package myst.session;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import myst.channel.ChannelState;
import myst.core.EphemeralMessageStore;
import myst.core.FloorControl;
import myst.core.VoicePacket;
import myst.crypto.ChannelCrypto;
import myst.crypto.ChannelInvite;
import myst.crypto.MystIdentity;
import myst.crypto.Receipt;
import myst.crypto.SecureText;
import myst.mesh.MeshRouter;
import myst.voice.VoiceReceiver;
import myst.voice.VoiceSender;

/**
 * All live state of one Myst device, independent of the user interface. Messages and audio are memory only; the identity
 * and the saved channel go through the storage ports (which must encrypt). The desktop app uses this; the Android app has
 * its own Kotlin equivalent (MystState) with the same behaviour.
 * Threading: UI, network and capture threads all call in; every method that touches crypto/voice state is synchronized
 * on one lock. Outbound work must only be posted to other threads, never block on them.
 */
public final class MystSession {
    public static final class Person {
        public final String fingerprint, label;
        Person(String fingerprint, String label) { this.fingerprint = fingerprint; this.label = label; }
    }

    /** How many receipts came back for something we sent. */
    public static final class Delivery {
        public final int received, read, heard;
        Delivery(int received, int read, int heard) { this.received = received; this.read = read; this.heard = heard; }
        @Override public boolean equals(Object o) { return o instanceof Delivery && ((Delivery) o).received == received && ((Delivery) o).read == read && ((Delivery) o).heard == heard; }
        @Override public int hashCode() { return received * 31 * 31 + read * 31 + heard; }
        @Override public String toString() { return "Delivery(" + received + "," + read + "," + heard + ")"; }
    }

    private final Ports.IdentityStorage identityStore;
    private final Ports.ChannelStorage channelStorage;       // may be null
    private final VoicePacket.Codec sendCodec;
    private final LongSupplier clock;
    private final Object lock = new Object();

    private MystIdentity identity;
    private ChannelState channel;
    private ChannelCrypto crypto;
    private SecureText texts;
    private VoiceSender sender;
    private VoiceReceiver receiver;

    public final EphemeralMessageStore store;
    public final FloorControl floor;

    private volatile Ports.Outbound out;
    private volatile Ports.Audio audio;
    private volatile Runnable onChange = () -> { };

    private volatile boolean sendReadReceipts = true;
    private volatile boolean relayMode;
    private volatile String lastSentId;

