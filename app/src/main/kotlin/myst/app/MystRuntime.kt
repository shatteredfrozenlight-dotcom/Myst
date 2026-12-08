package myst.app

import android.content.Context
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.function.LongSupplier
import myst.core.Transport
import myst.mesh.MeshRouter
import myst.net.UdpTransport

/**
 * Owns the network side: one UDP LAN transport and the mesh router, confined to a single thread.
 * TODO: add the BLE and Wi-Fi Aware transports (ported from bitchat-android) next to [UdpTransport];
 * MeshRouter already takes a list of transports.
 */
class MystRuntime(private val context: Context, private val state: MystState) {
    companion object { const val PORT = 47770 }

    private val executor = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "myst-net").apply { isDaemon = true } }
    private var lan: UdpTransport? = null
    private var router: MeshRouter? = null
    @Volatile private var running = false

    @Synchronized
    fun start() {
        if (running) return
        running = true
        state.out = object : MystState.Outbound {
            override fun send(type: Int, payload: ByteArray) { executor.execute { router?.originate(type, payload) } }
            override fun nearby(): Int = lan?.peers()?.size ?: 0
        }
        executor.execute {
            try {
                val t = UdpTransport(InetAddress.getByName("0.0.0.0"), PORT, myst.net.LanTargets.broadcast(PORT), 1_000, 6_000, executor)
                lan = t
                router = MeshRouter(
                    listOf<Transport>(t),
                    LongSupplier { System.currentTimeMillis() },
                    MeshRouter.Scheduler { delayMs, r -> executor.schedule(r, delayMs, TimeUnit.MILLISECONDS) },
                    null,
                    MeshRouter.Listener { type, payload, from -> state.onMeshPacket(type, payload, from) },
                )
            } catch (_: Exception) {
                running = false // port busy or no network: stays off; the UI shows 0 nearby
            }
        }
        executor.scheduleWithFixedDelay({ state.tickVoice(); state.store.sweep() }, 20, 20, TimeUnit.MILLISECONDS)
        executor.scheduleWithFixedDelay({ state.maintenance() }, 10, 10, TimeUnit.SECONDS)
        // Hotspots and Wi-Fi networks come and go: re-learn the broadcast addresses regularly.
        executor.scheduleWithFixedDelay({ lan?.let { t -> myst.net.LanTargets.broadcast(PORT).forEach { t.addDiscoveryTarget(it) } } }, 5, 5, TimeUnit.SECONDS)
    }

    /** How many packets this phone has passed on for others (a count only). */
    fun relayedCount(): Int = router?.relayed ?: 0

    @Synchronized
    fun stop() {
        running = false
        state.out = null
        executor.execute { lan?.close(); router?.wipe(); lan = null; router = null }
    }
}
