package myst.crypto;

import java.security.GeneralSecurityException;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import myst.noise.southernstorm.protocol.CipherStatePair;
import myst.noise.southernstorm.protocol.HandshakeState;

/**
 * Noise_XX_25519_ChaChaPoly_SHA256 handshake: mutual authentication, both static keys hidden from
 * passive observers, forward secrecy from the ephemeral keys. Three messages:
 *   initiator -> responder, responder -> initiator, initiator -> responder.
 * Usage: while (!isComplete()) { if (myTurnToWrite()) send(write(...)); else read(recv()); }  then finish().
 */
public final class NoiseHandshake {
    public static final String PROTOCOL = "Noise_XX_25519_ChaChaPoly_SHA256";
    public static final int MAX_MESSAGE = 65535;

    private final HandshakeState hs;
    private final boolean initiator;

    private NoiseHandshake(MystIdentity id, boolean initiator, byte[] prologue) {
        try {
            this.initiator = initiator;
            this.hs = new HandshakeState(PROTOCOL, initiator ? HandshakeState.INITIATOR : HandshakeState.RESPONDER);
            hs.getLocalKeyPair().copyFrom(id.dh());
            byte[] p = prologue == null ? new byte[0] : prologue;
            hs.setPrologue(p, 0, p.length);
            hs.start();
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /** [prologue] must be identical on both sides (e.g. app tag + version); a mismatch fails the handshake. */
    public static NoiseHandshake initiator(MystIdentity id, byte[] prologue) { return new NoiseHandshake(id, true, prologue); }
    public static NoiseHandshake responder(MystIdentity id, byte[] prologue) { return new NoiseHandshake(id, false, prologue); }

    public boolean isInitiator() { return initiator; }
    public boolean myTurnToWrite() { return hs.getAction() == HandshakeState.WRITE_MESSAGE; }
    public boolean myTurnToRead() { return hs.getAction() == HandshakeState.READ_MESSAGE; }
    public boolean failed() { return hs.getAction() == HandshakeState.FAILED; }
    public boolean isComplete() { int a = hs.getAction(); return a == HandshakeState.SPLIT || a == HandshakeState.COMPLETE; }

    /** Produce the next handshake message, carrying an optional (encrypted after message 2) payload. */
    public byte[] write(byte[] payload) throws GeneralSecurityException {
        byte[] pl = payload == null ? new byte[0] : payload;
        byte[] buf = new byte[MAX_MESSAGE];
        int n = hs.writeMessage(buf, 0, pl, 0, pl.length);
        return Arrays.copyOf(buf, n);
    }

    /** Consume the peer's handshake message and return its payload. Throws on any tampering. */
    public byte[] read(byte[] message) throws GeneralSecurityException {
        if (message == null || message.length == 0 || message.length > MAX_MESSAGE) throw new GeneralSecurityException("bad length");
        byte[] buf = new byte[message.length];
        int n = hs.readMessage(message, 0, message.length, buf, 0);
        return Arrays.copyOf(buf, n);
    }

    /** Complete the handshake into a transport session. Must be called once [isComplete]. */
    public NoiseTransport finish() {
        if (!isComplete()) throw new IllegalStateException("handshake not complete");
        byte[] remote = new byte[32];
        hs.getRemotePublicKey().getPublicKey(remote, 0);
        byte[] hash = hs.getHandshakeHash();
        CipherStatePair pair = hs.split();
        hs.destroy();
        return new NoiseTransport(pair, remote, hash);
    }
}
