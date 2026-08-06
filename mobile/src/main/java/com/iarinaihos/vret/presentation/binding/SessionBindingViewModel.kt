package com.iarinaihos.vret.presentation.binding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.iarinaihos.vret.data.firebase.PatientRepository
import com.iarinaihos.vret.data.firebase.SessionSyncCoordinator
import com.iarinaihos.vret.domain.model.Patient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Picking which patient this phone is recording for.
 *
 * In the finished system the desktop sets `activeSessionId` and the phone simply follows, never
 * being touched. This exists so the pipeline can be driven end to end before the desktop is
 * built - it writes the same field the desktop will.
 */
class SessionBindingViewModel(
    private val sync: SessionSyncCoordinator,
    private val patients: PatientRepository
) : ViewModel() {

    val boundSessionId: StateFlow<String?> = sync.boundSessionId

    private val _patientList = MutableStateFlow<List<Patient>>(emptyList())
    val patientList: StateFlow<List<Patient>> = _patientList.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    fun load(therapistId: String) {
        viewModelScope.launch {
            _isBusy.value = true
            patients.listPatients(therapistId)
                .onSuccess { list ->
                    _patientList.value = list
                    _error.value = if (list.isEmpty()) {
                        "No patients found for this therapist."
                    } else {
                        null
                    }
                }
                .onFailure { _error.value = it.message ?: "Could not load patients." }
            _isBusy.value = false
        }
    }

    fun openSession(patient: Patient) {
        viewModelScope.launch {
            _isBusy.value = true
            sync.openSessionFor(patient.id)
                .onFailure { _error.value = it.message ?: "Could not create session." }
            _isBusy.value = false
        }
    }

    fun closeSession() {
        viewModelScope.launch { sync.closeSession() }
    }
}
