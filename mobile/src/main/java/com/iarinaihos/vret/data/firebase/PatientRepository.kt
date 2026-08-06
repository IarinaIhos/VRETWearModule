package com.iarinaihos.vret.data.firebase

import android.util.Log
import com.google.firebase.firestore.Query
import com.iarinaihos.vret.domain.model.Patient
import kotlinx.coroutines.tasks.await

/**
 * Read access to the therapist's own patients.
 *
 * The phone never creates or edits patients - that is the desktop's job. It only needs to
 * resolve which patient a session belongs to, which is why this is a query and nothing more.
 */
class PatientRepository {

    /**
     * Ordered most-recently-updated first, which is served by the
     * `therapistId ASC, updatedAt DESC` composite index. Without that index this query fails
     * at runtime with a link to create it rather than returning partial results.
     */
    suspend fun listPatients(therapistId: String): Result<List<Patient>> = runCatching {
        FirebaseModule.firestore.collection(COLLECTION)
            .whereEqualTo("therapistId", therapistId)
            .orderBy("updatedAt", Query.Direction.DESCENDING)
            .get()
            .await()
            .documents
            .map { document ->
                @Suppress("UNCHECKED_CAST")
                val clinical = document.get("clinical") as? Map<String, Any?>
                Patient(
                    id = document.id,
                    patientCode = document.getString("patientCode").orEmpty(),
                    status = document.getString("status").orEmpty(),
                    phobiaType = clinical?.get("phobiaType") as? String ?: ""
                )
            }
    }.onFailure { Log.e(TAG, "Patient query failed: ${it.message}") }

    private companion object {
        const val TAG = "VRET"
        const val COLLECTION = "patients"
    }
}
