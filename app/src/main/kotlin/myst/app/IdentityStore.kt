package myst.app

import android.content.Context
import myst.crypto.MystIdentity

interface IdentityStorage {
    fun loadOrCreate(): MystIdentity
    fun wipe()
}

/** Saved channel (key, owner, members, pending key drops), encrypted. Absent in tests. */
interface ChannelStorage {
    fun load(): ByteArray?
    fun save(data: ByteArray)
    fun wipe()
}

/**
 * Myst writes exactly two things to disk, both encrypted by a Keystore key: the long-term identity private key
 * and the saved channel (see [ChannelStorage]). Messages and audio are never written. If storage fails the app
 * still works in memory (the identity then changes on every launch). Wipe deletes the Keystore key first, then files.
 */
class IdentityStore(context: Context) : IdentityStorage {
    private val f = KeystoreFile(context, "identity.bin")

    override fun loadOrCreate(): MystIdentity {
        f.read()?.let { priv ->
            try { return MystIdentity.fromPrivate(priv) } catch (_: Exception) { } finally { priv.fill(0) }
        }
        val id = MystIdentity.generate()
        val priv = id.exportPrivate()
        try { f.write(priv) } catch (_: Exception) { /* in-memory identity */ } finally { priv.fill(0) }
        return id
    }

    override fun wipe() { f.destroyKey(); f.delete() }
}

class ChannelFileStorage(context: Context) : ChannelStorage {
    private val f = KeystoreFile(context, "channel.bin")
    override fun load(): ByteArray? = f.read()
    override fun save(data: ByteArray) = f.write(data)
    override fun wipe() { f.delete() }
}
