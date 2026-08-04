package com.iarinaihos.vret

import android.app.Application
import com.iarinaihos.vret.data.firebase.FirebaseModule

/**
 * Firebase persistence settings must be applied before the SDKs are used for anything else,
 * which means before any Activity or Service touches them.
 */
class VretApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        FirebaseModule.initialise(this)
    }
}
