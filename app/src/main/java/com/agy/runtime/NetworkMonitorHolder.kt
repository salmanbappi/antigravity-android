package com.agy.runtime

import android.content.Context
import com.agy.core.McpHealthMonitor
import com.agy.net.NetworkMonitor
import com.agy.ui.MainActivity
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Owns the single network monitor for the process with debounced async DNS sync. */
class NetworkMonitorHolder(context: Context) {
    private val appContext: Context = context.applicationContext
    private val dnsExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "AgyDnsSync").apply { isDaemon = true }
    }
    private var monitor: NetworkMonitor? = null
    private var pendingWrite: ScheduledFuture<*>? = null

    @Synchronized
    fun start() {
        val m = monitor ?: NetworkMonitor(
            appContext,
            { scheduleDnsWrite() },
            {
                McpHealthMonitor.triggerRecovery(appContext, true)
                MainActivity.activeActivity?.notifyNetworkRecovered()
            },
        ).also { monitor = it }
        m.register()
    }

    @Synchronized
    private fun scheduleDnsWrite() {
        pendingWrite?.cancel(false)
        pendingWrite = dnsExecutor.schedule(
            { NetworkConfigWriter.write(appContext) },
            DNS_WRITE_DEBOUNCE_MS,
            TimeUnit.MILLISECONDS,
        )
    }

    @Synchronized
    fun unregister() {
        pendingWrite?.cancel(false)
        pendingWrite = null
        monitor?.unregister()
    }

    companion object {
        private const val DNS_WRITE_DEBOUNCE_MS = 500L
    }
}
