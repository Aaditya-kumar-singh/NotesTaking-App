package com.notestaking.app.core.update

/** PackageInstaller status mapping and session reconciliation. Success requires actual installed version. */
object InstallOutcome {
    const val INSTALL_TIMEOUT_MS: Long = 30L * 60L * 1000L

    fun fromStatus(status: Int): String = when (status) {
        -1 -> "confirmation-required"
        0 -> "awaiting-version-check"
        2 -> "installation-blocked"
        3 -> "installation-cancelled"
        4 -> "invalid-apk"
        5 -> "package-conflict"
        6 -> "insufficient-storage"
        7 -> "incompatible-device"
        8 -> "installation-timeout"
        else -> "installation-failed"
    }

    fun reconcile(
        installedVersionCode: Long,
        targetVersionCode: Long,
        storedStatus: String,
        sessionExists: Boolean,
        confirmationExists: Boolean,
        startedAtMs: Long = 0L,
        nowMs: Long = 0L,
    ): String {
        if (targetVersionCode <= 0L) return "idle"
        if (installedVersionCode == targetVersionCode) return "installed"
        if (installedVersionCode > targetVersionCode) return "superseded"

        // Never auto-abandon a possibly committed OS session. Expose a recoverable
        // state after an interrupted staging operation or a long wait.
        if (storedStatus == "staging") return "installation-incomplete"

        val waiting = storedStatus == "installing" ||
            storedStatus == "awaiting-version-check" ||
            storedStatus == "confirmation-required"
        if (waiting && sessionExists && startedAtMs > 0L && nowMs >= startedAtMs &&
            nowMs - startedAtMs >= INSTALL_TIMEOUT_MS
        ) {
            return "installation-timeout"
        }
        if (storedStatus == "confirmation-required" && !confirmationExists) {
            return if (sessionExists) "confirmation-lost" else "installation-incomplete"
        }
        if (waiting) {
            return if (sessionExists) storedStatus else "installation-incomplete"
        }
        return storedStatus
    }
}
