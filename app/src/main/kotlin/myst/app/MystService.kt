package myst.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** Keeps the radio running while the app is in the background. The notification shows no message content. */
class MystService : Service() {
    private companion object {
        const val CHANNEL = "myst_running"
        const val ID = 1
    }

    // Without these, many phones silently stop receiving the LAN beacons (broadcast) that other devices use to find this one.
    private var multicast: WifiManager.MulticastLock? = null
    private var wifi: WifiManager.WifiLock? = null

    private fun holdWifi() {
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicast = wm.createMulticastLock("myst-lan").apply { setReferenceCounted(false); acquire() }
            wifi = wm.createWifiLock(if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF, "myst-lan")
                .apply { setReferenceCounted(false); acquire() }
        } catch (_: Exception) { /* the app still works on networks that deliver broadcasts anyway */ }
    }

    private fun releaseWifi() {
        try { multicast?.takeIf { it.isHeld }?.release() } catch (_: Exception) { }
        try { wifi?.takeIf { it.isHeld }?.release() } catch (_: Exception) { }
        multicast = null; wifi = null
    }

    override fun onCreate() {
        super.onCreate()
        holdWifi()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Myst is running", NotificationManager.IMPORTANCE_LOW).apply {
            lockscreenVisibility = Notification.VISIBILITY_SECRET
            setShowBadge(false)
        })
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("Myst")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(ID, n)
        (application as MystApplication).runtime.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        (application as MystApplication).runtime.stop()
        releaseWifi()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
