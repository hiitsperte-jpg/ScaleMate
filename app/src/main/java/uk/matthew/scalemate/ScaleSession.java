package uk.matthew.scalemate;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.TimeZone;
import java.util.UUID;

/**
 * Drives a connected Renpho scale over GATT. Handles three wire variants:
 * the QN-series protocol (services FFF0 / FFE0), the 0x55aa variant
 * (service 1A10) and the MorphoScan family (R-MSC02/R-MSC04, also 1A10,
 * data on indicate 2A12). Session runs in guest mode, so nothing is
 * registered on the scale and the official app keeps working.
 */
public final class ScaleSession {

    public interface Listener {
        void onState(String line);
        void onLive(float weightKg);
        void onFinal(ReadingsDb.Reading r);
        void onLog(String line);
        void onDisconnected(String reason);
    }

    // QN-series (ES-CS20M, FFF0 layout)
    private static final UUID SVC_FFF0 = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb");
    private static final UUID CHR_FFF1 = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb");
    private static final UUID CHR_FFF2 = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb");

    // Other QN scales (FFE0 layout)
    private static final UUID SVC_FFE0 = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb");
    private static final UUID CHR_FFE1 = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb");
    private static final UUID CHR_FFE3 = UUID.fromString("0000ffe3-0000-1000-8000-00805f9b34fb");

    // 0x55aa variant
    private static final UUID SVC_1A10 = UUID.fromString("00001a10-0000-1000-8000-00805f9b34fb");
    private static final UUID CHR_2A10 = UUID.fromString("00002a10-0000-1000-8000-00805f9b34fb");
    private static final UUID CHR_2A11 = UUID.fromString("00002a11-0000-1000-8000-00805f9b34fb");
    private static final UUID CHR_2A12 = UUID.fromString("00002a12-0000-1000-8000-00805f9b34fb");

    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private static final int GUEST_USER_ID = 0xFE;
    private static final int UNASSIGNED_USER_ID = 0xF0;

    private static final String TAG = "ScaleSession";

    private final Context context;
    private final ScaleProfile profile;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private BluetoothGatt gatt;
    private final Deque<byte[]> writeQueue = new ArrayDeque<>();

    private volatile boolean unitSet;
    private volatile boolean measInitSet;
    private volatile boolean profileSent;
    private volatile boolean finalDelivered;
    private volatile boolean closed;
    private int vendor = QnProtocol.DEFAULT_VENDOR;

    private enum Mode { PENDING, QN, X55AA, MORPHO }
    private Mode mode = Mode.PENDING;
    private boolean x55aaExtended = false;
    private final ByteArrayOutputStream x55aaBuffer = new ByteArrayOutputStream();

    // Morpho state
    private BluetoothGattCharacteristic morphoIndicate;
    private BluetoothGattCharacteristic pickWriteChar;
    private int morphoFramesReceived;
    private final MorphoProtocol.FragmentReassembler morphoReassembler =
            new MorphoProtocol.FragmentReassembler();
    private Float heldFinalWeight;
    private boolean fallbackPosted;

    // Reconnect state
    private BluetoothDevice connectedDevice;
    private int connectAttempts;
    private final Runnable reconnectRunnable = new Runnable() {
        @Override public void run() {
            if (closed || connectedDevice == null) return;
            connectAttempts++;
            try {
                if (Build.VERSION.SDK_INT >= 31 && context.checkSelfPermission(
                        "android.permission.BLUETOOTH_CONNECT")
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    return;
                }
                new ScaleSession(context, profile, listener, connectedDevice).run();
            } catch (Exception e) {
                Log.e(TAG, "reconnect failed", e);
            }
        }
    };
    private final Runnable fallbackEmit = new Runnable() {
        @Override public void run() {
            if (!fallbackPosted && heldFinalWeight != null) {
                fallbackPosted = true;
                Log.d(TAG, "no composition record within 20s, emitting weight only");
                ReadingsDb.Reading r = new ReadingsDb.Reading();
                r.weightKg = heldFinalWeight;
                r.source = "Renpho MorphoScan (weight)";
                listener.onFinal(r);
            }
        }
    };

    private static int nextSeq = 0;
    private static synchronized int nextSeq() { return nextSeq = (nextSeq + 1) & 0xFF; }

    public ScaleSession(Context context, ScaleProfile profile, Listener listener) {
        this.context = context;
        this.profile = profile;
        this.listener = listener;
    }

