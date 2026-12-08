package myst.channel;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import myst.crypto.ChannelCrypto;
import myst.crypto.ChannelInvite;
import myst.crypto.KeyDrop;
import myst.crypto.MystIdentity;

/**
 * One saved channel: its key, who owns it, and (for the owner) who is in it.
 * <p>
 * Hub model: the channel's owner is the only one who can rotate the key. Members ask to join by sending the
 * owner a {@link KeyDrop} "join request"; the owner approves it in the UI. To remove someone the owner calls
 * {@link #remove}: that generates a new key, destroys the old one, and produces one KeyDrop per remaining
 * member carrying the new key. The removed person never receives it. A member accepts a new key only if it
 * comes from the owner's identity key and has a higher epoch than the current one (so old drops can't be
 * replayed). This is persisted by the app (wrapped by the Keystore) so keys survive restarts.
 * Not thread-safe: guard with the caller's lock.
 */
public final class ChannelState {
    public static final int MAX_NAME = 64, MAX_LABEL = 32, MAX_MEMBERS = 64;
    private static final byte VERSION = 1;
    private static final byte MSG_JOIN = 'J', MSG_REKEY = 'K', MSG_ACK = 'A';

    public static final class Member {
        public final byte[] pub; public final String label;
        Member(byte[] pub, String label) { this.pub = pub; this.label = label; }
        public String fingerprint() { return MystIdentity.fingerprintOf(pub); }
    }

    public static final class Outgoing {
        public final byte[] recipientPub; public final byte[] frame; public final int epoch;
        Outgoing(byte[] recipientPub, byte[] frame, int epoch) { this.recipientPub = recipientPub; this.frame = frame; this.epoch = epoch; }
    }

    private String name;
    private byte[] key;
    private int epoch;
    private byte[] ownerPub;                 // null = old-style invite, key can never be rotated
    private boolean iAmOwner;
    private final Map<String, Member> members = new LinkedHashMap<>();   // owner only: fingerprint -> member
    private final Map<String, Member> requests = new LinkedHashMap<>();  // owner only, memory only
    private final Set<String> banned = new LinkedHashSet<>();             // owner only: fingerprints
    private final Map<String, Outgoing> pending = new LinkedHashMap<>();  // owner only: fp -> unacknowledged key drop

    private ChannelState() {}

    public static ChannelState create(String name, MystIdentity me) {
        ChannelState c = new ChannelState();
        c.name = clip(name, MAX_NAME); c.key = ChannelCrypto.generateKey(); c.epoch = 0;
        c.ownerPub = me.publicKey(); c.iAmOwner = true;
        return c;
    }

    public static ChannelState join(ChannelInvite inv, MystIdentity me) {
        ChannelState c = new ChannelState();
        c.name = clip(inv.name, MAX_NAME); c.key = inv.key.clone(); c.epoch = 0;
        c.ownerPub = inv.ownerPub == null ? null : inv.ownerPub.clone();
        c.iAmOwner = c.ownerPub != null && Arrays.equals(c.ownerPub, me.publicKey());
        return c;
    }

    public String name() { return name; }
    public byte[] key() { return key.clone(); }
    public int epoch() { return epoch; }
    public boolean isOwner() { return iAmOwner; }
    public byte[] ownerPub() { return ownerPub == null ? null : ownerPub.clone(); }
    public boolean canRotate() { return ownerPub != null; }
    public String invite() { return ChannelInvite.encode(name, key, ownerPub); }
    public List<Member> members() { return new ArrayList<>(members.values()); }
    public List<Member> joinRequests() { return new ArrayList<>(requests.values()); }
    public List<Outgoing> pendingDrops() { return new ArrayList<>(pending.values()); }

    // ---------------- member side ----------------

    /** A frame asking the owner to add us (the owner still has to approve). Null if this invite has no owner. */
    public byte[] joinRequest(MystIdentity me, String label) {
        if (ownerPub == null || iAmOwner) return null;
        byte[] l = clip(label, MAX_LABEL).getBytes(StandardCharsets.UTF_8);
        byte[] p = new byte[1 + l.length]; p[0] = MSG_JOIN; System.arraycopy(l, 0, p, 1, l.length);
        return KeyDrop.seal(me, ownerPub, p);
    }

