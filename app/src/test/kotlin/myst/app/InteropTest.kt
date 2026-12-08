package myst.app

import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import myst.core.Transport
import myst.core.VoicePacket
import myst.crypto.MystIdentity
import myst.mesh.MeshRouter
import myst.net.UdpTransport
import myst.session.MystSession
import myst.session.Ports

/**
 * The Android implementation (Kotlin MystState) and the desktop implementation (Java MystSession) talking to each other over
 * real UDP sockets through the real mesh router. This is the check that a phone and a Linux computer speak the same protocol.
 */
class InteropTest {
    private val closers = CopyOnWriteArrayList<() -> Unit>()
    @AfterTest fun cleanup() { closers.forEach { try { it() } catch (_: Exception) { } }; closers.clear() }

    private class IdMem : IdentityStorage { val id = MystIdentity.generate(); override fun loadOrCreate() = id; override fun wipe() {} }
    private class ChMem : ChannelStorage { var d: ByteArray? = null; override fun load() = d?.clone(); override fun save(data: ByteArray) { d = data.clone() }; override fun wipe() { d = null } }
    private class JIdMem : Ports.IdentityStorage { val id = MystIdentity.generate(); override fun loadOrCreate() = id; override fun wipe() {} }
    private class JChMem : Ports.ChannelStorage { var d: ByteArray? = null; override fun load() = d?.clone(); override fun save(data: ByteArray) { d = data.clone() }; override fun wipe() { d = null } }

    /** Audio stand-in for the Android side. */
    private class AndroidAudio(val frames: Int = 25) : AudioEngine() {
        val played = CopyOnWriteArrayList<ByteArray>(); @Volatile var run = false; var t: Thread? = null
        override fun startCapture(onFrame: (ByteArray) -> Unit): Boolean { run = true; t = thread(isDaemon = true) { for (i in 0 until frames) { if (!run) break; onFrame(byteArrayOf(i.toByte(), 1, 2, 3, 4, 5, 6, 7)); Thread.sleep(10) } }; return true }
        override fun stopCapture() { run = false; t?.join(1000) }
        override fun play(frames: List<ByteArray>) { played.addAll(frames) }
        override fun shutdown() { run = false }
    }

    private class DesktopAudio(val frames: Int = 25) : Ports.Audio {
        val played = CopyOnWriteArrayList<ByteArray>(); @Volatile var run = false; var t: Thread? = null
        override fun startCapture(onFrame: java.util.function.Consumer<ByteArray>): Boolean { run = true; t = thread(isDaemon = true) { for (i in 0 until frames) { if (!run) break; onFrame.accept(byteArrayOf(i.toByte(), 9, 8, 7, 6, 5, 4, 3)); Thread.sleep(10) } }; return true }
        override fun stopCapture() { run = false; t?.join(1000) }
        override fun play(c: VoicePacket.Codec, f: List<ByteArray>) { played.addAll(f) }
        override fun shutdown() { run = false }
    }

    private class Net(val lan: UdpTransport, val ex: ScheduledExecutorService, val router: MeshRouter) {
        val outbound = object : Ports.Outbound {
            override fun send(type: Int, payload: ByteArray) { ex.execute { router.originate(type, payload) } }
            override fun nearby() = lan.peers().size
        }
    }

    private fun net(listener: (Int, ByteArray, String) -> Unit): Net {
        val ex = Executors.newSingleThreadScheduledExecutor { r -> Thread(r).apply { isDaemon = true } }
        val lan = UdpTransport(InetAddress.getByName("127.0.0.1"), 0, emptyList(), 100, 4000, ex, true)
        val router = MeshRouter(listOf<Transport>(lan), { System.currentTimeMillis() }, MeshRouter.Scheduler { d, r -> ex.schedule(r, d, TimeUnit.MILLISECONDS) }, null, MeshRouter.Listener { t, p, f -> listener(t, p, f) })
        closers.add { lan.close(); ex.shutdownNow() }
        return Net(lan, ex, router)
    }

    private class Android(val state: MystState, val net: Net, val audio: AndroidAudio, val id: MystIdentity) {
        val fp get() = id.fingerprint()
    }
    private class Desktop(val s: MystSession, val net: Net, val audio: DesktopAudio, val id: MystIdentity) {
        val fp get() = id.fingerprint()
    }

    private fun android(): Android {
        val idm = IdMem(); val st = MystState(idm, ChMem()); val au = AndroidAudio(); st.audio = au
        lateinit var n: Net
        n = net { t, p, f -> st.onMeshPacket(t, p, f) }
        st.out = object : MystState.Outbound { override fun send(type: Int, payload: ByteArray) = n.outbound.send(type, payload); override fun nearby() = n.outbound.nearby() }
        return Android(st, n, au, idm.id)
    }

    private fun desktop(): Desktop {
        val idm = JIdMem(); val s = MystSession(idm, JChMem(), VoicePacket.Codec.AAC_LC_16K_MONO); val au = DesktopAudio(); s.setAudio(au)
        val n = net { t, p, f -> s.onMeshPacket(t, p, f) }
        s.setOutbound(n.outbound)
        return Desktop(s, n, au, idm.id)
    }

    /** Introduce two nodes on loopback (a real LAN does this with broadcast beacons). */
    private fun meet(vararg ns: Net) {
        for (a in ns) for (b in ns) if (a !== b) a.lan.addDiscoveryTarget(InetSocketAddress("127.0.0.1", b.lan.localPort()))
        waitFor { ns.all { it.lan.peers().size == ns.size - 1 } }
        assertTrue(ns.all { it.lan.peers().size == ns.size - 1 }, "nodes found each other")
    }

