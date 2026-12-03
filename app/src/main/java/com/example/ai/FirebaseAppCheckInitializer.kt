package com.example.ai

import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory

private const val TAG = "AppCheckInit"

private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"

private val firebaseInitLock = Any()

fun ensureFirebaseAppInitialized(context: Context): FirebaseApp {
    val appContext = context.applicationContext ?: context
    synchronized(firebaseInitLock) {
        FirebaseApp.getApps(appContext).firstOrNull()?.let { return it }

        FirebaseApp.initializeApp(appContext)?.let { return it }

        val options = buildFirebaseOptionsFromResources(appContext)
        if (options != null) {
            return FirebaseApp.initializeApp(appContext, options)
        }

        throw IllegalStateException(
            "Default FirebaseApp is not initialized. Verify google-services.json and generated Firebase resources."
        )
    }
}

private fun buildFirebaseOptionsFromResources(context: Context): FirebaseOptions? {
    val appId = resolveStringResource(context, "google_app_id") ?: return null
    val apiKey = resolveStringResource(context, "google_api_key") ?: return null
    val builder = FirebaseOptions.Builder()
        .setApplicationId(appId)
        .setApiKey(apiKey)

    resolveStringResource(context, "project_id")?.let { builder.setProjectId(it) }
    resolveStringResource(context, "gcm_defaultSenderId")?.let { builder.setGcmSenderId(it) }
    resolveStringResource(context, "google_storage_bucket")?.let { builder.setStorageBucket(it) }

    return builder.build()
}

private fun resolveStringResource(context: Context, name: String): String? {
    val candidatePackages = listOfNotNull(
        context.packageName,
        BuildConfig.APPLICATION_ID,
        "com.example"
    ).distinct()

    for (pkg in candidatePackages) {
        val resId = context.resources.getIdentifier(name, "string", pkg)
        if (resId != 0) {
            val value = runCatching { context.getString(resId) }.getOrNull()
            if (!value.isNullOrBlank()) {
                return value
            }
        }
    }
    return null
}

fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        val app = ensureFirebaseAppInitialized(context)

        if (BuildConfig.DEBUG) {
            val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)

            if (!debugToken.isNullOrEmpty()) {
                val persistenceKey = app.persistenceKey
                val prefs = context.getSharedPreferences(
                    "$DEBUG_STORE_PREFIX$persistenceKey",
                    Context.MODE_PRIVATE
                )
                // Synchronous commit() ensures the debug token is persisted before
                // DebugAppCheckProviderFactory reads SharedPreferences.
                prefs.edit()
                    .putString(DEBUG_SECRET_KEY, debugToken)
                    .commit()
                Log.d(TAG, "App Check debug secret configured successfully.")
            } else {
                Log.w(TAG, "No debug token found in Intent extra.")
            }

            FirebaseAppCheck.getInstance(app).installAppCheckProviderFactory(
                DebugAppCheckProviderFactory.getInstance()
            )
            Log.d(TAG, "DebugAppCheckProviderFactory installed.")
        } else {
            val siteKey = resolveStringResource(context, RECAPTCHA_SITE_KEY_RES)
            if (!siteKey.isNullOrBlank()) {
                FirebaseAppCheck.getInstance(app).installAppCheckProviderFactory(
                    RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                )
                Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
            } else {
                Log.e(TAG, "recaptcha_site_key string resource not found or blank.")
            }
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to initialize Firebase App Check", e)
    }
}
