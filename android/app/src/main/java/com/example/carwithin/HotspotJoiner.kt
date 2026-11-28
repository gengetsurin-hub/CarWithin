package com.example.carwithin

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Handler
import android.os.Looper
import java.net.Inet4Address
import java.net.InetAddress

/**
 * 让手机加入仪表自己开的热点（625X 是 KY_ADV_* 普通 AP，不是 Wi-Fi Direct）。
 *
 * 优先复用已经连上的 192.168.4.x 网络；否则用 WifiNetworkSpecifier 发起
 * 应用专属连接，系统可能弹出「是否加入网络」确认框。拿到 [Network] 之后，
 * 调用方必须把 EYLink 的 socket 绑到这张网络上（network.bindSocket）。
 */
class HotspotJoiner(
    private val context: Context,
    private val log: (String) -> Unit,
) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var callback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var joined: Network? = null

    fun current(): Network? = joined ?: findDashNetwork()

    /** 已连接的 192.168.4.x Wi-Fi（手机在系统设置里手动连上的情况）。 */
    fun findDashNetwork(): Network? {
        val cm = connectivity ?: return null
        for (network in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(network) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
            val link = cm.getLinkProperties(network) ?: continue
            for (addr: LinkAddress in link.linkAddresses) {
                val ip: InetAddress = addr.address
                if (ip is Inet4Address && ip.hostAddress?.startsWith("192.168.4.") == true) {
                    return network
                }
            }
        }
        return null
    }

    fun join(
        ssid: String,
        password: String,
        timeoutMs: Int = 20_000,
        onReady: (Network) -> Unit,
        onFailed: (String) -> Unit,
    ) {
        findDashNetwork()?.let {
            log("已在本机 192.168.4.x Wi-Fi 上，直接使用现有网络")
            joined = it
            onReady(it)
            return
        }
        if (ssid.isBlank()) {
            onFailed("未填写仪表 Wi-Fi 名称")
            return
        }
        val cm = connectivity
        if (cm == null) {
            onFailed("系统没有 ConnectivityManager")
            return
        }
        release()
        val builder = WifiNetworkSpecifier.Builder().setSsid(ssid)
        if (password.isNotBlank()) builder.setWpa2Passphrase(password)
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .setNetworkSpecifier(builder.build())
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                joined = network
                log("已加入仪表 Wi-Fi：$ssid")
                main.post { onReady(network) }
            }

            override fun onUnavailable() {
                log("系统未允许加入 $ssid（可能被拒绝或超时）")
                main.post { onFailed("未能加入 $ssid，请在系统 Wi-Fi 设置里手动连接仪表热点后重试") }
            }

            override fun onLost(network: Network) {
                if (joined == network) joined = null
                log("仪表 Wi-Fi 已断开：$ssid")
            }
        }
        callback = cb
        main.post {
            try {
                cm.requestNetwork(request, cb, timeoutMs)
                log("正在加入仪表 Wi-Fi：$ssid")
            } catch (error: Exception) {
                log("加入仪表 Wi-Fi 失败：" + error.message)
                onFailed("加入 Wi-Fi 失败：" + error.message)
            }
        }
    }

    fun release() {
        val cb = callback ?: return
        callback = null
        runCatching { connectivity?.unregisterNetworkCallback(cb) }
        joined = null
    }
}
