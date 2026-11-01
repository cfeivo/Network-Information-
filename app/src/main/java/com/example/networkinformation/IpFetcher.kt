package com.example.networkinformation

import android.content.Context
import android.telephony.TelephonyManager
import android.util.Log
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.NetworkInterface
import java.net.URL
import java.util.Locale
import java.util.concurrent.TimeUnit

object IpFetcher {
    private const val TAG = "IpFetcher"
    private val ROTATE_INTERVAL_MS = TimeUnit.SECONDS.toMillis(15)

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

    /**
     * 核心 IP 获取与本地持久化缓存双核引擎：
     * 1. 优先检索本地数据库文件夹下的 ip_sb_cache.json。若遇到相同 IP 且在 1 小时内，直接采用本地持久化快照 (0ms 极速响应，极大节省网络资源)；
     * 2. 若缓存满 1 小时，先返回快照避免 UI 等待，后台异步发起 IP.SB 网络比对更新；
     * 3. 无论 IPv4 还是 IPv6，无论是国内还是国外网络，网络探测 100% 优先采用 IP.SB（4000ms 超时保证）；
     * 4. 成功获取后，主动持久化保存至本地数据库文件夹 ip_sb_cache.json。
     */
    suspend fun fetchIpInfo(context: Context? = null): IpInfo = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()

        // 0. 内存热缓存检查
        cachedResult?.let {
            if (now - lastFetchTimestamp < ROTATE_INTERVAL_MS && it.ip.isNotBlank() && it.ip != "未连接" && !it.ip.contains("断开")) {
                return@withContext it
            }
        }

        context?.let { GeoDataManager.triggerBackgroundSync(it) }

        // 1. 【本地持久化缓存优先】：先探测出当前活跃 IP（极速 800ms 探测纯 IP 字符）
        val detectedIp = if (hasDeviceGlobalIpv6()) {
            quickProbeIpv6() ?: quickProbeIpv4()
        } else {
            quickProbeIpv4() ?: quickProbeIpv6()
        }

        if (context != null && !detectedIp.isNullOrBlank() && detectedIp != "未连接") {
            val localRecord = GeoDataManager.getIpSbRecord(context, detectedIp)
            if (localRecord != null) {
                // 如果在 1 小时内，100% 优先直接采用本地持久化数据，零网络耗时
                if (!GeoDataManager.isCacheExpired(localRecord)) {
                    Log.i(TAG, "【本地 IP.SB 缓存命中 (1小时内)】0ms 直接采用: ${localRecord.ip} -${localRecord.isp}")
                    val info = GeoDataManager.cacheRecordToIpInfo(localRecord)
                    return@withContext updateCache(info, now)
                } else {
                    // 满 1 小时：先返回本地快照防止卡顿，后台异步发起 1 小时网络对比
                    Log.i(TAG, "【本地 IP.SB 缓存满 1 小时】触发后台网络比对更新: ${localRecord.ip}")
                    CoroutineScope(Dispatchers.IO).launch {
                        val fresh = fetchIpSb(timeoutMs = 4000)
                        if (fresh != null && fresh.ip.isNotBlank()) {
                            GeoDataManager.saveIpSbRecord(context, fresh)
                        }
                    }
                    val info = GeoDataManager.cacheRecordToIpInfo(localRecord)
                    return@withContext updateCache(info, now)
                }
            }
        }

        // 2. 【IP.SB 100% 最高优先】：发起完整 IP.SB 查询 (4000ms 超时保证)
        val ipsbInfo = fetchIpSb(timeoutMs = 4000)
        if (ipsbInfo != null && ipsbInfo.ip.isNotBlank() && ipsbInfo.ip != "未连接") {
            Log.i(TAG, "【IP.SB 权威直连命中】精准识别: ${ipsbInfo.isp} (${ipsbInfo.asn}), IP:${ipsbInfo.ip}")
            context?.let { GeoDataManager.saveIpSbRecord(it, ipsbInfo) }
            val fused = fuseWithOfflineData(context, ipsbInfo)
            return@withContext updateCache(fused, now)
        }

        Log.w(TAG, "IP.SB 超时或未返回有效数据，降级启用备用多源与国内探针")

