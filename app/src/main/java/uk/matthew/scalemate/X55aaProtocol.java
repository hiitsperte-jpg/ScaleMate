package uk.matthew.scalemate;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;

/**
 * Wire protocol for the 0x55aa GATT variant (LeFu hardware, e.g. newer
 * ES-CS20M revisions). Envelope: 55 AA | cmd | len16 BE | payload | checksum.
 */
public final class X55aaProtocol {

    public static final int CMD_MEASUREMENT = 0x14;        // basic flavor final
    public static final int CMD_EXTENDED_MEASUREMENT = 0x18; // extended flavor final
    public static final int CMD_STATUS = 0x11;
    public static final int CMD_SET_DISPLAY_UNIT = 0x90;
    public static final int CMD_USER_PROFILE = 0x96;
    public static final int CMD_SETTINGS = 0x97;

    public static final int LEN_MEASUREMENT = 7;
    public static final int LEN_EXTENDED_MEASUREMENT = 13;

    public static final int MAGIC0 = 0x55;
    public static final int MAGIC1 = 0xAA;

    // Advertisement parsing.
    public static final int ADV_PREFIX0 = 0x00;
    public static final int ADV_PREFIX1 = 0x04;

    public static final int STATUS_ZERO_CURRENT = 0x10;

    public static int checksum(byte[] data, int len) {
        int sum = 0;
        for (int i = 0; i < len; i++) sum += data[i] & 0xFF;
        return sum & 0xFF;
    }

