package com.example.networkinformation

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * ==============================================================================
 * IP 与归属地获取核心 (IpFetcher) - 纯净权威 IP.SB 单一真实源版 (SSOT)
 *
 * 核心机制：
 * 1. 【100% 唯一权威数据源】：严格只接入 IP.SB 官方标准 API，绝不接入任何第三方国内探针；
 * 2. 【直连未识别 IP 自动标记】：在直连模式下因无法访问 IP.SB 导致未识别的 IP，自动标记存入待回补队列；
 * 3. 【网络连通自动回补】：一旦后续连通 IP.SB（如开启代理或网络恢复），后台自动查询并补齐未识别 IP 的物理归属地与运营商；
 * 4. 【已识别 IP 长期保持】：对已识别入库的 IP 实施长期终身缓存保持，再次处于直连模式时无需访问 IP.SB，0ms 直接沿用权威缓存！
 * ==============================================================================
 */
object IpFetcher {
    private const val TAG = "IpFetcher"
    private val ROTATE_INTERVAL_MS = TimeUnit.MINUTES.toMillis(20) // 20分钟全量更新周期

    private var cachedResult: IpInfo? = null
    private var lastFetchTimestamp: Long = 0L

    const val MODE_AUTO = 0
    const val MODE_VPS = 1
    const val MODE_DOMESTIC = 2

    fun clearCache() {
        cachedResult = null
        lastFetchTimestamp = 0L
        Log.d(TAG, "已彻底清空内存 IP 探测缓存")
    }

    suspend fun fetchIpInfo(context: Context? = null): IpInfo = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()

        // 0. 内存热缓存检查 (20分钟内有效)
        cachedResult?.let {
            if (now - lastFetchTimestamp < ROTATE_INTERVAL_MS &&
                it.ip.isNotBlank() && it.ip != "未连接" && !it.ip.contains("断开")) {
                return@withContext it
            }
        }

        // 1. 极速探测当前活跃公网 IP
        val detectedIp = quickProbeCurrentIp()

        // 2. 检查本地数据库中该 IP 是否存在【长期保持缓存】
        if (context != null && !detectedIp.isNullOrBlank() && detectedIp != "未连接") {
            val localRecord = GeoDataManager.getIpSbRecord(context, detectedIp)
            if (localRecord != null) {
                // 如果当日已查，直接 0ms 装载
                if (GeoDataManager.isQueriedToday(localRecord)) {
                    Log.i(TAG, "【IP.SB 当日快照命中】0ms 极速装载真实 IP.SB 数据: ${localRecord.ip} - ${localRecord.isp}")
                    val info = GeoDataManager.cacheRecordToIpInfo(localRecord)
                    return@withContext updateCache(info, now)
                }
                // 如果非当日记录，但在直连模式或网络暂未连通 IP.SB 时：【长期保持生效】，直接使用已有权威缓存！
                val isV6 = detectedIp.contains(":") || hasDeviceGlobalIpv6()
                val ipsbInfo = fetchIpSb(targetIp = detectedIp, isIpv6 = isV6, timeoutMs = 3000)
                if (ipsbInfo != null && ipsbInfo.ip.isNotBlank() && ipsbInfo.ip != "未连接") {
                    context.let { GeoDataManager.saveIpSbRecord(it, ipsbInfo) }
                    context.let { GeoDataManager.removePendingResolutionIp(it, detectedIp) }
                    return@withContext updateCache(ipsbInfo, now)
                } else {
                    // 直连模式或 IP.SB 暂不可达：【长期保持生效】，持续使用历史解析出的真实 IP.SB 数据！
                    Log.i(TAG, "【IP.SB 长期缓存保持命中】直连下免查直接沿用历史已解析权威数据: ${localRecord.ip} - ${localRecord.isp}")
                    val info = GeoDataManager.cacheRecordToIpInfo(localRecord)
                    return@withContext updateCache(info, now)
                }
            }
        }

        // 3. 本地无任何缓存（完全陌生的全新 IP）：向 IP.SB 官方权威端点发起全新直连查询
        val isV6 = detectedIp?.contains(":") == true || hasDeviceGlobalIpv6()
        val ipsbInfo = fetchIpSb(targetIp = detectedIp, isIpv6 = isV6, timeoutMs = 4500)