        // 3. 降级备用分支
        val prefs = context?.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        val routeMode = prefs?.getInt("route_mode", MODE_AUTO) ?: MODE_AUTO

        val fallbackResult = when (routeMode) {
            MODE_DOMESTIC -> fetchDomesticNode(context)
            MODE_VPS -> fetchOverseasExitNodeFallback() ?: fetchDomesticNode(context)
            else -> {
                val overseasDeferred = async { fetchOverseasExitNodeFallback() }
                val domesticDeferred = async { fetchDomesticNode(context) }

                val overseas = try { overseasDeferred.await() } catch (_: Exception) { null }
                if (overseas != null && overseas.countryCode != "CN" && overseas.countryCode != "NC") {
                    overseas
                } else {
                    val domestic = try { domesticDeferred.await() } catch (_: Exception) { null }
                    domestic ?: overseas
                }
            }
        } ?: fetchCloudflareTrace() ?: IpInfo(
            ip = "未连接",
            countryCode = "NC",
            countryName = "未连接",
            regionName = "",
            cityName = "",
            districtName = "",
            isp = "无网络连接",
            apiSource = "网络异常"
        )

        val finalInfo = fuseWithOfflineData(context, fallbackResult)
        if (finalInfo.ip.isNotBlank() && finalInfo.ip != "未连接") {
            context?.let { GeoDataManager.saveIpSbRecord(it, finalInfo) }
        }
        updateCache(finalInfo, now)
    }

    private fun updateCache(info: IpInfo, timestamp: Long): IpInfo {
        cachedResult = info
        lastFetchTimestamp = timestamp
        return info
    }

    private fun fuseWithOfflineData(context: Context?, raw: IpInfo): IpInfo {
        if (context == null || raw.ip.isBlank() || raw.ip == "未连接" || raw.ip.contains("断开")) {
            return raw
        }
        // 如果在线查询（如 IP.SB 权威直连）已经具有完整准确的 ASN 与运营商，直接采用，跳过离线库解析
        if (raw.asn.isNotBlank() && raw.isp.isNotBlank() && raw.isp != "未知运营商" && raw.isp != "网络节点" && raw.countryCode.isNotBlank()) {
            return raw
        }
        val offlineRes = GeoDataManager.lookupIp(context, raw.ip) ?: return raw
        return raw.copy(
            asn = raw.asn.ifBlank { offlineRes.asn },
            isp = if (raw.isp.isBlank() || raw.isp == "中国网络直连" || raw.isp == "未知运营商" || raw.isp == "网络节点") {
                NetworkFormatter.cleanIspName(offlineRes.org, offlineRes.asn)
            } else raw.isp,
            countryCode = raw.countryCode.ifBlank { offlineRes.countryCode }
        )
    }

    private fun quickProbeIpv4(): String? {
        val targets = listOf("https://api.ip.sb/ip", "https://api.ipw.cn")
        for (target in targets) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(target).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 800
                    readTimeout = 800
                    setRequestProperty("User-Agent", "curl/8.4.0")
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
        val targets = listOf("https://api-ipv6.ip.sb/ip", "https://6.ipw.cn")
        for (target in targets) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(target).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 800
                    readTimeout = 800
                    setRequestProperty("User-Agent", "curl/8.4.0")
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

    /* ==================== 1. IP.SB 核心通道 (100% 最高优先) ==================== */

    fun fetchIpSb(timeoutMs: Int = 4000): IpInfo? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://api.ip.sb/geoip")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "curl/8.4.0")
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

                // 核心：优先使用 asn_organization 与 organization，精准识别电信、联通
                val rawIsp = asnOrg.ifBlank { org.ifBlank { isp } }
                val cleanIsp = NetworkFormatter.cleanIspName(rawIsp, asnStr)

                val countryCode = json.optString("country_code", "NC").uppercase(Locale.ROOT)
                val countryName = json.optString("country", "").ifBlank { NetworkFormatter.getCountryZh(countryCode) }
                val region = NetworkFormatter.formatChineseProvince(json.optString("region", "").trim())
                val city = NetworkFormatter.formatChineseCity(json.optString("city", "").trim())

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
            Log.d(TAG, "IP.SB 请求暂未返回: ${e.message}")
            null
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    /* ==================== 2. 国内 IPv6 探测 (IP.SB 优先) ==================== */

    private suspend fun fetchDomesticNode(context: Context? = null): IpInfo? = coroutineScope {
        if (hasDeviceGlobalIpv6()) {
            val v6 = fetchDomesticIpv6(context)
            if (v6 != null) return@coroutineScope v6
        }

        val bilibiliDeferred = async { fetchBilibili() }
        val pconlineDeferred = async { fetchPconline() }
        val baiduDeferred = async { fetchBaidu() }
        val zxincDeferred = async { fetchZxinc() }

        val fastResult = bilibiliDeferred.await()
            ?: pconlineDeferred.await()
            ?: baiduDeferred.await()
            ?: zxincDeferred.await()
            ?: fetchSohu()
            ?: fetchIpipNet()

        if (fastResult != null) return@coroutineScope fastResult

        if (!hasDeviceGlobalIpv6()) {
            fetchDomesticIpv6(context)?.let { return@coroutineScope it }
        }

        null
    }

    private fun hasDeviceGlobalIpv6(): Boolean {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr is Inet6Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress && !addr.isSiteLocalAddress) {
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

    private fun fetchDomesticIpv6(context: Context? = null): IpInfo? {
        val ipv6Endpoints = listOf(
            "https://6.ipw.cn",
            "http://6.ipw.cn",
            "https://speed.neu6.edu.cn/getIP.php",
            "https://v6.ident.me",
            "https://api6.ipify.org"
        )

        for (endpoint in ipv6Endpoints) {
            var conn: HttpURLConnection? = null
            try {
                val url = URL(endpoint)
                conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 1500
                    readTimeout = 1500
                    setRequestProperty("User-Agent", "curl/8.0")
                    setRequestProperty("Connection", "close")
                }

                if (conn.responseCode == 200) {
                    val rawText = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
                    if (rawText.contains(":") && rawText.matches(Regex("^[0-9a-fA-F:]+$"))) {
                        return runBlocking { resolveDomesticIpv6Dynamic(rawText, context) }
                    }
                }
            } catch (_: Exception) {
            } finally {
                conn?.disconnect()
            }
        }
        return null
    }

    private suspend fun resolveDomesticIpv6Dynamic(ipv6: String, context: Context? = null): IpInfo = coroutineScope {
        // 优先尝试 IP.SB 的 IPv6 接口 (4000ms 超时)
        val ipsbResult = withContext(Dispatchers.IO) { queryIpSbIpv6(ipv6, timeoutMs = 4000) }
        if (ipsbResult != null && ipsbResult.isp.isNotBlank() && ipsbResult.isp != "网络节点" && ipsbResult.isp != "未知运营商") {
            Log.i(TAG, "【IPv6 IP.SB 优先命中】成功识别运营商: ${ipsbResult.isp} (${ipsbResult.asn})")
            val info = IpInfo(
                ip = ipv6,
                countryCode = "CN",
                countryName = "中国",
                regionName = ipsbResult.prov,
                cityName = ipsbResult.city,
                districtName = "",
                isp = ipsbResult.isp,
                apiSource = "IP.SB (权威)",
                asn = ipsbResult.asn
            )
            context?.let { GeoDataManager.saveIpSbRecord(it, info) }
            return@coroutineScope info
        }

        val candidates = mutableListOf<Triple<String, String, String>>()
        val sourcesUsed = mutableListOf<String>()

        var cellularIsp = ""
        try {
            context?.let { ctx ->
                val tm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                val simName = tm?.simOperatorName?.trim().orEmpty()
                val netName = tm?.networkOperatorName?.trim().orEmpty()
                val candidate = if (simName.isNotBlank()) simName else netName
                if (candidate.isNotBlank()) {
                    val trans = NetworkFormatter.cleanIspName(candidate)
                    if (trans != "网络节点" && trans != "未知运营商") {
                        cellularIsp = trans
                        sourcesUsed.add("基站硬件")
                    }
                }
            }
        } catch (_: Exception) {}

        var offlineAsn = ""
        var offlineIsp = ""
        context?.let { ctx ->
            GeoDataManager.lookupIp(ctx, ipv6)?.let { res ->
                offlineAsn = res.asn
                if (res.org.isNotBlank()) {
                    offlineIsp = NetworkFormatter.cleanIspName(res.org, res.asn)
                    sourcesUsed.add("离线库")
                }
            }
        }

        val pconlineDeferred = async { queryPconlineIpv6(ipv6) }
        val ipapiDeferred = async { queryIpApiIpv6(ipv6) }
        val zxincDeferred = async { queryZxincIpv6(ipv6) }

        var onlineAsn = ""
        var onlineIsp = ""

        val pconlineResult = try { pconlineDeferred.await() } catch (_: Exception) { null }
        if (pconlineResult != null) {
            if (onlineIsp.isBlank() && pconlineResult.isp.isNotBlank() && pconlineResult.isp != "网络节点") {
                onlineIsp = pconlineResult.isp
            }
            if (pconlineResult.prov.isNotBlank()) {
                candidates.add(Triple(pconlineResult.prov, pconlineResult.city, pconlineResult.isp))
                sourcesUsed.add("太平洋")
            }
        }

        val ipapiResult = try { ipapiDeferred.await() } catch (_: Exception) { null }
        if (ipapiResult != null) {
            if (onlineAsn.isBlank() && ipapiResult.asn.isNotBlank()) onlineAsn = ipapiResult.asn
            if (onlineIsp.isBlank() && ipapiResult.isp.isNotBlank() && ipapiResult.isp != "网络节点") {
                onlineIsp = ipapiResult.isp
            }
            if (ipapiResult.prov.isNotBlank()) {
                candidates.add(Triple(ipapiResult.prov, ipapiResult.city, ipapiResult.isp))
                sourcesUsed.add("IP-API")
            }
        }

        val zxincResult = try { zxincDeferred.await() } catch (_: Exception) { null }
        if (zxincResult != null && zxincResult.prov.isNotBlank()) {
            candidates.add(Triple(zxincResult.prov, zxincResult.city, zxincResult.isp))
            sourcesUsed.add("纯真")
        }

        val (topIsp, topAsn) = inferTopLevelIpv6Asn(ipv6)

        val finalIsp = when {
            cellularIsp.isNotBlank() && (cellularIsp == topIsp || topIsp == "中国互联网 IPv6") -> cellularIsp
            onlineIsp.isNotBlank() && onlineIsp != "未知运营商" && onlineIsp != "网络节点" -> onlineIsp
            offlineIsp.isNotBlank() && offlineIsp != "未知运营商" -> offlineIsp
            topIsp.isNotBlank() && topIsp != "中国互联网 IPv6" -> topIsp
            cellularIsp.isNotBlank() -> cellularIsp
            else -> "中国互联网 IPv6"
        }

        val finalAsn = onlineAsn.ifBlank { offlineAsn.ifBlank { topAsn } }

        val provVotes = candidates.map { it.first }.filter { it.isNotBlank() }
        val bestProv = provVotes.groupBy { it }.maxByOrNull { it.value.size }?.key ?: ""
        val matchingCandidate = candidates.firstOrNull { it.first == bestProv && it.second.isNotBlank() }
            ?: candidates.firstOrNull { it.first == bestProv }

        val finalProv = bestProv
        val finalCity = matchingCandidate?.second ?: ""

        val cleanSourceName = if (sourcesUsed.size >= 2) "动态融合 (${sourcesUsed.distinct().take(3).joinToString("+")})"
        else (sourcesUsed.firstOrNull() ?: "BGP自治域")

        IpInfo(
            ip = ipv6,
            countryCode = "CN",
            countryName = "中国",
            regionName = finalProv,
            cityName = finalCity,
            districtName = "",
            isp = finalIsp,
            apiSource = cleanSourceName,
            asn = finalAsn
        )
    }
    private data class Ipv6QueryResult(val prov: String, val city: String, val isp: String, val asn: String)

    private fun queryIpSbIpv6(ipv6: String, timeoutMs: Int = 4000): Ipv6QueryResult? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://api.ip.sb/geoip/$ipv6")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", "curl/8.4.0")
                setRequestProperty("Connection", "close")
            }
            if (conn.responseCode == 200) {
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(text)
                val asnNum = json.optInt("asn", 0)
                val asnStr = if (asnNum > 0) "AS$asnNum" else ""
                val rawIsp = json.optString("asn_organization").ifBlank { json.optString("isp") }
                val parsedIsp = NetworkFormatter.cleanIspName(rawIsp, asnStr)
                val reg = NetworkFormatter.formatChineseProvince(json.optString("region"))
                val cit = NetworkFormatter.formatChineseCity(json.optString("city"))
                Ipv6QueryResult(reg, cit, parsedIsp, asnStr)
            } else null
        } catch (_: Exception) { null } finally { conn?.disconnect() }
    }

    private fun queryPconlineIpv6(ipv6: String): Ipv6QueryResult? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("http://whois.pconline.com.cn/ipJson.jsp?ip=$ipv6&json=true")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 1800
                readTimeout = 1800
                setRequestProperty("User-Agent", "Mozilla/5.0")
                setRequestProperty("Connection", "close")
            }
            if (conn.responseCode == 200) {
                val reader = BufferedReader(InputStreamReader(conn.inputStream, "GBK"))
                val text = reader.use { it.readText() }
                val jsonStr = text.replace("ipJson(", "").replace(");", "").trim()
                val json = JSONObject(jsonStr)
                val prov = NetworkFormatter.formatChineseProvince(json.optString("pro").trim())
                val city = NetworkFormatter.formatChineseCity(json.optString("city").trim())
                val addr = json.optString("addr").trim()
                val isp = NetworkFormatter.cleanIspName(addr)
                Ipv6QueryResult(prov, city, isp, "")
            } else null
        } catch (_: Exception) { null } finally { conn?.disconnect() }
    }

    private fun queryIpApiIpv6(ipv6: String): Ipv6QueryResult? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("http://ip-api.com/json/$ipv6?lang=zh-CN&fields=status,query,country,regionName,city,isp,org,as")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 1800
                readTimeout = 1800
                setRequestProperty("User-Agent", "Mozilla/5.0")
                setRequestProperty("Connection", "close")
            }
            if (conn.responseCode == 200) {
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(text)
                if (json.optString("status") == "success") {
                    val rawAs = json.optString("as").trim()
                    val asnStr = if (rawAs.startsWith("AS", ignoreCase = true)) rawAs.substringBefore(" ").uppercase(Locale.ROOT) else ""
                    val isp = NetworkFormatter.cleanIspName(rawAs.ifBlank { json.optString("isp") }, asnStr)
                    val prov = NetworkFormatter.formatChineseProvince(json.optString("regionName").trim())
                    val city = NetworkFormatter.formatChineseCity(json.optString("city").trim())
                    Ipv6QueryResult(prov, city, isp, asnStr)
                } else null
            } else null
        } catch (_: Exception) { null } finally { conn?.disconnect() }
    }

    private fun queryZxincIpv6(ipv6: String): Ipv6QueryResult? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://ip.zxinc.org/api.php?type=json&ip=$ipv6")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 2000
                readTimeout = 2000
                setRequestProperty("User-Agent", "Mozilla/5.0")
                setRequestProperty("Connection", "close")
            }
            if (conn.responseCode == 200) {
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(text)
                if (json.optInt("code", -1) == 0) {
                    val data = json.optJSONObject("data")
                    if (data != null) {
                        val country = data.optString("country", "").trim()
                        val location = data.optString("location", "").trim()
                        val local = data.optString("local", "").trim()
                        val (prov, city, _) = NetworkFormatter.parseChineseLocation("$country $location $local")
                        val isp = NetworkFormatter.cleanIspName(location.ifBlank { local })
                        Ipv6QueryResult(prov, city, isp, "")
                    } else null
                } else null
            } else null
        } catch (_: Exception) { null } finally { conn?.disconnect() }
    }

    private fun inferTopLevelIpv6Asn(ipv6: String): Pair<String, String> {
        val lower = ipv6.lowercase(Locale.ROOT).trim()
        return when {
            lower.startsWith("240e:") -> Pair("中国电信", "AS4134")
            lower.startsWith("2409:") -> Pair("中国移动", "AS9808")
            lower.startsWith("2408:") -> Pair("中国联通", "AS4837")
            lower.startsWith("240a:") -> Pair("中国广电", "AS140340")
            lower.startsWith("2001:da8:") -> Pair("中国教育网 (CERNET)", "AS4538")
            lower.startsWith("2001:250:") -> Pair("中国科技网 (CSTNET)", "AS7497")
            lower.startsWith("2400:a480:") -> Pair("阿里云", "AS37963")
            lower.startsWith("2402:4e00:") -> Pair("腾讯云", "AS132203")
            lower.startsWith("2403:b400:") -> Pair("华为云", "AS55990")
            lower.startsWith("2400:da00:") -> Pair("百度云", "AS38365")
            else -> Pair("中国互联网 IPv6", "")
        }
    }

    /* ---------------- 3. 国内备用探测源 ---------------- */

    private fun fetchBilibili(): IpInfo? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://api.bilibili.com/x/web-interface/zone")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 1800
                readTimeout = 1800
                setRequestProperty("User-Agent", "Mozilla/5.0")
                setRequestProperty("Connection", "close")
            }
            if (conn.responseCode == 200) {
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(text)
                if (json.optInt("code", -1) == 0) {
                    val data = json.optJSONObject("data") ?: return null
                    val ip = data.optString("addr").ifBlank { data.optString("ip") }.trim()
                    if (ip.isBlank()) return null
                    IpInfo(
                        ip = ip,
                        countryCode = "CN",
                        countryName = data.optString("country", "中国").trim(),
                        regionName = NetworkFormatter.formatChineseProvince(data.optString("province", "").trim()),
                        cityName = NetworkFormatter.formatChineseCity(data.optString("city", "").trim()),
                        districtName = "",
                        isp = NetworkFormatter.cleanIspName(data.optString("isp", "").trim()),
                        apiSource = "Bilibili"
                    )
                } else null
            } else null
        } catch (_: Exception) { null } finally { conn?.disconnect() }
    }

    private fun fetchBaidu(): IpInfo? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://qifu-api.baidubce.com/ip/local/geo/v1/district")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 1800
                readTimeout = 1800
                setRequestProperty("User-Agent", "Mozilla/5.0")
                setRequestProperty("Connection", "close")
            }
            if (conn.responseCode == 200) {
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(text)
                if (json.optString("code") == "Success") {
                    val data = json.optJSONObject("data") ?: return null
                    val ip = data.optString("ip").trim()
                    if (ip.isBlank()) return null
                    IpInfo(
                        ip = ip,
                        countryCode = "CN",
                        countryName = "中国",
                        regionName = NetworkFormatter.formatChineseProvince(data.optString("prov", "").trim()),
                        cityName = NetworkFormatter.formatChineseCity(data.optString("city", "").trim()),
                        districtName = data.optString("district", "").trim(),
                        isp = NetworkFormatter.cleanIspName(data.optString("isp", "").trim()),
                        apiSource = "百度云"
                    )
                } else null
            } else null
        } catch (_: Exception) { null } finally { conn?.disconnect() }
    }

    private fun fetchPconline(): IpInfo? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("http://whois.pconline.com.cn/ipJson.jsp?json=true")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 1800
                readTimeout = 1800
                setRequestProperty("User-Agent", "Mozilla/5.0")
                setRequestProperty("Connection", "close")
            }
            if (conn.responseCode == 200) {
                val reader = BufferedReader(InputStreamReader(conn.inputStream, "GBK"))
                val text = reader.use { it.readText() }
                val jsonStr = text.replace("ipJson(", "").replace(");", "").trim()
                val json = JSONObject(jsonStr)
                val ip = json.optString("ip").trim()
                if (ip.isBlank()) return null
                IpInfo(
                    ip = ip,
                    countryCode = "CN",
                    countryName = "中国",
                    regionName = NetworkFormatter.formatChineseProvince(json.optString("pro", "").trim()),
                    cityName = NetworkFormatter.formatChineseCity(json.optString("city", "").trim()),
                    districtName = json.optString("region", "").trim(),
                    isp = NetworkFormatter.cleanIspName(json.optString("addr", "").trim()),
                    apiSource = "Pconline"
                )
            } else null
        } catch (_: Exception) { null } finally { conn?.disconnect() }
    }

    private fun fetchZxinc(): IpInfo? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://ip.zxinc.org/api.php?type=json")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 1800
                readTimeout = 1800
                setRequestProperty("User-Agent", "Mozilla/5.0")
                setRequestProperty("Connection", "close")
            }
            if (conn.responseCode == 200) {
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(text)
                if (json.optInt("code", -1) == 0) {
                    val data = json.optJSONObject("data") ?: return null
                    val ip = data.optString("myip").trim()
                    if (ip.isBlank()) return null
                    val (prov, city, dist) = NetworkFormatter.parseChineseLocation(
                        "${data.optString("country")} ${data.optString("location")} ${data.optString("local")}"
                    )
                    IpInfo(
                        ip = ip,
                        countryCode = "CN",
                        countryName = "中国",
                        regionName = prov,
                        cityName = city,
                        districtName = dist,
                        isp = NetworkFormatter.cleanIspName(data.optString("location").ifBlank { data.optString("local") }),
                        apiSource = "纯真"
                    )
                } else null
            } else null
        } catch (_: Exception) { null } finally { conn?.disconnect() }
    }

    private fun fetchSohu(): IpInfo? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://pv.sohu.com/cityjson?ie=utf-8")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 1800
                readTimeout = 1800
                setRequestProperty("User-Agent", "Mozilla/5.0")
                setRequestProperty("Connection", "close")
            }
            if (conn.responseCode == 200) {
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val jsonStr = text.substringAfter("var returnCitySN = ").substringBefore(";").trim()
                val json = JSONObject(jsonStr)
                val ip = json.optString("cip").trim()
                val cname = json.optString("cname").trim()
                if (ip.isBlank()) return null
                val (prov, city, _) = NetworkFormatter.parseChineseLocation(cname)
                val isp = NetworkFormatter.cleanIspName(cname)
                IpInfo(
                    ip = ip,
                    countryCode = "CN",
                    countryName = "中国",
                    regionName = prov,
                    cityName = city,
                    districtName = "",
                    isp = isp,
                    apiSource = "搜狐"
                )
            } else null
        } catch (_: Exception) { null } finally { conn?.disconnect() }
    }

    private fun fetchIpipNet(): IpInfo? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://myip.ipip.net/json")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 1800
                readTimeout = 1800
                setRequestProperty("User-Agent", "curl/8.0")
                setRequestProperty("Connection", "close")
            }
            if (conn.responseCode == 200) {
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(text)
                val data = json.optJSONObject("data") ?: return null
                val ip = data.optString("ip").trim()
                if (ip.isBlank()) return null
                val locArray = data.optJSONArray("location")
                val prov = locArray?.optString(1) ?: ""
                val city = locArray?.optString(2) ?: ""
                val isp = locArray?.optString(4) ?: ""
                IpInfo(
                    ip = ip,
                    countryCode = "CN",
                    countryName = "中国",
                    regionName = NetworkFormatter.formatChineseProvince(prov),
                    cityName = NetworkFormatter.formatChineseCity(city),
                    districtName = "",
                    isp = NetworkFormatter.cleanIspName(isp),
                    apiSource = "IPIP.net"
                )
            } else null
        } catch (_: Exception) { null } finally { conn?.disconnect() }
    }

    /* ---------------- 4. 海外备用节点探针 ---------------- */

    private suspend fun fetchOverseasExitNodeFallback(): IpInfo? = coroutineScope {
        val ipwhoisDeferred = async { fetchIpWhois() }
        val ipapiCoDeferred = async { fetchIpApiCo() }
        val ifconfigDeferred = async { fetchIfconfigCo() }

        ipwhoisDeferred.await()
            ?: ipapiCoDeferred.await()
            ?: ifconfigDeferred.await()
    }

    private fun fetchIpWhois(): IpInfo? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://ipwho.is/")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 2500
                readTimeout = 2500
                setRequestProperty("User-Agent", "curl/8.0")
                setRequestProperty("Connection", "close")
            }
            if (conn.responseCode == 200) {
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(text)
                if (json.optBoolean("success", false)) {
                    val ip = json.optString("ip").trim()
                    val countryCode = json.optString("country_code", "NC").uppercase(Locale.ROOT)
                    val connObj = json.optJSONObject("connection")
                    val asnNum = connObj?.optInt("asn", 0) ?: 0
                    val asnStr = if (asnNum > 0) "AS$asnNum" else ""
                    val isp = connObj?.optString("isp") ?: connObj?.optString("org") ?: ""
                    IpInfo(
                        ip = ip,
                        countryCode = countryCode,
                        countryName = json.optString("country").ifBlank { NetworkFormatter.getCountryZh(countryCode) },
                        regionName = json.optString("region"),
                        cityName = json.optString("city"),
                        districtName = "",
                        isp = NetworkFormatter.cleanIspName(isp, asnStr),
                        apiSource = "ipwho.is",
                        asn = asnStr
                    )
                } else null
            } else null
        } catch (_: Exception) { null } finally { conn?.disconnect() }
    }

    private fun fetchIpApiCo(): IpInfo? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://ipapi.co/json/")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 2500
                readTimeout = 2500
                setRequestProperty("User-Agent", "curl/8.0")
                setRequestProperty("Connection", "close")
            }
            if (conn.responseCode == 200) {
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(text)
                val ip = json.optString("ip").trim()
                if (ip.isBlank()) return null
                val countryCode = json.optString("country_code", "NC").uppercase(Locale.ROOT)
                val asnStr = json.optString("asn", "").uppercase(Locale.ROOT)
                val org = json.optString("org")
                IpInfo(
                    ip = ip,
                    countryCode = countryCode,
                    countryName = json.optString("country_name").ifBlank { NetworkFormatter.getCountryZh(countryCode) },
                    regionName = json.optString("region"),
                    cityName = json.optString("city"),
                    districtName = "",
                    isp = NetworkFormatter.cleanIspName(org, asnStr),
                    apiSource = "ipapi.co",
                    asn = asnStr
                )
            } else null
        } catch (_: Exception) { null } finally { conn?.disconnect() }
    }

    private fun fetchIfconfigCo(): IpInfo? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://ifconfig.co/json")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 2500
                readTimeout = 2500
                setRequestProperty("User-Agent", "curl/8.0")
                setRequestProperty("Connection", "close")
            }
            if (conn.responseCode == 200) {
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(text)
                val ip = json.optString("ip").trim()
                if (ip.isBlank()) return null
                val countryCode = json.optString("country_iso", "NC").uppercase(Locale.ROOT)
                val asnStr = json.optString("asn", "")
                val asnOrg = json.optString("asn_org")
                IpInfo(
                    ip = ip,
                    countryCode = countryCode,
                    countryName = json.optString("country").ifBlank { NetworkFormatter.getCountryZh(countryCode) },
                    regionName = json.optString("region_name"),
                    cityName = json.optString("city"),
                    districtName = "",
                    isp = NetworkFormatter.cleanIspName(asnOrg, asnStr),
                    apiSource = "ifconfig.co",
                    asn = asnStr
                )
            } else null
        } catch (_: Exception) { null } finally { conn?.disconnect() }
    }

    private fun fetchCloudflareTrace(): IpInfo? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://1.1.1.1/cdn-cgi/trace")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 2500
                readTimeout = 2500
                setRequestProperty("User-Agent", "curl/8.0")
                setRequestProperty("Connection", "close")
            }
            if (conn.responseCode == 200) {
                val lines = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readLines() }
                val map = lines.mapNotNull {
                    val parts = it.split("=", limit = 2)
                    if (parts.size == 2) parts[0].trim() to parts[1].trim() else null
                }.toMap()
                val ip = map["ip"] ?: return null
                val loc = map["loc"]?.uppercase(Locale.ROOT) ?: "NC"
                IpInfo(
                    ip = ip,
                    countryCode = loc,
                    countryName = NetworkFormatter.getCountryZh(loc),
                    regionName = "",
                    cityName = "",
                    districtName = "",
                    isp = "Cloudflare 边缘节点",
                    apiSource = "Cloudflare Trace"
                )
            } else null
        } catch (_: Exception) { null } finally { conn?.disconnect() }
    }
}
