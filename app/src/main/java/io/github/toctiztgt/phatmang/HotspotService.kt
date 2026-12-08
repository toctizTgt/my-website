package io.github.toctiztgt.phatmang

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager

/**
 * Keeps the Wi-Fi Direct group and the proxy alive. Stability comes from: foreground service,
 * wake + Wi-Fi locks, START_STICKY, and a watchdog that recreates the group or proxy if either dies.
 */
class HotspotService : Service(), WifiP2pManager.ChannelListener {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var p2p: WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var cm: ConnectivityManager? = null
    private var createdAt = 0L
    private var tick = 0

    private val cellularCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            Hub.cellularNetwork = network
        }

        override fun onLost(network: Network) {
            if (Hub.cellularNetwork == network) Hub.cellularNetwork = null
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        Hub.init(this)
        Hub.serviceOn = true
        Hub.status = "Đang khởi động…"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Phát mạng", NotificationManager.IMPORTANCE_LOW),
        )
        startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)

        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phatmang:proxy")
            .apply { setReferenceCounted(false); acquire() }
        @Suppress("DEPRECATION")
        wifiLock = applicationContext.getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "phatmang")
            .apply { setReferenceCounted(false); acquire() }

        Hub.startProxy()
        cm = getSystemService(ConnectivityManager::class.java)
        runCatching {
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm?.requestNetwork(req, cellularCallback)
        }
        p2p = getSystemService(WifiP2pManager::class.java)
        channel = p2p.initialize(this, mainLooper, this)
        // WIFI_P2P_STATE_CHANGED is sticky, so registering immediately tells us whether we can create the group.
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(receiver, filter)
        createGroup()
        main.postDelayed(ticker, TICK_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopSelf()
            ACTION_RESTART -> createGroup()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(receiver) }
        runCatching { cm?.unregisterNetworkCallback(cellularCallback) }
        Hub.cellularNetwork = null
        channel?.let { ch ->
            val done = object : WifiP2pManager.ActionListener {
                override fun onSuccess() = ch.close()
                override fun onFailure(reason: Int) = ch.close()
            }
            p2p.removeGroup(ch, done)
        }
        channel = null
        Hub.proxy.stop()
        Hub.running = false
        Hub.serviceOn = false
        Hub.p2pClients = 0
        Hub.actualSsid = ""
        Hub.actualPass = ""
        Hub.actualIp = Hub.GROUP_IP
        Hub.status = "Đã tắt"
        Hub.save()
        wake?.release()
        wifiLock?.release()
        super.onDestroy()
    }

    override fun onChannelDisconnected() {
        Hub.running = false
        Hub.status = "Mất kết nối Wi-Fi Direct, đang thử lại…"
        channel = p2p.initialize(this, mainLooper, this)
        createGroup()
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION ->
                    if (intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1) == WifiP2pManager.WIFI_P2P_STATE_ENABLED) {
                        ensureGroup()
                    } else {
                        Hub.running = false
                        Hub.status = "Wi-Fi đang tắt. Bật Wi-Fi để phát mạng."
                    }
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> refreshGroup()
            }
        }
    }

    private val retry = Runnable { createGroup() }

    private val ticker = object : Runnable {
        override fun run() {
            tick++
            if (Hub.overLimit()) {
                val nm = getSystemService(NotificationManager::class.java)
                val alert = Notification.Builder(this@HotspotService, CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("Đã tự tắt phát mạng")
                    .setContentText("Tổng lưu lượng đã đạt giới hạn ${fmtBytes(Hub.limitBytes())}.")
                    .setAutoCancel(true)
                    .build()
                nm.notify(LIMIT_NOTIFICATION_ID, alert)
                stopSelf()
                return
            }
            if (!Hub.proxy.alive) Hub.startProxy()
            if (tick % 3 == 0) refreshGroup()
            if (tick % 6 == 0) Hub.save()
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
            main.postDelayed(this, TICK_MS)
        }
    }

    private fun ensureGroup() {
        if (!Hub.running && System.currentTimeMillis() - createdAt > CREATE_TIMEOUT_MS) createGroup()
    }

    @SuppressLint("MissingPermission") // granted by MainActivity before the service is started
    private fun createGroup(forceBand: Int? = null) {
        val wifi = applicationContext.getSystemService(WifiManager::class.java)
        if (!wifi.isWifiEnabled) {
            Hub.running = false
            Hub.status = "Wi-Fi đang tắt. Hãy bật Wi-Fi để phát mạng."
            return
        }
        if (Build.VERSION.SDK_INT < 33) {
            val lm = getSystemService(LocationManager::class.java)
            if (!lm.isLocationEnabled) {
                Hub.running = false
                Hub.status = "Hãy bật Vị trí (GPS) để Android cho phép tạo Wi-Fi Direct."
                return
            }
        }
        val ch = channel ?: return
        main.removeCallbacks(retry)
        createdAt = System.currentTimeMillis()
        Hub.running = false
        Hub.status = "Đang tạo mạng…"
        val useBand = forceBand ?: Hub.band
        val config = try {
            WifiP2pConfig.Builder()
                .setNetworkName(Hub.ssid())
                .setPassphrase(Hub.wifiPass)
                .setGroupOperatingBand(useBand)
                .enablePersistentMode(false)
                .build()
        } catch (e: IllegalArgumentException) {
            Hub.status = "Tên hoặc mật khẩu Wi-Fi không hợp lệ."
            return
        }
        // Clear any pending discovery/stale group, then wait 400ms so the Wi-Fi HAL is not BUSY.
        p2p.stopPeerDiscovery(ch, null)
        p2p.cancelConnect(ch, null)
        p2p.removeGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { main.postDelayed({ create(ch, config, useBand) }, 400) }
            override fun onFailure(reason: Int) { main.postDelayed({ create(ch, config, useBand) }, 400) }
        })
    }

    @SuppressLint("MissingPermission")
    private fun create(ch: WifiP2pManager.Channel, config: WifiP2pConfig, useBand: Int) {
        try {
            p2p.createGroup(ch, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { main.postDelayed({ refreshGroup() }, 1200) }
                override fun onFailure(reason: Int) {
                    if (reason == WifiP2pManager.ERROR && useBand != WifiP2pConfig.GROUP_OWNER_BAND_2GHZ) {
                        // Some chips reject AUTO/5GHz; fall back to 2.4GHz automatically.
                        main.postDelayed({ createGroup(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ) }, 1000)
                    } else {
                        failed(reasonText(reason))
                    }
                }
            })
        } catch (e: SecurityException) {
            failed("thiếu quyền Wi-Fi Direct")
        }
    }

    private fun failed(why: String) {
        Hub.running = false
        Hub.status = "Không tạo được mạng ($why). Thử lại sau 5 giây…"
        createdAt = 0
        main.removeCallbacks(retry)
        main.postDelayed(retry, 5000)
    }

    @SuppressLint("MissingPermission")
    private fun refreshGroup() {
        val ch = channel ?: return
        try {
            p2p.requestGroupInfo(ch) { g ->
                if (g != null && g.isGroupOwner) {
                    Hub.running = true
                    Hub.p2pClients = g.clientList.size
                    Hub.actualSsid = g.networkName.orEmpty()
                    Hub.actualPass = g.passphrase.orEmpty()
                    Hub.status = "Đang phát"
                    p2p.requestConnectionInfo(ch) { info ->
                        info?.groupOwnerAddress?.hostAddress?.let { Hub.actualIp = it }
                    }
                } else {
                    if (Hub.running) Hub.status = "Mạng bị ngắt, đang tạo lại…"
                    Hub.running = false
                    Hub.p2pClients = 0
                    Hub.actualSsid = ""
                    Hub.actualPass = ""
                    ensureGroup()
                }
            }
        } catch (e: SecurityException) {
            failed("thiếu quyền Wi-Fi Direct")
        }
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this, 1, Intent(this, HotspotService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val devices = Hub.registry.devices.values
        val active = devices.count { it.active }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(if (Hub.running) Hub.displaySsid() else Hub.status)
            .setContentText("$active thiết bị đang dùng · tổng ${fmtBytes(devices.sumOf { it.total })}")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_stat), "Tắt", stop).build())
            .build()
    }

    companion object {
        const val ACTION_STOP = "stop"
        const val ACTION_RESTART = "restart"
        private const val CHANNEL = "hotspot"
        private const val NOTIFICATION_ID = 1
        private const val LIMIT_NOTIFICATION_ID = 2
        private const val TICK_MS = 5000L
        private const val CREATE_TIMEOUT_MS = 20_000L

        fun reasonText(r: Int) = when (r) {
            WifiP2pManager.P2P_UNSUPPORTED -> "máy không hỗ trợ Wi-Fi Direct"
            WifiP2pManager.BUSY -> "Wi-Fi đang bận — hãy tắt Điểm phát sóng hệ thống / Chia sẻ nhanh"
            WifiP2pManager.ERROR -> "lỗi hệ thống, thử tắt/bật Wi-Fi hoặc chọn băng tần 2.4 GHz"
            else -> "mã lỗi $r"
        }
    }
}
