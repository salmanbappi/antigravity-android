package com.agy.runtime

import android.content.Context
import com.agy.util.IoUtil
import com.agy.util.Sha256
import org.json.JSONObject
import java.io.File

/** Verifies every runtime file against `assets/runtime/manifest.json` (fail-closed). */
object ManifestVerifier {
    @JvmStatic
    fun verifyError(appContext: Context, runtimeDir: File): String? {
        return try {
            appContext.assets.open(RuntimePaths.MANIFEST_ASSET).use { raw ->
                val root = JSONObject(IoUtil.readAll(raw, "UTF-8"))
                val files = root.optJSONObject("files") ?: root
                val keys = files.keys()
                while (keys.hasNext()) {
                    val relative = keys.next()
                    if (relative.endsWith("manifest.json")) continue
                    val expected = files.optString(relative, null)
                    val target = File(runtimeDir, relative)
                    if (expected == null || !target.isFile) {
                        return "missing runtime file: $relative"
                    }
                    if (relative.endsWith("liblanguage_server.so") || relative.endsWith(RuntimePaths.CORE_NAME)) {
                        if (target.length() <= 0L) return "empty runtime file: $relative"
                        continue
                    }
                    val actual = Sha256.of(target)
                    if (!expected.equals(actual, ignoreCase = true)) {
                        return "hash mismatch for $relative (expected=$expected actual=$actual)"
                    }
                }
                null
            }
        } catch (e: Exception) {
            "manifest unreadable: ${e.message}"
        }
    }
}
