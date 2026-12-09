package org.localroute.android.telegram

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import io.github.valnesfjord.tgwsproxyrs.NativeProxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import org.localroute.android.MainActivity
import org.localroute.android.R

class TelegramProxyService : LifecycleService() {
    companion object {
        const val START = "org.localroute.TGWS_START"
        const val STOP = "org.localroute.TGWS_STOP"
        const val CHECK = "org.localroute.TGWS_CHECK"
        const val RECONNECT = "org.localroute.TGWS_RECONNECT"
        private const val CHANNEL = "local_route_telegram"
    }
    private var ownsProxy = false
    private var generation = 0
    private var reconnectJob: Job? = null
    private var lastDefaultNetwork: android.net.Network? = null
    private var checkJob: Job? = null
    private var lastNetwork: android.net.Network? = null
    private val connectivity by lazy { getSystemService(android.net.ConnectivityManager::class.java) }
    private val networkCallback = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: android.net.Network) { networkChanged() }
        override fun onLost(network: android.net.Network) { networkChanged(network) }
        override fun onCapabilitiesChanged(network: android.net.Network, capabilities: android.net.NetworkCapabilities) { networkChanged() }
    }
    private val defaultNetworkCallback = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: android.net.Network) { networkChanged() }
        override fun onLost(network: android.net.Network) { networkChanged() }
    }
    private fun physicalNetwork(lost: android.net.Network? = null): android.net.Network? {
        val candidates = connectivity.allNetworks.mapNotNull { network ->
            if(network == lost) return@mapNotNull null
            val caps=connectivity.getNetworkCapabilities(network) ?: return@mapNotNull null
            if(!caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN) || !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)) return@mapNotNull null
            org.localroute.android.core.PhysicalNetworkSelection.Candidate(network,caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED))
        }
        return org.localroute.android.core.PhysicalNetworkSelection.choose(candidates,connectivity.activeNetwork,lastNetwork)
    }
    private fun networkChanged(lost: android.net.Network? = null) { lifecycleScope.launch {
        val next = physicalNetwork(lost)
        val default = connectivity.activeNetwork
        if(next != lastNetwork || default != lastDefaultNetwork) {
            lastNetwork=next
            lastDefaultNetwork=default
            if(ownsProxy && next != null) reconnect()
            else if(ownsProxy) { generation++; TelegramProxyRuntime.checked("Нет подключения к интернету. Прокси ждёт сеть.",false) }
        }
    } }
    override fun onCreate() {
        super.onCreate()
        lastNetwork = physicalNetwork()
        lastDefaultNetwork = connectivity.activeNetwork
        connectivity.registerDefaultNetworkCallback(defaultNetworkCallback)
        connectivity.registerNetworkCallback(android.net.NetworkRequest.Builder()
            .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(),networkCallback)
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "Telegram-прокси", NotificationManager.IMPORTANCE_LOW))
        lifecycleScope.launch {
            TelegramProxyRuntime.state.collect { state ->
                if (ownsProxy && state.phase in setOf(TelegramProxyPhase.ERROR, TelegramProxyPhase.STOPPED)) stopSelf()
                if (ownsProxy && reconnectJob?.isActive != true && state.phase == TelegramProxyPhase.LISTENING && state.verified == null && !state.checking) checkConnection()
            }
        }

    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            STOP -> stopSelf()
            CHECK -> checkConnection()
            RECONNECT -> reconnect()
            START -> if (!ownsProxy && reconnectJob?.isActive != true) {
                launchProxy()
            }
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }
    private fun reconnect() {
        if (!ownsProxy || reconnectJob?.isActive == true) return
        generation++
        ownsProxy = false
        checkJob?.cancel()
        runCatching { NativeProxy.nativeStop() }
        reconnectJob = lifecycleScope.launch { delay(500); reconnectJob = null; launchProxy() }
    }
    private fun launchProxy() {
        generation++
        TelegramProxyRuntime.starting()
        showNotification()
        ownsProxy = true
        lastNetwork = physicalNetwork()
        lastDefaultNetwork = connectivity.activeNetwork
        val externalVpn = connectivity.getNetworkCapabilities(lastDefaultNetwork)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
        org.localroute.android.core.DiagnosticJournal.record("TG/ROUTE", "Сеть Android: ${if (externalVpn) "VPN" else "обычная"}; транспорт медиа: WebSocket; прямой WS + CF")
        runCatching { NativeProxy.nativeStart(TelegramProxySettings(this).arguments()) }.fold(
            { error -> if (error != null) { TelegramProxyRuntime.failed(error); stopSelf() } },
            { error -> TelegramProxyRuntime.failed(error.message ?: "Не удалось загрузить ядро Telegram"); stopSelf() })
    }
    private fun checkConnection() {
        if (!ownsProxy || checkJob?.isActive == true || TelegramProxyRuntime.state.value.phase != TelegramProxyPhase.LISTENING) return
        val currentGeneration = generation
        TelegramProxyRuntime.checking()
        checkJob = lifecycleScope.launch(Dispatchers.IO) {
            val secret = TelegramProxySettings(this@TelegramProxyService).secret()
            var success = false
            for (dc in listOf(2, 4)) {
                ensureActive()
                if (currentGeneration != generation) return@launch
                val result = runCatching { TelegramMtprotoProbe.check(secret, port = TelegramProxySettings(this@TelegramProxyService).port(), dc = dc, timeout = 22000) }
                TelegramProxyRuntime.log("Проверка DC$dc ${TelegramProxySettings.routeLabel()}: " +
                    result.fold({ "ответ MTProto получен" }, { "${it.javaClass.simpleName}: ${it.message ?: "нет ответа"}" }))
                if (result.isSuccess) {
                    success = true
                    break
                }
            }
            if (currentGeneration == generation && TelegramProxyRuntime.state.value.phase == TelegramProxyPhase.LISTENING) {
                val route = TelegramProxySettings.routeLabel()
                TelegramProxyRuntime.checked(if (success) "Тестовый узел Telegram ответил $route. Теперь подключите прокси в Telegram и проверьте сообщения: тест не проверяет ваш аккаунт и звонки."
                    else "Telegram не ответил $route. Попробуйте переподключить прокси или сменить сеть. Подробности — в журнале.", success)
            }
        }
    }
    private fun showNotification() {
        val open = PendingIntent.getActivity(this, 20, Intent(this, MainActivity::class.java).putExtra("open_tab", 1), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 21, Intent(this, TelegramProxyService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_local_route)
            .setContentTitle("Local Route · TG Proxy").setContentText("Локальный Telegram-прокси включён")
            .setContentIntent(open).setOngoing(true).addAction(0, "Остановить", stop).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(18, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(18, notification)
    }
    override fun onDestroy() {
        runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
        generation++
        reconnectJob?.cancel()
        checkJob?.cancel()
        runCatching { connectivity.unregisterNetworkCallback(defaultNetworkCallback) }
        if (ownsProxy) runCatching { NativeProxy.nativeStop() }
        ownsProxy = false
        TelegramProxyRuntime.stopped()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
