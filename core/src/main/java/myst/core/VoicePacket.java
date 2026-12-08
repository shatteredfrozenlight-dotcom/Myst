package myst.core;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * One live PTT packet (plaintext layout; {@code VoiceWire} then encrypts the body):
 *   [burstId: 8][seq: u16 BE][flags: u8][body...]
 * START body = [codec: u8]; DATA body = repeated [len: u16 BE][frame]; END body = [totalPackets: u16 BE].
 * Voice is best-effort: no retransmit, late packets are dropped, nothing is stored.
 */
public abstract class VoicePacket {
    public static final int BURST_ID_SIZE = 8;
    public static final int HEADER_SIZE = BURST_ID_SIZE + 2 + 1;
    private static final int FLAG_START = 0x01, FLAG_END = 0x02;

    public enum Codec {
        AAC_LC_16K_MONO(0x01), OPUS_16K_MONO(0x02), ADPCM_16K_MONO(0x03);
        public final int id;
        Codec(int id) { this.id = id; }
        public static Codec of(int id) { for (Codec c : values()) if (c.id == id) return c; return null; }
    }

    public final byte[] burstId;
    public final int seq;
    private VoicePacket(byte[] burstId, int seq) { this.burstId = burstId; this.seq = seq; }

    public static final class Start extends VoicePacket {
        public final Codec codec;
        public Start(byte[] burstId, int seq, Codec codec) { super(burstId, seq); this.codec = codec; }
    }
    public static final class Data extends VoicePacket {
        public final List<byte[]> frames;
        public Data(byte[] burstId, int seq, List<byte[]> frames) { super(burstId, seq); this.frames = frames; }
    }
    public static final class End extends VoicePacket {
        public final int totalPackets;
        public End(byte[] burstId, int seq, int totalPackets) { super(burstId, seq); this.totalPackets = totalPackets; }
    }

    public static byte[] encode(VoicePacket p) {
        if (p.burstId.length != BURST_ID_SIZE) throw new IllegalArgumentException("burstId must be 8 bytes");
        if (p.seq < 0 || p.seq > 0xFFFF) throw new IllegalArgumentException("seq out of range");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(p.burstId, 0, BURST_ID_SIZE);
        out.write(p.seq >>> 8); out.write(p.seq & 0xFF);
        if (p instanceof Start) {
            out.write(FLAG_START); out.write(((Start) p).codec.id);
        } else if (p instanceof Data) {
            out.write(0);
            for (byte[] f : ((Data) p).frames) {
                if (f.length == 0 || f.length > 0xFFFF) throw new IllegalArgumentException("bad frame size");
                out.write(f.length >>> 8); out.write(f.length & 0xFF); out.write(f, 0, f.length);
            }
        } else {
            int t = ((End) p).totalPackets;
            out.write(FLAG_END); out.write(t >>> 8); out.write(t & 0xFF);
        }
        return out.toByteArray();
    }

    /** Returns null for anything malformed. Never throws on attacker-controlled input. */
    public static VoicePacket decode(byte[] b) {
        if (b == null || b.length < HEADER_SIZE) return null;
        byte[] id = Arrays.copyOfRange(b, 0, BURST_ID_SIZE);
        int seq = ((b[8] & 0xFF) << 8) | (b[9] & 0xFF);
        int flags = b[10] & 0xFF;
        int pos = HEADER_SIZE;
        if ((flags & FLAG_START) != 0) {
            if (flags != FLAG_START || b.length != pos + 1) return null;
            Codec c = Codec.of(b[pos] & 0xFF);
            return c == null ? null : new Start(id, seq, c);
        }
        if ((flags & FLAG_END) != 0) {
            if (flags != FLAG_END || b.length != pos + 2) return null;
            return new End(id, seq, ((b[pos] & 0xFF) << 8) | (b[pos + 1] & 0xFF));
        }
        if (flags != 0) return null;
        List<byte[]> frames = new ArrayList<>();
        while (pos < b.length) {
            if (pos + 2 > b.length) return null;
            int len = ((b[pos] & 0xFF) << 8) | (b[pos + 1] & 0xFF);
            pos += 2;
            if (len == 0 || pos + len > b.length) return null;
            frames.add(Arrays.copyOfRange(b, pos, pos + len)); pos += len;
        }
        return frames.isEmpty() ? null : new Data(id, seq, frames);
    }
}
