package com.example.networkinformation

import android.content.Context
import android.util.Log
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets

/**
 * ==============================================================================
 * 离线数据源管理核心 (Route B 离线引擎)
 * 1. 包含 4 项核心离线规则库 (MMDB: geoip.metadb, ASN: GeoLite2-ASN.mmdb, GEOIP: geoip.dat, GEOSITE: geosite.dat)
 * 2. 本地数据库目录持久化缓存：ip_sb_cache.json
 *    - 严格只缓存通过 IP.SB 官方真实查询成功的 IP、ASN、地理位置、运营商、国旗等数据；
 *    - 对已识别入库的信息实施【长期保持机制】，直连模式下免查直接长期沿用；
 * 3. 待回补标记队列：pending_unresolved_ips.json
 *    - 记录直连模式下因无法访问 IP.SB 而未识别的公网 IP，待网络连通后自动回补入库。
 * ==============================================================================
 */
object GeoDataManager {

    private const val TAG = "GeoDataManager"
    private const val PREFS_NAME = "geo_offline_prefs"
    private const val KEY_LAST_SYNC_TIME = "last_sync_timestamp"
    private const val SYNC_INTERVAL_MS = 24 * 60 * 60 * 1000L // 24小时静默同步周期

    data class GeoResource(
        val id: String,
        val fileName: String,
        val originalUrl: String
    )

    val REQUIRED_FILES = listOf(
        GeoResource(
            id = "mmdb",
            fileName = "geoip.metadb",
            originalUrl = "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geoip.metadb"
        ),
        GeoResource(
            id = "asn",
            fileName = "GeoLite2-ASN.mmdb",
            originalUrl = "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/GeoLite2-ASN.mmdb"
        ),
        GeoResource(
            id = "geoip",
            fileName = "geoip.dat",
            originalUrl = "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geoip.dat"
        ),
        GeoResource(
            id = "geosite",
            fileName = "geosite.dat",
            originalUrl = "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geosite.dat"
        )
    )

    data class OfflineLookupResult(
        val asn: String,
        val org: String,
        val countryCode: String
    )

    data class IpSbCacheRecord(
        val ip: String,
        val asn: String,
        val countryCode: String,
        val countryName: String,
        val regionName: String,
        val cityName: String,
        val districtName: String,
        val isp: String,
        val org: String = "",
        val flagEmoji: String,
        val timestamp: Long
    )