    /**
     * Handle a KeyDrop frame addressed to us as a member. Returns an ack frame to send back to the owner if a
     * new key was installed, otherwise null (not for us, forged, not from the owner, or an old epoch).
     */
    public byte[] onRekeyFrame(MystIdentity me, byte[] frame) {
        if (iAmOwner || ownerPub == null) return null;
        KeyDrop.Opened o = KeyDrop.open(me, frame);
        if (o == null || !Arrays.equals(o.senderPub, ownerPub)) return null;
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(o.payload));
            if (in.readByte() != MSG_REKEY) return null;
            int newEpoch = in.readInt();
            byte[] newKey = new byte[32]; in.readFully(newKey);
            String newName = readStr(in, MAX_NAME);
            if (newEpoch <= epoch) return null;
            Arrays.fill(key, (byte) 0);
            key = newKey; epoch = newEpoch; name = newName;
            return KeyDrop.seal(me, ownerPub, ByteBuffer4(MSG_ACK, newEpoch));
        } catch (IOException | RuntimeException e) { return null; }
    }

    // ---------------- owner side ----------------

    /** Owner receives a join request frame. Returns the new request, or null if ignored (not for us, banned, already a member). */
    public Member onJoinFrame(MystIdentity me, byte[] frame) {
        if (!iAmOwner) return null;
        KeyDrop.Opened o = KeyDrop.open(me, frame);
        if (o == null || o.payload.length < 1 || o.payload[0] != MSG_JOIN) return null;
        String fp = MystIdentity.fingerprintOf(o.senderPub);
        if (banned.contains(fp) || members.containsKey(fp)) return null;
        if (requests.size() >= MAX_MEMBERS) return null;
        String label = new String(o.payload, 1, Math.min(o.payload.length - 1, MAX_LABEL * 4), StandardCharsets.UTF_8);
        Member m = new Member(o.senderPub, clip(label, MAX_LABEL));
        requests.put(fp, m);
        return m;
    }

    /** Owner receives an ack that a member installed epoch N. */
    public boolean onAckFrame(MystIdentity me, byte[] frame) {
        if (!iAmOwner) return false;
        KeyDrop.Opened o = KeyDrop.open(me, frame);
        if (o == null || o.payload.length != 5 || o.payload[0] != MSG_ACK) return false;
        int e = java.nio.ByteBuffer.wrap(o.payload, 1, 4).getInt();
        String fp = MystIdentity.fingerprintOf(o.senderPub);
        Outgoing p = pending.get(fp);
        if (p == null || e < p.epoch) return false;
        pending.remove(fp);
        return true;
    }

    public boolean approve(String fingerprint) {
        Member m = requests.remove(fingerprint);
        if (!iAmOwner || m == null || members.size() >= MAX_MEMBERS) return false;
        members.put(fingerprint, m);
        return true;
    }

    /** Decline and refuse future requests from this identity. */
    public boolean decline(String fingerprint) {
        if (!iAmOwner) return false;
        boolean had = requests.remove(fingerprint) != null;
        banned.add(fingerprint);
        return had;
    }

    /**
     * Remove a member: new key, old key destroyed, one key drop per remaining member (returned and also kept as
     * pending until acknowledged). The removed identity is banned from future join requests.
     */
    public List<Outgoing> remove(MystIdentity me, String fingerprint) {
        if (!iAmOwner) throw new IllegalStateException("only the owner can remove members");
        Member gone = members.remove(fingerprint);
        requests.remove(fingerprint); pending.remove(fingerprint);
        banned.add(fingerprint);
        if (gone == null) return Collections.emptyList();
        Arrays.fill(key, (byte) 0);
        key = ChannelCrypto.generateKey();
        epoch++;
        // Pending drops carry the previous key; they are superseded, so rebuild for everyone remaining.
        pending.clear();
        List<Outgoing> out = new ArrayList<>();
        for (Map.Entry<String, Member> e : members.entrySet()) {
            Outgoing o = new Outgoing(e.getValue().pub, KeyDrop.seal(me, e.getValue().pub, rekeyPayload()), epoch);
            out.add(o); pending.put(e.getKey(), o);
        }
        return out;
    }

    private byte[] rekeyPayload() {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream(); DataOutputStream d = new DataOutputStream(b);
            d.writeByte(MSG_REKEY); d.writeInt(epoch); d.write(key); writeStr(d, name);
            return b.toByteArray();
        } catch (IOException e) { throw new IllegalStateException(e); }
    }

    // ---------------- persistence ----------------

    /** Plaintext form. The app must encrypt it (Keystore) before it touches disk, and zero it afterwards. */
    public byte[] serialize() {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream(); DataOutputStream d = new DataOutputStream(b);
            d.writeByte(VERSION); writeStr(d, name); d.write(key); d.writeInt(epoch);
            d.writeBoolean(ownerPub != null); if (ownerPub != null) d.write(ownerPub);
            d.writeBoolean(iAmOwner);
            d.writeInt(members.size());
            for (Member m : members.values()) { d.write(m.pub); writeStr(d, m.label); }
            d.writeInt(banned.size()); for (String s : banned) writeStr(d, s);
            d.writeInt(pending.size());
            for (Map.Entry<String, Outgoing> e : pending.entrySet()) {
                writeStr(d, e.getKey()); d.write(e.getValue().recipientPub); d.writeInt(e.getValue().epoch);
                d.writeInt(e.getValue().frame.length); d.write(e.getValue().frame);
            }
            return b.toByteArray();
        } catch (IOException e) { throw new IllegalStateException(e); }
    }

    /** Null if the data is damaged or from an unknown version. */
    public static ChannelState deserialize(byte[] data) {
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
            if (in.readByte() != VERSION) return null;
            ChannelState c = new ChannelState();
            c.name = readStr(in, MAX_NAME); c.key = new byte[32]; in.readFully(c.key); c.epoch = in.readInt();
            if (in.readBoolean()) { c.ownerPub = new byte[32]; in.readFully(c.ownerPub); }
            c.iAmOwner = in.readBoolean();
            int n = in.readInt(); if (n < 0 || n > MAX_MEMBERS) return null;
            for (int i = 0; i < n; i++) { byte[] p = new byte[32]; in.readFully(p); Member m = new Member(p, readStr(in, MAX_LABEL)); c.members.put(m.fingerprint(), m); }
            n = in.readInt(); if (n < 0 || n > 4096) return null;
            for (int i = 0; i < n; i++) c.banned.add(readStr(in, 128));
            n = in.readInt(); if (n < 0 || n > MAX_MEMBERS) return null;
            for (int i = 0; i < n; i++) {
                String fp = readStr(in, 128); byte[] p = new byte[32]; in.readFully(p); int ep = in.readInt();
                int len = in.readInt(); if (len < 0 || len > 2048) return null;
                byte[] f = new byte[len]; in.readFully(f); c.pending.put(fp, new Outgoing(p, f, ep));
            }
            return in.available() == 0 ? c : null;
        } catch (IOException | RuntimeException e) { return null; }
    }

    /** Zero the key (leaving the channel, deleting the contact, panic wipe). */
    public void destroy() { Arrays.fill(key, (byte) 0); members.clear(); requests.clear(); banned.clear(); pending.clear(); }

    // ---------------- helpers ----------------

    private static String clip(String s, int max) { return s == null ? "" : (s.length() <= max ? s : s.substring(0, max)); }
    private static void writeStr(DataOutputStream d, String s) throws IOException { byte[] b = s.getBytes(StandardCharsets.UTF_8); d.writeShort(b.length); d.write(b); }
    private static String readStr(DataInputStream in, int maxChars) throws IOException {
        int n = in.readUnsignedShort(); if (n > maxChars * 4) throw new IOException("too long");
        byte[] b = new byte[n]; in.readFully(b); String s = new String(b, StandardCharsets.UTF_8);
        if (s.length() > maxChars) throw new IOException("too long");
        return s;
    }
    private static byte[] ByteBuffer4(byte kind, int v) { return java.nio.ByteBuffer.allocate(5).put(kind).putInt(v).array(); }
}
