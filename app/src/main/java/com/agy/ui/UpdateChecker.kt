package com.agy.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.agy.runtime.RuntimeConfig
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight GitHub Release update checker targeting salmanbappi/antigravity-android.
 *
 * Passively checks at most once every 24 hours after UI ready (respecting skipped
 * versions).
 */
object UpdateChecker {

    private const val TAG = "UpdateChecker"
    private const val RELEASES_API_URL =
        "https://api.github.com/repos/salmanbappi/antigravity-android/releases/latest"
    private const val RELEASES_PAGE_URL =
        "https://github.com/salmanbappi/antigravity-android/releases"
    private const val PREFS_NAME = "agy_update_checker"
    private const val KEY_LAST_CHECK_MS = "last_check_ms"
    private const val KEY_SKIPPED_TAG = "skipped_tag"
    private const val AUTO_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L // 24 hours
    private const val CONNECT_TIMEOUT_MS = 8000
    private const val READ_TIMEOUT_MS = 8000

    private val LAUNCH_CHECKED = AtomicBoolean(false)

    class ReleaseInfo(
        tagName: String?,
        htmlUrl: String?,
        standardApkUrl: String?,
        bypassApkUrl: String?,
        changelogPreview: String?
    ) {
        @JvmField val tagName: String = tagName ?: ""
        @JvmField val htmlUrl: String = if (!htmlUrl.isNullOrEmpty()) htmlUrl else RELEASES_PAGE_URL
        @JvmField val standardApkUrl: String = standardApkUrl ?: ""
        @JvmField val bypassApkUrl: String = bypassApkUrl ?: ""
        @JvmField val changelogPreview: String = changelogPreview ?: ""
    }

    /** Passive background check called once per app launch, throttled to once per 24h. */
    @JvmStatic
    fun checkOnLaunch(activity: Activity?) {
        if (activity == null || activity.isFinishing) {
            return
        }
        if (!LAUNCH_CHECKED.compareAndSet(false, true)) {
            return
        }
        val prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val last = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        if (now - last < AUTO_CHECK_INTERVAL_MS) {
            return
        }
        checkAsync(activity, false)
    }

    /** Manual check trigger that always probes GitHub and shows feedback. */
    @JvmStatic
    fun checkManually(activity: Activity?) {
        if (activity == null || activity.isFinishing) {
            return
        }
        Toast.makeText(activity, "Checking for updates...", Toast.LENGTH_SHORT).show()
        checkAsync(activity, true)
    }

