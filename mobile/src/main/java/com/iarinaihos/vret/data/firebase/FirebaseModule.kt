package com.iarinaihos.vret.data.firebase

import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import com.google.firebase.firestore.PersistentCacheSettings

/**
 * Single point of Firebase initialisation.
 *
 * Offline persistence is enabled on both SDKs because a therapy session cannot be repeated: if
 * the network drops mid-session, writes queue locally and sync on reconnect rather than being
 * lost. This is why no custom write-ahead buffer is needed anywhere in the pipeline.
 *
 * Persistence settings must be applied before any other use of the SDKs, so [initialise] runs
 * from Application.onCreate.
 */
object FirebaseModule {

    private const val TAG = "VRET"

    @Volatile
    private var initialised = false

    fun initialise(context: Context) {
        if (initialised) return
        synchronized(this) {
            if (initialised) return

            FirebaseApp.initializeApp(context.applicationContext)

            FirebaseFirestore.getInstance().firestoreSettings =
                FirebaseFirestoreSettings.Builder()
                    .setLocalCacheSettings(PersistentCacheSettings.newBuilder().build())
                    .build()

            // Queues writes on disk while offline and replays them on reconnect. Must be set
            // once only - calling it twice throws.
            runCatching { FirebaseDatabase.getInstance().setPersistenceEnabled(true) }
                .onFailure { Log.w(TAG, "RTDB persistence already configured: ${it.message}") }

            initialised = true
            Log.i(TAG, "Firebase initialised with offline persistence")
        }
    }

    val auth: FirebaseAuth get() = FirebaseAuth.getInstance()

    val firestore: FirebaseFirestore get() = FirebaseFirestore.getInstance()

    /**
     * Throws if the project has no Realtime Database, which shows up as a missing
     * `firebase_url` in google-services.json.
     */
    val database: FirebaseDatabase get() = FirebaseDatabase.getInstance()

    /** Whether an RTDB instance is actually configured for this project. */
    fun hasRealtimeDatabase(): Boolean =
        runCatching { FirebaseDatabase.getInstance() }.isSuccess

    /** Unused for now; kept so callers do not reach for a cache-less configuration by accident. */
    internal fun memoryOnlySettings(): FirebaseFirestoreSettings =
        FirebaseFirestoreSettings.Builder()
            .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
            .build()
}