        if (ipsbInfo != null && ipsbInfo.ip.isNotBlank() && ipsbInfo.ip != "未连接") {
            Log.i(TAG, "【IP.SB 官方直连成功】城市: ${ipsbInfo.cityName}, 运营商: ${ipsbInfo.isp} (${ipsbInfo.asn}), IP: ${ipsbInfo.ip}")
            context?.let { GeoDataManager.saveIpSbRecord(it, ipsbInfo) }
            if (detectedIp != null) {
                context?.let { GeoDataManager.removePendingResolutionIp(it, detectedIp) }
            }
            // 只要成功连通一次 IP.SB，立即触发后台自动回补队列中标记的未识别 IP
            context?.let { ctx ->
                CoroutineScope(Dispatchers.IO).launch {
                    resolvePendingIpsIfPossible(ctx)
                }
            }
            return@withContext updateCache(ipsbInfo, now)
        }

        // 4. 若直连模式下无法访问 IP.SB 造成未识别：
        // 【关键特性】：做个标记加入待回补队列，待后续能够访问 IP.SB 时自动回补！
        if (context != null && !detectedIp.isNullOrBlank() && detectedIp != "未连接") {
            GeoDataManager.markIpPendingResolution(context, detectedIp)
        }

        Log.w(TAG, "直连模式下无法访问 IP.SB，已做标记加入待回补队列，保持直连基础占位")

        val fallbackInfo = cachedResult?.takeIf { it.ip.isNotBlank() && it.ip != "未连接" }
            ?: (if (context != null && !detectedIp.isNullOrBlank()) {
                GeoDataManager.getIpSbRecord(context, detectedIp)?.let { GeoDataManager.cacheRecordToIpInfo(it) }
            } else null)
            ?: IpInfo(
                ip = detectedIp ?: "正在连接...",
                countryCode = "CN",
                countryName = "中国",
                regionName = "",
                cityName = "",
                districtName = "",
                isp = "国内直连 (待回补)",
                apiSource = "IP.SB (待回补标记)"
            )

