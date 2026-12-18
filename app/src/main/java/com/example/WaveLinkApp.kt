package com.example

import android.app.Application
import com.example.audio.AudioEngine
import com.example.data.WaveLinkRepository
import com.example.data.local.WaveLinkDatabase
import com.example.data.prefs.UserPreferences
import com.example.network.P2pNetworkManager

class WaveLinkApp : Application() {

    val database: WaveLinkDatabase by lazy { WaveLinkDatabase.getInstance(this) }
    val userPreferences: UserPreferences by lazy { UserPreferences(this) }
    val networkManager: P2pNetworkManager by lazy { P2pNetworkManager(this) }
    val audioEngine: AudioEngine by lazy { AudioEngine(this) }

    val repository: WaveLinkRepository by lazy {
        WaveLinkRepository(
            context = this,
            dao = database.waveLinkDao(),
            prefs = userPreferences,
            networkManager = networkManager,
            audioEngine = audioEngine
        )
    }

    override fun onTerminate() {
        super.onTerminate()
        audioEngine.release()
        networkManager.stop()
    }
}
