package com.agy.runtime

import android.util.Log
import com.agy.install.EnvBundleManifest
import com.agy.install.EnvInstaller
import com.agy.install.SeedPackageInstaller
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Phase 2: extract the bionic toolchain and regenerate runtime/bin bridges on a
 * daemon thread, in parallel with core startup.
 */
object EnvInstallScheduler {
    private const val TAG = "EnvInstallScheduler"

    @JvmStatic
    fun schedule(rm: RuntimeManager, started: AtomicBoolean) {
        if (!started.compareAndSet(false, true)) {
            Log.i(TAG, "env install already started; skipping duplicate")
            return
        }
        Thread({
            try {
                val fresh = EnvInstaller.install(rm.appContext())
                val manifest = EnvBundleManifest.load(rm.appContext().assets)
                val seeded = SeedPackageInstaller.installDefaults(
                    rm.appContext(),
                    EnvInstaller.prefix(rm.appContext()),
                    manifest.seedPackages,
                )
                ShellBridgeInstaller.install(rm, fresh || seeded)
                CoreInstaller.syncBuiltinPlugins(rm)
                Log.i(TAG, "env ready; bundle=${manifest.bundleId} seeded=$seeded; runtime/bin bridges refreshed")
            } catch (e: Throwable) {
                started.set(false)
                Log.e(
                    TAG,
                    "env install failed; core continues without bionic tools: ${e.message ?: e.javaClass.simpleName}",
                    e,
                )
            }
        }, "EnvInstallThread").apply {
            isDaemon = true
            start()
        }
    }
}
