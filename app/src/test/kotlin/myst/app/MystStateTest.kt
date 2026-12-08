package myst.app

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import myst.core.FloorControl
import myst.crypto.MystIdentity
import myst.mesh.MeshRouter

/** Several app instances joined by a fake network: exercises the real crypto, voice, channel and receipt code. */
class MystStateTest {
    private class MemoryIdentity(private val id: MystIdentity = MystIdentity.generate()) : IdentityStorage {
        override fun loadOrCreate(): MystIdentity = id
        override fun wipe() {}
    }

    private class MemoryChannel : ChannelStorage {
        var data: ByteArray? = null
        override fun load(): ByteArray? = data?.clone()
        override fun save(data: ByteArray) { this.data = data.clone() }
        override fun wipe() { data = null }
    }

    /** Pretends to be a microphone: pushes numbered 8-byte "frames" from a thread, and records what would be played. */
    private class FakeAudio(private val frames: Int = 30, private val intervalMs: Long = 10) : AudioEngine() {
        val played = CopyOnWriteArrayList<ByteArray>()
        private var t: Thread? = null
        @Volatile private var run = false
        override fun startCapture(onFrame: (ByteArray) -> Unit): Boolean {
            run = true
            t = thread(isDaemon = true) {
                for (i in 0 until frames) { if (!run) break; onFrame(byteArrayOf(i.toByte(), 9, 9, 9, 9, 9, 9, 9)); Thread.sleep(intervalMs) }
            }
            return true
        }
        override fun stopCapture() { run = false; t?.join(1000) }
        override fun play(frames: List<ByteArray>) { played.addAll(frames) }
        override fun shutdown() { run = false }
    }

    /** Broadcast radio: every packet goes to every listed phone (except the sender, as a real radio would). */
    private class Link(val async: Boolean = false, val to: () -> List<MystState>) : MystState.Outbound {
        val frames = CopyOnWriteArrayList<Pair<Int, ByteArray>>()
        var peers = 1
        private val exec = if (async) Executors.newSingleThreadExecutor { r -> Thread(r).apply { isDaemon = true } } else null
        override fun send(type: Int, payload: ByteArray) {
            frames.add(type to payload)
            val go = { to().forEach { it.onMeshPacket(type, payload, "peer") } }
            if (exec != null) exec.execute(go) else go()
        }
        override fun nearby(): Int = peers
        fun of(type: Int) = frames.filter { it.first == type }.map { it.second }
    }

    private class Phone(val id: MystIdentity = MystIdentity.generate(), val storage: MemoryChannel = MemoryChannel()) {
        val audio = FakeAudio()
        var state = start()
        fun start() = MystState(MemoryIdentity(id), storage).also { it.audio = audio }
        fun restart() { state = start() }
    }

    /** Wire phones together in one room: whatever one sends, all the others get (after `exclude` filters). */
    private fun room(vararg p: Phone, async: Boolean = false, cut: (Phone) -> Boolean = { false }) {
        p.forEach { me -> me.state.out = Link(async) { p.filter { it !== me && !cut(it) && !cut(me) }.map { it.state } } }
    }

