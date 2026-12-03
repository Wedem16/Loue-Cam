package com.example

import android.app.Application
import android.util.Log
import com.example.ai.ensureFirebaseAppInitialized

class Optic600Application : Application() {

    override fun onCreate() {
        super.onCreate()
        // Initialize FirebaseApp once at process start so any component accessing Firebase
        // sees the [DEFAULT] instance. App Check stays in MainActivity.onCreate(intent)
        // so launch debug token extras are preserved.
        runCatching {
            ensureFirebaseAppInitialized(this)
        }.onFailure { err ->
            Log.e("Optic600Application", "Deferred FirebaseApp initialization check failed", err)
        }
    }
}
