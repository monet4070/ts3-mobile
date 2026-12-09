package io.github.ts3mobile.app.updates

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat
import io.github.ts3mobile.app.Ts3MobileApplication
import kotlinx.coroutines.launch

class UpdateInstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != AndroidUpdateApkInstaller.ACTION_INSTALL_RESULT) return
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        if (sessionId < 0 || !intent.hasExtra(PackageInstaller.EXTRA_STATUS)) return
        val installer = (context.applicationContext as Ts3MobileApplication).updateInstaller
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val result = goAsync()
        installer.scope.launch {
            try {
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                    installer.controller.onUserActionRequired(
                        sessionId,
                        confirm?.let {
                            UpdateInstallConfirmation {
                                    activity ->
                                activity.startActivity(it)
                            }
                        },
                    )
                } else {
                    installer.controller.onInstallResult(sessionId, status)
                }
            } finally {
                result.finish()
            }
        }
    }
}

class UpdatePackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val installer = (context.applicationContext as Ts3MobileApplication).updateInstaller
        val result = goAsync()
        installer.scope.launch {
            try {
                installer.cleanCache()
            } finally {
                result.finish()
            }
        }
    }
}
