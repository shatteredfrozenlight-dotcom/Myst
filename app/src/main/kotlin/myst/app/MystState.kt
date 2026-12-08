package myst.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Base64
import java.util.function.LongSupplier
import myst.channel.ChannelState
import myst.core.EphemeralMessageStore
import myst.core.FloorControl
import myst.core.VoicePacket
import myst.crypto.ChannelCrypto
import myst.crypto.ChannelInvite
import myst.crypto.MystIdentity
import myst.crypto.Receipt
import myst.crypto.SecureText
import myst.mesh.MeshRouter
import myst.voice.VoiceReceiver
import myst.voice.VoiceSender

/** A person in the channel (owner's view) or asking to join. */
data class Person(val fingerprint: String, val label: String)

/** How many receipts came back for something we sent. */
data class Delivery(val received: Int, val read: Int, val heard: Int)

/**
 * All live state. Messages and audio are memory only. The identity key and the saved channel (key, owner, members)
 * are the only things persisted, both Keystore-encrypted (see [IdentityStore]).
 * Threading: UI thread, the network thread and the capture thread all call in, so every method that touches the
 * crypto/voice objects is synchronized on one lock. Outbound work is only posted to other threads, never blocked on.
 */
class MystState(
    private val identityStore: IdentityStorage,
    private val channelStorage: ChannelStorage? = null,
) {
    interface Outbound {
        fun send(type: Int, payload: ByteArray)
        fun nearby(): Int
    }

    private val clock = LongSupplier { System.currentTimeMillis() }
    private val lock = Any()

    var identity: MystIdentity = identityStore.loadOrCreate(); private set
    var fingerprint by mutableStateOf(identity.fingerprint()); private set

    private var channel: ChannelState = loadChannel()
    var channelName by mutableStateOf(channel.name()); private set
    var isOwner by mutableStateOf(channel.isOwner); private set
    var members by mutableStateOf(emptyList<Person>()); private set
    var joinRequests by mutableStateOf(emptyList<Person>()); private set

    /** Read and heard receipts tell the sender when you looked at / listened to something. "Received" is always sent. */
    @Volatile var sendReadReceipts = true

    /**
     * Relay-only: this phone just forwards other people's encrypted packets (the router never decrypts anything) to
     * extend range. It opens nothing, stores nothing, sends no receipts and cannot talk. It does not need to be in a channel.
     */
    var relayMode by mutableStateOf(false); private set
    fun enableRelay(on: Boolean) = synchronized(lock) {
        if (on) { stopTalkingLocked(); store.wipe() }
        relayMode = on
    }

    private var crypto = ChannelCrypto(channel.key())
    private var texts = SecureText(crypto, clock)

    val store = EphemeralMessageStore(clock)
    val floor = FloorControl(clock)

    @Volatile var out: Outbound? = null
    @Volatile var audio: AudioEngine? = null

    private var sender = newSender()
    private var receiver = newReceiver()

    private val delivery = object : LinkedHashMap<String, IntArray>() {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, IntArray>?) = size > 256
    }
    private val receiptsSeen = LinkedHashSet<String>()
    private val readReceipted = HashSet<String>()
    private var lastBurst: String? = null
    private var joinRetryUntil = 0L
    private var lastJoinSend = 0L

    init { refresh() }

    private fun newSender() = VoiceSender(crypto, { wire -> out?.send(MeshRouter.TYPE_VOICE, wire) }, VoicePacket.Codec.AAC_LC_16K_MONO, 1, 10)

    private fun newReceiver() = VoiceReceiver(crypto, floor, clock, object : VoiceReceiver.Listener {
        override fun onBurstStart(burstId: String) { }
        override fun onFrames(burstId: String, codec: VoicePacket.Codec, frames: List<ByteArray>) {
            if (codec == VoicePacket.Codec.AAC_LC_16K_MONO) audio?.play(frames)
        }
        override fun onBurstEnd(burstId: String, lostPackets: Int) { if (sendReadReceipts) sendReceipt(Receipt.HEARD, burstId) }
    }, 3, 250, 300)

    fun nearby(): Int = out?.nearby() ?: 0

    // ---------- channel persistence ----------

    private fun loadChannel(): ChannelState {
        channelStorage?.load()?.let { raw ->
            val c = try { ChannelState.deserialize(raw) } finally { raw.fill(0) }
            // A saved "owner" channel must belong to this identity, otherwise the files don't match: start over.
            if (c != null && (!c.isOwner || java.util.Arrays.equals(c.ownerPub(), identity.publicKey()))) return c
        }
        return ChannelState.create("My channel", identity).also { saveChannel(it) }
    }

    private fun saveChannel(c: ChannelState = channel) {
        val st = channelStorage ?: return
        val b = c.serialize()
        try { st.save(b) } catch (_: Exception) { /* keep running in memory */ } finally { b.fill(0) }
    }

    private fun refresh() {
        channelName = channel.name(); isOwner = channel.isOwner
        members = channel.members().map { Person(it.fingerprint(), it.label) }
        joinRequests = channel.joinRequests().map { Person(it.fingerprint(), it.label) }
    }

    /** Swap in the current channel key everywhere that uses it. Caller holds the lock. */
    private fun rebuildCrypto() {
        stopTalkingLocked()
        crypto.destroy()
        crypto = ChannelCrypto(channel.key())
        texts = SecureText(crypto, clock)
        sender = newSender(); receiver = newReceiver()
        refresh()
    }

    // ---------- invite / join / people ----------

    /** Secret. Anyone with this can read and talk on the channel. Includes the owner's public key. */
    fun inviteUri(): String = synchronized(lock) { channel.invite() }

    fun joinInvite(uri: String): Boolean = synchronized(lock) {
        val inv = ChannelInvite.decode(uri.trim()) ?: return false
        val next = ChannelState.join(inv, identity)
        channel.destroy()
        channel = next
        rebuildCrypto(); store.wipe(); saveChannel()
        joinRetryUntil = clock.asLong + 10 * 60_000L
        sendJoinRequest()
        true
    }

    private fun sendJoinRequest() {
        val f = channel.joinRequest(identity, "ID " + fingerprint.take(8)) ?: return
        lastJoinSend = clock.asLong
        out?.send(MeshRouter.TYPE_JOIN, f)
    }

    fun approve(fp: String) = synchronized(lock) { if (channel.approve(fp)) saveChannel(); refresh() }
    fun decline(fp: String) = synchronized(lock) { channel.decline(fp); saveChannel(); refresh() }

    /** Owner only: remove someone. A new key is made, the old one destroyed, and the new one sent to everyone else. */
    fun removeMember(fp: String) = synchronized(lock) {
        if (!channel.isOwner) return@synchronized
        val drops = channel.remove(identity, fp)
        rebuildCrypto(); saveChannel()
        drops.forEach { out?.send(MeshRouter.TYPE_KEYDROP, it.frame) }
    }

    /** Member: leave and forget this channel. Starts a fresh channel of your own. */
    fun leaveChannel() = synchronized(lock) {
        channel.destroy()
        channel = ChannelState.create("My channel", identity)
        rebuildCrypto(); store.wipe(); saveChannel()
    }

    /** Called every ~10 s: re-send unacknowledged key drops (owner) and retry a recent join request (member). */
    fun maintenance() = synchronized(lock) {
        if (relayMode) return@synchronized
        if (channel.isOwner) channel.pendingDrops().forEach { out?.send(MeshRouter.TYPE_KEYDROP, it.frame) }
        else if (clock.asLong < joinRetryUntil && clock.asLong - lastJoinSend >= 30_000L) sendJoinRequest()
    }

    // ---------- chat ----------

    /** Encrypts and sends to everyone in range. Returns the message id (hex) via [lastSentId] and how many devices were nearby. */
    @Volatile var lastSentId: String? = null; private set

    fun sendChat(text: String): Int = synchronized(lock) {
        if (relayMode) return 0
        val s = texts.sealWithId(text)
        delivery[s.id] = IntArray(3)
        lastSentId = s.id
        store.add(s.id, "me", text)
        out?.send(MeshRouter.TYPE_CHAT, s.frame)
        nearby()
    }

    /** The UI calls this when a message is shown. Starts its 30 s countdown and (if enabled) tells the sender. */
    fun markRead(id: String) = synchronized(lock) {
        val m = store.snapshot().firstOrNull { it.id == id } ?: return@synchronized
        store.markRead(id)
        if (m.from != "me" && readReceipted.add(id)) {
            if (readReceipted.size > 512) readReceipted.clear()
            if (sendReadReceipts) sendReceipt(Receipt.READ, id)
        }
    }

    fun deliveryOf(id: String): Delivery? = synchronized(lock) { delivery[id]?.let { Delivery(it[0], it[1], it[2]) } }
    fun lastBurstId(): String? = synchronized(lock) { lastBurst }

    private fun sendReceipt(kind: Int, refIdHex: String) {
        val ref = unhex(refIdHex) ?: return
        out?.send(MeshRouter.TYPE_RECEIPT, Receipt.seal(crypto, kind, ref, clock.asLong))
    }

    private fun unhex(s: String): ByteArray? {
        if (s.length != 16) return null
        return try { ByteArray(8) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() } } catch (_: NumberFormatException) { null }
    }

    // ---------- incoming ----------

    /** Called from the network thread for every packet the mesh delivers. */
    fun onMeshPacket(type: Int, payload: ByteArray, fromPeer: String) = synchronized(lock) {
        if (relayMode) return@synchronized
        when (type) {
            MeshRouter.TYPE_CHAT -> texts.open(payload)?.let {
                store.add(it.id, "someone", it.text)
                sendReceipt(Receipt.RECEIVED, it.id)
            }
            MeshRouter.TYPE_VOICE -> receiver.onWire(payload)
            MeshRouter.TYPE_RECEIPT -> onReceipt(payload)
            MeshRouter.TYPE_KEYDROP -> onKeyDrop(payload)
            MeshRouter.TYPE_JOIN -> if (channel.isOwner && channel.onJoinFrame(identity, payload) != null) refresh()
        }
    }

    private fun onReceipt(payload: ByteArray) {
        val r = Receipt.open(crypto, payload) ?: return
        val counts = delivery[r.refId] ?: return                         // not something we sent
        if (!receiptsSeen.add(Base64.getEncoder().encodeToString(payload))) return   // replayed receipt
        if (receiptsSeen.size > 2048) receiptsSeen.remove(receiptsSeen.first())
        counts[r.kind - 1]++
    }

    private fun onKeyDrop(payload: ByteArray) {
        if (channel.isOwner) {
            if (channel.onAckFrame(identity, payload)) saveChannel()
        } else {
            val ack = channel.onRekeyFrame(identity, payload) ?: return
            rebuildCrypto(); saveChannel()
            out?.send(MeshRouter.TYPE_KEYDROP, ack)
        }
    }

    /** Called every ~20 ms. */
    fun tickVoice() = synchronized(lock) { receiver.tick() }

    // ---------- voice ----------

    /** Press-to-talk. False if the floor is taken or the microphone/encoder is unavailable. */
    fun startTalking(): Boolean = synchronized(lock) {
        if (relayMode) return false
        val a = audio ?: return false
        if (!floor.requestTransmit()) return false
        sender.start()
        val bid = sender.burstId()
        receiver.ignoreBurst(bid)
        lastBurst = bid.joinToString("") { "%02x".format(it) }.also { delivery[it] = IntArray(3) }
        val ok = a.startCapture { frame -> synchronized(lock) { sender.pushFrame(frame) } }
        if (!ok) { sender.stop(); floor.releaseTransmit(); return false }
        true
    }

    fun stopTalking() {
        audio?.stopCapture()           // joins the capture thread first (outside the lock: it takes the lock to push frames)
        synchronized(lock) { stopTalkingLocked() }
    }

    private fun stopTalkingLocked() { sender.stop(); floor.releaseTransmit() }

    // ---------- wipe ----------

    /** Panic wipe: destroy keys and every trace, then start over with a fresh identity and channel. */
    fun panicWipe() {
        audio?.shutdown()
        synchronized(lock) {
            stopTalkingLocked()
            store.wipe(); texts.wipe(); receiver.wipe()
            delivery.clear(); receiptsSeen.clear(); readReceipted.clear(); lastBurst = null; lastSentId = null
            crypto.destroy(); channel.destroy()
            identity.destroy(); identityStore.wipe(); channelStorage?.wipe()
            identity = identityStore.loadOrCreate(); fingerprint = identity.fingerprint()
            channel = ChannelState.create("My channel", identity)
            saveChannel()
            rebuildCrypto()
        }
    }
}
