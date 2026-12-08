package myst.session;

import static org.junit.Assert.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;
import myst.core.FloorControl;
import myst.core.VoicePacket;
import myst.crypto.MystIdentity;
import myst.mesh.MeshRouter;
import org.junit.Test;

/** Several sessions joined by a fake radio: exercises the real crypto, voice, channel and receipt code. */
public class MystSessionTest {
    static final class MemoryIdentity implements Ports.IdentityStorage {
        final MystIdentity id = MystIdentity.generate();
        public MystIdentity loadOrCreate() { return id; }
        public void wipe() { }
    }

    static final class MemoryChannel implements Ports.ChannelStorage {
        byte[] data;
        public byte[] load() { return data == null ? null : data.clone(); }
        public void save(byte[] d) { data = d.clone(); }
        public void wipe() { data = null; }
    }

    /** Pretends to be a microphone (numbered 8-byte frames from a thread) and a speaker (records what it was given). */
    static final class FakeAudio implements Ports.Audio {
        final List<byte[]> played = new CopyOnWriteArrayList<>();
        private final int frames; private Thread t; private volatile boolean run;
        FakeAudio(int frames) { this.frames = frames; }
        public boolean startCapture(Consumer<byte[]> onFrame) {
            run = true;
            t = new Thread(() -> {
                for (int i = 0; i < frames && run; i++) {
                    onFrame.accept(new byte[] {(byte) i, 9, 9, 9, 9, 9, 9, 9});
                    try { Thread.sleep(10); } catch (InterruptedException e) { return; }
                }
            });
            t.setDaemon(true); t.start();
            return true;
        }
        public void stopCapture() { run = false; try { if (t != null) t.join(1000); } catch (InterruptedException e) { } }
        public void play(VoicePacket.Codec c, List<byte[]> f) { played.addAll(f); }
        public void shutdown() { run = false; }
    }