    private final Map<String, int[]> delivery = new LinkedHashMap<String, int[]>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, int[]> e) { return size() > 256; }
    };
    private final Set<String> receiptsSeen = new LinkedHashSet<>();
    private final Set<String> readReceipted = new HashSet<>();
    private String lastBurst;
    private long joinRetryUntil, lastJoinSend;

    // state mirrored for the UI (read via getters, which take the lock)
    private String channelName; private boolean isOwner; private List<Person> members = Collections.emptyList(), joinRequests = Collections.emptyList();

    public MystSession(Ports.IdentityStorage identityStore, Ports.ChannelStorage channelStorage, VoicePacket.Codec sendCodec, LongSupplier clock) {
        this.identityStore = identityStore; this.channelStorage = channelStorage; this.sendCodec = sendCodec; this.clock = clock;
        this.store = new EphemeralMessageStore(clock);
        this.floor = new FloorControl(clock);
        this.identity = identityStore.loadOrCreate();
        this.channel = loadChannel();
        this.crypto = new ChannelCrypto(channel.key());
        this.texts = new SecureText(crypto, clock);
        this.sender = newSender();
        this.receiver = newReceiver();
        refresh();
    }

    public MystSession(Ports.IdentityStorage identityStore, Ports.ChannelStorage channelStorage, VoicePacket.Codec sendCodec) {
        this(identityStore, channelStorage, sendCodec, System::currentTimeMillis);
    }

    // ---------- wiring ----------
    public void setOutbound(Ports.Outbound o) { this.out = o; }
    public Ports.Outbound outbound() { return out; }
    public void setAudio(Ports.Audio a) { this.audio = a; }
    /** Called (from any thread) whenever something the UI shows may have changed. */
    public void setOnChange(Runnable r) { this.onChange = r == null ? () -> { } : r; }
    private void changed() { onChange.run(); }

    public boolean sendReadReceipts() { return sendReadReceipts; }
    public void setSendReadReceipts(boolean b) { sendReadReceipts = b; }
    public boolean relayMode() { return relayMode; }
    public String lastSentId() { return lastSentId; }
    public int nearby() { Ports.Outbound o = out; return o == null ? 0 : o.nearby(); }

    public String fingerprint() { synchronized (lock) { return identity.fingerprint(); } }
    public byte[] publicKey() { synchronized (lock) { return identity.publicKey(); } }
    public String channelName() { synchronized (lock) { return channelName; } }
    public boolean isOwner() { synchronized (lock) { return isOwner; } }
    public List<Person> members() { synchronized (lock) { return members; } }
    public List<Person> joinRequests() { synchronized (lock) { return joinRequests; } }

    // ---------- crypto objects ----------
    private VoiceSender newSender() {
        return new VoiceSender(crypto, wire -> { Ports.Outbound o = out; if (o != null) o.send(MeshRouter.TYPE_VOICE, wire); }, sendCodec, 1, 10);
    }

    private VoiceReceiver newReceiver() {
        return new VoiceReceiver(crypto, floor, clock, new VoiceReceiver.Listener() {
            @Override public void onBurstStart(String burstId) { changed(); }
            @Override public void onFrames(String burstId, VoicePacket.Codec codec, List<byte[]> frames) {
                Ports.Audio a = audio; if (a != null) a.play(codec, frames);
            }
            @Override public void onBurstEnd(String burstId, int lostPackets) { if (sendReadReceipts) sendReceipt(Receipt.HEARD, burstId); changed(); }
        }, 3, 250, 300);
    }

    // ---------- channel persistence ----------
    private ChannelState loadChannel() {
        if (channelStorage != null) {
            byte[] raw = channelStorage.load();
            if (raw != null) {
                ChannelState c;
                try { c = ChannelState.deserialize(raw); } finally { Arrays.fill(raw, (byte) 0); }
                // A saved "owner" channel must belong to this identity, otherwise the files don't match: start over.
                if (c != null && (!c.isOwner() || Arrays.equals(c.ownerPub(), identity.publicKey()))) return c;
            }
        }
        ChannelState c = ChannelState.create("My channel", identity);
        saveChannel(c);
        return c;
    }

    private void saveChannel() { saveChannel(channel); }

    private void saveChannel(ChannelState c) {
        if (channelStorage == null) return;
        byte[] b = c.serialize();
        try { channelStorage.save(b); } catch (RuntimeException e) { /* keep running in memory */ } finally { Arrays.fill(b, (byte) 0); }
    }

    private void refresh() {
        channelName = channel.name(); isOwner = channel.isOwner();
        List<Person> m = new ArrayList<>(); for (ChannelState.Member x : channel.members()) m.add(new Person(x.fingerprint(), x.label));
        List<Person> r = new ArrayList<>(); for (ChannelState.Member x : channel.joinRequests()) r.add(new Person(x.fingerprint(), x.label));
        members = Collections.unmodifiableList(m); joinRequests = Collections.unmodifiableList(r);
    }

    /** Swap in the current channel key everywhere that uses it. Caller holds the lock. */
    private void rebuildCrypto() {
        stopTalkingLocked();
        crypto.destroy();
        crypto = new ChannelCrypto(channel.key());
        texts = new SecureText(crypto, clock);
        sender = newSender(); receiver = newReceiver();
        refresh();
    }

    // ---------- invite / join / people ----------
    /** Secret. Anyone with this can read and talk on the channel. Includes the owner's public key. */
    public String inviteUri() { synchronized (lock) { return channel.invite(); } }

    public boolean joinInvite(String uri) {
        synchronized (lock) {
            ChannelInvite inv = ChannelInvite.decode(uri == null ? "" : uri.trim());
            if (inv == null) return false;
            ChannelState next = ChannelState.join(inv, identity);
            channel.destroy();
            channel = next;
            rebuildCrypto(); store.wipe(); saveChannel();
            joinRetryUntil = clock.getAsLong() + 10 * 60_000L;
            sendJoinRequest();
        }
        changed();
        return true;
    }

    private void sendJoinRequest() {
        byte[] f = channel.joinRequest(identity, "ID " + identity.fingerprint().substring(0, 8));
        if (f == null) return;
        lastJoinSend = clock.getAsLong();
        Ports.Outbound o = out; if (o != null) o.send(MeshRouter.TYPE_JOIN, f);
    }

    public void approve(String fp) { synchronized (lock) { if (channel.approve(fp)) saveChannel(); refresh(); } changed(); }
    public void decline(String fp) { synchronized (lock) { channel.decline(fp); saveChannel(); refresh(); } changed(); }

    /** Owner only: remove someone. A new key is made, the old one destroyed, and the new one sent to everyone else. */
    public void removeMember(String fp) {
        synchronized (lock) {
            if (!channel.isOwner()) return;
            List<ChannelState.Outgoing> drops = channel.remove(identity, fp);
            rebuildCrypto(); saveChannel();
            Ports.Outbound o = out;
            if (o != null) for (ChannelState.Outgoing d : drops) o.send(MeshRouter.TYPE_KEYDROP, d.frame);
        }
        changed();
    }

    /** Member: leave and forget this channel. Starts a fresh channel of your own. */
    public void leaveChannel() {
        synchronized (lock) {
            channel.destroy();
            channel = ChannelState.create("My channel", identity);
            rebuildCrypto(); store.wipe(); saveChannel();
        }
        changed();
    }

    /** Start a brand-new channel you own, with its own fresh key. Whatever channel you were in is forgotten. Returns false for an empty or too-long name. */
    public boolean createChannel(String name) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() || n.length() > ChannelState.MAX_NAME) return false;
        synchronized (lock) {
            channel.destroy();
            channel = ChannelState.create(n, identity);
            rebuildCrypto(); store.wipe(); saveChannel();
        }
        changed();
        return true;
    }

    /** Called every ~10 s: re-send unacknowledged key drops (owner) and retry a recent join request (member). */
    public void maintenance() {
        synchronized (lock) {
            if (relayMode) return;
            Ports.Outbound o = out;
            if (channel.isOwner()) { if (o != null) for (ChannelState.Outgoing d : channel.pendingDrops()) o.send(MeshRouter.TYPE_KEYDROP, d.frame); }
            else if (clock.getAsLong() < joinRetryUntil && clock.getAsLong() - lastJoinSend >= 30_000L) sendJoinRequest();
        }
    }

    /**
     * Relay-only: forward other people's encrypted packets (the router never decrypts anything) and nothing else.
     * Opens nothing, stores nothing, sends no receipts, cannot talk.
     */
    public void setRelayMode(boolean on) {
        synchronized (lock) { if (on) { stopTalkingLocked(); store.wipe(); } relayMode = on; }
        changed();
    }

    // ---------- chat ----------
    /** Encrypts and sends to everyone in range; returns how many devices were nearby (0 = nobody could receive it). */
    public int sendChat(String text) {
        synchronized (lock) {
            if (relayMode) return 0;
            SecureText.Sealed s = texts.sealWithId(text);
            delivery.put(s.id, new int[3]);
            lastSentId = s.id;
            store.add(s.id, "me", text);
            Ports.Outbound o = out; if (o != null) o.send(MeshRouter.TYPE_CHAT, s.frame);
        }
        changed();
        return nearby();
    }

    /** The UI calls this when a message is shown. Starts its 30 s countdown and (if enabled) tells the sender. */
    public void markRead(String id) {
        synchronized (lock) {
            EphemeralMessageStore.Message m = null;
            for (EphemeralMessageStore.Message x : store.snapshot()) if (x.id.equals(id)) { m = x; break; }
            if (m == null) return;
            store.markRead(id);
            if (!m.from.equals("me") && readReceipted.add(id)) {
                if (readReceipted.size() > 512) readReceipted.clear();
                if (sendReadReceipts) sendReceipt(Receipt.READ, id);
            }
        }
    }

    public Delivery deliveryOf(String id) { synchronized (lock) { int[] d = delivery.get(id); return d == null ? null : new Delivery(d[0], d[1], d[2]); } }
    public String lastBurstId() { synchronized (lock) { return lastBurst; } }

    private void sendReceipt(int kind, String refIdHex) {
        byte[] ref = unhex(refIdHex);
        if (ref == null) return;
        Ports.Outbound o = out; if (o != null) o.send(MeshRouter.TYPE_RECEIPT, Receipt.seal(crypto, kind, ref, clock.getAsLong()));
    }

    private static byte[] unhex(String s) {
        if (s == null || s.length() != 16) return null;
        try { byte[] b = new byte[8]; for (int i = 0; i < 8; i++) b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16); return b; }
        catch (NumberFormatException e) { return null; }
    }

    // ---------- incoming ----------
    /** Called from the network thread for every packet the mesh delivers. */
    public void onMeshPacket(int type, byte[] payload, String fromPeer) {
        synchronized (lock) {
            if (relayMode) return;
            switch (type) {
                case MeshRouter.TYPE_CHAT: {
                    SecureText.Received r = texts.open(payload);
                    if (r != null) { store.add(r.id, "someone", r.text); sendReceipt(Receipt.RECEIVED, r.id); }
                    break;
                }
                case MeshRouter.TYPE_VOICE: receiver.onWire(payload); break;
                case MeshRouter.TYPE_RECEIPT: onReceipt(payload); break;
                case MeshRouter.TYPE_KEYDROP: onKeyDrop(payload); break;
                case MeshRouter.TYPE_JOIN:
                    if (channel.isOwner() && channel.onJoinFrame(identity, payload) != null) refresh();
                    break;
                default: break;
            }
        }
        changed();
    }

    private void onReceipt(byte[] payload) {
        Receipt r = Receipt.open(crypto, payload);
        if (r == null) return;
        int[] counts = delivery.get(r.refId);
        if (counts == null) return;                                             // not something we sent
        if (!receiptsSeen.add(Base64.getEncoder().encodeToString(payload))) return;  // replayed receipt
        if (receiptsSeen.size() > 2048) receiptsSeen.remove(receiptsSeen.iterator().next());
        counts[r.kind - 1]++;
    }

    private void onKeyDrop(byte[] payload) {
        if (channel.isOwner()) {
            if (channel.onAckFrame(identity, payload)) saveChannel();
        } else {
            byte[] ack = channel.onRekeyFrame(identity, payload);
            if (ack == null) return;
            rebuildCrypto(); saveChannel();
            Ports.Outbound o = out; if (o != null) o.send(MeshRouter.TYPE_KEYDROP, ack);
        }
    }

    /** Called every ~20 ms. */
    public void tickVoice() { synchronized (lock) { receiver.tick(); } }

    // ---------- voice ----------
    /** Press-to-talk. False if the floor is taken or the microphone/encoder is unavailable. */
    public boolean startTalking() {
        synchronized (lock) {
            if (relayMode) return false;
            Ports.Audio a = audio;
            if (a == null) return false;
            if (!floor.requestTransmit()) return false;
            sender.start();
            byte[] bid = sender.burstId();
            receiver.ignoreBurst(bid);
            StringBuilder sb = new StringBuilder(); for (byte x : bid) sb.append(String.format("%02x", x));
            lastBurst = sb.toString();
            delivery.put(lastBurst, new int[3]);
            boolean ok = a.startCapture(frame -> { synchronized (lock) { sender.pushFrame(frame); } });
            if (!ok) { sender.stop(); floor.releaseTransmit(); return false; }
        }
        changed();
        return true;
    }

    public void stopTalking() {
        Ports.Audio a = audio;
        if (a != null) a.stopCapture();   // joins the capture thread first (outside the lock: it takes the lock to push frames)
        synchronized (lock) { stopTalkingLocked(); }
        changed();
    }

    private void stopTalkingLocked() { sender.stop(); floor.releaseTransmit(); }

    // ---------- wipe ----------
    /** Panic wipe: destroy keys and every trace, then start over with a fresh identity and channel. */
    public void panicWipe() {
        Ports.Audio a = audio; if (a != null) a.shutdown();
        synchronized (lock) {
            stopTalkingLocked();
            store.wipe(); texts.wipe(); receiver.wipe();
            delivery.clear(); receiptsSeen.clear(); readReceipted.clear(); lastBurst = null; lastSentId = null;
            crypto.destroy(); channel.destroy();
            identity.destroy(); identityStore.wipe(); if (channelStorage != null) channelStorage.wipe();
            identity = identityStore.loadOrCreate();
            channel = ChannelState.create("My channel", identity);
            saveChannel();
            rebuildCrypto();
        }
        changed();
    }
}
