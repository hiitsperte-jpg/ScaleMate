package uk.matthew.scalemate;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Calendar;

/**
 * Wire protocol for the QN-series Renpho ES-CS20M (extended + basic flavors).
 * Frames are: opcode, length, vendor byte, ... , checksum (sum of all
 * preceding bytes & 0xFF).
 */
public final class QnProtocol {

    public static final int OP_MEASUREMENT = 0x10;
    public static final int OP_UNIT_REQUEST = 0x12;
    public static final int OP_MEAS_INIT_REQUEST = 0x14;
    public static final int OP_EXTENDED_METRICS_1 = 0x15;
    public static final int OP_EXTENDED_METRICS_2 = 0x16;
    public static final int OP_PRE_MEASUREMENT = 0x21;
    public static final int OP_STORED_MEASUREMENT = 0x23;
    public static final int OP_USER_PROFILE = 0xA0;
    public static final int OP_PROFILE_ACK = 0xA1;

    public static final int LEN_EXTENDED_MEASUREMENT = 0x0E;
    public static final int LEN_EXTENDED_MEASUREMENT_LONG = 0x0F;
    public static final int LEN_BASIC_MEASUREMENT = 0x0B;
    public static final int LEN_EXTENDED_PRE_MEASUREMENT = 0x05;

    public static final byte DEFAULT_VENDOR = (byte) 0xFF;

    // Extended flavor status (frame byte 4).
    public static final int ST_UNSTABLE = 0;
    public static final int ST_STABLE = 1;
    public static final int ST_STABLE_WITH_METRICS = 2;

    // Basic flavor status (frame byte 5).
    public static final int BASIC_SETTLING = 0x00;
    public static final int BASIC_BIA_RUNNING = 0x11;
    public static final int BASIC_FINAL = 0x01;

    private static final long EPOCH_OFFSET = 946656000L; // 2000-01-01 UTC

    public static int checksum(byte[] data, int len) {
        int sum = 0;
        for (int i = 0; i < len; i++) sum += data[i] & 0xFF;
        return sum & 0xFF;
    }

    public static int checksum(byte[] data) {
        return checksum(data, data.length);
    }

    /** Set display unit: 1=kg 2=lb 8=st:lb 16=st. Returns 9 bytes. */
    public static byte[] buildUnitCommand(int unitByte, int vendor) {
        byte[] p = new byte[]{0x13, 0x09, (byte) vendor, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00};
        p[3] = (byte) unitByte;
        p[8] = (byte) checksum(p, 8);
        return p;
    }

    /** Measurement initiation command with the current timestamp. */
    public static byte[] buildMeasInitCommand(int vendor) {
        byte[] p = new byte[8];
        p[0] = 0x20; p[1] = 0x08; p[2] = (byte) vendor;
        long ts = System.currentTimeMillis() / 1000L - EPOCH_OFFSET;
        // little-endian uint32 at offset 3
        p[3] = (byte) (ts & 0xFF);
        p[4] = (byte) ((ts >> 8) & 0xFF);
        p[5] = (byte) ((ts >> 16) & 0xFF);
        p[6] = (byte) ((ts >> 24) & 0xFF);
        p[7] = (byte) checksum(p, 7);
        return p;
    }

    public static byte[] buildEndMeasurementCommand(int vendor) {
        byte[] p = new byte[]{0x1F, 0x05, (byte) vendor, 0x10, 0x00};
        p[4] = (byte) checksum(p, 4);
        return p;
    }

    /** Stored-measurement query, basic flavor. Delivering records deletes them. */
    public static byte[] buildStoredQueryBasic(int vendor) {
        byte[] p = new byte[]{0x22, 0x04, (byte) vendor, 0x00};
        p[3] = (byte) checksum(p, 3);
        return p;
    }

    /**
     * 13-byte guest-mode user profile command (guest sentinels, nothing
     * persists on the scale). algorithm 0x04 default; 0x00 disables body fat.
     */
    public static byte[] buildUserProfileCommand(int sexByte, int age,
            double heightM, boolean athlete, int algorithm) {
        int heightMm = (int) Math.round(heightM * 1000);
        if (heightMm < 0) heightMm = 0;
        if (heightMm > 0xFFFF) heightMm = 0xFFFF;
        int flag = (algorithm + (athlete ? 0x0A : 0)) & 0xFF;
        byte[] p = new byte[]{
                (byte) OP_USER_PROFILE, 0x0D, 0x02,
                (byte) 0xFE, // guest user id
                (byte) 0xFF, (byte) 0xEE, // guest pads
                (byte) (sexByte & 0xFF),
                (byte) (age & 0xFF),
                (byte) ((heightMm >> 8) & 0xFF),
                (byte) (heightMm & 0xFF),
                (byte) flag,
                0x02, // trailer tail
                0x00};
        p[12] = (byte) checksum(p, 12);
        return p;
    }

    /** Parsed basic-flavor measurement frame (10 0b). */
    public static final class BasicFrame {
        public final float weightKg;
        public final int status;
        public final int r1;
        public final int r2;

