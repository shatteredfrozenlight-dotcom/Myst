package myst.crypto;

import static org.junit.Assert.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import myst.noise.southernstorm.protocol.*;
import org.junit.Test;

/** Replays the official noise-c test vector for Noise_XX_25519_ChaChaPoly_SHA256 against the bundled library. */
public class NoiseVectorTest {
    private static Map<String, String> load() throws IOException {
        Map<String, String> m = new LinkedHashMap<>();
        try (InputStream in = NoiseVectorTest.class.getResourceAsStream("/noise-xx-vector.txt");
             BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.US_ASCII))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("#") || !line.contains("=")) continue;
                int i = line.indexOf('=');
                m.put(line.substring(0, i), line.substring(i + 1));
            }
        }
        return m;
    }

    private static HandshakeState make(int role, byte[] stat, byte[] eph, byte[] prologue) throws Exception {
        HandshakeState hs = new HandshakeState(NoiseHandshake.PROTOCOL, role);
        hs.getLocalKeyPair().setPrivateKey(stat, 0);
        hs.getFixedEphemeralKey().setPrivateKey(eph, 0);
        hs.setPrologue(prologue, 0, prologue.length);
        hs.start();
        return hs;
    }

    @Test public void officialVectorMatches() throws Exception {
        Map<String, String> v = load();
        HandshakeState ini = make(HandshakeState.INITIATOR, Hex.of(v.get("init_static")), Hex.of(v.get("init_ephemeral")), Hex.of(v.get("init_prologue")));
        HandshakeState res = make(HandshakeState.RESPONDER, Hex.of(v.get("resp_static")), Hex.of(v.get("resp_ephemeral")), Hex.of(v.get("resp_prologue")));

        // Three handshake messages: 0 and 2 written by the initiator, 1 by the responder.
        for (int i = 0; i < 3; i++) {
            String[] parts = v.get("msg" + i).split("\\|");
            byte[] payload = Hex.of(parts[0]);
            byte[] expected = Hex.of(parts[1]);
            HandshakeState w = (i % 2 == 0) ? ini : res;
            HandshakeState r = (i % 2 == 0) ? res : ini;
            byte[] buf = new byte[65535];
            int n = w.writeMessage(buf, 0, payload, 0, payload.length);
            assertEquals("msg" + i + " ciphertext", Hex.of(expected), Hex.of(Arrays.copyOf(buf, n)));
            byte[] out = new byte[65535];
            int pn = r.readMessage(buf, 0, n, out, 0);
            assertEquals("msg" + i + " payload", Hex.of(payload), Hex.of(Arrays.copyOf(out, pn)));
        }
        assertEquals(v.get("handshake_hash"), Hex.of(ini.getHandshakeHash()));
        assertEquals(v.get("handshake_hash"), Hex.of(res.getHandshakeHash()));

        CipherStatePair pi = ini.split();
        CipherStatePair pr = res.split();
        // Transport messages 3..5 alternate starting with the responder.
        for (int i = 3; i < 6; i++) {
            String[] parts = v.get("msg" + i).split("\\|");
            byte[] payload = Hex.of(parts[0]);
            CipherState snd = (i % 2 == 1) ? pr.getSender() : pi.getSender();
            CipherState rcv = (i % 2 == 1) ? pi.getReceiver() : pr.getReceiver();
            byte[] ct = new byte[payload.length + 16];
            snd.encryptWithAd(new byte[0], payload, 0, ct, 0, payload.length);
            assertEquals("transport msg" + i, parts[1], Hex.of(ct));
            byte[] pt = new byte[payload.length];
            rcv.decryptWithAd(new byte[0], ct, 0, pt, 0, ct.length);
            assertEquals(parts[0], Hex.of(pt));
        }
    }
}
