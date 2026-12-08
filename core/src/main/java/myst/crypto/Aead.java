package myst.crypto;

import java.security.GeneralSecurityException;
import java.util.Arrays;
import myst.noise.southernstorm.protocol.CipherState;
import myst.noise.southernstorm.protocol.Noise;

/** One-shot ChaCha20-Poly1305 using the bundled Noise-Java implementation (works on all Android API levels). */
final class Aead {
    static final int TAG = 16;
    private Aead() {}

    /** Returns ciphertext||tag. The key must be unique per (key, nonce) use. */
    static byte[] seal(byte[] key32, long nonce, byte[] ad, byte[] plaintext) {
        try {
            CipherState c = Noise.createCipher("ChaChaPoly");
            c.initializeKey(key32, 0);
            c.setNonce(nonce);
            byte[] out = new byte[plaintext.length + TAG];
            c.encryptWithAd(ad, plaintext, 0, out, 0, plaintext.length);
            c.destroy();
            return out;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Returns plaintext, or null if authentication fails. Never throws on bad input. */
    static byte[] open(byte[] key32, long nonce, byte[] ad, byte[] ct) {
        if (ct == null || ct.length < TAG) return null;
        CipherState c = null;
        try {
            c = Noise.createCipher("ChaChaPoly");
            c.initializeKey(key32, 0);
            c.setNonce(nonce);
            byte[] out = new byte[ct.length - TAG];
            int n = c.decryptWithAd(ad, ct, 0, out, 0, ct.length);
            return n == out.length ? out : Arrays.copyOf(out, n);
        } catch (GeneralSecurityException | RuntimeException e) {
            return null;
        } finally {
            if (c != null) c.destroy();
        }
    }
}