        BasicFrame(float w, int status, int r1, int r2) {
            this.weightKg = w; this.status = status; this.r1 = r1; this.r2 = r2;
        }
    }

    public static BasicFrame parseBasicMeasurement(byte[] p) {
        int w = ((p[3] & 0xFF) << 8) | (p[4] & 0xFF);
        int r1 = ((p[6] & 0xFF) << 8) | (p[7] & 0xFF);
        int r2 = ((p[8] & 0xFF) << 8) | (p[9] & 0xFF);
        return new BasicFrame(Math.round(w / 100.0f * 100) / 100.0f, p[5] & 0xFF, r1, r2);
    }

    /** Parsed extended-flavor measurement frame (10 0e / 10 0f). */
    public static final class ExtendedFrame {
        public final float weightKg;
        public final int status;
        public final int userId;
        public final boolean hasBodyFat;
        public final float bodyFat;
        public final int r1;
        public final int r2;

        ExtendedFrame(float w, int status, int userId,
                boolean hasBodyFat, float bodyFat, int r1, int r2) {
            this.weightKg = w; this.status = status; this.userId = userId;
            this.hasBodyFat = hasBodyFat; this.bodyFat = bodyFat;
            this.r1 = r1; this.r2 = r2;
        }
    }

    public static ExtendedFrame parseExtendedMeasurement(byte[] p) {
        int status = p[4] & 0xFF;
        int userId = p[3] & 0xFF;
        int w = ((p[5] & 0xFF) << 8) | (p[6] & 0xFF);
        float weight = (float) (Math.round(w) / 100.0);
        boolean hasBf = false;
        float bf = 0;
        int r1 = 0, r2 = 0;
        if (status == ST_STABLE_WITH_METRICS && p.length >= 13) {
            int bfRaw = ((p[11] & 0xFF) << 8) | (p[12] & 0xFF);
            if (bfRaw != 0) {
                hasBf = true;
                bf = (float) (Math.round(bfRaw / 10.0 * 10) / 10.0);
            }
            r1 = ((p[7] & 0xFF) << 8) | (p[8] & 0xFF);
            r2 = ((p[9] & 0xFF) << 8) | (p[10] & 0xFF);
        }
        return new ExtendedFrame(weight, status, userId, hasBf, bf, r1, r2);
    }

    /** Parsed stored (offline) record. */
    public static final class StoredFrame {
        public final int count;
        public final int index;
        public final long timestampUnix;
        public final float weightKg;
        public final int r1;
        public final int r2;
        public final boolean hasBodyFat;
        public final float bodyFat;
        public final boolean extended;

        StoredFrame(int count, int index, long ts, float w, int r1, int r2,
                boolean hasBf, float bf, boolean extended) {
            this.count = count; this.index = index; this.timestampUnix = ts;
            this.weightKg = w; this.r1 = r1; this.r2 = r2;
            this.hasBodyFat = hasBf; this.bodyFat = bf; this.extended = extended;
        }
    }

    public static StoredFrame parseStoredMeasurement(byte[] p) {
        boolean extended = p.length >= 19;
        int count = p[3] & 0xFF;
        int index = p[4] & 0xFF;
        if (count == 0) return new StoredFrame(0, 0, 0, 0, 0, 0, false, 0, extended);
        long ts;
        float w;
        int r1, r2;
        boolean hasBf = false;
        float bf = 0;
        if (extended) {
            ts = readUInt32LE(p, 6) + EPOCH_OFFSET;
            w = (float) ((((p[10] & 0xFF) << 8) | (p[11] & 0xFF)) / 100.0);
            r1 = ((p[12] & 0xFF) << 8) | (p[13] & 0xFF);
            r2 = ((p[14] & 0xFF) << 8) | (p[15] & 0xFF);
            int bfRaw = ((p[16] & 0xFF) << 8) | (p[17] & 0xFF);
            if (bfRaw != 0) { hasBf = true; bf = bfRaw / 10.0f; }
        } else {
            ts = readUInt32LE(p, 5) + EPOCH_OFFSET;
            w = (float) ((((p[9] & 0xFF) << 8) | (p[10] & 0xFF)) / 100.0);
            r1 = ((p[11] & 0xFF) << 8) | (p[12] & 0xFF);
            r2 = ((p[13] & 0xFF) << 8) | (p[14] & 0xFF);
        }
        return new StoredFrame(count, index, ts, w, r1, r2, hasBf, bf, extended);
    }

    static long readUInt32LE(byte[] p, int off) {
        return ((p[off] & 0xFFL)) | ((p[off + 1] & 0xFFL) << 8)
                | ((p[off + 2] & 0xFFL) << 16) | ((p[off + 3] & 0xFFL) << 24);
    }

    /** True when a notification passes the frame checksum (offsets per opcode). */
    public static boolean checksumOk(byte[] p) {
        if (p.length < 2) return false;
        return (checksum(p, p.length - 1) & 0xFF) == (p[p.length - 1] & 0xFF);
    }

    private QnProtocol() {}
}
