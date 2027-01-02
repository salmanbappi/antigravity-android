package com.agy.shell

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader

/** Runs a shell command through the bundled rish bridge. */
class RishExecutor(context: Context) {
    private val appContext: Context = context.applicationContext
    private val locator = RishLocator(context)

    fun exec(cmd: String?): String {
        if (cmd == null || cmd.trim().isEmpty()) return "error: empty command"
        val rish = locator.rishBinary()
        if (!rish.isFile) return "error: bundled rish not found at ${rish.absolutePath}"
        if (!rish.canExecute()) {
            return "error: rish not executable: ${rish.absolutePath} (Shizuku may be unavailable)"
        }
        val pb = ProcessBuilder(rish.absolutePath, "-c", "env -u LD_LIBRARY_PATH $cmd").apply {
            redirectErrorStream(true)
            environment().apply {
                remove("LD_LIBRARY_PATH")
                put("RISH_APPLICATION_ID", appContext.packageName)
            }
            directory(appContext.filesDir)
        }
        var process: Process? = null
        return try {
            process = pb.start()
            val out = StringBuilder()
            BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    out.append(line).append('\n')
                }
            }
            val code = process.waitFor()
            val text = out.toString().trim()
            if (code != 0 && text.isEmpty()) "error: rish exited $code" else text
        } catch (e: Exception) {
            "error: ${e.message}"
        } finally {
            process?.destroy()
        }
    }
}
