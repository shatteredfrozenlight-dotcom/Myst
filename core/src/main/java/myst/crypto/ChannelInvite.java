package myst.crypto;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** QR/link form of a channel key: myst://join/<base64url key>?n=<name>. Treat it as a secret. */
public final class ChannelInvite {
    public final String name;
    public final byte[] key;
    /** Public key of the channel owner (who can rotate the key), or null for an old-style invite. */
    public final byte[] ownerPub;
    private ChannelInvite(String name, byte[] key, byte[] ownerPub) { this.name = name; this.key = key; this.ownerPub = ownerPub; }

    public static String encode(String name, byte[] key32) { return encode(name, key32, null); }

    public static String encode(String name, byte[] key32, byte[] ownerPub) {
        if (key32.length != ChannelCrypto.KEY_SIZE) throw new IllegalArgumentException("need 32-byte key");
        String n = Base64.getUrlEncoder().withoutPadding().encodeToString(name.getBytes(StandardCharsets.UTF_8));
        String s = "myst://join/" + Base64.getUrlEncoder().withoutPadding().encodeToString(key32) + "?n=" + n;
        if (ownerPub != null) {
            if (ownerPub.length != 32) throw new IllegalArgumentException("need 32-byte owner key");
            s += "&o=" + Base64.getUrlEncoder().withoutPadding().encodeToString(ownerPub);
        }
        return s;
    }

    /** Returns null if malformed. */
    public static ChannelInvite decode(String uri) {
        try {
            String pre = "myst://join/";
            if (uri == null || !uri.startsWith(pre)) return null;
            String rest = uri.substring(pre.length());
            int q = rest.indexOf("?n=");
            if (q < 0) return null;
            byte[] key = Base64.getUrlDecoder().decode(rest.substring(0, q));
            if (key.length != ChannelCrypto.KEY_SIZE) return null;
            String tail = rest.substring(q + 3);
            byte[] owner = null;
            int o = tail.indexOf("&o=");
            if (o >= 0) {
                owner = Base64.getUrlDecoder().decode(tail.substring(o + 3));
                if (owner.length != 32) return null;
                tail = tail.substring(0, o);
            }
            String name = new String(Base64.getUrlDecoder().decode(tail), StandardCharsets.UTF_8);
            return new ChannelInvite(name, key, owner);
        } catch (IllegalArgumentException e) { return null; }
    }
}
