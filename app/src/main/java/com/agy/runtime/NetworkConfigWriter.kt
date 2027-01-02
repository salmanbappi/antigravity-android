package com.agy.runtime

import android.content.Context
import android.util.Log
import com.agy.net.DnsCollector
import com.agy.util.AtomicFileWriter
import java.io.File

/** Materializes `etc/resolv.conf` and `etc/hosts` atomically for the core and prefix. */
object NetworkConfigWriter {
    private const val TAG = "NetworkConfigWriter"
    private const val HOSTS_CONTENT = "127.0.0.1 localhost\n::1 localhost\n"

    @Volatile
    private var lastResolvContent: String? = null

    @Volatile
    private var lastProjectCount: Int = -1

    @JvmStatic
    @Synchronized
    fun write(appContext: Context) {
        val filesDir = appContext.filesDir
        val etc = File(filesDir, "etc")
        if (!etc.exists() && !etc.mkdirs()) {
            Log.w(TAG, "cannot create $etc")
            return
        }

        val resolvContent = buildString {
            append("options timeout:2 attempts:2\n")
            for (ip in DnsCollector.collectDnsServers(appContext)) {
                append("nameserver ").append(ip).append('\n')
            }
        }

        val geminiProjects = File(filesDir, ".gemini/config/projects")
        val geminiDirs = geminiProjects.listFiles()
        val legacyProjects = File(filesDir, "projects")
        val legacyDirs = legacyProjects.listFiles()
        val projectCount = (geminiDirs?.size ?: 0) + (legacyDirs?.size ?: 0)

        if (resolvContent == lastResolvContent &&
            projectCount == lastProjectCount &&
            File(etc, "resolv.conf").isFile
        ) {
            return
        }

        if (lastResolvContent == null) {
            try {
                File("/sdcard/rslv.cnf").delete()
                File("/sdcard/hs").delete()
                File("/storage/emulated/0/rslv.cnf").delete()
                File("/storage/emulated/0/hs").delete()
            } catch (_: Exception) {
            }
        }

        syncDirFiles(etc, resolvContent)

        val usrEtc = File(filesDir, "usr/etc")
        if (usrEtc.exists() || usrEtc.mkdirs()) syncDirFiles(usrEtc, resolvContent)

        syncDirectoryEtc(geminiProjects, resolvContent)
        geminiDirs?.forEach { if (it.isDirectory) syncDirectoryEtc(it, resolvContent) }

        syncDirectoryEtc(legacyProjects, resolvContent)
        legacyDirs?.forEach { if (it.isDirectory) syncDirectoryEtc(it, resolvContent) }

        val runtimeEtc = File(filesDir, "runtime/etc")
        if (runtimeEtc.exists()) syncDirFiles(runtimeEtc, resolvContent)

        lastResolvContent = resolvContent
        lastProjectCount = projectCount
    }

    private fun syncDirFiles(etcDir: File, resolvContent: String) {
        AtomicFileWriter.writeText(File(etcDir, "resolv.conf"), resolvContent)
        val hosts = File(etcDir, "hosts")
        if (!hosts.isFile || hosts.length() == 0L) {
            AtomicFileWriter.writeText(hosts, HOSTS_CONTENT)
        }
    }

    private fun syncDirectoryEtc(dir: File, resolvContent: String) {
        if (!dir.exists() && !dir.mkdirs()) return
        val etc = File(dir, "etc")
        if (etc.exists() || etc.mkdirs()) syncDirFiles(etc, resolvContent)
    }
}
