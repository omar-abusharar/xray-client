package com.oabsh.xrayclient

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.io.File

/**
 * The VPN tunnel.
 *
 * Architecture (verified against libv2ray's Go source, not assumed):
 *
 *   VpnService.establish() -> ParcelFileDescriptor -> .fd
 *   CoreController.startLoop(configJson, tunFd)
 *       -> sets env "xray.tun.fd"
 *       -> Xray-core reads the TUN device itself
 *
 * There is deliberately NO tun2socks / hev-socks5-tunnel here. The core consumes the TUN
 * fd directly; the signature is StartLoop(configContent string, tunFd int32), where a fd of
 * 0 means "no TUN" (proxy-only mode).
 *
 * This runs as a foreground service. Without that, Android — and ColorOS especially —
 * kills the process once the app leaves the screen, and the tunnel dies with it.
 */
class XrayVpnService : VpnService() {

    companion object {
        private const val TAG = "XrayVpnService"
        const val ACTION_START = "com.oabsh.xrayclient.START"
        const val ACTION_STOP = "com.oabsh.xrayclient.STOP"

        private const val CHANNEL_ID = "vpn_status"
        private const val NOTIFICATION_ID = 1

        @Volatile
        var isRunning: Boolean = false
            private set

        /**
         * Which profile the live tunnel is actually using.
         *
         * Not the same thing as the stored selection: the user can change the selection
         * while connected, and the tunnel keeps running whatever it started with. The UI
         * must show this, or it will confidently display the wrong server.
         */
        @Volatile
        var activeProfileName: String? = null
            private set
    }

    private var tunInterface: ParcelFileDescriptor? = null
    private var controller: CoreController? = null

    /** Core lifecycle callbacks. All three must return Long. */
    private val callbackHandler = object : CoreCallbackHandler {
        override fun startup(): Long {
            Log.i(TAG, "core startup")
            return 0
        }

        override fun shutdown(): Long {
            Log.i(TAG, "core shutdown")
            return 0
        }

        override fun onEmitStatus(code: Long, message: String?): Long {
            Log.i(TAG, "core status $code: $message")
            return 0
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTunnel()
                return START_NOT_STICKY
            }
            else -> startTunnel()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopTunnel()
        super.onDestroy()
    }

    /** Android calls this when the user revokes VPN permission from system settings. */
    override fun onRevoke() {
        Log.w(TAG, "VPN permission revoked by user")
        stopTunnel()
        super.onRevoke()
    }

    private fun startTunnel() {
        if (isRunning) {
            Log.w(TAG, "already running, ignoring start")
            return
        }
        val profile = ProfileStore(this).selected()
        if (profile == null || !profile.isUsable) {
            Log.e(TAG, "no usable profile - redeem an access code first")
            stopSelf()
            return
        }

        // Go foreground before establishing. Android gives a service only a few seconds
        // after startService() before it kills it for not posting a notification.
        startForeground(NOTIFICATION_ID, buildNotification(profile, connected = false))

        try {
            val fd = establishTun(profile) ?: run {
                Log.e(TAG, "establish() returned null - no VPN permission?")
                stopTunnel()
                return
            }

            // Xray needs geoip.dat / geosite.dat on disk. They ship inside the AAR as assets,
            // so copy them out to filesDir on first run and point the core env at that dir.
            val assetDir = prepareAssets()
            Libv2ray.initCoreEnv(assetDir, "")

            val config = XrayConfig.build(profile)
            val ctrl = Libv2ray.newCoreController(callbackHandler)
            ctrl.startLoop(config, fd)

            controller = ctrl
            isRunning = true
            activeProfileName = profile.name
            updateNotification(profile, connected = true)
            Log.i(TAG, "tunnel up (fd=$fd, mtu=${profile.mtu})")
        } catch (e: Exception) {
            Log.e(TAG, "failed to start tunnel", e)
            stopTunnel()
        }
    }

    private fun establishTun(profile: Profile): Int? {
        val builder = Builder()
            .setSession(profile.name)
            .setMtu(profile.mtu)
            .addAddress(XrayConfig.TUN_ADDRESS, XrayConfig.TUN_PREFIX)
            .addRoute("0.0.0.0", 0)
            .addDnsServer(profile.dns)

        // Critical: exclude ourselves from the tunnel. Without this, the core's own
        // connection to the server would be routed back into the TUN it is reading from,
        // and nothing would ever leave the device.
        try {
            builder.addDisallowedApplication(packageName)
        } catch (e: Exception) {
            Log.w(TAG, "could not exclude self from VPN", e)
        }

        builder.setConfigureIntent(contentIntent())

        val pfd = builder.establish() ?: return null
        tunInterface = pfd
        return pfd.fd
    }

    /** Copies geoip.dat / geosite.dat out of the APK assets into filesDir. */
    private fun prepareAssets(): String {
        val dir = filesDir
        listOf("geoip.dat", "geosite.dat").forEach { name ->
            val out = File(dir, name)
            if (!out.exists() || out.length() == 0L) {
                try {
                    assets.open(name).use { input ->
                        out.outputStream().use { output -> input.copyTo(output) }
                    }
                    Log.i(TAG, "extracted $name (${out.length()} bytes)")
                } catch (e: Exception) {
                    Log.w(TAG, "could not extract $name", e)
                }
            }
        }
        return dir.absolutePath
    }

    private fun stopTunnel() {
        try {
            controller?.stopLoop()
        } catch (e: Exception) {
            Log.w(TAG, "stopLoop failed", e)
        }
        controller = null

        try {
            tunInterface?.close()
        } catch (e: Exception) {
            Log.w(TAG, "closing TUN failed", e)
        }
        tunInterface = null

        isRunning = false
        activeProfileName = null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
        Log.i(TAG, "tunnel down")
    }

    // ---- notification ----

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.channel_name),
                NotificationManager.IMPORTANCE_LOW // no sound; it's a persistent status
            ).apply { setShowBadge(false) }
            getSystemService(NotificationManager::class.java)
                ?.createNotificationChannel(channel)
        }
    }

    private fun contentIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun buildNotification(profile: Profile, connected: Boolean): Notification {
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, XrayVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(if (connected) R.string.status_connected else R.string.status_connecting))
            .setContentText("${profile.address}:${profile.port}")
            .setSmallIcon(R.drawable.ic_vpn_notification)
            .setContentIntent(contentIntent())
            .addAction(0, getString(R.string.disconnect), stopIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateNotification(profile: Profile, connected: Boolean) {
        getSystemService(NotificationManager::class.java)
            ?.notify(NOTIFICATION_ID, buildNotification(profile, connected))
    }
}
