package com.agy.install

import android.content.Context
import java.io.File
import java.util.regex.Pattern

/** Resolved filesystem layout and asset names for the Bionic environment. */
object EnvPaths {
    const val PREFIX_DIR = "usr"
    const val MARKER = ".installed"
    const val BASH_REL = "bin/bash"
    const val USER_DATA_DIR = ".gemini"

    const val ASSET_BOOTSTRAP = "env/bootstrap/bootstrap.tar.gz"
    const val ASSET_BOOTSTRAP_PLAIN = "env/bootstrap/bootstrap.tar"
    const val ASSET_BOOTSTRAP_ARM = "env/bootstrap/bootstrap-arm.tar.gz"
    const val ASSET_MANIFEST = "env/manifest.json"
    const val ASSET_OVERLAY = "env/overlay"
    const val ASSET_PKG = "env/pkg"

    private const val ANDROID_PREFIX_REGEX = "/data/(?:data|user/[0-9]+)/[^/]+/files/usr"

    const val TERMUX_PREFIX = "/data/data/com.termux/files/usr"

    @JvmField val TERMUX_SHEBANG: Pattern = Pattern.compile("^#!($ANDROID_PREFIX_REGEX)(.*)$")
    @JvmField val TERMUX_SHEBANG_LINES: Pattern = Pattern.compile("(?m)^#!($ANDROID_PREFIX_REGEX)([^\\n]*)$")
    @JvmField val ENV_SHEBANG: Pattern = Pattern.compile("^#![ \\t]*/usr/bin/env[ \\t]+([^ \\t\\r\\n]+)(.*)$")
    @JvmField val ENV_SHEBANG_LINES: Pattern = Pattern.compile("(?m)^#![ \\t]*/usr/bin/env[ \\t]+([^ \\t\\r\\n]+)([^\\n]*)$")
    @JvmField val TERMUX_ANY_PREFIX: Pattern = Pattern.compile("$ANDROID_PREFIX_REGEX(?=/|$)")

    const val PREFIX_MARKER = "/data/"
    const val FIX_PATHS_REL = "bin/agy-fix-paths"

    @JvmField val SCRIPT_DIRS = arrayOf("bin", "libexec", "etc", "share", "var")

    const val TOYBOX = "/system/bin/toybox"
    const val TAR = "/system/bin/tar"
    const val CHMOD = "/system/bin/chmod"

    @JvmStatic
    fun prefix(context: Context): File = File(context.filesDir, PREFIX_DIR)
}