    /** Reconnect constructor: reuses a device we already know. */
    private ScaleSession(Context context, ScaleProfile profile, Listener listener,
            BluetoothDevice device) {
        this(context, profile, listener);
        this.connectedDevice = device;
    }

    private void run() {
        listener.onState("Connecting...");
        if (Build.VERSION.SDK_INT >= 31 && context.checkSelfPermission(
                "android.permission.BLUETOOTH_CONNECT")
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            listener.onDisconnected("Missing Bluetooth permission");
            return;
        }
        if (Build.VERSION.SDK_INT >= 23) {
            gatt = connectedDevice.connectGatt(context, false, callback,
                    BluetoothDevice.TRANSPORT_LE);
        } else {
            gatt = connectedDevice.connectGatt(context, false, callback);
        }
    }

    public void start(BluetoothDevice device) {
        this.connectedDevice = device;
        run();
    }

    public void close() {
        closed = true;
        main.removeCallbacks(reconnectRunnable);
        main.removeCallbacks(fallbackEmit);
        if (gatt != null) {
            try { gatt.disconnect(); gatt.close(); } catch (Exception ignored) {}
            gatt = null;
        }
    }

    private void scheduleReconnect() {
        if (closed || connectedDevice == null) {
            listener.onDisconnected("disconnected");
            return;
        }
        long delay = connectAttempts <= 3 ? 25000L : 15000L;
        if (connectAttempts > 40) {
            Log.d(TAG, "giving up reconnect after " + connectAttempts + " attempts");
            listener.onDisconnected("couldn't reconnect");
            return;
        }
        Log.d(TAG, "reconnecting in " + delay + "ms (attempt " + (connectAttempts + 1) + ")");
        listener.onState("Connection lost. Reconnecting ("
                + (connectAttempts + 1) + ")...");
        main.postDelayed(reconnectRunnable, delay);
    }

