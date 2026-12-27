package com.notestaking.app.platform.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Explicit non-exported PackageInstaller callback receiver. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ApkInstallSession.receive(context.applicationContext, intent)
    }
}
