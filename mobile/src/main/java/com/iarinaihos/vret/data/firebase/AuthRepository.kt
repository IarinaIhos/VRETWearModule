package com.iarinaihos.vret.data.firebase

import android.util.Log
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.SetOptions
import com.iarinaihos.vret.domain.model.AuthState
import com.iarinaihos.vret.domain.model.Therapist
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.Date

/**
 * Therapist authentication and profile bootstrap.
 *
 * The Firebase Auth session persists across process death and reboots, refreshing tokens
 * silently, so the phone is signed in once at deployment and never touched again - which is
 * what allows it to run headless as a relay.
 */
class AuthRepository(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {

    private val _authState = MutableStateFlow<AuthState>(AuthState.Unknown)
    val authState: StateFlow<AuthState> = _authState.asStateFlow()

    val currentTherapistId: String? get() = FirebaseModule.auth.currentUser?.uid

    init {
        // Fires immediately with the restored session, so a relaunch does not require sign-in.
        FirebaseModule.auth.addAuthStateListener { auth ->
            val user = auth.currentUser
            if (user == null) {
                _authState.value = AuthState.SignedOut
            } else {
                scope.launch { loadOrCreateProfile(user) }
            }
        }
    }

    suspend fun signIn(email: String, password: String): Result<Therapist> = runCatching {
        val result = FirebaseModule.auth
            .signInWithEmailAndPassword(email.trim(), password)
            .await()
        val user = requireNotNull(result.user) { "Sign-in returned no user" }
        loadOrCreateProfile(user)
    }.onFailure {
        Log.e(TAG, "Sign-in failed: ${it.message}")
        _authState.value = AuthState.Failed(it.friendlyMessage())
    }

    fun signOut() {
        FirebaseModule.auth.signOut()
        _authState.value = AuthState.SignedOut
    }

    /**
     * Creates `therapists/{uid}` on first sign-in and refreshes `lastSeenAt` thereafter.
     * Merged rather than overwritten so a profile edited elsewhere is not clobbered.
     *
     * Times are stored as Firestore [Timestamp], matching every other document in the schema.
     * The domain model keeps epoch millis so it stays free of any storage type - this mapper is
     * the only place the two representations meet.
     */
    private suspend fun loadOrCreateProfile(user: FirebaseUser): Therapist {
        val document = FirebaseModule.firestore.collection(COLLECTION).document(user.uid)
        val now = System.currentTimeMillis()

        val existing = runCatching { document.get().await() }.getOrNull()
        val createdAt = existing?.getTimestamp("createdAt")?.toDate()?.time ?: now

        val therapist = Therapist(
            id = user.uid,
            email = user.email.orEmpty(),
            displayName = existing?.getString("displayName")
                ?: user.displayName
                ?: user.email?.substringBefore('@').orEmpty(),
            organisation = existing?.getString("organisation").orEmpty(),
            createdAtMs = createdAt,
            lastSeenAtMs = now
        )

        runCatching {
            document.set(
                mapOf(
                    "email" to therapist.email,
                    "displayName" to therapist.displayName,
                    "organisation" to therapist.organisation,
                    "createdAt" to Timestamp(Date(therapist.createdAtMs)),
                    "lastSeenAt" to Timestamp(Date(therapist.lastSeenAtMs))
                ),
                SetOptions.merge()
            ).await()
        }.onFailure {
            // The session is still valid offline; the write will replay when connectivity
            // returns, so this must not block sign-in.
            Log.w(TAG, "Could not write therapist profile: ${it.message}")
        }

        _authState.value = AuthState.SignedIn(therapist)
        Log.i(TAG, "Signed in as ${therapist.email}")
        return therapist
    }

    private fun Throwable.friendlyMessage(): String = when {
        message?.contains("password is invalid", true) == true ||
            message?.contains("no user record", true) == true ||
            message?.contains("INVALID_LOGIN_CREDENTIALS", true) == true ->
            "Incorrect email or password."
        message?.contains("network", true) == true ->
            "No network connection."
        message?.contains("blocked", true) == true ->
            "Too many attempts. Try again shortly."
        else -> message ?: "Sign-in failed."
    }

    private companion object {
        const val TAG = "VRET"
        const val COLLECTION = "therapists"
    }
}
