package com.deniscerri.ytdl.util

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.work.DownloadWorker
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Wi-Fi vs. mobile data handling for the download queue.
 *
 * "Wi-Fi" means an unmetered network (NET_CAPABILITY_NOT_METERED), so a metered
 * hotspot counts as mobile data - same semantics as the metered_networks preference.
 */
object NetworkUtil {
    const val PREF_FEATURE_ENABLED = "wifi_queue_feature"
    const val PREF_ALLOW_METERED = "metered_networks"
    const val PREF_QUEUE_OVERRIDE = "metered_queue_override"
    private const val WIFI_WAITER_WORK = "wifi_waiter"

    private val watchedPrefs = setOf(PREF_FEATURE_ENABLED, PREF_ALLOW_METERED, PREF_QUEUE_OVERRIDE)

    fun isFeatureEnabled(prefs: SharedPreferences) = prefs.getBoolean(PREF_FEATURE_ENABLED, true)

    fun isOnUnmetered(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    fun unmeteredFlow(context: Context): Flow<Boolean> = callbackFlow {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                trySend(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
            }

            override fun onLost(network: Network) {
                trySend(isOnUnmetered(context))
            }
        }
        trySend(isOnUnmetered(context))
        cm.registerDefaultNetworkCallback(callback)
        awaitClose { cm.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged()

    /** Emits once initially and whenever one of the queue-related network preferences changes. */
    fun prefsFlow(prefs: SharedPreferences): Flow<Unit> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in watchedPrefs) trySend(Unit)
        }
        trySend(Unit)
        prefs.registerOnSharedPreferenceChangeListener(listener)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun canDownloadNow(item: DownloadItem, prefs: SharedPreferences, unmetered: Boolean) =
        canDownloadNow(item.wifiOnly, item.allowMetered, prefs, unmetered)

    fun canDownloadNow(wifiOnly: Boolean, allowMetered: Boolean, prefs: SharedPreferences, unmetered: Boolean): Boolean {
        if (!isFeatureEnabled(prefs) || unmetered) return true
        if (allowMetered || prefs.getBoolean(PREF_QUEUE_OVERRIDE, false)) return true
        return !wifiOnly && prefs.getBoolean(PREF_ALLOW_METERED, true)
    }

    /**
     * Network constraint for the queue worker. With the feature enabled the worker gates
     * items itself, otherwise fall back to the upstream all-or-nothing constraint.
     */
    fun queueWorkerConstraints(prefs: SharedPreferences): Constraints {
        val builder = Constraints.Builder()
        if (!isFeatureEnabled(prefs) && !prefs.getBoolean(PREF_ALLOW_METERED, true)) {
            builder.setRequiredNetworkType(NetworkType.UNMETERED)
        }
        return builder.build()
    }

    /** Re-evaluates the queue after a network preference changed, the worker exits again if nothing may run. */
    fun restartQueue(context: Context) {
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .addTag("download")
            .setConstraints(queueWorkerConstraints(prefs))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(System.currentTimeMillis().toString(), ExistingWorkPolicy.REPLACE, request)
    }

    /** Starts the download worker as soon as an unmetered network is available, even if the app was killed. */
    fun scheduleWifiWaiter(context: Context) {
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .addTag("download")
            .addTag(WIFI_WAITER_WORK)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WIFI_WAITER_WORK, ExistingWorkPolicy.REPLACE, request)
    }
}
