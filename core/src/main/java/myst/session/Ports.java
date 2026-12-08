package myst.session;

import java.util.List;
import java.util.function.Consumer;
import myst.core.VoicePacket;
import myst.crypto.MystIdentity;

/** The small interfaces a platform (desktop, tests) plugs into {@link MystSession}. */
public final class Ports {
    private Ports() {}

    public interface IdentityStorage {
        MystIdentity loadOrCreate();
        void wipe();
    }

    /** Saved channel (key, owner, members). Implementations must encrypt it. May be absent (memory-only session). */
    public interface ChannelStorage {
        byte[] load();
        void save(byte[] data);
        void wipe();
    }

    public interface Outbound {
        void send(int type, byte[] payload);
        int nearby();
    }

    /** Microphone and speaker. Frames are already encoded in the session's send codec. */
    public interface Audio {
        /** Start capturing; calls onFrame with one encoded frame at a time from its own thread. False if unavailable. */
        boolean startCapture(Consumer<byte[]> onFrame);
        /** Stop and wait for the capture thread to finish. */
        void stopCapture();
        /** Play encoded frames of the given codec in order. */
        void play(VoicePacket.Codec codec, List<byte[]> frames);
        void shutdown();
    }
}