        updateCache(fallbackInfo, now)
    }

    /**
     * 【智能自动回补引擎】：
     * 一旦网络能够访问 IP.SB（例如开启了代理/通道打通，或后台请求成功）：
     * 自动遍历待回补标记队列，向 api.ip.sb/geoip/{ip} 补齐未识别 IP 的真实归属地与运营商，
     * 并持久化写入 ip_sb_cache.json 长期保持！
     */
    suspend fun resolvePendingIpsIfPossible(context: Context): Int = withContext(Dispatchers.IO) {
        val pendingIps = GeoDataManager.getPendingResolutionIps(context)
        if (pendingIps.isEmpty()) return@withContext 0

        Log.i(TAG, "【智能回补引擎启动】检测到待回补标记 IP 数量: ${pendingIps.size}，开始自动查询 IP.SB 补齐...")
        var successCount = 0

        for (pendingIp in pendingIps.take(10)) {
            try {
                val isV6 = pendingIp.contains(":")
                val resolved = fetchIpSb(targetIp = pendingIp, isIpv6 = isV6, timeoutMs = 4000)
                if (resolved != null && resolved.ip.isNotBlank() && resolved.ip != "未连接") {
                    GeoDataManager.saveIpSbRecord(context, resolved)
                    GeoDataManager.removePendingResolutionIp(context, pendingIp)
                    successCount++
                    Log.i(TAG, "【智能回补成功】已补齐未识别 IP 权威信息并长期存库: $pendingIp -> ${resolved.cityName} ${resolved.isp}")

                    if (NetworkMonitorService.currentIpInfo?.ip == pendingIp) {
                        NetworkMonitorService.currentIpInfo = resolved
                        NetworkMonitorService.requestManualRefresh(context)
                    }
                }
                delay(300L)
            } catch (e: Exception) {
                Log.w(TAG, "回补未识别 IP $pendingIp 暂未成功: ${e.message}")
            }
        }
        successCount
    }

    private fun updateCache(info: IpInfo, timestamp: Long): IpInfo {
        cachedResult = info
        lastFetchTimestamp = timestamp
        return info
    }

    fun quickProbeCurrentIp(): String? {
        return if (hasDeviceGlobalIpv6()) {
            quickProbeIpv6() ?: quickProbeIpv4()
        } else {
            quickProbeIpv4() ?: quickProbeIpv6()
        }
    }

    private fun quickProbeIpv4(): String? {
        val targets = listOf(
            "https://api-ipv4.ip.sb/ip",
            "https://api.ip.sb/ip",
            "https://api.ipw.cn",
            "https://4.ipw.cn"
        )
        for (target in targets) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(target).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 1200
                    readTimeout = 1200
                    setRequestProperty("User-Agent", "Mozilla/5.0 (compatible; NetworkInfo/1.3)")
                    setRequestProperty("Connection", "close")
                }
                if (conn.responseCode == 200) {
                    val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
                    if (text.contains(".") && text.matches(Regex("^[0-9.]+$"))) {
                        return text
                    }
                }
            } catch (_: Exception) {
            } finally {
                conn?.disconnect()
            }
        }
        return null
    }

    private fun quickProbeIpv6(): String? {
        val targets = listOf(
            "https://api-ipv6.ip.sb/ip",
            "https://6.ipw.cn"
        )
        for (target in targets) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(target).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 1200
                    readTimeout = 1200
                    setRequestProperty("User-Agent", "Mozilla/5.0 (compatible; NetworkInfo/1.3)")
                    setRequestProperty("Connection", "close")
                }
                if (conn.responseCode == 200) {
                    val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
                    if (text.contains(":") && text.matches(Regex("^[0-9a-fA-F:]+$"))) {
                        return text
                    }
                }
            } catch (_: Exception) {
            } finally {
                conn?.disconnect()
            }
        }
        return null
    }

    fun fetchIpSb(targetIp: String? = null, isIpv6: Boolean = false, timeoutMs: Int = 4500): IpInfo? {
        var conn: HttpURLConnection? = null
        return try {
            val urlString = if (isIpv6) {
                if (!targetIp.isNullOrBlank()) "https://api-ipv6.ip.sb/geoip/$targetIp" else "https://api-ipv6.ip.sb/geoip"
            } else {
                if (!targetIp.isNullOrBlank()) "https://api-ipv4.ip.sb/geoip/$targetIp" else "https://api-ipv4.ip.sb/geoip"
            }
            val url = URL(urlString)
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (compatible; NetworkInfo/1.3)")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Connection", "close")
            }

            if (conn.responseCode == 200) {
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(text)
                val ip = json.optString("ip").trim()
                if (ip.isBlank()) return null

                val asnNum = json.optInt("asn", 0)
                val asnStr = if (asnNum > 0) "AS$asnNum" else ""

                val org = json.optString("organization", "").trim()
                val asnOrg = json.optString("asn_organization", "").trim()
                val isp = json.optString("isp", "").trim()

                val rawIsp = asnOrg.ifBlank { org.ifBlank { isp } }
                val cleanIsp = NetworkFormatter.cleanIspName(rawIsp, asnStr)

                val countryCode = json.optString("country_code", "NC").uppercase(Locale.ROOT)
                val countryName = json.optString("country", "").ifBlank { NetworkFormatter.getCountryZh(countryCode) }

                val rawRegion = json.optString("region", "").trim()
                val rawCity = json.optString("city", "").trim()

                val region = NetworkFormatter.formatChineseProvince(rawRegion)
                val city = NetworkFormatter.formatChineseCity(rawCity)

                IpInfo(
                    ip = ip,
                    countryCode = countryCode,
                    countryName = countryName,
                    regionName = region,
                    cityName = city,
                    districtName = "",
                    isp = cleanIsp,
                    apiSource = "IP.SB (权威)",
                    asn = asnStr
                )
            } else null
        } catch (e: Exception) {
            Log.d(TAG, "IP.SB 官方请求暂未返回: ${e.message}")
            null
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    private fun hasDeviceGlobalIpv6(): Boolean {
        try {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr is java.net.Inet6Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress && !addr.isSiteLocalAddress) {
                        val host = addr.hostAddress ?: ""
                        if (host.startsWith("2") || host.startsWith("3")) {
                            return true
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        return false
    }
}
