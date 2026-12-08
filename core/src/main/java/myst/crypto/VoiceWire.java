package myst.crypto;

import java.util.Arrays;

/**
 * Encrypts a plaintext voice packet (layout [burstId 8][seq u16 BE][flags u8][body...], see VoicePacket)
 * for the air. The 11-byte header stays readable (needed for routing, jitter handling and floor control)
 * but is authenticated; the body (codec id, audio frames, counts) is encrypted. Adds 16 bytes per packet.
 * What a passive listener still learns: that a burst of N packets happened, its packet types and timing.
 */
public final class VoiceWire {
    public static final int HEADER = 11;
    private VoiceWire() {}

    public static byte[] seal(ChannelCrypto c, byte[] plainPacket) {
        if (plainPacket == null || plainPacket.length <= HEADER) throw new IllegalArgumentException("packet too short");
        byte[] id = Arrays.copyOfRange(plainPacket, 0, 8);
        int seq = ((plainPacket[8] & 0xFF) << 8) | (plainPacket[9] & 0xFF);
        int flags = plainPacket[10] & 0xFF;
        byte[] sealedBody = c.sealVoice(id, seq, flags, Arrays.copyOfRange(plainPacket, HEADER, plainPacket.length));
        byte[] out = new byte[HEADER + sealedBody.length];
        System.arraycopy(plainPacket, 0, out, 0, HEADER);
        System.arraycopy(sealedBody, 0, out, HEADER, sealedBody.length);
        return out;
    }

    /** Returns the plaintext packet, or null for anything forged, corrupted or from another channel. */
    public static byte[] open(ChannelCrypto c, byte[] wire) {
        if (wire == null || wire.length <= HEADER + 16) return null;
        byte[] id = Arrays.copyOfRange(wire, 0, 8);
        int seq = ((wire[8] & 0xFF) << 8) | (wire[9] & 0xFF);
        int flags = wire[10] & 0xFF;
        byte[] body = c.openVoice(id, seq, flags, Arrays.copyOfRange(wire, HEADER, wire.length));
        if (body == null) return null;
        byte[] out = new byte[HEADER + body.length];
        System.arraycopy(wire, 0, out, 0, HEADER);
        System.arraycopy(body, 0, out, HEADER, body.length);
        return out;
    }
}