    fun getGeoDir(context: Context): File {
        val dir = File(context.filesDir, "geo_databases")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    private val cacheLock = Any()

    fun clearIpSbCache(context: Context) {
        synchronized(cacheLock) {
            try {
                val cacheFile = File(getGeoDir(context), "ip_sb_cache.json")
                if (cacheFile.exists()) {
                    cacheFile.delete()
                    Log.i(TAG, "已彻底清除旧版/可能受污染的 IP.SB 暂存库文件")
                }
            } catch (_: Exception) {}
        }
    }

    fun saveIpSbRecord(context: Context, info: IpInfo) {
        if (info.ip.isBlank() || info.ip == "未连接" || info.ip.contains("断开")) return
        if (!info.apiSource.startsWith("IP.SB")) return

        synchronized(cacheLock) {
            try {
                val cacheFile = File(getGeoDir(context), "ip_sb_cache.json")
                val rootJson = if (cacheFile.exists() && cacheFile.length() > 0) {
                    try {
                        JSONObject(cacheFile.readText(Charsets.UTF_8))
                    } catch (_: Exception) {
                        JSONObject()
                    }
                } else {
                    JSONObject()
                }

                val itemJson = JSONObject().apply {
                    put("ip", info.ip)
                    put("asn", info.asn)
                    put("countryCode", info.countryCode)
                    put("countryName", info.countryName)
                    put("regionName", info.regionName)
                    put("cityName", info.cityName)
                    put("districtName", info.districtName)
                    put("isp", info.isp)
                    put("org", info.isp)
                    put("flagEmoji", NetworkFormatter.countryCodeToEmoji(info.countryCode))
                    put("timestamp", System.currentTimeMillis())
                }

                rootJson.put(info.ip.trim(), itemJson)

                val tempFile = File(getGeoDir(context), "ip_sb_cache.json.tmp")
                tempFile.writeText(rootJson.toString(), Charsets.UTF_8)
                if (tempFile.exists()) {
                    if (cacheFile.exists()) cacheFile.delete()
                    tempFile.renameTo(cacheFile)
                    Log.d(TAG, "成功持久化缓存 IP.SB 数据: ${info.ip} - ${info.isp}")
                }
            } catch (e: Exception) {
                Log.e(TAG, "保存 IP.SB 本地缓存异常", e)
            }
        }
    }

    fun getIpSbRecord(context: Context, ip: String): IpSbCacheRecord? {
        if (ip.isBlank()) return null
        synchronized(cacheLock) {
            return try {
                val cacheFile = File(getGeoDir(context), "ip_sb_cache.json")
                if (!cacheFile.exists() || cacheFile.length() == 0L) return null

                val rootJson = JSONObject(cacheFile.readText(Charsets.UTF_8))
                val item = rootJson.optJSONObject(ip.trim()) ?: return null

                IpSbCacheRecord(
                    ip = item.optString("ip"),
                    asn = item.optString("asn"),
                    countryCode = item.optString("countryCode"),
                    countryName = item.optString("countryName"),
                    regionName = item.optString("regionName"),
                    cityName = item.optString("cityName"),
                    districtName = item.optString("districtName"),
                    isp = item.optString("isp"),
                    org = item.optString("org", item.optString("isp")),
                    flagEmoji = item.optString("flagEmoji"),
                    timestamp = item.optLong("timestamp", 0L)
                )
            } catch (e: Exception) {
                null
            }
        }
    }

    fun hasIpSbRecord(context: Context, ip: String): Boolean {
        return getIpSbRecord(context, ip) != null
    }

    fun isQueriedToday(record: IpSbCacheRecord): Boolean {
        val calRecord = java.util.Calendar.getInstance().apply { timeInMillis = record.timestamp }
        val calNow = java.util.Calendar.getInstance()
        return calRecord.get(java.util.Calendar.YEAR) == calNow.get(java.util.Calendar.YEAR) &&
                calRecord.get(java.util.Calendar.DAY_OF_YEAR) == calNow.get(java.util.Calendar.DAY_OF_YEAR)
    }

    fun isCacheExpired(record: IpSbCacheRecord): Boolean {
        return !isQueriedToday(record)
    }

    /* ==================== 直连未识别 IP 标记与待回补队列管理 ==================== */

    private val pendingLock = Any()

    fun markIpPendingResolution(context: Context, ip: String) {
        val cleanIp = ip.trim()
        if (cleanIp.isBlank() || cleanIp == "未连接" || cleanIp.contains("断开") || cleanIp.startsWith("127.") || cleanIp.startsWith("192.168.")) return
        if (hasIpSbRecord(context, cleanIp)) return

        synchronized(pendingLock) {
            try {
                val pendingFile = File(getGeoDir(context), "pending_unresolved_ips.json")
                val rootJson = if (pendingFile.exists() && pendingFile.length() > 0) {
                    try { JSONObject(pendingFile.readText(Charsets.UTF_8)) } catch (_: Exception) { JSONObject() }
                } else {
                    JSONObject()
                }

                if (!rootJson.has(cleanIp)) {
                    rootJson.put(cleanIp, System.currentTimeMillis())
                    val temp = File(getGeoDir(context), "pending_unresolved_ips.json.tmp")
                    temp.writeText(rootJson.toString(), Charsets.UTF_8)
                    if (temp.exists()) {
                        if (pendingFile.exists()) pendingFile.delete()
                        temp.renameTo(pendingFile)
                        Log.i(TAG, "【直连未识别 IP 标记】已成功加入待回补队列: $cleanIp")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "标记未识别 IP 异常", e)
            }
        }
    }

    fun getPendingResolutionIps(context: Context): Set<String> {
        synchronized(pendingLock) {
            return try {
                val pendingFile = File(getGeoDir(context), "pending_unresolved_ips.json")
                if (!pendingFile.exists() || pendingFile.length() == 0L) return emptySet()

                val rootJson = JSONObject(pendingFile.readText(Charsets.UTF_8))
                val keys = rootJson.keys()
                val result = mutableSetOf<String>()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (key.isNotBlank()) result.add(key)
                }
                result
            } catch (_: Exception) {
                emptySet()
            }
        }
    }

    fun removePendingResolutionIp(context: Context, ip: String) {
        val cleanIp = ip.trim()
        if (cleanIp.isBlank()) return
        synchronized(pendingLock) {
            try {
                val pendingFile = File(getGeoDir(context), "pending_unresolved_ips.json")
                if (!pendingFile.exists() || pendingFile.length() == 0L) return

                val rootJson = JSONObject(pendingFile.readText(Charsets.UTF_8))
                if (rootJson.has(cleanIp)) {
                    rootJson.remove(cleanIp)
                    val temp = File(getGeoDir(context), "pending_unresolved_ips.json.tmp")
                    temp.writeText(rootJson.toString(), Charsets.UTF_8)
                    if (temp.exists()) {
                        if (pendingFile.exists()) pendingFile.delete()
                        temp.renameTo(pendingFile)
                        Log.d(TAG, "已从未识别待回补队列中移除已识别 IP: $cleanIp")
                    }
                }
            } catch (_: Exception) {}
        }
    }

    fun cacheRecordToIpInfo(record: IpSbCacheRecord): IpInfo {
        return IpInfo(
            ip = record.ip,
            countryCode = record.countryCode,
            countryName = record.countryName,
            regionName = record.regionName,
            cityName = record.cityName,
            districtName = record.districtName,
            isp = record.isp,
            apiSource = "IP.SB (权威缓存)",
            asn = record.asn
        )
    }

    fun triggerBackgroundSync(context: Context) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val lastSync = prefs.getLong(KEY_LAST_SYNC_TIME, 0L)
                val now = System.currentTimeMillis()

                val geoDir = getGeoDir(context)
                var hasMissingFile = false
                for (res in REQUIRED_FILES) {
                    val file = File(geoDir, res.fileName)
                    if (!file.exists() || file.length() < 1024L) {
                        hasMissingFile = true
                        break
                    }
                }

                if (!hasMissingFile && (now - lastSync < SYNC_INTERVAL_MS)) {
                    return@launch
                }

                Log.d(TAG, "后台静默检查并同步 4 项离线规则库...")

                val jobs = REQUIRED_FILES.map { res ->
                    async { downloadResourceFile(geoDir, res) }
                }
                jobs.awaitAll()

                prefs.edit().putLong(KEY_LAST_SYNC_TIME, now).apply()
                Log.d(TAG, "离线规则库全量就绪")
            } catch (e: Exception) {
                Log.w(TAG, "离线数据库同步异常: ${e.message}")
            }
        }
    }

    private fun downloadResourceFile(dir: File, res: GeoResource): Boolean {
        val targetFile = File(dir, res.fileName)
        val tempFile = File(dir, "${res.fileName}.tmp")

        val urlCandidates = listOf(
            res.originalUrl
        )

        for (candidateUrl in urlCandidates) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(candidateUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Mozilla/5.0")
                }

                if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                    conn.inputStream.use { input ->
                        FileOutputStream(tempFile).use { output ->
                            input.copyTo(output)
                        }
                    }

                    if (tempFile.exists() && tempFile.length() > 1024L) {
                        if (targetFile.exists()) targetFile.delete()
                        tempFile.renameTo(targetFile)
                        Log.d(TAG, "离线库 ${res.fileName} 同步成功 (${targetFile.length() / 1024} KB)")
                        return true
                    }
                }
            } catch (_: Exception) {
            } finally {
                conn?.disconnect()
                if (tempFile.exists()) tempFile.delete()
            }
        }
        return false
    }

    fun lookupIp(context: Context, ip: String): OfflineLookupResult? {
        if (ip.isBlank() || ip == "未连接" || ip.contains("断开")) return null
        return try {
            val geoDir = getGeoDir(context)
            val asnFile = File(geoDir, "GeoLite2-ASN.mmdb")
            val metaFile = File(geoDir, "geoip.metadb")

            var result: OfflineLookupResult? = null
            if (asnFile.exists() && asnFile.length() > 10000L) {
                result = queryMmdb(asnFile, ip)
            }
            if (result == null && metaFile.exists() && metaFile.length() > 10000L) {
                result = queryMmdb(metaFile, ip)
            }
            result
        } catch (t: Throwable) {
            Log.w(TAG, "离线数据库解析跳过: ${t.message}")
            null
        }
    }

    private fun queryMmdb(dbFile: File, ipStr: String): OfflineLookupResult? {
        var raf: RandomAccessFile? = null
        return try {
            val ipBytes = InetAddress.getByName(ipStr.trim()).address
            raf = RandomAccessFile(dbFile, "r")
            val fileLength = raf.length()
            if (fileLength < 16) return null

            val channel = raf.channel
            val mmap = channel.map(FileChannel.MapMode.READ_ONLY, 0, fileLength)

            val searchLength = minOf(fileLength, 128 * 1024L).toInt()
            val tailBuffer = ByteArray(searchLength)
            raf.seek(fileLength - searchLength)
            raf.readFully(tailBuffer)

            val delimiter = byteArrayOf(
                0xAB.toByte(), 0xCD.toByte(), 0xEF.toByte(),
                'M'.code.toByte(), 'a'.code.toByte(), 'x'.code.toByte(), 'M'.code.toByte(),
                'i'.code.toByte(), 'n'.code.toByte(), 'd'.code.toByte(), '.'.code.toByte(),
                'c'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte()
            )

            var metaOffset = -1
            for (i in (searchLength - delimiter.size) downTo 0) {
                var found = true
                for (j in delimiter.indices) {
                    if (tailBuffer[i + j] != delimiter[j]) {
                        found = false
                        break
                    }
                }
                if (found) {
                    metaOffset = (fileLength - searchLength + i + delimiter.size).toInt()
                    break
                }
            }
            if (metaOffset == -1) return null

            val metaDecoder = MmdbDecoder(mmap, metaOffset.toLong())
            val metaMap = metaDecoder.decodeAt(metaOffset.toLong()) as? Map<*, *> ?: return null

            val nodeCount = ((metaMap["node_count"] as? Number)?.toLong() ?: 0L).toInt()
            val recordSize = ((metaMap["record_size"] as? Number)?.toInt() ?: 24)
            val ipVersion = ((metaMap["ip_version"] as? Number)?.toInt() ?: 6)

            if (nodeCount <= 0) return null

            val nodeByteSize = (recordSize * 2) / 8
            val searchTreeSize = nodeCount.toLong() * nodeByteSize
            val dataSectionStart = searchTreeSize + 16

            var currentNode = 0
            val isIpv4 = ipBytes.size == 4

            if (ipVersion == 6 && isIpv4) {
                for (bit in 0 until 96) {
                    val next = readRecordFromMmap(mmap, currentNode, 0, recordSize, nodeByteSize)
                    if (next >= nodeCount) {
                        currentNode = next
                        break
                    }
                    currentNode = next
                }
            }

            if (currentNode < nodeCount) {
                for (byteIndex in ipBytes.indices) {
                    val b = ipBytes[byteIndex].toInt() and 0xFF
                    for (bitIndex in 7 downTo 0) {
                        val bit = (b shr bitIndex) and 1
                        val next = readRecordFromMmap(mmap, currentNode, bit, recordSize, nodeByteSize)
                        if (next >= nodeCount) {
                            currentNode = next
                            break
                        }
                        currentNode = next
                    }
                    if (currentNode >= nodeCount) break
                }
            }

            if (currentNode > nodeCount) {
                val dataOffset = (currentNode - nodeCount - 16).toLong()
                val targetAbsOffset = dataSectionStart + dataOffset
                if (targetAbsOffset < fileLength) {
                    val dataDecoder = MmdbDecoder(mmap, dataSectionStart)
                    val record = dataDecoder.decodeAt(targetAbsOffset) as? Map<*, *>
                    if (record != null) {
                        val asnNum = (record["autonomous_system_number"] as? Number)?.toLong()
                        val asn = if (asnNum != null) "AS$asnNum" else ""
                        val org = (record["autonomous_system_organization"] as? String)
                            ?: (record["as_organization"] as? String)
                            ?: ""

                        var country = ""
                        val countryMap = record["country"] as? Map<*, *>
                        if (countryMap != null) {
                            country = (countryMap["iso_code"] as? String) ?: ""
                        }
                        if (country.isBlank()) {
                            country = (record["registered_country"] as? Map<*, *>)?.get("iso_code") as? String ?: ""
                        }

                        if (asn.isNotBlank() || org.isNotBlank() || country.isNotBlank()) {
                            return OfflineLookupResult(asn, org, country)
                        }
                    }
                }
            }
            null
        } catch (t: Throwable) {
            Log.w(TAG, "MMDB query error for $ipStr: ${t.message}")
            null
        } finally {
            try { raf?.close() } catch (_: Throwable) {}
        }
    }

    private fun readRecordFromMmap(
        mmap: ByteBuffer,
        nodeIndex: Int,
        bit: Int,
        recordSize: Int,
        nodeByteSize: Int
    ): Int {
        val offset = nodeIndex.toLong() * nodeByteSize
        if (offset + nodeByteSize > mmap.limit()) return 0
        mmap.position(offset.toInt())
        val buf = ByteArray(nodeByteSize)
        mmap.get(buf)

        return when (recordSize) {
            24 -> {
                if (bit == 0) {
                    ((buf[0].toInt() and 0xFF) shl 16) or ((buf[1].toInt() and 0xFF) shl 8) or (buf[2].toInt() and 0xFF)
                } else {
                    ((buf[3].toInt() and 0xFF) shl 16) or ((buf[4].toInt() and 0xFF) shl 8) or (buf[5].toInt() and 0xFF)
                }
            }
            28 -> {
                val middle = buf[3].toInt() and 0xFF
                if (bit == 0) {
                    ((middle and 0xF0) shl 20) or ((buf[0].toInt() and 0xFF) shl 16) or ((buf[1].toInt() and 0xFF) shl 8) or (buf[2].toInt() and 0xFF)
                } else {
                    ((middle and 0x0F) shl 24) or ((buf[4].toInt() and 0xFF) shl 16) or ((buf[5].toInt() and 0xFF) shl 8) or (buf[6].toInt() and 0xFF)
                }
            }
            32 -> {
                if (bit == 0) {
                    ((buf[0].toInt() and 0xFF) shl 24) or ((buf[1].toInt() and 0xFF) shl 16) or ((buf[2].toInt() and 0xFF) shl 8) or (buf[3].toInt() and 0xFF)
                } else {
                    ((buf[4].toInt() and 0xFF) shl 24) or ((buf[5].toInt() and 0xFF) shl 16) or ((buf[6].toInt() and 0xFF) shl 8) or (buf[7].toInt() and 0xFF)
                }
            }
            else -> 0
        }
    }

    private class MmdbDecoder(
        private val buffer: ByteBuffer,
        private val dataSectionStart: Long
    ) {
        fun decodeAt(absOffset: Long, depth: Int = 0, visited: MutableSet<Long> = HashSet()): Any? {
            if (depth > 6 || absOffset < 0 || absOffset >= buffer.limit() || !visited.add(absOffset)) {
                return null
            }
            buffer.position(absOffset.toInt())
            return decode(depth, visited)
        }

        private fun decode(depth: Int, visited: MutableSet<Long>): Any? {
            if (depth > 6 || !buffer.hasRemaining()) return null

            val ctrl = buffer.get().toInt() and 0xFF
            var type = ctrl shr 5
            var size = ctrl and 0x1F

            if (type == 0) {
                if (!buffer.hasRemaining()) return null
                type = (buffer.get().toInt() and 0xFF) + 7
            }

            if (type == 1) {
                val pSize = (size shr 3) and 0x03
                val pOffset = when (pSize) {
                    0 -> {
                        if (!buffer.hasRemaining()) return null
                        ((size and 0x07) shl 8) or (buffer.get().toInt() and 0xFF)
                    }
                    1 -> {
                        if (buffer.remaining() < 2) return null
                        2048 + (((size and 0x07) shl 16) or ((buffer.get().toInt() and 0xFF) shl 8) or (buffer.get().toInt() and 0xFF))
                    }
                    2 -> {
                        if (buffer.remaining() < 3) return null
                        526336 + (((size and 0x07) shl 24) or ((buffer.get().toInt() and 0xFF) shl 16) or ((buffer.get().toInt() and 0xFF) shl 8) or (buffer.get().toInt() and 0xFF))
                    }
                    3 -> {
                        if (buffer.remaining() < 4) return null
                        ((buffer.get().toInt() and 0xFF) shl 24) or ((buffer.get().toInt() and 0xFF) shl 16) or ((buffer.get().toInt() and 0xFF) shl 8) or (buffer.get().toInt() and 0xFF)
                    }
                    else -> return null
                }
                val targetAbsOffset = dataSectionStart + pOffset
                val savedPos = buffer.position()
                val targetVal = decodeAt(targetAbsOffset, depth + 1, visited)
                buffer.position(savedPos)
                return targetVal
            }

            size = when (size) {
                29 -> {
                    if (!buffer.hasRemaining()) return null
                    29 + (buffer.get().toInt() and 0xFF)
                }
                30 -> {
                    if (buffer.remaining() < 2) return null
                    285 + (((buffer.get().toInt() and 0xFF) shl 8) or (buffer.get().toInt() and 0xFF))
                }
                31 -> {
                    if (buffer.remaining() < 3) return null
                    65821 + (((buffer.get().toInt() and 0xFF) shl 16) or ((buffer.get().toInt() and 0xFF) shl 8) or (buffer.get().toInt() and 0xFF))
                }
                else -> size
            }

            return when (type) {
                2 -> {
                    if (size <= 0 || buffer.remaining() < size) return ""
                    val bytes = ByteArray(size)
                    buffer.get(bytes)
                    String(bytes, StandardCharsets.UTF_8)
                }
                3 -> {
                    if (buffer.remaining() < 8) return null
                    buffer.double
                }
                4 -> {
                    if (buffer.remaining() < size) return null
                    val bytes = ByteArray(size)
                    buffer.get(bytes)
                    bytes
                }
                5, 6, 9 -> {
                    if (buffer.remaining() < size) return 0L
                    var value = 0L
                    for (i in 0 until size) {
                        value = (value shl 8) or (buffer.get().toLong() and 0xFF)
                    }
                    value
                }
                7 -> {
                    val map = mutableMapOf<String, Any?>()
                    val count = minOf(size, 48)
                    for (i in 0 until count) {
                        val key = decode(depth + 1, visited) as? String ?: break
                        val value = decode(depth + 1, visited)
                        map[key] = value
                    }
                    map
                }
                11 -> {
                    val list = mutableListOf<Any?>()
                    val count = minOf(size, 48)
                    for (i in 0 until count) {
                        val item = decode(depth + 1, visited) ?: break
                        list.add(item)
                    }
                    list
                }
                14 -> size > 0
                15 -> {
                    if (buffer.remaining() < 4) return null
                    buffer.float
                }
                else -> {
                    if (buffer.remaining() >= size) {
                        buffer.position(buffer.position() + size)
                    }
                    null
                }
            }
        }
    }
}
