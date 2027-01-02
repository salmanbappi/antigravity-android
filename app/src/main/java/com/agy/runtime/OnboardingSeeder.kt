package com.agy.runtime

import android.content.Context
import android.util.Log
import com.agy.BuildConfig
import com.agy.util.AtomicFileWriter
import com.agy.util.IoUtil
import com.agy.util.Sha256
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets

/** Materializes a fully-onboarded state before the core starts, preserving user edits to AGENTS.md. */
object OnboardingSeeder {
    private const val TAG = "OnboardingSeeder"

    @JvmStatic
    fun seed(appContext: Context, appData: File, projects: File) {
        try {
            if (!appData.exists() && !appData.mkdirs()) {
                Log.w(TAG, "cannot create $appData")
                return
            }
            seedStateFile(appContext, "jetski_state.pbtxt", File(appData, "jetski_state.pbtxt"))
            seedStateFile(appContext, "antigravity_state.pbtxt", File(appData, "antigravity_state.pbtxt"))

            val configDir = projects.parentFile
            if (configDir != null && (configDir.isDirectory || configDir.mkdirs())) {
                seedVersionedFile(
                    appContext,
                    "AGENTS.md",
                    File(configDir, "AGENTS.md"),
                    File(configDir, ".agents_seed_version"),
                )
            }

            if (!projects.exists() && !projects.mkdirs()) {
                Log.w(TAG, "cannot create $projects")
                return
            }
            val outside = File(projects, "outside-of-project.json")
            if (!outside.isFile) AtomicFileWriter.writeText(outside, "{}\n")

            val homeDir = appContext.filesDir
            val profile = File(homeDir, ".profile")
            if (!profile.isFile || profile.length() == 0L) {
                val profileContent = "# Antigravity Shell Profile\n" +
                    "if [ -n \"\$PREFIX\" ] && [ -f \"\$PREFIX/etc/profile\" ]; then\n" +
                    "    . \"\$PREFIX/etc/profile\"\n" +
                    "elif [ -f \"\$HOME/usr/etc/profile\" ]; then\n" +
                    "    . \"\$HOME/usr/etc/profile\"\n" +
                    "fi\n" +
                    "if [ -f \"\$HOME/.bashrc\" ]; then\n" +
                    "    . \"\$HOME/.bashrc\"\n" +
                    "fi\n"
                AtomicFileWriter.writeText(profile, profileContent)
            }

            val bashrc = File(homeDir, ".bashrc")
            if (!bashrc.isFile || bashrc.length() == 0L) {
                val bashrcContent = "# Antigravity Interactive Bash Config\n" +
                    "if [ -n \"\$PREFIX\" ] && [ -f \"\$PREFIX/etc/bash.bashrc\" ]; then\n" +
                    "    . \"\$PREFIX/etc/bash.bashrc\"\n" +
                    "elif [ -f \"\$HOME/usr/etc/bash.bashrc\" ]; then\n" +
                    "    . \"\$HOME/usr/etc/bash.bashrc\"\n" +
                    "fi\n"
                AtomicFileWriter.writeText(bashrc, bashrcContent)
            }
        } catch (e: Exception) {
            Log.w(TAG, "onboarding seed failed (continuing): ${e.message}")
        }
    }

    @Throws(Exception::class)
    private fun seedVersionedFile(appContext: Context, assetName: String, target: File, stamp: File) {
        val assetBytes = appContext.assets.open("${RuntimePaths.SEED_ASSET}/$assetName").use {
            IoUtil.readAllBytes(it)
        }
        val assetContent = String(assetBytes, StandardCharsets.UTF_8)
        val assetHash = Sha256.of(ByteArrayInputStream(assetBytes))
        val currentVersion = BuildConfig.APP_VERSION_CODE.toString()
        val newStamp = "$currentVersion:$assetHash"
        val lastSeededHash = parseSeededHash(stamp)
        val defaultCopy = File(target.parentFile, "${target.name}.default")

        if (!target.isFile || target.length() == 0L) {
            AtomicFileWriter.writeText(target, assetContent)
            IoUtil.deleteQuietly(defaultCopy)
            AtomicFileWriter.writeText(stamp, "$newStamp\n")
            Log.i(TAG, "seeded missing default ($currentVersion): $target")
            return
        }

        val targetHash = Sha256.of(target)
        if (targetHash == assetHash) {
            IoUtil.deleteQuietly(defaultCopy)
            if (assetHash != lastSeededHash) AtomicFileWriter.writeText(stamp, "$newStamp\n")
            Log.i(TAG, "versioned seed up to date ($currentVersion): $target")
            return
        }

        if (lastSeededHash.isNotEmpty() && targetHash == lastSeededHash) {
            AtomicFileWriter.writeText(target, assetContent)
            IoUtil.deleteQuietly(defaultCopy)
            AtomicFileWriter.writeText(stamp, "$newStamp\n")
            Log.i(TAG, "updated untouched seed ($currentVersion): $target")
            return
        }

        if (!defaultCopy.isFile || assetHash != Sha256.of(defaultCopy)) {
            AtomicFileWriter.writeText(defaultCopy, assetContent)
        }
        Log.i(TAG, "preserved customized ${target.name}; wrote latest default to ${defaultCopy.name}")
    }

    private fun parseSeededHash(stamp: File): String {
        if (!stamp.isFile) return ""
        return try {
            FileInputStream(stamp).use { fis ->
                val raw = IoUtil.readAll(fis, "UTF-8").trim()
                val colon = raw.indexOf(':')
                if (colon >= 0) raw.substring(colon + 1).trim() else ""
            }
        } catch (_: Exception) {
            ""
        }
    }

    @Throws(Exception::class)
    private fun seedStateFile(appContext: Context, assetName: String, target: File) {
        if (target.isFile && target.length() > 0L) {
            Log.i(TAG, "state present; left untouched: $target")
            return
        }
        val content = appContext.assets.open("${RuntimePaths.SEED_ASSET}/$assetName").use {
            IoUtil.readAll(it, "UTF-8")
        }
        AtomicFileWriter.writeText(target, content)
        Log.i(TAG, "seeded onboarding state (was missing): $target")
    }
}
