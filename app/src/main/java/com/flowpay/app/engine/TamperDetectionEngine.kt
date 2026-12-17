package com.flowpay.app.engine

import android.os.Build
import android.os.Debug
import java.io.File

data class TamperCheckResult(
    val isIntegrityClean: Boolean,
    val flags: List<String>,
    val summary: String
)

/**
 * Detects suspicious device integrity conditions (root binaries, test-keys, debugger, emulator).
 */
class TamperDetectionEngine {

    fun inspectDevice(): TamperCheckResult {
        val flags = mutableListOf<String>()

        if (Debug.isDebuggerConnected() || Debug.waitingForDebugger()) {
            flags.add("DEBUGGER_ATTACHED")
        }
        val buildTags = Build.TAGS ?: ""
        if (buildTags.contains("test-keys", ignoreCase = true)) {
            flags.add("TEST_KEYS_BUILD")
        }
        val suPaths = listOf(
            "/system/bin/su", "/system/xbin/su", "/sbin/su",
            "/system/app/Superuser.apk", "/system/bin/.ext/.su"
        )
        if (suPaths.any { File(it).exists() }) {
            flags.add("ROOT_BINARY_FOUND")
        }
        val isEmulator = (Build.FINGERPRINT.startsWith("generic") ||
            Build.FINGERPRINT.contains("emulator", ignoreCase = true) ||
            Build.MODEL.contains("Emulator", ignoreCase = true) ||
            Build.MODEL.contains("Android SDK built for", ignoreCase = true))
        if (isEmulator) {
            flags.add("EMULATOR_ENVIRONMENT")
        }

        val clean = flags.isEmpty()
        val summary = if (clean) {
            "Device integrity verified"
        } else {
            "Integrity warning: ${flags.joinToString(", ")}"
        }
        return TamperCheckResult(isIntegrityClean = clean, flags = flags, summary = summary)
    }
}