    static final class Link implements Ports.Outbound {
        final List<Object[]> frames = new CopyOnWriteArrayList<>();
        final java.util.function.Supplier<List<MystSession>> to;
        final ExecutorService exec;
        Link(boolean async, java.util.function.Supplier<List<MystSession>> to) {
            this.to = to;
            exec = async ? Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r); t.setDaemon(true); return t; }) : null;
        }
        public void send(int type, byte[] payload) {
            frames.add(new Object[] {type, payload});
            Runnable go = () -> { for (MystSession s : to.get()) s.onMeshPacket(type, payload, "peer"); };
            if (exec != null) exec.execute(go); else go.run();
        }
        public int nearby() { return 1; }
        List<byte[]> of(int type) { List<byte[]> r = new ArrayList<>(); for (Object[] f : frames) if ((Integer) f[0] == type) r.add((byte[]) f[1]); return r; }
    }

    static final class Phone {
        final MemoryIdentity idStore = new MemoryIdentity();
        final MemoryChannel storage = new MemoryChannel();
        final FakeAudio audio = new FakeAudio(30);
        MystSession s = start();
        MystSession start() { MystSession x = new MystSession(idStore, storage, VoicePacket.Codec.AAC_LC_16K_MONO); x.setAudio(audio); return x; }
        void restart() { s = start(); }
        String fp() { return idStore.id.fingerprint(); }
        Link link() { return (Link) s.outbound(); }
    }

    private static void room(boolean async, Predicate<Phone> cut, Phone... p) {
        for (Phone me : p) {
            me.s.setOutbound(new Link(async, () -> {
                List<MystSession> l = new ArrayList<>();
                for (Phone o : p) if (o != me && !cut.test(o) && !cut.test(me)) l.add(o.s);
                return l;
            }));
        }
    }
    private static void room(Phone... p) { room(false, x -> false, p); }

    private static void until(java.util.function.BooleanSupplier c) throws Exception {
        long end = System.currentTimeMillis() + 2000;
        while (System.currentTimeMillis() < end && !c.getAsBoolean()) Thread.sleep(5);
    }

    private static void pump(MystSession s, long ms) throws Exception { long end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { s.tickVoice(); Thread.sleep(5); } }

    /** First phone owns the channel; every other phone joins by invite and is approved. */
    private List<Phone> crew(int n, boolean async) throws Exception {
        List<Phone> ps = new ArrayList<>();
        for (int i = 0; i < n; i++) ps.add(new Phone());
        room(async, x -> false, ps.toArray(new Phone[0]));
        for (int i = 1; i < n; i++) {
            final Phone joiner = ps.get(i);
            assertTrue(joiner.s.joinInvite(ps.get(0).s.inviteUri()));
            until(() -> hasRequest(ps.get(0).s, joiner.fp()));
            assertTrue("owner sees request", hasRequest(ps.get(0).s, joiner.fp()));
            ps.get(0).s.approve(joiner.fp());
        }
        return ps;
    }
    private List<Phone> crew(int n) throws Exception { return crew(n, false); }

    private static boolean hasRequest(MystSession s, String fp) { for (MystSession.Person p : s.joinRequests()) if (p.fingerprint.equals(fp)) return true; return false; }
    private static boolean has(MystSession s, String text) { for (myst.core.EphemeralMessageStore.Message m : s.store.snapshot()) if (m.text.equals(text)) return true; return false; }
    private static int fromOthers(MystSession s) { int n = 0; for (myst.core.EphemeralMessageStore.Message m : s.store.snapshot()) if (m.from.equals("someone")) n++; return n; }

    // ---------- chat ----------

    @Test public void chatTravelsEncryptedBetweenTwoPhonesThatShareAnInvite() throws Exception {
        List<Phone> c = crew(2); Phone a = c.get(0), b = c.get(1);
        assertEquals(1, a.s.sendChat("meet at the bridge"));
        assertEquals(1, b.s.store.snapshot().size());
        assertEquals("meet at the bridge", b.s.store.snapshot().get(0).text);
        for (byte[] f : a.link().of(MeshRouter.TYPE_CHAT)) assertFalse(new String(f, "ISO-8859-1").contains("bridge"));
    }

    @Test public void capturedFrameCannotBeReplayedIntoTheStoreAfterItWasRead() throws Exception {
        List<Phone> c = crew(2); Phone a = c.get(0), b = c.get(1);
        a.s.sendChat("one-time");
        String id = b.s.store.snapshot().get(0).id;
        b.s.markRead(id);
        b.s.onMeshPacket(MeshRouter.TYPE_CHAT, a.link().of(MeshRouter.TYPE_CHAT).get(0), "attacker");
        assertEquals("replay must not create a second copy", 1, fromOthers(b.s));
    }

    @Test public void aPhoneOnAnotherChannelHearsNothing() throws Exception {
        Phone a = crew(2).get(0);
        Phone x = new Phone();
        a.s.setOutbound(new Link(false, () -> Arrays.asList(x.s)));
        a.s.sendChat("private");
        assertEquals(0, x.s.store.size());
    }

    @Test public void invalidInvitesAreRejectedAndKeepTheCurrentChannel() throws Exception {
        Phone a = crew(2).get(0);
        String before = a.s.inviteUri();
        assertFalse(a.s.joinInvite("https://example.com"));
        assertFalse(a.s.joinInvite("myst://join/AAAA?n=eA"));
        assertEquals(before, a.s.inviteUri());
    }

    // ---------- saved keys ----------

    @Test public void channelKeySurvivesARestartAndChatKeepsWorking() throws Exception {
        List<Phone> c = crew(2); Phone a = c.get(0), b = c.get(1);
        a.restart(); b.restart(); room(a, b);
        assertTrue(a.s.isOwner());
        assertEquals(1, a.s.members().size());
        a.s.sendChat("after restart");
        assertEquals("after restart", b.s.store.snapshot().get(0).text);
        b.s.sendChat("and back");
        assertTrue(has(a.s, "and back"));
    }

    @Test public void messagesAreGoneAfterARestartButTheChannelIsKept() throws Exception {
        List<Phone> c = crew(2); Phone a = c.get(0), b = c.get(1);
        a.s.sendChat("ephemeral");
        b.restart();
        assertEquals("messages are memory only", 0, b.s.store.size());
        assertNull("no network until something attaches one", b.s.outbound());
    }

    @Test public void savedChannelNeverContainsMessages() throws Exception {
        Phone a = crew(2).get(0);
        a.s.sendChat("secret words");
        assertFalse(new String(a.storage.data, "ISO-8859-1").contains("secret words"));
    }

    // ---------- removal and rekey ----------

    @Test public void removingAMemberGivesEveryoneElseANewKeyAndLocksTheRemovedOneOut() throws Exception {
        List<Phone> cr = crew(3); Phone a = cr.get(0), b = cr.get(1), c = cr.get(2);
        a.s.sendChat("before");
        assertTrue(has(c.s, "before"));
        String oldInvite = a.s.inviteUri();
        a.s.removeMember(c.fp());
        assertNotEquals(oldInvite, a.s.inviteUri());
        assertEquals(1, a.s.members().size());
        a.s.sendChat("after removal");
        assertTrue("b reads new messages", has(b.s, "after removal"));
        assertFalse("c cannot", has(c.s, "after removal"));
        c.s.sendChat("let me back in");
        assertFalse(has(a.s, "let me back in"));
        assertFalse(has(b.s, "let me back in"));
        c.s.maintenance();
        assertFalse(hasRequest(a.s, c.fp()));
    }

    @Test public void aMemberWhoWasOutOfRangeGetsTheNewKeyWhenBackAndAcks() throws Exception {
        List<Phone> cr = crew(3); Phone a = cr.get(0), b = cr.get(1), c = cr.get(2);
        boolean[] bAway = {true};
        room(false, x -> x == b && bAway[0], a, b, c);
        a.s.removeMember(c.fp());
        a.s.sendChat("while b is away");
        assertFalse(has(b.s, "while b is away"));
        bAway[0] = false;
        a.s.maintenance();
        a.s.sendChat("b is back");
        assertTrue(has(b.s, "b is back"));
        int before = a.link().of(MeshRouter.TYPE_KEYDROP).size();
        a.s.maintenance();
        assertEquals("nothing pending after the ack", before, a.link().of(MeshRouter.TYPE_KEYDROP).size());
    }

    @Test public void newKeySurvivesARestartOfTheMember() throws Exception {
        List<Phone> cr = crew(3); Phone a = cr.get(0), b = cr.get(1), c = cr.get(2);
        a.s.removeMember(c.fp());
        b.restart(); room(a, b, c);
        a.s.sendChat("post-rekey, post-restart");
        assertTrue(has(b.s, "post-rekey, post-restart"));
    }

    @Test public void onlyApprovedPeopleAreCountedAndStrangersCanBeDeclined() throws Exception {
        Phone a = new Phone(), s = new Phone(); room(a, s);
        s.s.joinInvite(a.s.inviteUri());
        assertEquals(1, a.s.joinRequests().size());
        assertEquals(0, a.s.members().size());
        a.s.decline(s.fp());
        assertEquals(0, a.s.joinRequests().size());
        s.s.maintenance();
        assertEquals("declined identity stays out", 0, a.s.joinRequests().size());
    }

    @Test public void leavingAChannelForgetsItsKeyAndStartsAFreshOwnChannel() throws Exception {
        List<Phone> c = crew(2); Phone a = c.get(0), b = c.get(1);
        String inv = b.s.inviteUri();
        b.s.leaveChannel();
        assertNotEquals(inv, b.s.inviteUri());
        assertTrue(b.s.isOwner());
        a.s.sendChat("hello?");
        assertEquals(0, b.s.store.size());
    }

    @Test public void creatingANewChannelGivesYouANamedChannelWithAFreshKeyAndOldPeersHearNothing() throws Exception {
        List<Phone> c = crew(2); Phone a = c.get(0), b = c.get(1);
        String old = a.s.inviteUri();
        a.s.sendChat("before");
        assertEquals(1, b.s.store.size());
        assertFalse(a.s.createChannel("   "));
        assertFalse(a.s.createChannel("x".repeat(65)));
        assertEquals("a refused name changes nothing", old, a.s.inviteUri());
        assertTrue(a.s.createChannel("  Hiking crew "));
        assertEquals("Hiking crew", a.s.channelName());
        assertTrue(a.s.isOwner());
        assertNotEquals(old, a.s.inviteUri());
        assertEquals("Hiking crew", myst.crypto.ChannelInvite.decode(a.s.inviteUri()).name);
        assertEquals("old messages are cleared", 0, a.s.store.size());
        a.s.sendChat("after");
        assertEquals("the old channel's member hears nothing on the new one", 1, b.s.store.size());
    }

    // ---------- receipts ----------

    @Test public void senderLearnsReceivedThenRead() throws Exception {
        List<Phone> c = crew(2); Phone a = c.get(0), b = c.get(1);
        a.s.sendChat("ping");
        String id = a.s.lastSentId();
        assertEquals(new MystSession.Delivery(1, 0, 0), a.s.deliveryOf(id));
        for (myst.core.EphemeralMessageStore.Message m : b.s.store.snapshot()) if (m.from.equals("someone")) b.s.markRead(m.id);
        assertEquals(new MystSession.Delivery(1, 1, 0), a.s.deliveryOf(id));
    }

    @Test public void readReceiptsCanBeTurnedOffButReceivedStillGoesOut() throws Exception {
        List<Phone> c = crew(2); Phone a = c.get(0), b = c.get(1);
        b.s.setSendReadReceipts(false);
        a.s.sendChat("ping");
        for (myst.core.EphemeralMessageStore.Message m : b.s.store.snapshot()) if (m.from.equals("someone")) b.s.markRead(m.id);
        assertEquals(new MystSession.Delivery(1, 0, 0), a.s.deliveryOf(a.s.lastSentId()));
    }

    @Test public void replayedReceiptsDoNotInflateTheCounts() throws Exception {
        List<Phone> c = crew(2); Phone a = c.get(0), b = c.get(1);
        a.s.sendChat("ping");
        byte[] rec = b.link().of(MeshRouter.TYPE_RECEIPT).get(0);
        for (int i = 0; i < 5; i++) a.s.onMeshPacket(MeshRouter.TYPE_RECEIPT, rec, "attacker");
        assertEquals(1, a.s.deliveryOf(a.s.lastSentId()).received);
    }

    @Test public void receiptsForMessagesWeDidNotSendAreIgnored() throws Exception {
        List<Phone> c = crew(2); Phone a = c.get(0), b = c.get(1);
        b.s.sendChat("from b");
        byte[] rec = a.link().of(MeshRouter.TYPE_RECEIPT).get(0);
        assertNull(a.s.deliveryOf(b.s.lastSentId()));
        b.s.onMeshPacket(MeshRouter.TYPE_RECEIPT, rec, "x");
        assertEquals(1, b.s.deliveryOf(b.s.lastSentId()).received);
    }

    @Test public void receiptsAreEncryptedAndUselessToAnOutsider() throws Exception {
        List<Phone> c = crew(2); Phone a = c.get(0), b = c.get(1);
        Phone outsider = new Phone();
        a.s.sendChat("ping");
        outsider.s.onMeshPacket(MeshRouter.TYPE_RECEIPT, b.link().of(MeshRouter.TYPE_RECEIPT).get(0), "x");
        assertNull(outsider.s.deliveryOf(a.s.lastSentId()));
    }

    // ---------- voice ----------

    @Test public void livePushToTalkReachesTheOtherPhoneInOrderAndStopsCleanly() throws Exception {
        List<Phone> c = crew(2, true); Phone a = c.get(0), b = c.get(1);
        assertTrue(a.s.startTalking());
        Thread.sleep(400);
        a.s.stopTalking();
        pump(b.s, 1500);
        List<byte[]> heard = b.audio.played;
        assertEquals(30, heard.size());
        for (int i = 0; i < 30; i++) assertEquals((byte) i, heard.get(i)[0]);
        assertEquals("floor released", FloorControl.Kind.IDLE, a.s.floor.state().kind);
        assertEquals("listener floor freed", FloorControl.Kind.IDLE, b.s.floor.state().kind);
    }

    @Test public void talkerLearnsTheBurstWasHeard() throws Exception {
        List<Phone> c = crew(2, true); Phone a = c.get(0), b = c.get(1);
        assertTrue(a.s.startTalking()); Thread.sleep(300); a.s.stopTalking();
        pump(b.s, 1500);
        Thread.sleep(200);
        MystSession.Delivery d = a.s.deliveryOf(a.s.lastBurstId());
        assertNotNull(d);
        assertEquals(1, d.heard);
    }

    @Test public void nobodyCanTalkOverASpeakerAndTheLoserIsToldNo() throws Exception {
        List<Phone> c = crew(2, true); Phone a = c.get(0), b = c.get(1);
        assertTrue(a.s.startTalking());
        Thread.sleep(300);
        pump(b.s, 300);
        assertFalse("floor busy", b.s.startTalking());
        a.s.stopTalking();
        pump(b.s, 1500);
        assertTrue("free again", b.s.startTalking());
        b.s.stopTalking();
    }

    // ---------- relay only ----------

    @Test public void relayOnlyPhoneOpensNothingAnswersNothingAndCannotTalk() throws Exception {
        List<Phone> c = crew(2); Phone a = c.get(0), b = c.get(1);
        b.s.setRelayMode(true);
        int receiptsBefore = b.link().of(MeshRouter.TYPE_RECEIPT).size();
        a.s.sendChat("not for the relay");
        assertEquals(0, b.s.store.size());
        assertEquals("no receipts from a relay", receiptsBefore, b.link().of(MeshRouter.TYPE_RECEIPT).size());
        assertEquals(new MystSession.Delivery(0, 0, 0), a.s.deliveryOf(a.s.lastSentId()));
        assertFalse(b.s.startTalking());
        assertEquals(0, b.s.sendChat("hi"));
        b.s.setRelayMode(false);
        a.s.sendChat("back to normal");
        assertTrue(has(b.s, "back to normal"));
    }

    @Test public void relayModeClearsMessagesAlreadyOnScreen() throws Exception {
        List<Phone> c = crew(2); Phone a = c.get(0), b = c.get(1);
        a.s.sendChat("x");
        assertEquals(1, fromOthers(b.s));
        b.s.setRelayMode(true);
        assertEquals(0, b.s.store.size());
    }

    // ---------- wipe + threads ----------

    @Test public void panicWipeLeavesOldTrafficUnreadableAndTheSavedChannelReplaced() throws Exception {
        Phone a = new Phone(), b = new Phone(); room(a, b);
        b.s.joinInvite(a.s.inviteUri());
        byte[] oldSaved = a.storage.data.clone();
        a.s.sendChat("x");
        b.s.store.wipe();
        a.s.panicWipe();
        assertEquals(0, a.s.store.size());
        assertFalse("saved channel replaced", Arrays.equals(oldSaved, a.storage.data));
        assertEquals(0, a.s.members().size());
        a.s.sendChat("after the wipe");
        assertEquals("wiped phone is on a new channel", 0, b.s.store.size());
    }

    @Test(timeout = 20000) public void noDeadlocksUnderConcurrentUse() throws Exception {
        List<Phone> c = crew(2, true); Phone a = c.get(0), b = c.get(1);
        AtomicBoolean stop = new AtomicBoolean();
        CountDownLatch done = new CountDownLatch(5);
        List<Thread> ws = Arrays.asList(
            new Thread(() -> { while (!stop.get()) { a.s.sendChat("x"); b.s.sendChat("y"); } done.countDown(); }),
            new Thread(() -> { while (!stop.get()) { a.s.tickVoice(); b.s.tickVoice(); } done.countDown(); }),
            new Thread(() -> { while (!stop.get()) { if (a.s.startTalking()) { sleep(20); a.s.stopTalking(); } sleep(5); } done.countDown(); }),
            new Thread(() -> { while (!stop.get()) { b.s.store.sweep(); b.s.nearby(); a.s.inviteUri(); a.s.maintenance(); } done.countDown(); }),
            new Thread(() -> { while (!stop.get()) { for (myst.core.EphemeralMessageStore.Message m : b.s.store.snapshot()) b.s.markRead(m.id); sleep(2); } done.countDown(); }));
        for (Thread t : ws) { t.setDaemon(true); t.start(); }
        Thread.sleep(1500);
        stop.set(true);
        assertTrue("threads finished (no deadlock)", done.await(5, TimeUnit.SECONDS));
    }

    private static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException e) { } }
}
