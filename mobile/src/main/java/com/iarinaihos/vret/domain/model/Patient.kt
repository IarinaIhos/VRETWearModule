package com.iarinaihos.vret.domain.model

/**
 * A patient as the phone needs to know them: enough to pick one and open a session against it.
 *
 * Deliberately carries no identifying detail. Names, contact details and date of birth live in
 * the `identity` subcollection and are never loaded here, so the device that runs unattended in
 * a treatment room holds no directly identifying data at all.
 */
data class Patient(
    val id: String,
    val patientCode: String,
    val status: String,
    val phobiaType: String = ""
) {
    val isActive: Boolean get() = status == "active"
}