    private fun checkAsync(activity: Activity, manual: Boolean) {
        val appCtx = activity.applicationContext
        val main = Handler(Looper.getMainLooper())
        Thread({
            try {
                val info = fetchLatestRelease()
                val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                prefs.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()

                if (info == null || info.tagName.isEmpty()) {
                    if (manual) {
                        postToast(main, appCtx, "No releases found on GitHub yet.")
                    }
                    return@Thread
                }

                val current = RuntimeConfig.APP_VERSION_NAME
                val newer = compareVersions(info.tagName, current) > 0
                if (!newer) {
                    if (manual) {
                        postToast(main, appCtx, "You're up to date (v$current)")
                    }
                    return@Thread
                }

                val skipped = prefs.getString(KEY_SKIPPED_TAG, "")
                if (!manual && info.tagName == skipped) {
                    return@Thread
                }

                main.post {
                    if (!activity.isFinishing) {
                        showUpdateDialog(activity, info, current)
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "update check skipped/failed: ${e.message}")
                if (manual) {
                    postToast(main, appCtx, "Update check failed: ${e.message}")
                }
            }
        }, "AgyUpdateChecker").apply {
            isDaemon = true
            start()
        }
    }

    @Throws(Exception::class)
    private fun fetchLatestRelease(): ReleaseInfo {
        var conn: HttpURLConnection? = null
        try {
            val url = URL(RELEASES_API_URL)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "Antigravity-Android/${RuntimeConfig.APP_VERSION_NAME}")
            }

            val code = conn.responseCode
            if (code != 200) {
                throw Exception("GitHub HTTP $code")
            }

            val sb = StringBuilder()
            BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8)).use { br ->
                var line: String?
                while (br.readLine().also { line = it } != null) {
                    sb.append(line)
                }
            }

            val obj = JSONObject(sb.toString())
            val tag = obj.optString("tag_name", "").trim()
            val htmlUrl = obj.optString("html_url", RELEASES_PAGE_URL).trim()
            val body = obj.optString("body", "")

            var standardApk = ""
            var bypassApk = ""
            val assets = obj.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name", "").lowercase(Locale.US)
                    val dl = a.optString("browser_download_url", "")
                    if (name == "antigravity.apk") {
                        standardApk = dl
                    } else if (name.contains("bypass") && name.endsWith(".apk")) {
                        bypassApk = dl
                    }
                }
            }

            val preview = extractChangelogPreview(body)
            return ReleaseInfo(tag, htmlUrl, standardApk, bypassApk, preview)
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    private fun extractChangelogPreview(body: String?): String {
        if (body == null || body.trim().isEmpty()) {
            return "A newer release is available on GitHub."
        }
        val out = StringBuilder()
        val lines = body.split(Regex("\\r?\\n"))
        var hasWhatsNew = false
        for (raw in lines) {
            if (raw.trim().startsWith("### What's New")) {
                hasWhatsNew = true
                break
            }
        }
        var capturing = !hasWhatsNew
        var count = 0
        for (raw in lines) {
            val line = raw.trim()
            if (!capturing) {
                if (line.startsWith("### What's New")) {
                    capturing = true
                } else {
                    continue
                }
            } else if (line.startsWith("### Foundation Highlights") || line.startsWith("---")) {
                break
            }
            if (line.isEmpty() || line.startsWith("<") || line.startsWith("---") ||
                line.startsWith("|") || line.startsWith(">")
            ) {
                continue
            }
            if (line.startsWith("*") || line.startsWith("-") || line.startsWith("###")) {
                val clean = line.replace("**", "").replace("`", "")
                if (out.isNotEmpty()) {
                    out.append('\n')
                }
                out.append(clean)
                count++
                if (count >= 8 || out.length > 800) {
                    break
                }
            }
        }
        return if (out.isNotEmpty()) out.toString() else "A newer release is available on GitHub."
    }

    private fun showUpdateDialog(activity: Activity, info: ReleaseInfo, current: String) {
        val message = "Current: v$current (Antigravity ${RuntimeConfig.CORE_VERSION})\n" +
            "Latest:  ${info.tagName}\n\n" +
            info.changelogPreview

        AlertDialog.Builder(activity)
            .setTitle("Update Available (${info.tagName})")
            .setMessage(message)
            .setPositiveButton("Download APK") { _, _ ->
                val target = if (info.standardApkUrl.isNotEmpty()) info.standardApkUrl else info.htmlUrl
                openUrl(activity, target)
            }
            .setNeutralButton("Release Page") { _, _ ->
                openUrl(activity, info.htmlUrl)
            }
            .setNegativeButton("Skip") { _, _ ->
                val prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                prefs.edit().putString(KEY_SKIPPED_TAG, info.tagName).apply()
            }
            .show()
    }

    private fun openUrl(activity: Activity, url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            activity.startActivity(intent)
        } catch (t: Throwable) {
            Toast.makeText(activity, "Cannot open URL: ${t.message}", Toast.LENGTH_SHORT).show()
        }
    }

    /** Compares semantic version strings like "v2.34.15" vs "2.34.11". Returns >0 if a > b. */
    @JvmStatic
    fun compareVersions(a: String?, b: String?): Int {
        val pa = parseVersionParts(a)
        val pb = parseVersionParts(b)
        val len = maxOf(pa.size, pb.size)
        for (i in 0 until len) {
            val va = if (i < pa.size) pa[i] else 0
            val vb = if (i < pb.size) pb[i] else 0
            if (va != vb) {
                return va.compareTo(vb)
            }
        }
        return 0
    }

    private fun parseVersionParts(raw: String?): IntArray {
        if (raw == null) {
            return intArrayOf(0)
        }
        var s = raw.trim()
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1)
        }
        val dash = s.indexOf('-')
        if (dash >= 0) {
            s = s.substring(0, dash)
        }
        val tokens = s.split(".")
        val nonDigit = Regex("[^0-9]")
        val nums = IntArray(tokens.size)
        for (i in tokens.indices) {
            nums[i] = try {
                tokens[i].replace(nonDigit, "").toInt()
            } catch (_: Exception) {
                0
            }
        }
        return nums
    }

    private fun postToast(main: Handler, ctx: Context, msg: String) {
        main.post { Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show() }
    }
}
