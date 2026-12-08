package myst.app

import android.app.Application

/** Process-wide holders so state survives activity recreation. */
class MystApplication : Application() {
    val audio by lazy { AudioEngine() }
    val state by lazy { MystState(IdentityStore(this), ChannelFileStorage(this)).also { it.audio = audio } }
    val runtime by lazy { MystRuntime(this, state) }
}
