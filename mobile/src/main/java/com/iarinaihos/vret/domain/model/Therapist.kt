package com.iarinaihos.vret.domain.model

/**
 * The signed-in clinician. The document id is the Firebase Auth uid, so security rules can
 * compare it against `request.auth.uid` with no lookup.
 *
 * Therapists are the only authenticated principals in the system. Patients are records, never
 * user accounts, and never sign in.
 */
data class Therapist(
    val id: String,
    val email: String,
    val displayName: String,
    val organisation: String = "",
    val createdAtMs: Long = 0L,
    val lastSeenAtMs: Long = 0L
)

/** Authentication state, as observed by the UI. */
sealed class AuthState {
    data object Unknown : AuthState()
    data object SignedOut : AuthState()
    data class SignedIn(val therapist: Therapist) : AuthState()
    data class Failed(val message: String) : AuthState()
}
