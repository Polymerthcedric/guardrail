package dev.fidelco.guardrail

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.ConnectivityManager.NetworkCallback
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.util.Log
import androidx.core.app.ServiceCompat
import dev.fidelco.guardrail.core.DnsAction
import dev.fidelco.guardrail.core.DnsFilter
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

class DnsVpnService : VpnService() {

    @Volatile
    private var running = false
    @Volatile
    private var tunFd: ParcelFileDescriptor? = null
    private var upstreams: List<InetSocketAddress> = emptyList()
    private var reader: Thread? = null
    private var executor: ExecutorService? = null
    private var callbackRegistered = false
    private var callbackRegisteredAt = 0L
    private var lastRestartAt = 0L

    private val outputLock = Any()

    private val handler = Handler(Looper.getMainLooper())
    private val restartRunnable = Runnable { restartTunnel() }

    private val networkCallback = object : NetworkCallback() {
        override fun onAvailable(network: Network) = scheduleRestart()
        override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = scheduleRestart()
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            prefs().edit().putBoolean(BootReceiver.PREFS_VPN_WANTED, false).commit()
            prefs().edit().putBoolean(BootReceiver.PREFS_VPN_RUNNING, false).commit()
            unregisterNetworkCallback()
            teardown(removeForeground = true)
            requestTileUpdate()
            stopSelf()
            return START_NOT_STICKY
        }
        goForeground()
        if (running && tunFd != null) return START_STICKY
        running = true
        prefs().edit().putBoolean(BootReceiver.PREFS_VPN_WANTED, true).commit()
        start()
        if (running && tunFd != null) {
            registerNetworkCallback()
        }
        requestTileUpdate()
        return START_STICKY
    }

    private fun registerNetworkCallback() {
        if (callbackRegistered) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        try {
            cm.registerNetworkCallback(request, networkCallback)
            callbackRegistered = true
            callbackRegisteredAt = SystemClock.elapsedRealtime()
        } catch (e: Exception) {
            Log.w(TAG, "network callback failed: ${e.message}")
        }
    }

    private fun unregisterNetworkCallback() {
        if (!callbackRegistered) return
        callbackRegistered = false
        handler.removeCallbacks(restartRunnable)
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {
        }
    }

    private fun scheduleRestart() {
        if (!running) return
        val now = SystemClock.elapsedRealtime()
        if (now - callbackRegisteredAt < 2500) return
        if (now - lastRestartAt < 2000) return
        handler.removeCallbacks(restartRunnable)
        handler.postDelayed(restartRunnable, 1500)
    }

    private fun restartTunnel() {
        if (!running) return
        lastRestartAt = SystemClock.elapsedRealtime()
        Log.i(TAG, "network changed \u2014 re-establishing vpn")
        // Keep foreground active across restart so Android 12+/15 never kills us mid-swap.
        teardown(removeForeground = false)
        running = true
        goForeground()
        start()
        requestTileUpdate()
    }

    private fun goForeground() {
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceCompat.startForeground(
                    this,
                    1,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(1, notification)
            }
        } catch (e: Exception) {
            Log.w(TAG, "typed startForeground failed, retrying untyped: ${e.message}")
            try {
                startForeground(1, notification)
            } catch (e2: Exception) {
                Log.e(TAG, "startForeground failed: ${e2.message}")
            }
        }
    }

    private fun teardown(removeForeground: Boolean) {
        running = false
        isRunning = false
        prefs().edit().putBoolean(BootReceiver.PREFS_VPN_RUNNING, false).commit()
        val oldReader = reader
        reader = null
        oldReader?.interrupt()
        executor?.shutdownNow()
        executor = null
        try {
            tunFd?.close()
        } catch (_: Exception) {
        }
        tunFd = null
        if (removeForeground) {
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (_: Exception) {
            }
        }
    }

    override fun onDestroy() {
        unregisterNetworkCallback()
        handler.removeCallbacks(restartRunnable)
        teardown(removeForeground = true)
        requestTileUpdate()
        Log.i(TAG, "vpn stopped")
        super.onDestroy()
    }

    override fun onRevoke() {
        Log.w(TAG, "vpn revoked by system")
        prefs().edit().putBoolean(BootReceiver.PREFS_VPN_WANTED, false).commit()
        prefs().edit().putBoolean(BootReceiver.PREFS_VPN_RUNNING, false).commit()
        unregisterNetworkCallback()
        teardown(removeForeground = true)
        requestTileUpdate()
        stopSelf()
        super.onRevoke()
    }

    private fun start() {
        executor?.shutdownNow()
        executor = Executors.newFixedThreadPool(8)

        val underlay = resolverAddresses()
        val candidates = LinkedHashSet<InetSocketAddress>()
        for (addr in underlay) {
            candidates.add(InetSocketAddress(addr, DnsFilter.DNS_PORT))
        }
        for (host in PUBLIC_FALLBACK_RESOLVERS) {
            try {
                candidates.add(InetSocketAddress(InetAddress.getByName(host), DnsFilter.DNS_PORT))
            } catch (_: Exception) {
            }
        }
        upstreams = candidates.toList()

        val builder = Builder()
        builder.addAddress("10.1.10.1", 32)
        builder.addAddress("fd00:1:2:3::1", 128)
        val routed = LinkedHashSet<InetAddress>()
        for (u in upstreams) routed.add(u.address)
        for (host in PUBLIC_RESOLVERS) {
            try {
                routed.add(InetAddress.getByName(host))
            } catch (_: Exception) {
            }
        }
        for (addr in routed) {
            builder.addRoute(addr, if (addr.address.size == 4) 32 else 128)
        }
        for (u in upstreams.take(4)) {
            builder.addDnsServer(u.address)
        }
        builder.setMtu(1360)
        try {
            builder.addDisallowedApplication(packageName)
        } catch (_: SecurityException) {
        }

        val fd = try {
            builder.establish()
        } catch (e: Exception) {
            Log.e(TAG, "vpn establish threw: ${e.message}")
            null
        }
        if (fd == null) {
            Log.w(TAG, "vpn establish failed (not prepared or revoked)")
            running = false
            isRunning = false
            executor?.shutdownNow()
            executor = null
            prefs().edit().putBoolean(BootReceiver.PREFS_VPN_RUNNING, false).commit()
            requestTileUpdate()
            stopSelf()
            return
        }
        tunFd = fd
        isRunning = true
        prefs().edit().putBoolean(BootReceiver.PREFS_VPN_RUNNING, true).commit()
        Log.i(TAG, "vpn established upstreams=${upstreams.map { it.address.hostAddress }}")

        val input = FileInputStream(fd.fileDescriptor)
        val output = FileOutputStream(fd.fileDescriptor)

        reader = Thread {
            val buf = ByteArray(4096)
            while (running) {
                val n = try {
                    input.read(buf)
                } catch (_: Exception) {
                    break
                }
                if (n < 0) break
                if (n == 0) {
                    try {
                        Thread.sleep(10)
                    } catch (_: InterruptedException) {
                        break
                    }
                    continue
                }
                try {
                    handlePacket(buf, n, output)
                } catch (t: Throwable) {
                    Log.e(TAG, "packet error: ${t.message}")
                }
            }
            Log.i(TAG, "vpn reader exiting")
        }.apply { start() }
    }

    private fun writeToTun(output: FileOutputStream, packet: ByteArray) {
        if (packet.isEmpty() || !running) return
        synchronized(outputLock) {
            if (!running) return
            try {
                output.write(packet)
                output.flush()
            } catch (e: Exception) {
                if (running && Log.isLoggable(TAG, Log.DEBUG)) {
                    Log.d(TAG, "tun write failed: ${e.message}")
                }
            }
        }
    }

    private fun handlePacket(buf: ByteArray, n: Int, output: FileOutputStream) {
        val prefs = prefs()
        val filterActive = Blocked.shouldFilterDnsNow(prefs)
        val domains = if (filterActive) Blocked.customDomains(prefs) else emptySet()
        when (val action = DnsFilter.inspect(buf, n, filterActive, domains)) {
            DnsAction.Drop -> return
            is DnsAction.Reply -> {
                writeToTun(output, action.packet)
                if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "blocked ${action.domain}")
            }
            // Copy the request packet synchronously: the reader thread reuses `buf`.
            is DnsAction.Forward -> forwardQuery(buf.copyOf(n), action, output)
        }
    }

    private fun forwardQuery(request: ByteArray, action: DnsAction.Forward, output: FileOutputStream) {
        val exec = executor ?: return
        val targets = upstreams.take(3)
        if (targets.isEmpty()) {
            writeToTun(
                output,
                DnsFilter.servfailReply(request, action.ipLen, action.ver, action.question)
            )
            return
        }
        try {
            exec.execute {
                if (!running) return@execute
                var socket: DatagramSocket? = null
                var answered = false
                try {
                    val s = DatagramSocket()
                    socket = s
                    if (!protect(s)) {
                        Log.w(TAG, "protect() returned false for upstream socket")
                    }
                    s.soTimeout = 250
                    for (target in targets) {
                        if (!running) break
                        try {
                            s.send(DatagramPacket(action.payload, action.payload.size, target))
                        } catch (e: Exception) {
                            if (Log.isLoggable(TAG, Log.DEBUG)) {
                                Log.d(TAG, "send to ${target.address.hostAddress} failed: ${e.message}")
                            }
                        }
                    }
                    val targetAddresses = targets.mapTo(HashSet()) { it.address }
                    val deadline = SystemClock.elapsedRealtime() + 2500L
                    while (running && SystemClock.elapsedRealtime() < deadline) {
                        val remaining = deadline - SystemClock.elapsedRealtime()
                        if (remaining <= 0L) break
                        s.soTimeout = minOf(250L, remaining).toInt().coerceAtLeast(1)
                        val recv = ByteArray(8192)
                        val packet = DatagramPacket(recv, recv.size)
                        try {
                            s.receive(packet)
                        } catch (_: SocketTimeoutException) {
                            continue
                        } catch (_: Exception) {
                            break
                        }
                        if (packet.port != DnsFilter.DNS_PORT) continue
                        if (packet.address !in targetAddresses) continue
                        val data = packet.data.copyOf(packet.length)
                        if (DnsFilter.isMatchingReply(action.payload, data, action.question.section)) {
                            val reply = DnsFilter.forwardReply(request, action.ipLen, action.ver, data)
                            writeToTun(output, reply)
                            if (Log.isLoggable(TAG, Log.DEBUG)) {
                                Log.d(TAG, "forwarded ${action.domain} via ${packet.address.hostAddress}")
                            }
                            answered = true
                            break
                        }
                    }
                } catch (e: Exception) {
                    if (running && Log.isLoggable(TAG, Log.DEBUG)) {
                        Log.d(TAG, "forward ${action.domain} error: ${e.message}")
                    }
                } finally {
                    try {
                        socket?.close()
                    } catch (_: Exception) {
                    }
                }
                if (!answered && running) {
                    // Return SERVFAIL on upstream timeout/failure so clients don't hang.
                    writeToTun(
                        output,
                        DnsFilter.servfailReply(request, action.ipLen, action.ver, action.question)
                    )
                }
            }
        } catch (_: RejectedExecutionException) {
            // Executor is shutting down during teardown; drop quietly.
        }
    }

    @Suppress("DEPRECATION")
    private fun resolverAddresses(): List<InetAddress> {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val out = LinkedHashSet<InetAddress>()
        fun isUnderlay(network: Network): Boolean = try {
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        } catch (_: Exception) {
            false
        }
        try {
            cm.activeNetwork?.takeIf(::isUnderlay)?.let { active ->
                cm.getLinkProperties(active)?.dnsServers?.let { out.addAll(it) }
            }
        } catch (_: Exception) {
        }
        for (net in cm.allNetworks) {
            if (!isUnderlay(net)) continue
            try {
                cm.getLinkProperties(net)?.dnsServers?.let { out.addAll(it) }
            } catch (_: Exception) {
            }
        }
        return out.toList()
    }

    private fun requestTileUpdate() {
        runCatching {
            TileService.requestListeningState(this, ComponentName(this, DnsTileService::class.java))
        }
    }

    private fun prefs() =
        getSharedPreferences(Blocked.PREFS_NAME, Context.MODE_PRIVATE)

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.vpn_channel_name),
            NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val content = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(this, 0, content, PendingIntent.FLAG_IMMUTABLE)
        val subtitle = if (Blocked.dnsFollowSchedule(prefs())) {
            "Following focus schedule"
        } else {
            "Always filtering listed domains"
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.vpn_channel_name))
            .setContentText(subtitle)
            .setContentIntent(pi)
            .setSmallIcon(android.R.drawable.ic_secure)
            .build()
    }

    companion object {
        private const val TAG = "Guardrail"
        private const val CHANNEL_ID = "guardrail_vpn"
        const val ACTION_STOP = "dev.fidelco.guardrail.STOP_VPN"

        private val PUBLIC_FALLBACK_RESOLVERS = listOf("1.1.1.1", "8.8.8.8", "9.9.9.9")

        private val PUBLIC_RESOLVERS = listOf(
            "8.8.8.8", "8.8.4.4",
            "1.1.1.1", "1.0.0.1",
            "9.9.9.9", "149.112.112.112",
            "208.67.222.222", "208.67.220.220",
            "2001:4860:4860::8888", "2001:4860:4860::8844",
            "2606:4700:4700::1111", "2606:4700:4700::1001",
            "2620:fe::fe", "2620:fe::9"
        )

        @Volatile
        var isRunning: Boolean = false
            private set

        fun isActive(context: Context): Boolean {
            if (isRunning) return true
            return try {
                context.getSharedPreferences(Blocked.PREFS_NAME, Context.MODE_PRIVATE)
                    .getBoolean(BootReceiver.PREFS_VPN_RUNNING, false)
            } catch (_: Exception) {
                false
            }
        }
    }
}
