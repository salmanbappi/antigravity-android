package com.agy.core

import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import com.agy.runtime.RuntimeManager
import com.agy.util.ProcessUtils
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/** Installs (phase 1 + phase 2) then launches the patched core process. */
object CoreLauncher {
    private const val TAG = "CoreLauncher"

    @JvmStatic
    fun killOrphanCoreProcesses() {
        val myPid = Process.myPid()
        val entries = File("/proc").listFiles() ?: return
        var killedAny = false
        for (entry in entries) {
            val name = entry.name
            if (!name.matches(Regex("\\d+"))) continue
            try {
                val pid = name.toInt()
                if (pid == myPid) continue
                val cmdlineFile = File(entry, "cmdline")
                if (!cmdlineFile.canRead()) continue
                val buf = ByteArray(512)
                val n = FileInputStream(cmdlineFile).use { it.read(buf) }
                if (n > 0) {
                    val cmdline = String(buf, 0, n)
                    if (cmdline.contains("language_server") || cmdline.contains("liblanguage_server")) {
                        Log.w(TAG, "Terminating orphan core process (PID $pid)")
                        Process.sendSignal(pid, Process.SIGNAL_KILL)
                        killedAny = true
                    }
                }
            } catch (_: Exception) {
            }
        }
        if (killedAny) ProcessUtils.sleep(200)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun launch(runtime: RuntimeManager, filesDir: File): java.lang.Process {
        CoreReadyProbe.resetSessionCert()
        killOrphanCoreProcesses()
        runtime.installCore()
        Handler(Looper.getMainLooper()).postDelayed({ runtime.installEnvInBackground() }, 3500)
        val pb = ProcessBuilder(*runtime.coreCommand())
        pb.directory(filesDir)
        File(filesDir, "logs").mkdirs()
        runtime.applyEnvironment(pb)
        return pb.start()
    }
}
