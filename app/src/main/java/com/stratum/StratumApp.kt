package com.stratum

import android.app.Application
import android.os.Build
import android.provider.Settings
import com.stratum.ml.ModelManager

/**
 * Stratum Application class.
 * Initializes the database and provides app-wide singletons.
 */
class StratumApp : Application() {

    /** Unique device ID for peer sync identification */
    val deviceId: String by lazy {
        Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID)
            ?: Build.SERIAL
            ?: "unknown-${System.currentTimeMillis()}"
    }

    /** Worker ID — in a real app this would come from login; for hackathon, use device ID */
    val workerId: String by lazy { "worker-${deviceId.take(8)}" }

    companion object {
        lateinit var instance: StratumApp
            private set
    }

    override fun onCreate() {
        super.onCreate()
        instance = this

        // Initialize the ML pipeline (loads TFLite backbone or enters demo mode)
        ModelManager.getInstance().initialize(this)
    }
}
