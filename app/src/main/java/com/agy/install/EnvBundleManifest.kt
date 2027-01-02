package com.agy.install

import android.content.res.AssetManager
import com.agy.util.IoUtil
import com.agy.util.Sha256
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.regex.Pattern

/** Parsed, deterministic metadata for the APK-bundled Bionic environment. */
class EnvBundleManifest private constructor(
    @JvmField val bundleId: String,
    @JvmField val bootstrapSha256: String,
    @JvmField val bootstrapArmSha256: String?,
    @JvmField val overlaySha256: String,
    @JvmField val pkgSha256: String,
    @JvmField val bootstrapSymlinkCount: Int,
    @JvmField val bootstrapArmSymlinkCount: Int,
    seedPackages: List<String>,
) {
    @JvmField val seedPackages: List<String> = Collections.unmodifiableList(seedPackages)

    @Throws(IOException::class)
    fun verifyBootstrap(archive: File) {
        try {
            val actual = Sha256.of(archive)
            if (bootstrapSha256 != actual) {
                throw IOException("bootstrap sha256 mismatch: got $actual want $bootstrapSha256")
            }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("cannot hash bootstrap archive", e)
        }
    }

    companion object {
        private val SHA256 = Pattern.compile("^[0-9a-f]{64}$")
        private val PACKAGE = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9+._-]*$")
        private const val SUPPORTED_SCHEMA = 1

        @JvmStatic
        fun load(assets: AssetManager): EnvBundleManifest {
            return try {
                assets.open(EnvPaths.ASSET_MANIFEST).use { input ->
                    val json = JSONObject(IoUtil.readAll(input, "UTF-8"))
                    val schema = json.getInt("schema")
                    if (schema != SUPPORTED_SCHEMA) {
                        throw IllegalStateException("unsupported env manifest schema: $schema")
                    }
                    val bundleId = requireSha256(json.getString("bundleId"), "bundleId")
                    val bootstrapSha = requireSha256(json.getString("bootstrapSha256"), "bootstrapSha256")
                    val bootstrapArmSha = json.optString("bootstrapArmSha256", null)?.ifEmpty { null }
                    val overlaySha = requireSha256(json.getString("overlaySha256"), "overlaySha256")
                    val pkgSha = requireSha256(json.getString("pkgSha256"), "pkgSha256")
                    val symlinks = json.getInt("bootstrapSymlinkCount")
                    if (symlinks < 1) {
                        throw IllegalStateException("env manifest contains no bootstrap symlinks")
                    }
                    val armSymlinks = json.optInt("bootstrapArmSymlinkCount", 0)
                    val packagesJson = json.getJSONArray("seedPackages")
                    val packages = ArrayList<String>()
                    for (i in 0 until packagesJson.length()) {
                        val name = packagesJson.getString(i)
                        if (!PACKAGE.matcher(name).matches()) {
                            throw IllegalStateException("invalid seed package name: $name")
                        }
                        if (name !in packages) packages.add(name)
                    }
                    EnvBundleManifest(
                        bundleId, bootstrapSha, bootstrapArmSha, overlaySha,
                        pkgSha, symlinks, armSymlinks, packages,
                    )
                }
            } catch (e: IOException) {
                throw IllegalStateException("required asset missing: ${EnvPaths.ASSET_MANIFEST}", e)
            } catch (e: JSONException) {
                throw IllegalStateException("invalid env manifest: ${e.message}", e)
            }
        }

        private fun requireSha256(value: String?, name: String): String {
            if (value == null || !SHA256.matcher(value).matches()) {
                throw IllegalStateException("invalid env manifest field: $name")
            }
            return value
        }
    }
}