    private fun waitFor(ms: Long = 4000, c: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end && !c()) Thread.sleep(10) }
    private fun pumpAndroid(a: Android, ms: Long) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { a.state.tickVoice(); Thread.sleep(5) } }
    private fun pumpDesktop(d: Desktop, ms: Long) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { d.s.tickVoice(); Thread.sleep(5) } }
    private fun androidHas(a: Android, t: String) = a.state.store.snapshot().any { it.text == t }
    private fun desktopHas(d: Desktop, t: String) = d.s.store.snapshot().any { it.text == t }

    // ---------- Linux owns the channel, the phone joins ----------

    @Test fun phoneJoinsADesktopChannelAndTheyChatBothWaysWithReceipts() {
        val d = desktop(); val a = android(); meet(d.net, a.net)
        assertTrue(a.state.joinInvite(d.s.inviteUri()))
        waitFor { d.s.joinRequests().any { it.fingerprint == a.fp } }
        assertTrue(d.s.joinRequests().any { it.fingerprint == a.fp }, "desktop sees the phone's request")
        d.s.approve(a.fp)
        assertEquals(1, d.s.members().size)

        d.s.sendChat("hello phone")
        waitFor { androidHas(a, "hello phone") }
        assertTrue(androidHas(a, "hello phone"))
        a.state.sendChat("hello linux")
        waitFor { desktopHas(d, "hello linux") }
        assertTrue(desktopHas(d, "hello linux"))

        // receipts across implementations
        val id = d.s.lastSentId()
        waitFor { d.s.deliveryOf(id).received >= 1 }
        assertEquals(1, d.s.deliveryOf(id).received)
        a.state.markRead(a.state.store.snapshot().first { it.from == "someone" }.id)
        waitFor { d.s.deliveryOf(id).read >= 1 }
        assertEquals(1, d.s.deliveryOf(id).read)
        d.s.markRead(d.s.store.snapshot().first { it.from == "someone" }.id)
        waitFor { (a.state.deliveryOf(a.state.lastSentId!!)?.read ?: 0) >= 1 }
        assertEquals(1, a.state.deliveryOf(a.state.lastSentId!!)?.read)
    }

    // ---------- phone owns the channel, Linux joins ----------

    @Test fun desktopJoinsAPhoneChannelAndRemovalRotatesTheKeyAcrossImplementations() {
        val a = android(); val d1 = desktop(); val d2 = desktop(); meet(a.net, d1.net, d2.net)
        for (d in listOf(d1, d2)) {
            assertTrue(d.s.joinInvite(a.state.inviteUri()))
            waitFor { a.state.joinRequests.any { it.fingerprint == d.fp } }
            assertTrue(a.state.joinRequests.any { it.fingerprint == d.fp })
            a.state.approve(d.fp)
        }
        a.state.sendChat("welcome both")
        waitFor { desktopHas(d1, "welcome both") && desktopHas(d2, "welcome both") }
        assertTrue(desktopHas(d1, "welcome both") && desktopHas(d2, "welcome both"))

        a.state.removeMember(d2.fp)                                 // Kotlin owner rotates; Java member must accept the drop
        a.state.sendChat("after removal")
        waitFor { desktopHas(d1, "after removal") }
        assertTrue(desktopHas(d1, "after removal"), "remaining Linux member got the new key")
        Thread.sleep(300)
        assertFalse(desktopHas(d2, "after removal"), "removed Linux member cannot read")
        d1.s.sendChat("still here")
        waitFor { androidHas(a, "still here") }
        assertTrue(androidHas(a, "still here"))
    }

    @Test fun javaOwnerRemovesAPhoneAndTheOtherPhoneKeepsWorking() {
        val d = desktop(); val a1 = android(); val a2 = android(); meet(d.net, a1.net, a2.net)
        for (a in listOf(a1, a2)) {
            assertTrue(a.state.joinInvite(d.s.inviteUri()))
            waitFor { d.s.joinRequests().any { it.fingerprint == a.fp } }
            d.s.approve(a.fp)
        }
        d.s.removeMember(a2.fp)                                     // Java owner rotates; Kotlin member must accept the drop
        d.s.sendChat("new key only")
        waitFor { androidHas(a1, "new key only") }
        assertTrue(androidHas(a1, "new key only"))
        Thread.sleep(300)
        assertFalse(androidHas(a2, "new key only"))
    }

    // ---------- voice ----------

    @Test fun pushToTalkCrossesBetweenLinuxAndPhoneInBothDirections() {
        val d = desktop(); val a = android(); meet(d.net, a.net)
        a.state.joinInvite(d.s.inviteUri()); waitFor { d.s.joinRequests().isNotEmpty() }; d.s.approve(a.fp)

        assertTrue(d.s.startTalking()); Thread.sleep(400); d.s.stopTalking()
        pumpAndroid(a, 1500)
        assertEquals(25, a.audio.played.size, "phone heard all 25 desktop frames")
        for (i in 0 until 25) assertEquals(i.toByte(), a.audio.played[i][0])

        assertTrue(a.state.startTalking()); Thread.sleep(400); a.state.stopTalking()
        pumpDesktop(d, 1500)
        assertEquals(25, d.audio.played.size, "desktop heard all 25 phone frames")
        for (i in 0 until 25) assertEquals(i.toByte(), d.audio.played[i][0])

        waitFor { (d.s.deliveryOf(d.s.lastBurstId())?.heard ?: 0) >= 1 }
        assertEquals(1, d.s.deliveryOf(d.s.lastBurstId()).heard, "desktop learns the phone heard it")
        waitFor { (a.state.deliveryOf(a.state.lastBurstId()!!)?.heard ?: 0) >= 1 }
        assertEquals(1, a.state.deliveryOf(a.state.lastBurstId()!!)?.heard, "phone learns the desktop heard it")
    }
}
