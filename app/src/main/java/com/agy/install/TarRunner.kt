package com.agy.install

import android.util.Log
import com.agy.util.ProcessUtils
import java.io.File
import java.util.concurrent.TimeUnit

/** Extracts the bootstrap with toybox tar, then the plain system tar. */
object TarRunner {
    private const val TAG = "TarRunner"

    @JvmStatic
    fun runToyboxTar(archive: File, prefix: File, gzip: Boolean): Boolean =
        runTar(EnvPaths.TOYBOX, true, archive, prefix, gzip) ||
            runTar(EnvPaths.TAR, false, archive, prefix, gzip)

    private fun runTar(exe: String, viaToybox: Boolean, archive: File, prefix: File, gzip: Boolean): Boolean {
        if (!File(exe).isFile) return false
        val cmd = ArrayList<String>().apply {
            add(exe)
            if (viaToybox) add("tar")
            add(if (gzip) "-xzf" else "-xf")
            add(archive.absolutePath)
            add("-C")
            add(prefix.absolutePath)
        }
        return try {
            val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
            if (!ProcessUtils.drainAndWait(p, 120, TimeUnit.SECONDS)) {
                p.destroyForcibly()
                Log.w(TAG, "tar timed out: $cmd")
                return false
            }
            val rc = p.exitValue()
            if (rc != 0) Log.w(TAG, "tar exit $rc: $cmd")
            rc == 0
        } catch (e: Exception) {
            Log.w(TAG, "tar exec failed $cmd: $e")
            false
        }
    }
}
