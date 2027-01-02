package com.agy.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Build
import android.util.Log

/**
 * Watches the system default network and notifies its listener on every
 * connectivity change. Degrades to a no-op (older device, missing permission,
 * SecurityException) instead of breaking core startup.
 */
class NetworkMonitor @JvmOverloads constructor(
    context: Context,
    private val listener: Listener?,
    private val recoveryListener: RecoveryListener? = null,
) {
    fun interface Listener {
        fun onNetworkChanged()
    }

    fun interface RecoveryListener {
        fun onNetworkRecovered()
    }

    private val appContext: Context = context.applicationContext
    private val stateLock = Any()

    private var connectivityManager: ConnectivityManager? = null
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var registered = false
    private var offline = false
    private var ignoreInitialAvailable = false
    private var currentNetwork: Network? = null

    /** Idempotent. Safe to call from any thread; never throws. */
    @Synchronized
    fun register() {
        if (registered) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            Log.i(TAG, "default network callback needs API 24; DNS refresh disabled")
            return
        }
        try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm == null) {
                Log.w(TAG, "ConnectivityManager unavailable; DNS refresh disabled")
                return
            }
            val initialNet = cm.activeNetwork
            synchronized(stateLock) {
                currentNetwork = initialNet
                offline = initialNet == null
                ignoreInitialAvailable = initialNet != null
            }
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    notifyChanged()
                    var recovered = false
                    synchronized(stateLock) {
                        if (ignoreInitialAvailable && !offline &&
                            (currentNetwork == null || currentNetwork == network)
                        ) {
                            ignoreInitialAvailable = false
                        } else if (offline) {
                            offline = false
                            ignoreInitialAvailable = false
                            currentNetwork = network
                            recovered = true
                        } else {
                            val handoff = currentNetwork != null && currentNetwork != network
                            ignoreInitialAvailable = false
                            currentNetwork = network
                            if (handoff) recovered = true
                        }
                    }
                    if (recovered) notifyRecovered()
                }

                override fun onLost(network: Network) {
                    synchronized(stateLock) {
                        if (currentNetwork == null || currentNetwork == network || cm.activeNetwork == null) {
                            offline = true
                            ignoreInitialAvailable = false
                            currentNetwork = null
                        }
                    }
                    notifyChanged()
                }

                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    notifyChanged()
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            connectivityManager = cm
            callback = cb
            registered = true
            Log.i(TAG, "registered default network callback")
        } catch (e: SecurityException) {
            Log.w(TAG, "ACCESS_NETWORK_STATE missing; DNS refresh disabled", e)
        } catch (e: Exception) {
            Log.w(TAG, "cannot register network callback; DNS refresh disabled", e)
        }
    }

    /** Idempotent teardown. Safe to call from any thread; never throws. */
    @Synchronized
    fun unregister() {
        val cm = connectivityManager
        val cb = callback
        if (!registered || cm == null || cb == null) {
            registered = false
            callback = null
            return
        }
        try {
            cm.unregisterNetworkCallback(cb)
        } catch (e: Exception) {
            Log.w(TAG, "cannot unregister network callback", e)
        } finally {
            registered = false
            connectivityManager = null
            callback = null
            synchronized(stateLock) {
                currentNetwork = null
                offline = false
                ignoreInitialAvailable = false
            }
        }
    }

    private fun notifyChanged() {
        listener ?: return
        try {
            listener.onNetworkChanged()
        } catch (e: Exception) {
            Log.w(TAG, "network change listener failed", e)
        }
    }

    private fun notifyRecovered() {
        recoveryListener ?: return
        try {
            recoveryListener.onNetworkRecovered()
        } catch (e: Exception) {
            Log.w(TAG, "network recovery listener failed", e)
        }
    }

    companion object {
        private const val TAG = "NetworkMonitor"
    }
}
