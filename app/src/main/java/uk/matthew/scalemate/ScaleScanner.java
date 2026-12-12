package uk.matthew.scalemate;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.ParcelUuid;

import java.util.List;

/**
 * Finds Renpho-scale-shaped BLE devices nearby. Renpho scales advertise in
 * several shapes: QN/AABB manufacturer data under company 0xFFFF, the
 * 0x55aa variant under company 0x1A10, or FFF0/FFE0 service UUIDs. We scan
 * unfiltered and match client-side so nothing is dropped by a filter.
 */
public final class ScaleScanner {

    public static final class Hit {
        public BluetoothDevice device;
        public String name;
        public int rssi;
        public boolean x55aaExtended;
        public String kind = "unknown";
    }

    public interface Listener {
        void onCleared();
        void onHit(Hit hit);
        void onError(String message);
    }

    private static final int MFG_QN = 0xFFFF;
    private static final int MFG_X55AA = 0x1A10;

    private static final String[] NAME_HINTS =
            {"renpho", "qn-scale", "qn_", "es-cs", "es26", "es30", "es32", "arboleaf", "r-msc"};

    private final Context context;
    private final Listener listener;
    private volatile boolean matchAll = false;
    private ScanCallback activeCallback;
    private boolean scanning;

    public ScaleScanner(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
    }

    public boolean isScanning() {
        return scanning;
    }

    public void setMatchAll(boolean all) {
        this.matchAll = all;
    }

    private static boolean nameMatches(String name) {
        if (name == null) return false;
        String n = name.toLowerCase();
        for (String hint : NAME_HINTS) {
            if (n.contains(hint)) return true;
        }
        return false;
    }

    private boolean matchResult(ScanResult result, Hit out) {
        BluetoothDevice d = result.getDevice();
        ScanRecord rec = result.getScanRecord();
        String name = rec == null ? null : rec.getDeviceName();
        String address = d.getAddress();

        if (rec != null) {
            byte[] m = rec.getManufacturerSpecificData(MFG_X55AA);
            if (m != null && X55aaProtocol.isAdvertisement(m)) {
                out.kind = "0x55aa";
                out.x55aaExtended = X55aaProtocol.isExtendedModel(
                        X55aaProtocol.parseModelId(m));
                out.device = d; out.name = name == null ? "Renpho scale" : name;
                out.rssi = result.getRssi();
                return true;
            }
            byte[] q = rec.getManufacturerSpecificData(MFG_QN);
            if (q != null && q.length >= 8 && (q[0] & 0xFF) == 0xAA && (q[1] & 0xFF) == 0xBB) {
                byte[] mac = parseMac(address);
                if (mac == null || echoMatchesForward(q, 2, mac)) {
                    out.kind = "aabb (broadcast only)";
                    out.device = d; out.name = name == null ? "Renpho scale" : name;
                    out.rssi = result.getRssi();
                    return true;
                }
            }
            if (q != null && q.length >= 11) {
                byte[] mac = parseMac(address);
                if (mac == null || echoMatchesReversed(q, 5, mac)) {
                    out.kind = "QN";
                    out.device = d; out.name = name == null ? "Renpho scale" : name;
                    out.rssi = result.getRssi();
                    return true;
                }
            }
            List<ParcelUuid> su = rec.getServiceUuids();
            if (su != null) {
                for (ParcelUuid u : su) {
                    String s = u.toString();
                    if (s.startsWith("0000fff0") || s.startsWith("0000ffe0")
                            || s.startsWith("00001a10")) {
                        out.kind = s.startsWith("00001a10") ? "0x55aa" : "QN";
                        out.device = d; out.name = name == null ? "Renpho scale" : name;
                        out.rssi = result.getRssi();
                        return true;
                    }
                }
            }
        }
        if (nameMatches(name)) {
            out.kind = "name match";
            out.device = d; out.name = name; out.rssi = result.getRssi();
            return true;
        }
        if (matchAll) {
            out.kind = "not identified";
            out.device = d; out.name = name == null ? "(no name)" : name;
            out.rssi = result.getRssi();
            return true;
        }
        return false;
    }

    private static byte[] parseMac(String address) {
        if (address == null) return null;
        String[] parts = address.split(":");
        if (parts.length != 6) return null;
        byte[] mac = new byte[6];
        try {
            for (int i = 0; i < 6; i++) mac[i] = (byte) Integer.parseInt(parts[i], 16);
        } catch (NumberFormatException e) {
            return null;
        }
        return mac;
    }

    private static boolean echoMatchesForward(byte[] p, int off, byte[] mac) {
        for (int i = 0; i < 6; i++) {
            if ((p[off + i] & 0xFF) != (mac[i] & 0xFF)) return false;
        }
        return true;
    }

    private static boolean echoMatchesReversed(byte[] p, int off, byte[] mac) {
        for (int i = 0; i < 6; i++) {
            if ((p[off + i] & 0xFF) != (mac[5 - i] & 0xFF)) return false;
        }
        return true;
    }

    public void startScan() {
        stopScan();
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            listener.onError("Bluetooth is off");
            return;
        }
        if (android.os.Build.VERSION.SDK_INT >= 31 && context.checkSelfPermission(
                Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
            listener.onError("Missing scan permission");
            return;
        }
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build();
        activeCallback = new ScanCallback() {
            @Override
            public void onScanResult(int callbackType, ScanResult result) {
                Hit hit = new Hit();
                if (matchResult(result, hit)) listener.onHit(hit);
            }

            @Override
            public void onScanFailed(int errorCode) {
                scanning = false;
                listener.onError("Scan failed (" + errorCode + ")");
            }
        };
        scanning = true;
        listener.onCleared();
        adapter.getBluetoothLeScanner().startScan(null, settings, activeCallback);
    }

    public void stopScan() {
        if (!scanning || activeCallback == null) {
            scanning = false;
            return;
        }
        scanning = false;
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter != null && adapter.isEnabled()) {
            try {
                adapter.getBluetoothLeScanner().stopScan(activeCallback);
            } catch (Exception ignored) {}
        }
        activeCallback = null;
    }
}
