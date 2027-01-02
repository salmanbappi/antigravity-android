package com.agy.shell

import android.content.Context
import android.os.Process
import android.util.Log
import com.agy.util.ShellQuote

/**
 * Root-assisted crash & anti-kill resilience for Antigravity.
 * Non-fatal no-op when root is not granted.
 */
object RootResilience {
    private const val TAG = "RootResilience"
    private const val TARGET_OOM_SCORE_ADJ = -100

    class ProtectionResult(
        @JvmField val rootGranted: Boolean,
        @JvmField val dozeWhitelisted: Boolean,
        @JvmField val protectedPids: Int,
        summary: String?,
    ) {
        @JvmField val summary: String = summary ?: ""
    }

    @JvmStatic
    fun applyProtectionAsync(context: Context?, rootBridge: RootBridge?, delayMs: Long) {
        context ?: return
        val appCtx = context.applicationContext
        val bridge = rootBridge ?: RootBridge.getShared(appCtx)
        Thread({
            try {
                if (delayMs > 0) Thread.sleep(delayMs)
                val res = applyProtection(appCtx, bridge)
                if (res.rootGranted) Log.i(TAG, "anti-kill resilience: ${res.summary}")
            } catch (tr: Throwable) {
                Log.w(TAG, "anti-kill resilience skipped: ${tr.message}")
            }
        }, "RootResilience").apply {
            isDaemon = true
            start()
        }
    }

    @JvmStatic
    fun applyProtection(context: Context, rootBridge: RootBridge?): ProtectionResult {
        val appCtx = context.applicationContext
        val bridge = rootBridge ?: RootBridge.getShared(appCtx)
        val info = bridge.getCachedOrProbe()
        if (!info.granted) {
            return ProtectionResult(false, false, 0, "root not granted")
        }
        val pkg = appCtx.packageName
        val myPid = Process.myPid()
        val myUid = Process.myUid()
        val cmd = "PKG=${ShellQuote.quote(pkg)}; " +
            "MY_PID=$myPid; " +
            "MY_UID=$myUid; " +
            "DOZE=0; " +
            "if /system/bin/cmd deviceidle whitelist +\"\$PKG\" >/dev/null 2>&1; then DOZE=1; " +
            "elif /system/bin/dumpsys deviceidle whitelist +\"\$PKG\" >/dev/null 2>&1; then DOZE=1; fi; " +
            "COUNT=0; " +
            "if [ -w \"/proc/\$MY_PID/oom_score_adj\" ]; then " +
            "  echo $TARGET_OOM_SCORE_ADJ > \"/proc/\$MY_PID/oom_score_adj\" 2>/dev/null && COUNT=\$((COUNT+1)); " +
            "fi; " +
            "for d in /proc/[0-9]*; do " +
            "  p=\"\${d#/proc/}\"; " +
            "  [ \"\$p\" = \"\$MY_PID\" ] && continue; " +
            "  grep -q \"^Uid:[[:space:]]*\$MY_UID[[:space:]]\" \"\$d/status\" 2>/dev/null || continue; " +
            "  cl=\"\$(tr '\\0' ' ' < \"\$d/cmdline\" 2>/dev/null || true)\"; " +
            "  case \"\$cl\" in *language_server*|*libloader*|*agy-daemon*) " +
            "    echo $TARGET_OOM_SCORE_ADJ > \"\$d/oom_score_adj\" 2>/dev/null && COUNT=\$((COUNT+1)); " +
            "  ;; esac; " +
            "done; " +
            "echo \"DOZE=\$DOZE COUNT=\$COUNT\""
        val r = bridge.exec(cmd, false, 8000L, appCtx.filesDir)
        val dozeOk = r.stdout.contains("DOZE=1")
        val count = parseCount(r.stdout)
        val summary = "doze=${if (dozeOk) "whitelisted" else "unchanged"}, " +
            "oom_protected_pids=$count (adj=$TARGET_OOM_SCORE_ADJ)"
        return ProtectionResult(true, dozeOk, count, summary)
    }

    private fun parseCount(out: String?): Int {
        out ?: return 0
        val idx = out.indexOf("COUNT=")
        if (idx < 0) return 0
        var tail = out.substring(idx + 6).trim()
        val sp = tail.indexOf(' ')
        if (sp >= 0) tail = tail.substring(0, sp)
        val nl = tail.indexOf('\n')
        if (nl >= 0) tail = tail.substring(0, nl)
        return try {
            tail.trim().toInt()
        } catch (_: Exception) {
            0
        }
    }
}
