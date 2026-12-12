package uk.matthew.scalemate;

/**
 * Renpho MorphoScan family (R-MSC02 / R-MSC04) on service 0x1A10.
 * Same 55 AA framing as the 0x55aa variant: 55 AA cmd len(u16 BE) payload
 * sum8, with the sum covering every byte before the checksum. Handshake
 * and frame layout follow the reverse-engineered R-MSC04 flow (clock b3,
 * guest profile b2, status acks b0, live 0x21 on notify, final 0x24 and
 * the fragmented composition record 0x25 on indicate).
 */
public final class MorphoProtocol {

    public static final java.util.UUID SERVICE_1A10 =
            java.util.UUID.fromString("00001a10-0000-1000-8000-00805f9b34fb");
    public static final java.util.UUID CHAR_NOTIFY =
            java.util.UUID.fromString("00002a10-0000-1000-8000-00805f9b34fb");
    public static final java.util.UUID CHAR_WRITE =
            java.util.UUID.fromString("00002a11-0000-1000-8000-00805f9b34fb");
    public static final java.util.UUID CHAR_INDICATE =
            java.util.UUID.fromString("00002a12-0000-1000-8000-00805f9b34fb");

    public static final int CMD_STATUS = 0x20;
    public static final int CMD_LIVE = 0x21;
    public static final int CMD_PROFILE_REPLY = 0x22;
    public static final int CMD_CLOCK_REPLY = 0x23;
    public static final int CMD_FINAL = 0x24;
    public static final int CMD_RECORD = 0x25;
    public static final int CMD_HISTORY = 0x26;

    private static final int CMD_PROFILE = 0xB2;
    private static final int CMD_CLOCK = 0xB3;
    private static final int CMD_ACK = 0xB0;

    /** The 0x25 record carries 36 payload bytes. */
    public static final int RECORD_PAYLOAD_LEN = 0x24;
    private static final int GUEST_SLOT = 0x09;
    private static final int GUEST_PROFILE_BYTE = 0xA9;

    public static final class Frame {
        public final int cmd, len, frameLen;
        Frame(int cmd, int len, int frameLen) { this.cmd = cmd; this.len = len; this.frameLen = frameLen; }
    }

    public static final class Record {
        public float weightKg, fatPercent, bmi, skeletalMusclePercent;
        public int visceralFat;
        public final int[] imp20 = new int[5];
        public final int[] imp100 = new int[5];
    }

    private static int sum8(byte[] b, int end) {
        int s = 0;
        for (int i = 0; i < end; i++) s += b[i] & 0xFF;
        return s & 0xFF;
    }

    public static byte[] buildFrame(int cmd, byte[] payload) {
        byte[] out = new byte[5 + payload.length + 1];
        out[0] = 0x55; out[1] = (byte) 0xAA; out[2] = (byte) cmd;
        out[3] = (byte) ((payload.length >> 8) & 0xFF);
        out[4] = (byte) (payload.length & 0xFF);
        System.arraycopy(payload, 0, out, 5, payload.length);
        out[out.length - 1] = (byte) sum8(out, out.length - 1);
        return out;
    }

    public static boolean isBareFrame(byte[] d) {
        return d.length >= 6 && d[0] == 0x55 && d[1] == (byte) 0xAA;
    }

    public static Frame validateFrame(byte[] d) {
        if (!isBareFrame(d)) return null;
        int len = ((d[3] & 0xFF) << 8) | (d[4] & 0xFF);
        int frameLen = 5 + len + 1;
        if (d.length < frameLen) return null;
        if ((d[frameLen - 1] & 0xFF) != sum8(d, frameLen - 1)) return null;
        return new Frame(d[2] & 0xFF, len, frameLen);
    }

    /** b3 clock: seq, 07 01 01, unix seconds u32 BE, zone u16 BE, 00. */
    public static byte[] buildClock(int seq, long unixSeconds, int zoneMinutesEast) {
        int zone;
        if (zoneMinutesEast >= 0 && zoneMinutesEast <= 840) {
            zone = zoneMinutesEast;
        } else {
            int west = Math.min(720, -zoneMinutesEast);
            zone = 0x8000 | west;
        }
        byte[] p = new byte[11];
        p[0] = (byte) seq; p[1] = 0x07; p[2] = 0x01; p[3] = 0x01;
        p[4] = (byte) ((unixSeconds >>> 24) & 0xFF);
        p[5] = (byte) ((unixSeconds >>> 16) & 0xFF);
        p[6] = (byte) ((unixSeconds >>> 8) & 0xFF);
        p[7] = (byte) (unixSeconds & 0xFF);
        p[8] = (byte) ((zone >> 8) & 0xFF);
        p[9] = (byte) (zone & 0xFF);
        p[10] = 0x00;
        return buildFrame(CMD_CLOCK, p);
    }