    private final BluetoothGattCallback callback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                listener.onState("Connected, discovering services...");
                g.discoverServices();
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                if (!closed) {
                    connectAttempts = 0;
                    scheduleReconnect();
                }
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            BluetoothGattService svc = g.getService(SVC_FFF0);
            if (svc != null && svc.getCharacteristic(CHR_FFF1) != null) {
                mode = Mode.QN;
                subscribe(g, svc, CHR_FFF1);
                return;
            }
            svc = g.getService(SVC_FFE0);
            if (svc != null && svc.getCharacteristic(CHR_FFE1) != null) {
                mode = Mode.QN;
                subscribe(g, svc, CHR_FFE1);
                return;
            }
            svc = g.getService(SVC_1A10);
            if (svc != null && svc.getCharacteristic(CHR_2A10) != null) {
                BluetoothGattCharacteristic ind =
                        svc.getCharacteristic(MorphoProtocol.CHAR_INDICATE);
                if (ind != null) {
                    mode = Mode.MORPHO;
                    morphoIndicate = ind;
                    subscribeMorpho(g, ind);
                    return;
                }
                mode = Mode.X55AA;
                subscribe(g, svc, CHR_2A10);
                return;
            }
            listener.onDisconnected("No known Renpho service on this device");
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            if (mode == Mode.MORPHO) {
                listener.onState("Handshaking with scale");
                long now = System.currentTimeMillis() / 1000L;
                TimeZone tz = TimeZone.getDefault();
                int zoneMin = (tz.getOffset(now * 1000L)) / 60000;
                send(MorphoProtocol.buildClock(nextSeq(), now, zoneMin));
                // The b2 guest profile stays out for the R-MSC02: writing a
                // profile slot it may not expect can wedge its firmware.
                // Weight and the 0x25 record still arrive without it.
                pickWriteChar = gatt.getService(SVC_1A10).getCharacteristic(CHR_2A11);
                return;
            }
            listener.onState("Watching for measurements...");
            if (mode == Mode.X55AA && x55aaExtended) {
                send(x55Protocol.time);
                send(x55Protocol.unit);
                send(x55Protocol.profile);
            }
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g,
                BluetoothGattCharacteristic c, int status) {
            if (mode == Mode.MORPHO && c != null && c.equals(pickWriteChar)) {
                pickWriteChar = null;
                Log.d(TAG, "morpho handshake sent");
                return;
            }
            writeNext();
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g,
                BluetoothGattCharacteristic c) {
            byte[] data = c.getValue();
            if (data == null) return;
            if (mode == Mode.MORPHO) {
                handleMorpho(c, data);
            } else if (mode == Mode.X55AA) {
                handleX55aa(data);
            } else {
                handleQn(data);
            }
        }
    };

    private static final class X55Preload {
        final byte[] time, unit, profile;
        X55Preload(byte[] time, byte[] unit, byte[] profile) {
            this.time = time; this.unit = unit; this.profile = profile;
        }
    }

    private X55Preload x55Protocol;

    /** Call before start() when the device was identified as an extended 0x55aa model. */
    public void setX55aaExtended(boolean extended) {
        x55aaExtended = extended;
    }

    private void subscribe(BluetoothGatt g, BluetoothGattService svc, UUID notifyUuid) {
        BluetoothGattCharacteristic c = svc.getCharacteristic(notifyUuid);
        if (c == null) {
            listener.onDisconnected("Notify characteristic missing");
            return;
        }
        g.setCharacteristicNotification(c, true);
        BluetoothGattDescriptor d = c.getDescriptor(CCCD);
        if (d != null) {
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            } else {
                d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                g.writeDescriptor(d);
            }
        }
        if (mode == Mode.X55AA && x55aaExtended) {
            long now = System.currentTimeMillis() / 1000L;
            java.util.TimeZone tz = java.util.TimeZone.getDefault();
            int offset = tz.getOffset(now) / 1000;
            x55Protocol = new X55Preload(
                    X55aaProtocol.buildSetTimeCommand(now, offset),
                    X55aaProtocol.buildDisplayUnitCommand(profile.x55aaUnitCode()),
                    X55aaProtocol.buildGuestProfileCommand(profile.sexType, profile.age,
                            profile.heightM, profile.athlete, 70f));
        }
    }

    private void subscribeMorpho(BluetoothGatt g, BluetoothGattCharacteristic indicate) {
        g.setCharacteristicNotification(indicate, true);
        BluetoothGattDescriptor d = indicate.getDescriptor(CCCD);
        if (d == null) {
            listener.onDisconnected("No CCCD on 2A12");
            return;
        }
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_INDICATION_VALUE);
        } else {
            d.setValue(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE);
            g.writeDescriptor(d);
        }
    }

    private void send(byte[] data) {
        if (gatt == null) return;
        writeQueue.add(data);
        if (writeQueue.size() == 1) writeNext();
    }

    private void writeNext() {
        if (gatt == null || writeQueue.isEmpty()) return;
        byte[] data = writeQueue.peek();
        BluetoothGattCharacteristic target = pickWriteChar();
        if (target == null) { writeQueue.clear(); return; }
        if (Build.VERSION.SDK_INT >= 33) {
            gatt.writeCharacteristic(target, data,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        } else {
            target.setValue(data);
            target.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            gatt.writeCharacteristic(target);
        }
    }

    private BluetoothGattCharacteristic pickWriteChar() {
        if (gatt == null) return null;
        if (mode == Mode.MORPHO) {
            return gatt.getService(SVC_1A10).getCharacteristic(CHR_2A11);
        }
        BluetoothGattService s;
        UUID w;
        if (mode == Mode.X55AA) { s = gatt.getService(SVC_1A10); w = CHR_2A11; }
        else {
            s = gatt.getService(SVC_FFF0);
            if (s == null) s = gatt.getService(SVC_FFE0);
            w = s != null && s.getCharacteristic(CHR_FFF2) != null ? CHR_FFF2 : CHR_FFE3;
        }
        return s == null ? null : s.getCharacteristic(w);
    }

    // ---- MorphoScan family (R-MSC02) ----

    private void handleMorpho(BluetoothGattCharacteristic c, byte[] d) {
        morphoFramesReceived++;
        if (morphoFramesReceived == 1) listener.onLog("First data from the scale");
        Log.d(TAG, "morpho frame " + Arrays.toString(d));
        byte[] frame = d;
        if (c.equals(morphoIndicate) && (d[0] & 0xFF) >= 0xAD) {
            byte[] assembled = morphoReassembler.push(d);
            if (assembled == null) return;
            Log.d(TAG, "morpho reassembled " + Arrays.toString(assembled));
            frame = assembled;
        }
        MorphoProtocol.Frame f = MorphoProtocol.validateFrame(frame);
        if (f == null) {
            listener.onLog("Unreadable frame from scale: " + hex(frame));
            return;
        }
        switch (f.cmd) {
            case MorphoProtocol.CMD_STATUS:
                send(MorphoProtocol.buildAck(frame[5] & 0xFF));
                return;
            case MorphoProtocol.CMD_LIVE: {
                Float live = MorphoProtocol.decodeWeight(frame, f.frameLen);
                if (live != null) listener.onLive(live);
                return;
            }
            case MorphoProtocol.CMD_FINAL: {
                Float fin = MorphoProtocol.decodeWeight(frame, f.frameLen);
                if (fin != null) {
                    heldFinalWeight = fin;
                    fallbackPosted = false;
                    main.removeCallbacks(fallbackEmit);
                    main.postDelayed(fallbackEmit, 20_000L);
                }
                return;
            }
            case MorphoProtocol.CMD_RECORD: {
                if (heldFinalWeight == null) return;
                MorphoProtocol.Record rec = MorphoProtocol.decodeRecord(frame);
                if (rec != null && Math.abs(rec.weightKg - heldFinalWeight) <= 0.5) {
                    main.removeCallbacks(fallbackEmit);
                    finalDelivered = true;
                    ReadingsDb.Reading r = new ReadingsDb.Reading();
                    r.weightKg = rec.weightKg;
                    r.source = "Renpho MorphoScan";
                    if (rec.fatPercent > 0) r.bodyFat = rec.fatPercent;
                    if (rec.bmi > 0) r.bmi = rec.bmi;
                    if (rec.skeletalMusclePercent > 0) r.muscle = rec.skeletalMusclePercent;
                    fillDerived(r);
                    listener.onFinal(r);
                }
                return;
            }
            default:
                Log.d(TAG, "morpho cmd 0x" + Integer.toHexString(f.cmd) + " ignored");
                return;
        }
    }

    // ---- QN series ----

    private void handleQn(byte[] p) {
        if (p.length < 2) return;
        if (!QnProtocol.checksumOk(p)) return;
        int opcode = p[0] & 0xFF;
        int length = p[1] & 0xFF;
        if (p.length >= 3 && opcode != QnProtocol.OP_USER_PROFILE
                && opcode != QnProtocol.OP_PROFILE_ACK) {
            vendor = p[2] & 0xFF;
        }
        switch (opcode) {
            case QnProtocol.OP_UNIT_REQUEST:
                if (!unitSet) {
                    unitSet = true;
                    send(QnProtocol.buildUnitCommand(profile.qnUnitByte(), vendor));
                }
                break;
            case QnProtocol.OP_MEAS_INIT_REQUEST:
                if (!measInitSet) {
                    measInitSet = true;
                    send(QnProtocol.buildMeasInitCommand(vendor));
                }
                break;
            case QnProtocol.OP_PRE_MEASUREMENT:
                if (length >= QnProtocol.LEN_EXTENDED_PRE_MEASUREMENT
                        && vendor == (QnProtocol.DEFAULT_VENDOR & 0xFF)) {
                    if (!profileSent) {
                        profileSent = true;
                        send(QnProtocol.buildUserProfileCommand(profile.sexType.value,
                                profile.age, profile.heightM, profile.athlete, 0x04));
                    }
                }
                // basic flavor takes no profile reply
                break;
            case QnProtocol.OP_MEASUREMENT:
                if (length == QnProtocol.LEN_EXTENDED_MEASUREMENT
                        || length == QnProtocol.LEN_EXTENDED_MEASUREMENT_LONG) {
                    handleQnExtendedFrame(p);
                } else if (length == QnProtocol.LEN_BASIC_MEASUREMENT) {
                    handleQnBasicFrame(p);
                }
                break;
            default:
                // stored records, metrics panels, acks: not used
                break;
        }
    }

    private void handleQnExtendedFrame(byte[] p) {
        QnProtocol.ExtendedFrame f = QnProtocol.parseExtendedMeasurement(p);
        if (p[3] != (byte) GUEST_USER_ID && p[3] != (byte) UNASSIGNED_USER_ID) {
            listener.onLog("note: frame user id 0x"
                    + Integer.toHexString(p[3] & 0xFF) + " (not guest)");
        }
        if (f.status == QnProtocol.ST_UNSTABLE) return;
        if (f.status == QnProtocol.ST_STABLE) {
            finalDelivered = false;
            listener.onLive(f.weightKg);
            return;
        }
        if (f.status != QnProtocol.ST_STABLE_WITH_METRICS || finalDelivered) return;
        finalDelivered = true;
        ReadingsDb.Reading r = new ReadingsDb.Reading();
        r.weightKg = f.weightKg;
        r.resistance = (f.r1 != 0 || f.r2 != 0) ? f.r1 : null;
        r.source = "Renpho QN extended";
        if (f.hasBodyFat) {
            r.bodyFat = f.bodyFat;
        } else if (r.resistance != null) {
            r.bodyFat = (float) BodyMath.calculateBodyFat(r.weightKg, profile.heightM,
                    profile.age, profile.sexType, f.r1 != 0 ? f.r1 : f.r2, profile.athlete);
        }
        fillDerived(r);
        send(QnProtocol.buildEndMeasurementCommand(vendor));
        listener.onFinal(r);
    }

    private void handleQnBasicFrame(byte[] p) {
        QnProtocol.BasicFrame f = QnProtocol.parseBasicMeasurement(p);
        if (f.status == QnProtocol.BASIC_SETTLING) {
            finalDelivered = false;
            listener.onLive(f.weightKg);
            return;
        }
        if (f.status == QnProtocol.BASIC_BIA_RUNNING) {
            listener.onLive(f.weightKg);
            return;
        }
        if (f.status != QnProtocol.BASIC_FINAL || finalDelivered) return;
        finalDelivered = true;
        ReadingsDb.Reading r = new ReadingsDb.Reading();
        r.weightKg = f.weightKg;
        r.source = "Renpho QN basic";
        if (f.r1 != 0 || f.r2 != 0) {
            int res = f.r1 != 0 ? f.r1 : f.r2;
            r.resistance = res;
            r.bodyFat = (float) BodyMath.calculateBodyFat(r.weightKg, profile.heightM,
                    profile.age, profile.sexType, res, profile.athlete);
        }
        fillDerived(r);
        send(QnProtocol.buildEndMeasurementCommand(vendor));
        listener.onFinal(r);
    }

    // ---- 0x55aa variant ----

    private void handleX55aa(byte[] data) {
        for (byte b : data) x55aaBuffer.write(b);
        byte[] buf = x55aaBuffer.toByteArray();
        x55aaBuffer.reset();
        java.util.List<X55aaProtocol.Frame> frames = X55aaProtocol.extractFrames(buf);
        for (X55aaProtocol.Frame fr : frames) {
            if (fr.cmd == X55aaProtocol.CMD_MEASUREMENT) {
                X55aaProtocol.Measurement m = X55aaProtocol.parseMeasurement(fr.payload);
                if (m == null) continue;
                if (!m.isFinal) {
                    finalDelivered = false;
                    listener.onLive(m.weightKg);
                } else if (!finalDelivered) {
                    finalDelivered = true;
                    ReadingsDb.Reading r = new ReadingsDb.Reading();
                    r.weightKg = m.weightKg;
                    r.source = "Renpho 0x55aa";
                    if (m.resistance > 0) {
                        r.resistance = m.resistance;
                        r.bodyFat = (float) BodyMath.calculateBodyFat(r.weightKg,
                                profile.heightM, profile.age, profile.sexType,
                                m.resistance, profile.athlete);
                    }
                    fillDerived(r);
                    listener.onFinal(r);
                }
            } else if (fr.cmd == X55aaProtocol.CMD_EXTENDED_MEASUREMENT) {
                X55aaProtocol.ExtendedMeasurement m =
                        X55aaProtocol.parseExtendedMeasurement(fr.payload);
                if (m == null) continue;
                if (!m.isFinal) {
                    finalDelivered = false;
                    listener.onLive(m.weightKg);
                } else if (!finalDelivered) {
                    finalDelivered = true;
                    ReadingsDb.Reading r = new ReadingsDb.Reading();
                    r.weightKg = m.weightKg;
                    r.source = "Renpho 0x55aa extended";
                    r.bmi = m.bmi > 0 ? m.bmi : null;
                    r.bodyFat = m.bodyFat > 0 ? m.bodyFat : null;
                    if (m.resistance > 0) r.resistance = m.resistance;
                    fillDerived(r);
                    listener.onFinal(r);
                }
            }
        }
        // keep any partial trailing bytes
        for (byte b : buf) x55aaBuffer.write(b);
    }

    private void fillDerived(ReadingsDb.Reading r) {
        if (r.bmi == null) r.bmi = (float) BodyMath.bmi(r.weightKg, profile.heightM);
        if (r.bodyFat == null || r.bodyFat <= 0) return;
        if (r.muscle == null) r.muscle = (float) BodyMath.muscleMass(r.weightKg, profile.sexType, r.bodyFat);
        if (r.water == null) r.water = (float) BodyMath.bodyWater(profile.sexType, r.bodyFat);
        if (r.bone == null) r.bone = (float) BodyMath.boneMass(r.weightKg, profile.sexType, r.bodyFat);
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x & 0xFF));
        return sb.toString();
    }
}
