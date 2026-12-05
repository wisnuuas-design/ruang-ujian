package com.ruangujianv2.vmkazp.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.telephony.PhoneStateListener
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat

data class DeviceStatusSnapshot(
    val batteryPercent: Int,
    val isCharging: Boolean,
    val isWifiConnected: Boolean,
    val isCellularConnected: Boolean,
    val cellularLevel: Int,
    val isAirplaneMode: Boolean
)

class DeviceStatusHelper(
    private val context: Context,
    private val onStatusChanged: (DeviceStatusSnapshot) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val appContext = context.applicationContext

    private var isStarted = false
    private var batteryPercent = 100
    private var isCharging = false
    private var isWifiConnected = false
    private var isCellularConnected = false
    private var cellularLevel = 0
    private var isAirplaneMode = false

    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var telephonyCallback: Any? = null
    @Suppress("DEPRECATION")
    private var legacyPhoneStateListener: PhoneStateListener? = null

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            updateBatteryFromIntent(intent)
            notifyChanged()
        }
    }

    fun start() {
        if (isStarted) return
        isStarted = true

        readInitialState()
        registerBatteryReceiver()
        registerNetworkMonitor()
        registerTelephonyMonitor()
        notifyChanged()
    }

    fun stop() {
        if (!isStarted) return
        isStarted = false

        try {
            appContext.unregisterReceiver(batteryReceiver)
        } catch (_: Exception) {
        }

        unregisterNetworkMonitor()
        unregisterTelephonyMonitor()
        mainHandler.removeCallbacksAndMessages(null)
    }

    private fun readInitialState() {
        isAirplaneMode = try {
            Settings.Global.getInt(appContext.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        } catch (_: Exception) {
            false
        }

        try {
            val sticky = ContextCompat.registerReceiver(
                appContext,
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            if (sticky != null) {
                updateBatteryFromIntent(sticky)
            } else {
                val bm = appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                val cap = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                if (cap in 0..100) {
                    batteryPercent = cap
                }
            }
        } catch (_: Exception) {
        }

        refreshNetworkCapabilities()
    }

    private fun updateBatteryFromIntent(intent: Intent?) {
        if (intent == null) return
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level >= 0 && scale > 0) {
            batteryPercent = ((level * 100f) / scale).toInt().coerceIn(0, 100)
        }
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
    }

    private fun registerBatteryReceiver() {
        try {
            ContextCompat.registerReceiver(
                appContext,
                batteryReceiver,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        } catch (_: Exception) {
        }
    }

    private fun registerNetworkMonitor() {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                postNetworkRefresh()
            }

            override fun onLost(network: Network) {
                postNetworkRefresh()
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities
            ) {
                postNetworkRefresh()
            }
        }
        networkCallback = callback
        try {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, callback)
        } catch (_: Exception) {
            networkCallback = null
        }
    }

    private fun unregisterNetworkMonitor() {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val callback = networkCallback
        networkCallback = null
        if (cm != null && callback != null) {
            try {
                cm.unregisterNetworkCallback(callback)
            } catch (_: Exception) {
            }
        }
    }

    private fun postNetworkRefresh() {
        mainHandler.post {
            if (!isStarted) return@post
            refreshNetworkCapabilities()
            notifyChanged()
        }
    }

    @Suppress("DEPRECATION")
    private fun refreshNetworkCapabilities() {
        isAirplaneMode = try {
            Settings.Global.getInt(appContext.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        } catch (_: Exception) {
            false
        }

        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm == null) {
            isWifiConnected = false
            isCellularConnected = false
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            var wifi = false
            var cellular = false
            try {
                val activeCaps = cm.getNetworkCapabilities(cm.activeNetwork)
                if (activeCaps != null) {
                    wifi = activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    cellular = activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                }
                if (!wifi || !cellular) {
                    cm.allNetworks.forEach { net ->
                        val caps = cm.getNetworkCapabilities(net) ?: return@forEach
                        if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) wifi = true
                            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) cellular = true
                        }
                    }
                }
            } catch (_: Exception) {
            }
            isWifiConnected = wifi
            isCellularConnected = cellular
        } else {
            val wifiInfo = cm.getNetworkInfo(ConnectivityManager.TYPE_WIFI)
            val mobileInfo = cm.getNetworkInfo(ConnectivityManager.TYPE_MOBILE)
            isWifiConnected = wifiInfo?.isConnected == true
            isCellularConnected = mobileInfo?.isConnected == true
        }
    }

    private fun registerTelephonyMonitor() {
        val tm = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                registerTelephonyCallbackApi31(tm)
            } else {
                registerLegacyPhoneStateListener(tm)
            }
        } catch (_: Exception) {
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun registerTelephonyCallbackApi31(tm: TelephonyManager) {
        val cb = object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener {
            override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
                cellularLevel = signalStrength.level.coerceIn(0, 4)
                mainHandler.post { notifyChanged() }
            }
        }
        telephonyCallback = cb
        tm.registerTelephonyCallback(ContextCompat.getMainExecutor(appContext), cb)
    }

    @Suppress("DEPRECATION")
    private fun registerLegacyPhoneStateListener(tm: TelephonyManager) {
        val listener = object : PhoneStateListener() {
            @Deprecated("Deprecated in Java")
            override fun onSignalStrengthsChanged(signalStrength: SignalStrength?) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && signalStrength != null) {
                    cellularLevel = signalStrength.level.coerceIn(0, 4)
                    mainHandler.post { notifyChanged() }
                }
            }
        }
        legacyPhoneStateListener = listener
        tm.listen(listener, PhoneStateListener.LISTEN_SIGNAL_STRENGTHS)
    }

    private fun unregisterTelephonyMonitor() {
        val tm = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val cb = telephonyCallback as? TelephonyCallback
                if (cb != null) {
                    tm.unregisterTelephonyCallback(cb)
                }
            } else {
                @Suppress("DEPRECATION")
                val listener = legacyPhoneStateListener
                if (listener != null) {
                    @Suppress("DEPRECATION")
                    tm.listen(listener, PhoneStateListener.LISTEN_NONE)
                }
            }
        } catch (_: Exception) {
        }
        telephonyCallback = null
        legacyPhoneStateListener = null
    }

    private fun notifyChanged() {
        if (!isStarted) return
        onStatusChanged(
            DeviceStatusSnapshot(
                batteryPercent = batteryPercent,
                isCharging = isCharging,
                isWifiConnected = isWifiConnected,
                isCellularConnected = isCellularConnected,
                cellularLevel = cellularLevel,
                isAirplaneMode = isAirplaneMode
            )
        )
    }
}