    /** b2 guest profile: seq, slot 09, height in 0.1 cm, weight in 0.01 kg, a9, ff 02. */
    public static byte[] buildGuestProfile(int seq, float heightMeters, float fallbackKg) {
        int tenths = Math.round(heightMeters * 1000f);
        if (tenths < 500 || tenths > 2500) tenths = 1700;
        int cg = Math.round(fallbackKg * 100f);
        if (cg < 50 || cg > 30000) cg = 7000;
        byte[] p = new byte[9];
        p[0] = (byte) seq; p[1] = (byte) GUEST_SLOT;
        p[2] = (byte) ((tenths >> 8) & 0xFF); p[3] = (byte) (tenths & 0xFF);
        p[4] = (byte) ((cg >> 8) & 0xFF); p[5] = (byte) (cg & 0xFF);
        p[6] = (byte) GUEST_PROFILE_BYTE;
        p[7] = (byte) 0xFF; p[8] = 0x02;
        return buildFrame(CMD_PROFILE, p);
    }

    /** Ack a 0x20 status: 55 AA B0 00 02 seq 01 sum8. */
    public static byte[] buildAck(int statusSeq) {
        byte[] p = new byte[2];
        p[0] = (byte) statusSeq;
        p[1] = 0x01;
        return buildFrame(CMD_ACK, p);
    }

    /** 0x21 / 0x24 weight: the two payload bytes before the checksum, u16 BE / 100 kg. */
    public static Float decodeWeight(byte[] d, int frameLen) {
        if (frameLen < 8) return null;
        int w = ((d[frameLen - 3] & 0xFF) << 8) | (d[frameLen - 2] & 0xFF);
        float kg = w / 100f;
        if (kg < 1f || kg > 300f) return null;
        return kg;
    }

    private static int u16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    /** 0x25 record: weight u32 BE at [7], ten segment impedances, fat, BMI, muscle, visceral. */
    public static Record decodeRecord(byte[] f) {
        int len = ((f[3] & 0xFF) << 8) | (f[4] & 0xFF);
        if (len != RECORD_PAYLOAD_LEN || f.length < 5 + len + 1) return null;
        Record r = new Record();
        long w32 = ((long) (f[7] & 0xFF) << 24) | ((f[8] & 0xFF) << 16)
                | ((f[9] & 0xFF) << 8) | (f[10] & 0xFF);
        r.weightKg = w32 / 100f;
        if (r.weightKg < 1f || r.weightKg > 300f) return null;
        for (int i = 0; i < 5; i++) {
            r.imp20[i] = u16(f, 12 + 2 * i) / 10;
            r.imp100[i] = u16(f, 22 + 2 * i) / 10;
        }
        r.fatPercent = u16(f, 33) / 10f;
        r.bmi = u16(f, 35) / 10f;
        r.skeletalMusclePercent = u16(f, 37) / 10f;
        r.visceralFat = u16(f, 39);
        return r;
    }

    /**
     * Reassembles the 0x25/0x26 records split across indications. Each
     * fragment is marker(0xAD/0xAE/0xAF), seq, remaining, chunk; a chain
     * continues only while it follows the previous fragment exactly, and
     * its first chunk must open a 55 AA frame.
     */
    public static final class FragmentReassembler {
        private final java.io.ByteArrayOutputStream chunks = new java.io.ByteArrayOutputStream();
        private int seq = -1, marker = -1, remaining = -1, size = 0;

        public byte[] push(byte[] data) {
            if (data.length <= 3) return null;
            int m = data[0] & 0xFF, s = data[1] & 0xFF, rem = data[2] & 0xFF;
            byte[] chunk = new byte[data.length - 3];
            System.arraycopy(data, 3, chunk, 0, chunk.length);
            boolean continues = remaining > 0 && s == seq
                    && rem == remaining - 1 && m == ((marker + 1) & 0xFF);
            if (!continues) {
                reset();
                if (!isBareFrame(chunk)) return null;
                seq = s;
            }
            marker = m;
            remaining = rem;
            size += chunk.length;
            chunks.write(chunk, 0, chunk.length);
            if (size > 256) { reset(); return null; }
            if (rem != 0) return null;
            byte[] out = chunks.toByteArray();
            reset();
            return out;
        }

        public void reset() {
            chunks.reset();
            size = 0; seq = -1; marker = -1; remaining = -1;
        }
    }
}