    private fun link(p: Phone) = p.state.out as Link
    private fun fp(p: Phone) = p.id.fingerprint()
    private fun pump(s: MystState, ms: Long) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { s.tickVoice(); Thread.sleep(5) } }

    /** a owns the channel; every other phone joins by invite and is approved. */
    private fun crew(n: Int = 2, async: Boolean = false): List<Phone> {
        val ps = List(n) { Phone() }
        room(*ps.toTypedArray(), async = async)
        for (i in 1 until n) {
            assertTrue(ps[i].state.joinInvite(ps[0].state.inviteUri()))
            val end = System.currentTimeMillis() + 2000
            while (System.currentTimeMillis() < end && ps[0].state.joinRequests.none { it.fingerprint == fp(ps[i]) }) Thread.sleep(5)
            assertTrue(ps[0].state.joinRequests.any { it.fingerprint == fp(ps[i]) }, "owner sees request")
            ps[0].state.approve(fp(ps[i]))
        }
        return ps
    }

    // ---------- chat ----------

    @Test fun chatTravelsEncryptedBetweenTwoPhonesThatShareAnInvite() {
        val (a, b) = crew()
        assertEquals(1, a.state.sendChat("meet at the bridge"))
        val got = b.state.store.snapshot()
        assertEquals(1, got.size)
        assertEquals(got[0].text, "meet at the bridge")
        assertFalse(link(a).frames.any { String(it.second, Charsets.ISO_8859_1).contains("bridge") }, "no plaintext on the air")
    }

    @Test fun capturedFrameCannotBeReplayedIntoTheStoreAfterItWasRead() {
        val (a, b) = crew()
        a.state.sendChat("one-time")
        val id = b.state.store.snapshot()[0].id
        b.state.markRead(id)
        b.state.onMeshPacket(MeshRouter.TYPE_CHAT, link(a).of(MeshRouter.TYPE_CHAT)[0], "attacker")
        assertEquals(1, b.state.store.snapshot().count { it.from == "someone" }, "replay must not create a second copy")
    }

    @Test fun aPhoneOnAnotherChannelHearsNothing() {
        val (a, _) = crew()
        val c = Phone()
        a.state.out = Link { listOf(c.state) }
        a.state.sendChat("private")
        assertEquals(0, c.state.store.size())
    }

    @Test fun invalidInvitesAreRejectedAndKeepTheCurrentChannel() {
        val (a, _) = crew()
        val before = a.state.inviteUri()
        assertFalse(a.state.joinInvite("https://example.com"))
        assertFalse(a.state.joinInvite("myst://join/AAAA?n=eA"))
        assertEquals(before, a.state.inviteUri())
    }

    // ---------- saved keys ----------

    @Test fun channelKeySurvivesARestartAndChatKeepsWorking() {
        val (a, b) = crew()
        a.restart(); b.restart(); room(a, b)
        assertEquals(true, a.state.isOwner, "owner is still owner")
        assertEquals(1, a.state.members.size)
        a.state.sendChat("after restart")
        assertEquals(b.state.store.snapshot()[0].text, "after restart")
        b.state.sendChat("and back")
        assertTrue(a.state.store.snapshot().any { it.text == "and back" })
    }

    @Test fun nothingAutoConnectsAfterRestartMessagesAreGoneButTheChannelIsKept() {
        val (a, b) = crew()
        a.state.sendChat("ephemeral")
        b.restart()
        assertEquals(0, b.state.store.size(), "messages are memory only")
        assertNull(b.state.out, "no network until the runtime attaches one")
    }

    @Test fun savedChannelIsEncryptedByTheStorageLayerNotPlainTextInState() {
        val (a, _) = crew()
        val raw = a.storage.data!!
        // Our test storage keeps the plaintext; the real one (KeystoreFile) encrypts it. What matters here is that
        // nothing but the serialized channel is handed to storage: no messages.
        a.state.sendChat("secret words")
        assertFalse(String(a.storage.data!!, Charsets.ISO_8859_1).contains("secret words"))
        assertTrue(raw.isNotEmpty())
    }

    // ---------- removal and rekey ----------

    @Test fun removingAMemberGivesEveryoneElseANewKeyAndLocksTheRemovedOneOut() {
        val (a, b, c) = crew(3)
        a.state.sendChat("before")
        assertTrue(c.state.store.snapshot().any { it.text == "before" })
        val oldInvite = a.state.inviteUri()
        a.state.removeMember(fp(c))
        assertNotEquals(oldInvite, a.state.inviteUri())
        assertEquals(1, a.state.members.size)
        // b got the new key (drop delivered while in range) and acked, so the owner has nothing pending
        a.state.sendChat("after removal")
        assertTrue(b.state.store.snapshot().any { it.text == "after removal" }, "b reads new messages")
        assertFalse(c.state.store.snapshot().any { it.text == "after removal" }, "c cannot")
        // and c's messages no longer reach anyone
        c.state.sendChat("let me back in")
        assertFalse(a.state.store.snapshot().any { it.text == "let me back in" })
        assertFalse(b.state.store.snapshot().any { it.text == "let me back in" })
        // c asking to rejoin is ignored
        c.state.maintenance()
        assertTrue(a.state.joinRequests.none { it.fingerprint == fp(c) })
    }

    @Test fun aMemberWhoWasOutOfRangeGetsTheNewKeyWhenBackAndAcks() {
        val (a, b, c) = crew(3)
        var bAway = true
        room(a, b, c, cut = { it === b && bAway })
        a.state.removeMember(fp(c))
        a.state.sendChat("while b is away")
        assertEquals(0, b.state.store.snapshot().count { it.text == "while b is away" })
        bAway = false
        a.state.maintenance()                        // owner re-sends the unacknowledged key drop
        a.state.sendChat("b is back")
        assertTrue(b.state.store.snapshot().any { it.text == "b is back" })
        // after the ack nothing stays pending: a second maintenance sends no key drops
        val before = link(a).of(MeshRouter.TYPE_KEYDROP).size
        a.state.maintenance()
        assertEquals(before, link(a).of(MeshRouter.TYPE_KEYDROP).size)
    }

    @Test fun newKeySurvivesARestartOfTheMember() {
        val (a, b, c) = crew(3)
        a.state.removeMember(fp(c))
        b.restart(); room(a, b, c)
        a.state.sendChat("post-rekey, post-restart")
        assertTrue(b.state.store.snapshot().any { it.text == "post-rekey, post-restart" })
    }

    @Test fun onlyApprovedPeopleAreCountedAndStrangersCanBeDeclined() {
        val a = Phone(); val s = Phone(); room(a, s)
        s.state.joinInvite(a.state.inviteUri())
        assertEquals(1, a.state.joinRequests.size)
        assertEquals(0, a.state.members.size)
        a.state.decline(fp(s))
        assertEquals(0, a.state.joinRequests.size)
        s.state.maintenance()
        assertEquals(0, a.state.joinRequests.size, "declined identity stays out")
    }

    @Test fun leavingAChannelForgetsItsKeyAndStartsAFreshOwnChannel() {
        val (a, b) = crew()
        val inv = b.state.inviteUri()
        b.state.leaveChannel()
        assertNotEquals(inv, b.state.inviteUri())
        assertTrue(b.state.isOwner)
        a.state.sendChat("hello?")
        assertEquals(0, b.state.store.size())
    }

    // ---------- receipts ----------

    @Test fun senderLearnsReceivedThenRead() {
        val (a, b) = crew()
        a.state.sendChat("ping")
        val id = a.state.lastSentId!!
        assertEquals(Delivery(1, 0, 0), a.state.deliveryOf(id))
        b.state.markRead(b.state.store.snapshot().first { it.from == "someone" }.id)
        assertEquals(Delivery(1, 1, 0), a.state.deliveryOf(id))
    }

    @Test fun readReceiptsCanBeTurnedOffButReceivedStillGoesOut() {
        val (a, b) = crew()
        b.state.sendReadReceipts = false
        a.state.sendChat("ping")
        val id = a.state.lastSentId!!
        b.state.markRead(b.state.store.snapshot().first { it.from == "someone" }.id)
        assertEquals(Delivery(1, 0, 0), a.state.deliveryOf(id))
    }

    @Test fun replayedReceiptsDoNotInflateTheCounts() {
        val (a, b) = crew()
        a.state.sendChat("ping")
        val id = a.state.lastSentId!!
        val rec = link(b).of(MeshRouter.TYPE_RECEIPT)[0]
        repeat(5) { a.state.onMeshPacket(MeshRouter.TYPE_RECEIPT, rec, "attacker") }
        assertEquals(1, a.state.deliveryOf(id)!!.received)
    }

    @Test fun receiptsForMessagesWeDidNotSendAreIgnored() {
        val (a, b) = crew()
        b.state.sendChat("from b")                       // a receives it and sends RECEIVED back
        val rec = link(a).of(MeshRouter.TYPE_RECEIPT)[0]
        assertNull(a.state.deliveryOf(b.state.lastSentId!!))   // a never sent that id
        b.state.onMeshPacket(MeshRouter.TYPE_RECEIPT, rec, "x")
        assertEquals(1, b.state.deliveryOf(b.state.lastSentId!!)!!.received)
    }

    @Test fun receiptsAreEncryptedAndUselessToAnOutsider() {
        val (a, b) = crew()
        val outsider = Phone()
        a.state.sendChat("ping")
        val id = a.state.lastSentId!!
        outsider.state.onMeshPacket(MeshRouter.TYPE_RECEIPT, link(b).of(MeshRouter.TYPE_RECEIPT)[0], "x")
        assertNull(outsider.state.deliveryOf(id))
    }

    // ---------- voice ----------

    @Test fun livePushToTalkReachesTheOtherPhoneInOrderAndStopsCleanly() {
        val (a, b) = crew(async = true)
        assertTrue(a.state.startTalking())
        Thread.sleep(400)
        a.state.stopTalking()
        pump(b.state, 1500)
        val heard = b.audio.played
        assertEquals(30, heard.size)
        for (i in 0 until 30) assertEquals(i.toByte(), heard[i][0])
        assertEquals(FloorControl.Kind.IDLE, a.state.floor.state().kind, "floor released")
        assertEquals(FloorControl.Kind.IDLE, b.state.floor.state().kind, "listener floor freed")
    }

    @Test fun talkerLearnsTheBurstWasHeard() {
        val (a, b) = crew(async = true)
        assertTrue(a.state.startTalking()); Thread.sleep(300); a.state.stopTalking()
        pump(b.state, 1500)
        Thread.sleep(200)
        val d = a.state.deliveryOf(a.state.lastBurstId()!!)
        assertNotNull(d)
        assertEquals(1, d.heard)
    }

    @Test fun nobodyCanTalkOverASpeakerAndTheLoserIsToldNo() {
        val (a, b) = crew(async = true)
        assertTrue(a.state.startTalking())
        Thread.sleep(300)
        pump(b.state, 300)
        assertFalse(b.state.startTalking(), "floor busy")
        a.state.stopTalking()
        pump(b.state, 1500)
        assertTrue(b.state.startTalking(), "free again")
        b.state.stopTalking()
    }

    // ---------- relay only ----------

    @Test fun relayOnlyPhoneOpensNothingAnswersNothingAndCannotTalk() {
        val (a, b) = crew()
        b.state.enableRelay(true)
        val receiptsBefore = link(b).of(MeshRouter.TYPE_RECEIPT).size
        a.state.sendChat("not for the relay")
        assertEquals(0, b.state.store.size())
        assertEquals(receiptsBefore, link(b).of(MeshRouter.TYPE_RECEIPT).size, "no receipts from a relay")
        assertEquals(Delivery(0, 0, 0), a.state.deliveryOf(a.state.lastSentId!!))
        assertFalse(b.state.startTalking())
        assertEquals(0, b.state.sendChat("hi"))
        b.state.enableRelay(false)
        a.state.sendChat("back to normal")
        assertTrue(b.state.store.snapshot().any { it.text == "back to normal" })
    }

    @Test fun relayModeClearsMessagesAlreadyOnScreen() {
        val (a, b) = crew()
        a.state.sendChat("x")
        assertEquals(1, b.state.store.snapshot().count { it.from == "someone" })
        b.state.enableRelay(true)
        assertEquals(0, b.state.store.size())
    }

    // ---------- wipe ----------

    @Test fun panicWipeLeavesOldTrafficUnreadableAndTheSavedChannelReplaced() {
        val a = Phone(); val b = Phone(); room(a, b)
        b.state.joinInvite(a.state.inviteUri())
        val oldSaved = a.storage.data!!.clone()
        a.state.sendChat("x")
        b.state.store.wipe()
        a.state.panicWipe()
        assertEquals(0, a.state.store.size())
        assertFalse(oldSaved.contentEquals(a.storage.data!!), "saved channel replaced")
        assertEquals(0, a.state.members.size)
        a.state.sendChat("after the wipe")
        assertEquals(0, b.state.store.size(), "wiped phone is on a new channel")
    }

    @Test fun noDeadlocksUnderConcurrentUse() {
        val (a, b) = crew(async = true)
        val stop = AtomicBoolean(false)
        val done = CountDownLatch(5)
        val workers = listOf(
            thread { while (!stop.get()) { a.state.sendChat("x"); b.state.sendChat("y") }; done.countDown() },
            thread { while (!stop.get()) { a.state.tickVoice(); b.state.tickVoice() }; done.countDown() },
            thread { while (!stop.get()) { if (a.state.startTalking()) { Thread.sleep(20); a.state.stopTalking() }; Thread.sleep(5) }; done.countDown() },
            thread { while (!stop.get()) { b.state.store.sweep(); b.state.nearby(); a.state.inviteUri(); a.state.maintenance() }; done.countDown() },
            thread { while (!stop.get()) { b.state.store.snapshot().forEach { b.state.markRead(it.id) }; Thread.sleep(2) }; done.countDown() },
        )
        Thread.sleep(1500)
        stop.set(true)
        assertTrue(done.await(5, TimeUnit.SECONDS), "threads finished (no deadlock)")
        workers.forEach { it.join(1000) }
    }
}
