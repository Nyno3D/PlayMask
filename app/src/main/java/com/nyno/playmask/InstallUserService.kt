package com.nyno.playmask

import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import kotlin.system.exitProcess

class InstallUserService @Keep constructor() : IInstallService.Stub() {

    override fun createSession(
        installerPackage: String,
        allowDowngrade: Boolean,
        bypassLowTargetSdk: Boolean,
        grantAllPermissions: Boolean
    ): Int {
        val cmd = mutableListOf("pm", "install-create", "-r", "-i", installerPackage)
        if (allowDowngrade) {
            cmd.add("-d")
        }
        if (bypassLowTargetSdk) {
            cmd.add("--bypass-low-target-sdk-block")
        }
        if (grantAllPermissions) {
            cmd.add("-g")
        }

        val process = ProcessBuilder(cmd)
            .redirectErrorStream(true)
            .start()

        val output = process.inputStream.bufferedReader().readText()
        process.waitFor()

        val match = Regex("""\[(\d+)]""").find(output)
        return match?.groupValues?.get(1)?.toIntOrNull() ?: -1
    }

    override fun writeApk(
        sessionId: Int,
        splitName: String,
        sizeBytes: Long,
        pfd: ParcelFileDescriptor
    ): String {
        val process = ProcessBuilder(
            "pm", "install-write", "-S", sizeBytes.toString(),
            sessionId.toString(), splitName, "-"
        ).redirectErrorStream(true).start()

        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            process.outputStream.use { output ->
                input.copyTo(output)
                output.flush()
            }
        }

        val result = process.inputStream.bufferedReader().readText().trim()
        process.waitFor()
        return result
    }

    override fun commitSession(sessionId: Int): String {
        val process = ProcessBuilder(
            "pm", "install-commit", sessionId.toString()
        ).redirectErrorStream(true).start()

        val result = process.inputStream.bufferedReader().readText().trim()
        process.waitFor()
        return result
    }

    override fun abandonSession(sessionId: Int) {
        ProcessBuilder("pm", "install-abandon", sessionId.toString())
            .start()
            .waitFor()
    }

    override fun installObb(
        packageName: String,
        fileName: String,
        sizeBytes: Long,
        pfd: ParcelFileDescriptor
    ): String {
        val safePkg = packageName.replace(Regex("[^a-zA-Z0-9._-]"), "")
        val safeFile = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "")
        if (safePkg.isEmpty() || safeFile.isEmpty()) {
            return "Error: invalid package or OBB filename"
        }

        val targetDir = "/storage/emulated/0/Android/obb/$safePkg"
        val targetPath = "$targetDir/$safeFile"

        val process = ProcessBuilder(
            "sh", "-c", "mkdir -p \"$targetDir\" && cat > \"$targetPath\""
        ).redirectErrorStream(true).start()

        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            process.outputStream.use { output ->
                input.copyTo(output)
                output.flush()
            }
        }

        val result = process.inputStream.bufferedReader().readText().trim()
        val exitCode = process.waitFor()
        return if (exitCode == 0) {
            "Success"
        } else {
            "Error ($exitCode): $result"
        }
    }

    override fun destroy() {
        exitProcess(0)
    }
}