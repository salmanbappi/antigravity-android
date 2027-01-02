package com.agy.runtime

import android.content.Context
import java.io.File

/** Resolves the app-private runtime/web/user-state directories and asset names. */
class RuntimePaths(context: Context) {

    private val appContext: Context = context.applicationContext

    fun getRuntimeDir(): File = File(appContext.filesDir, RUNTIME_ASSET)

    fun getWebDir(): File = File(appContext.filesDir, WEB_ASSET)

    fun getBinDir(): File = File(appContext.filesDir, BIN_DIR)

    fun getLibDir(): File = File(appContext.filesDir, LIB_DIR)

    fun getCertFile(): File = File(appContext.filesDir, CERT_REL)

    fun getGeminiDir(): File = File(appContext.filesDir, GEMINI_DIR)

    fun getAppDataDir(): File = File(getGeminiDir(), APP_DATA_DIR_NAME)

    fun getProjectsDir(): File = File(getGeminiDir(), CONFIG_PROJECTS)

    fun getConfigPluginsDir(): File = File(getGeminiDir(), CONFIG_PLUGINS)

    companion object {
        const val RUNTIME_ASSET = "runtime"
        const val WEB_ASSET = "web"
        const val MANIFEST_ASSET = "$RUNTIME_ASSET/manifest.json"
        const val SEED_ASSET = "$RUNTIME_ASSET/seed"

        /** Written after runtime extraction + manifest verification. Skips re-extract. */
        const val RUNTIME_MARKER = ".installed"
        const val WEB_MARKER = ".web_installed"
        const val BUNDLED_PLUGINS_MARKER = ".bundled_version"

        const val BIN_DIR = "runtime/bin"
        const val LIB_DIR = "runtime/lib"
        const val CERT_REL = "runtime/certs/ca-certificates.crt"
        const val LOADER_NAME = "libloader.so"
        const val CORE_NAME = "liblanguage_server.so"

        /**
         * The core resolves its state under `$HOME/.gemini/<app_data_dir>`
         * (HOME = getFilesDir(), app_data_dir = "antigravity-app"). It resolves
         * projects under `$HOME/.gemini/config/projects` and user/local
         * plugins (including `auth.json` providers) under
         * `$HOME/.gemini/config/plugins`.
         */
        const val GEMINI_DIR = ".gemini"
        const val APP_DATA_DIR_NAME = "antigravity-app"
        const val CONFIG_PROJECTS = "config/projects"
        const val CONFIG_PLUGINS = "config/plugins"
    }
}