    public static byte[] buildFrame(int cmd, byte[] payload) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(MAGIC0);
        out.write(MAGIC1);
        out.write(cmd);
        out.write((payload.length >> 8) & 0xFF);
        out.write(payload.length & 0xFF);
        out.write(payload, 0, payload.length);
        byte[] body = out.toByteArray();
        int ck = checksum(body, body.length);
        out.write(ck);
        return out.toByteArray();
    }

    /** Display unit command: [unit, 0, mode=0 (keep), 0]. 1=kg 2=lb 3=st:lb 4=st. */
    public static byte[] buildDisplayUnitCommand(int unitCode) {
        return buildFrame(CMD_SET_DISPLAY_UNIT, new byte[]{(byte) unitCode, 0, 0, 0});
    }

    /**
     * Guest profile for the extended flavor (slot 9, 0xFF mask, never
     * registers a user on the scale).
     */
    public static byte[] buildGuestProfileCommand(Sex sex, int ageYears,
            double heightM, boolean athlete, float lastWeightKg) {
        // The wire wants a birthday; derive one from the age (Jan 1).
        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        c.setTimeInMillis(System.currentTimeMillis());
        c.add(Calendar.YEAR, -ageYears);
        int year = c.get(Calendar.YEAR);
        int heightTenthCm = (int) Math.round(heightM * 1000);
        int weightCg = (int) Math.round(lastWeightKg * 100);
        int method = 2; // algorithm 0x04 equivalent
        int flags = (athlete ? 0x68 : 0xA8) | method;
        byte[] p = new byte[14];
        p[0] = (byte) (((sex == Sex.MALE ? 1 : 2) << 4) | 9);
        p[1] = (byte) ((year >> 8) & 0xFF);
        p[2] = (byte) (year & 0xFF);
        p[3] = 1;  // month (derived birthday)
        p[4] = 1;  // day
        p[5] = (byte) ((heightTenthCm >> 8) & 0xFF);
        p[6] = (byte) (heightTenthCm & 0xFF);
        p[7] = (byte) ((weightCg >> 24) & 0xFF);
        p[8] = (byte) ((weightCg >> 16) & 0xFF);
        p[9] = (byte) ((weightCg >> 8) & 0xFF);
        p[10] = (byte) (weightCg & 0xFF);
        p[11] = (byte) flags;
        p[12] = (byte) 0xFF; // guest mask
        p[13] = 0x05;        // normal impedance pass
        return buildFrame(CMD_USER_PROFILE, p);
    }

    /** Set-time command (sub-op 1): 6-byte unix seconds BE + tz sign/hours. */
    public static byte[] buildSetTimeCommand(long unixSeconds, int utcOffsetSeconds) {
        int hours = Math.abs(utcOffsetSeconds) / 3600;
        if (hours > 14) hours = 14;
        byte[] p = new byte[9];
        p[0] = 0x01;
        for (int i = 0; i < 6; i++) {
            p[1 + i] = (byte) ((unixSeconds >> ((5 - i) * 8)) & 0xFF);
        }
        p[7] = (byte) (utcOffsetSeconds >= 0 ? 0 : 1);
        p[8] = (byte) hours;
        return buildFrame(CMD_SETTINGS, p);
    }

    public static final class Frame {
        public final int cmd;
        public final byte[] payload;

        Frame(int cmd, byte[] payload) {
            this.cmd = cmd; this.payload = payload;
        }
    }

    private static final int MAX_PAYLOAD_LEN = 64;
    private static final int HEADER_LEN = 5;

    /** Extract complete checksum-valid frames; consumes the buffer as it goes. */
    public static List<Frame> extractFrames(byte[] bytes) {
        List<Frame> frames = new ArrayList<>();
        ByteArrayOutputStream acc = new ByteArrayOutputStream();
        acc.write(bytes, 0, bytes.length);
        byte[] buf = acc.toByteArray();
        List<Byte> working = new ArrayList<>();
        for (byte b : buf) working.add(b);

        while (true) {
            int start = -1;
            for (int i = 0; i + 1 < working.size(); i++) {
                if ((working.get(i) & 0xFF) == MAGIC0 && (working.get(i + 1) & 0xFF) == MAGIC1) {
                    start = i;
                    break;
                }
            }
            if (start == -1) {
                working.subList(0, Math.max(0, working.size() - 1)).clear();
                return frames;
            }
            if (start > 0) working.subList(0, start).clear();
            if (working.size() < HEADER_LEN) return frames;

            int length = ((working.get(3) & 0xFF) << 8) | (working.get(4) & 0xFF);
            if (length > MAX_PAYLOAD_LEN) {
                working.subList(0, 2).clear();
                continue;
            }
            int total = HEADER_LEN + length + 1;
            if (working.size() < total) return frames;

            byte[] raw = new byte[total];
            for (int i = 0; i < total; i++) raw[i] = working.get(i);
            if (checksum(raw, total - 1) != (raw[total - 1] & 0xFF)) {
                working.subList(0, 2).clear();
                continue;
            }
            working.subList(0, total).clear();
            byte[] payload = new byte[length];
            System.arraycopy(raw, HEADER_LEN, payload, 0, length);
            frames.add(new Frame(raw[2] & 0xFF, payload));
        }
    }

    public static final class Measurement {
        public final float weightKg;
        public final int resistance;
        public final int status;
        public final boolean isFinal;

        Measurement(float w, int r, int status) {
            this.weightKg = w; this.resistance = r; this.status = status;
            this.isFinal = (status & 0x0F) == 1;
        }
    }

    public static Measurement parseMeasurement(byte[] p) {
        if (p.length < LEN_MEASUREMENT) return null;
        int w = ((p[1] & 0xFF) << 24) | ((p[2] & 0xFF) << 16)
                | ((p[3] & 0xFF) << 8) | (p[4] & 0xFF);
        float weight = (float) (Math.round(w) / 100.0);
        int r = ((p[5] & 0xFF) << 8) | (p[6] & 0xFF);
        return new Measurement(weight, r, p[0] & 0xFF);
    }

    public static final class ExtendedMeasurement {
        public final float weightKg;
        public final int resistance;
        public final int status;
        public final int slot;
        public final float bmi;
        public final float bodyFat;
        public final boolean isFinal;

        ExtendedMeasurement(float w, int r, int status, int slot, float bmi, float bf) {
            this.weightKg = w; this.resistance = r; this.status = status;
            this.slot = slot; this.bmi = bmi; this.bodyFat = bf;
            this.isFinal = (status & 0x0F) == 1;
        }
    }

    public static ExtendedMeasurement parseExtendedMeasurement(byte[] p) {
        if (p.length < LEN_EXTENDED_MEASUREMENT) return null;
        long w = ((p[3] & 0xFFL) << 24) | ((p[4] & 0xFFL) << 16)
                | ((p[5] & 0xFFL) << 8) | (p[6] & 0xFFL);
        float weight = (float) (Math.round(w) / 100.0);
        int r = ((p[7] & 0xFF) << 8) | (p[8] & 0xFF);
        int slot = p[2] & 0xFF;
        int bmiRaw = ((p[9] & 0xFF) << 8) | (p[10] & 0xFF);
        int bfRaw = ((p[11] & 0xFF) << 8) | (p[12] & 0xFF);
        return new ExtendedMeasurement(weight, r, p[0] & 0xFF, slot,
                bmiRaw / 10.0f, bfRaw / 10.0f);
    }

    /** Advertisement shape check for the 0x1A10 manufacturer-data payload. */
    public static boolean isAdvertisement(byte[] p) {
        return p != null && p.length >= 10
                && p[0] == ADV_PREFIX0 && p[1] == ADV_PREFIX1;
    }

    public static int parseModelId(byte[] p) {
        if (p.length < 4) return -1;
        return ((p[2] & 0xFF) << 8) | (p[3] & 0xFF);
    }

    public static boolean isExtendedModel(int modelId) {
        return modelId == 0x0030 || modelId == 0x0031;
    }

    private X55aaProtocol() {}
}
