package com.agy.install

import android.content.res.AssetManager
import com.agy.util.FileModeUtil
import com.agy.util.ShellQuote
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets

/** Installs the bundled pkg wrapper under libexec/pkg and a bin/pkg shim. */
object PkgInstaller {
    @JvmStatic
    @JvmOverloads
    fun install(assets: AssetManager, root: File, targetPrefix: String = root.absolutePath) {
        val libexec = File(root, "libexec/pkg")
        if (!libexec.isDirectory && !libexec.mkdirs() && !libexec.isDirectory) {
            throw IllegalStateException("cannot create $libexec")
        }
        OverlayCopier.copyTree(assets, EnvPaths.ASSET_PKG, libexec)
        val script = File(libexec, "pkg")
        if (!script.isFile) {
            throw IllegalStateException("required asset missing: ${EnvPaths.ASSET_PKG}/pkg")
        }
        FileModeUtil.setExec(script)
        writeWrapper(File(root, "bin/pkg"), File(targetPrefix))
    }

    private fun writeWrapper(wrapper: File, prefix: File) {
        val bin = wrapper.parentFile
        if (bin != null && !bin.isDirectory && !bin.mkdirs() && !bin.isDirectory) {
            throw IllegalStateException("cannot create $bin")
        }
        val bash = File(prefix, "bin/bash").absolutePath
        val script = File(prefix, "libexec/pkg/pkg").absolutePath
        val content = "#!$bash\n" +
            "export PREFIX=${ShellQuote.quote(prefix.absolutePath)}\n" +
            "exec ${ShellQuote.quote(script)} \"\$@\"\n"
        try {
            FileOutputStream(wrapper).use { it.write(content.toByteArray(StandardCharsets.UTF_8)) }
        } catch (e: IOException) {
            throw IllegalStateException("cannot write $wrapper: ${e.message}", e)
        }
        FileModeUtil.setExec(wrapper)
    }
}
