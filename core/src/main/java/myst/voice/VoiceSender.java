package myst.voice;

import java.util.ArrayList;
import java.util.List;
import myst.core.VoicePacket;
import myst.crypto.ChannelCrypto;
import myst.crypto.VoiceWire;

/**
 * Turns encoded audio frames into encrypted over-the-air packets for ONE push-to-talk burst.
 * Sequence: START, DATA..., (START repeated every {@code startRepeatEvery} data packets so late listeners can
 * pick up the codec), END. Each packet has a unique sequence number (needed for nonce uniqueness).
 * A burst ends by itself at {@link #MAX_PACKETS}: the caller must start a new burst (new id => new key).
 */
public final class VoiceSender {
    public static final int MAX_PACKETS = 60_000;

    public interface Sink { void send(byte[] sealedWirePacket); }

    private final ChannelCrypto crypto;
    private final Sink sink;
    private final VoicePacket.Codec codec;
    private final int framesPerPacket, startRepeatEvery;
    private byte[] burstId;
    private int seq;
    private int dataSinceStart;
    private final List<byte[]> pending = new ArrayList<>();

    public VoiceSender(ChannelCrypto crypto, Sink sink, VoicePacket.Codec codec, int framesPerPacket, int startRepeatEvery) {
        this.crypto = crypto; this.sink = sink; this.codec = codec;
        this.framesPerPacket = framesPerPacket; this.startRepeatEvery = startRepeatEvery;
    }

    public boolean isActive() { return burstId != null; }
    /** The current burst id, so the local receiver can ignore its own audio. */
    public byte[] burstId() { return burstId == null ? null : burstId.clone(); }

    public void start() {
        if (burstId != null) return;
        burstId = ChannelCrypto.newBurstId();
        seq = 0; dataSinceStart = 0; pending.clear();
        // Sent twice up front: without START a listener cannot decode, so losing the only copy costs the opening audio.
        emit(new VoicePacket.Start(burstId, seq++, codec));
        emit(new VoicePacket.Start(burstId, seq++, codec));
    }

    public void pushFrame(byte[] frame) {
        if (burstId == null || frame == null || frame.length == 0 || frame.length > 0xFFFF) return;
        pending.add(frame);
        if (pending.size() >= framesPerPacket) flush();
    }

    private void flush() {
        if (pending.isEmpty()) return;
        if (seq >= MAX_PACKETS) { stop(); return; }
        emit(new VoicePacket.Data(burstId, seq++, new ArrayList<>(pending)));
        pending.clear();
        if (++dataSinceStart >= startRepeatEvery) { dataSinceStart = 0; emit(new VoicePacket.Start(burstId, seq++, codec)); }
    }

    public void stop() {
        if (burstId == null) return;
        flush();
        emit(new VoicePacket.End(burstId, seq, seq));
        burstId = null; pending.clear();
    }

    private void emit(VoicePacket p) { sink.send(VoiceWire.seal(crypto, VoicePacket.encode(p))); }
}
