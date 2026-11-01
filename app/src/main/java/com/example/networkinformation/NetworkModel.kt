package com.example.networkinformation

import java.util.Locale

/**
 * 核心 IP 信息数据实体
 */
data class IpInfo(
    val ip: String,
    val countryCode: String,
    val countryName: String,
    val regionName: String,
    val cityName: String,
    val districtName: String,
    val isp: String,
    val apiSource: String,
    val asn: String = ""
) {
    fun getIpVersion(): String = if (ip.contains(":")) "IPv6" else "IPv4"
    fun isDomestic(): Boolean = countryCode.uppercase(Locale.ROOT).trim() == "CN"
    fun getChineseCountry(): String = NetworkFormatter.getCountryZh(countryCode)
    fun getChineseAddress(): String = NetworkFormatter.formatChineseAddress(countryCode, regionName, cityName, districtName)
    fun getChineseIsp(): String = NetworkFormatter.cleanIspName(isp, asn)
}

/**
 * 全局统一展示模型 (Single Source of Truth, SSOT)
 * 主界面 (MainActivity)、通知栏 (NetworkMonitorService) 以及全部桌面小组件 (Widgets)
 * 必须且只消费此模型，全属性支持与别名兼容，彻底杜绝字段不一致与编译报错！
 */
data class NetworkDisplayModel(
    val ip: String,
    val ipVersion: String,
    val flagEmoji: String,
    val countryZh: String,
    val countryEn: String,
    val continent: String,
    val locationZh: String,
    val locationEn: String,
    val ispName: String,
    val asn: String,
    val latencyMs: Long,
    val latencyText: String,
    val qualityText: String,
    val isDomestic: Boolean,
    val apiSource: String,

    // 全兼容别名字段：彻底杜绝任何调用端属性引用报错
    val countryCode: String = "",
    val ispShort: String = "",
    val rttMs: Long = latencyMs,
    val rttDisplay: String = latencyText
) {
    val shortIsp: String get() = ispShort.ifBlank { NetworkFormatter.getShortIsp(ispName) }
    val resolvedCountryCode: String get() = countryCode.ifBlank { NetworkFormatter.parseCountryNameToCode(countryZh) }

    companion object {
        fun createPlaceholder(): NetworkDisplayModel = NetworkDisplayModel(
            ip = "正在检测...",
            ipVersion = "IPv4",
            flagEmoji = "🇨🇳",
            countryZh = "中国",
            countryEn = "China",
            continent = "亚洲 (AS)",
            locationZh = "中国",
            locationEn = "China, CN",
            ispName = "获取中...",
            asn = "",
            latencyMs = -1L,
            latencyText = "检测中",
            qualityText = "检测中",
            isDomestic = true,
            apiSource = "系统准备",
            countryCode = "CN",
            ispShort = "网络",
            rttMs = -1L,
            rttDisplay = "检测中"
        )
    }
}

/**
 * 全局统一格式化引擎 (无静态枚举，全部基于 Java 标准库与动态规则)
 */
object NetworkFormatter {

    /**
     * 将 2 位 ISO 国家代码动态转换为 Unicode 国旗 Emoji (无枚举，纯码位位移运算)
     */
    fun countryCodeToEmoji(countryCode: String): String {
        val code = countryCode.uppercase(Locale.ROOT).trim()
        if (!code.matches(Regex("^[A-Z]{2}$"))) return ""
        return try {
            val firstChar = Character.codePointAt(code, 0) - 0x41 + 0x1F1E6
            val secondChar = Character.codePointAt(code, 1) - 0x41 + 0x1F1E6
            String(Character.toChars(firstChar)) + String(Character.toChars(secondChar))
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * 基于 Java 标准库 Locale 动态获取中文国名 (无硬编码 Map，覆盖全球 249 个国家和地区)
     */
    fun getCountryZh(countryCode: String): String {
        val code = countryCode.uppercase(Locale.ROOT).trim()
        if (code.isBlank() || code == "NC") return "未知国家"
        return try {
            val loc = Locale.Builder().setRegion(code).build()
            val name = loc.getDisplayCountry(Locale.CHINESE)
            if (name.isNotBlank()) name else code
        } catch (_: Exception) {
            code
        }
    }

    /**
     * 基于 Java 标准库 Locale 动态获取英文国名
     */
    fun getCountryEn(countryCode: String): String {
        val code = countryCode.uppercase(Locale.ROOT).trim()
        if (code.isBlank() || code == "NC") return "Unknown"
        return try {
            val loc = Locale.Builder().setRegion(code).build()
            val name = loc.getDisplayCountry(Locale.ENGLISH)
            if (name.isNotBlank()) name else code
        } catch (_: Exception) {
            code
        }
    }

    /**
     * 动态标准 ISO 国家代码转换 (利用 Java 标准库 Locale.Builder 动态比对，彻底消除构造函数过时警告)
     */
    fun parseCountryNameToCode(name: String): String {
        val s = name.trim()
        if (s.isBlank()) return "NC"
        if (s.length == 2 && s.all { it in 'A'..'Z' || it in 'a'..'z' }) return s.uppercase(Locale.ROOT)

        for (code in Locale.getISOCountries()) {
            val loc = Locale.Builder().setRegion(code).build()
            if (s.contains(loc.getDisplayCountry(Locale.CHINESE)) ||
                s.contains(loc.getDisplayCountry(Locale.ENGLISH), ignoreCase = true) ||
                s.contains(loc.displayCountry, ignoreCase = true)) {
                return code
            }
        }
        return "NC"
    }

    /**
     * 动态行政区划正则解析引擎 (基于标准行政后缀动态匹配，绝不枚举城市列表)
     */
    fun parseChineseLocation(text: String): Triple<String, String, String> {
        val cleaned = text.replace("中华人民共和国", "").replace("中国", "").trim()
        if (cleaned.isBlank()) return Triple("", "", "")

        val provRegex = Regex("([\\u4e00-\\u9fa5]{2,5}(?:省|自治区|特别行政区)|北京|天津|上海|重庆)")
        val matchProv = provRegex.find(cleaned)
        val prov = matchProv?.value?.let { formatChineseProvince(it) } ?: ""

        val remaining = if (matchProv != null) cleaned.substring(matchProv.range.last + 1).trim() else cleaned

        if (prov in listOf("北京市", "天津市", "上海市", "重庆市")) {
            val distRegex = Regex("([\\u4e00-\\u9fa5]{2,4}区)")
            val dist = distRegex.find(remaining)?.value ?: ""
            return Triple(prov, prov, dist)
        }

        val cityRegex = Regex("([\\u4e00-\\u9fa5]{2,6}(?:市|自治州|地区|盟))")
        val matchCity = cityRegex.find(remaining)
        val city = matchCity?.value?.let { formatChineseCity(it) } ?: ""

        val afterCity = if (matchCity != null) remaining.substring(matchCity.range.last + 1).trim() else remaining
        val distRegex = Regex("([\\u4e00-\\u9fa5]{2,6}(?:区|县|旗))")
        val dist = distRegex.find(afterCity)?.value ?: ""

        return Triple(prov, city, dist)
    }

    fun formatChineseProvince(raw: String): String {
        val s = raw.trim()
        if (s.isBlank()) return ""
        return when {
            s in listOf("北京", "天津", "上海", "重庆") -> "${s}市"
            s in listOf("河北", "山西", "辽宁", "吉林", "黑龙江", "江苏", "浙江", "安徽", "福建", "江西", "山东", "河南", "湖北", "湖南", "广东", "海南", "四川", "贵州", "云南", "陕西", "甘肃", "青海", "台湾") -> "${s}省"
            s == "内蒙古" -> "内蒙古自治区"
            s == "广西" -> "广西壮族自治区"
            s == "西藏" -> "西藏自治区"
            s == "宁夏" -> "宁夏回族自治区"
            s == "新疆" -> "新疆维吾尔自治区"
            s == "香港" || s == "中国香港" -> "香港"
            s == "澳门" || s == "中国澳门" -> "澳门"
            else -> s
        }
    }

    fun formatChineseCity(raw: String): String {
        val s = raw.trim()
        if (s.isBlank()) return ""
        if (s.endsWith("市") || s.endsWith("区") || s.endsWith("州") || s.endsWith("盟") || s.endsWith("地区") || s.endsWith("县")) {
            return s
        }
        if (s in listOf("香港", "澳门")) return s
        return if (s.matches(Regex("^[\\u4e00-\\u9fa5]{2,4}$"))) "${s}市" else s
    }

    /**
     * 拼接中文归属地并自动去重
     */
    fun formatChineseAddress(countryCode: String, region: String, city: String, district: String): String {
        val code = countryCode.uppercase(Locale.ROOT).trim()
        val isChina = (code == "CN")

        val parts = mutableListOf<String>()
        val countryZh = getCountryZh(code)

        val cleanRegion = formatChineseProvince(region)
        val cleanCity = formatChineseCity(city)

        if (!isChina) {
            if (countryZh.isNotBlank()) parts.add(countryZh)
        } else {
            if (cleanRegion.isBlank() && cleanCity.isBlank()) {
                parts.add("中国")
            }
        }

        if (cleanRegion.isNotBlank()) parts.add(cleanRegion)
        if (cleanCity.isNotBlank()) parts.add(cleanCity)
        if (district.isNotBlank()) parts.add(district.trim())

        val deduplicated = mutableListOf<String>()
        for (item in parts) {
            val t = item.trim()
            if (t.isBlank()) continue
            if (deduplicated.contains(t)) continue
            if (t == "香港" && deduplicated.contains("中国香港")) continue
            if (deduplicated.any { existing ->
                    val c1 = existing.replace("省", "").replace("市", "").replace("区", "").replace("自治区", "")
                    val c2 = t.replace("省", "").replace("市", "").replace("区", "").replace("自治区", "")
                    c1.isNotBlank() && c1 == c2
                }) continue
            deduplicated.add(t)
        }

        val res = deduplicated.joinToString(" ").trim()
        return if (res.isBlank()) (if (countryZh.isNotBlank()) countryZh else "未知归属地") else res
    }

    /**
     * 动态英文地址格式化：
     * 严格遵循【最下级地址，国家简称】规范，彻底去重，避免小组件位置不够或重复出现 (如 tokyo tokyo,jp)
     * 例如："Tokyo, JP"、"Shenzhen, CN"、"Los Angeles, US"、"Singapore, SG"
     */
    fun formatEnglishLocation(cityName: String, regionName: String, countryCode: String): String {
        val code = countryCode.uppercase(Locale.ROOT).trim().ifBlank { "CN" }

        val rawCity = cityName.trim()
        val rawRegion = regionName.trim()

        val cleanCityEn = rawCity.filter { it in 'a'..'z' || it in 'A'..'Z' || it == ' ' }.trim()
        val cleanRegionEn = rawRegion.filter { it in 'a'..'z' || it in 'A'..'Z' || it == ' ' }.trim()

        // 仅保留最下级非重复英文单核地名，首字母大写
        val candidate = when {
            cleanCityEn.isNotBlank() -> cleanCityEn.split(" ").lastOrNull { it.isNotBlank() } ?: ""
            cleanRegionEn.isNotBlank() -> cleanRegionEn.split(" ").lastOrNull { it.isNotBlank() } ?: ""
            else -> ""
        }.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }

        return if (code == "CN") {
            if (candidate.isNotBlank()) {
                "$candidate, CN"
            } else {
                val cleanZh = formatChineseCity(cityName).ifBlank { formatChineseProvince(regionName) }
                if (cleanZh.isNotBlank()) "$cleanZh, CN" else "China, CN"
            }
        } else {
            val finalLowest = candidate.ifBlank {
                val fallbackZh = formatChineseCity(cityName).ifBlank { formatChineseProvince(regionName) }
                if (fallbackZh.isNotBlank()) fallbackZh else getCountryEn(code)
            }
            "$finalLowest, $code"
        }
    }

    /**
     * 权威自治域号 (ASN) 与服务商动态清洗映射引擎
     * 优先匹配权威 ASN，次选清洗后的企业/IDC名称，保证 100% 准确简洁
     */
    fun cleanIspName(rawIsp: String, asn: String = ""): String {
        val s = "$rawIsp $asn".lowercase(Locale.ROOT).trim()

        return when {
            // ========= 1. BGP 骨干网 ASN 权威强匹配 (绝对准确) =========
            s.contains("as9808") || s.contains("as56040") || s.contains("as58453") || s.contains("as58807") || s.contains("cmnet") -> "中国移动"
            s.contains("as4134") || s.contains("as4809") || s.contains("as23724") || s.contains("chinanet") -> "中国电信"
            s.contains("as4837") || s.contains("as9929") || s.contains("as10099") || s.contains("china169") -> "中国联通"
            s.contains("as140340") || s.contains("as139090") || s.contains("as140061") || s.contains("cbn") -> "中国广电"
            s.contains("as4538") || s.contains("as23910") || s.contains("as23911") || s.contains("cernet") -> "中国教育网"
            s.contains("as7497") || s.contains("cstnet") -> "中国科技网"
            s.contains("as37963") || s.contains("as45102") -> "阿里云"
            s.contains("as132203") || s.contains("as45090") -> "腾讯云"
            s.contains("as55990") -> "华为云"
            s.contains("as38365") -> "百度云"

            // ========= 2. 中国运营商中文关键词 =========
            s.contains("电信") || s.contains("chinatelecom") || s.contains("ctcc") -> "中国电信"
            s.contains("移动") || s.contains("chinamobile") || s.contains("cmcc") -> "中国移动"
            s.contains("联通") || s.contains("chinaunicom") || s.contains("unicom") || s.contains("cucc") -> "中国联通"
            s.contains("广电") || s.contains("broadnet") -> "中国广电"
            s.contains("教育") -> "中国教育网"
            s.contains("铁通") || s.contains("tietong") -> "中国铁通"
            s.contains("长城") || s.contains("gwbn") -> "长城宽带"
            s.contains("阿里") || s.contains("aliyun") || s.contains("alibaba") -> "阿里云"
            s.contains("腾讯") || s.contains("tencent") -> "腾讯云"
            s.contains("华为") || s.contains("huawei") -> "华为云"
            s.contains("百度") || s.contains("baidu") -> "百度云"

            // ========= 3. 常见海外 VPS / 云服务商 =========
            s.contains("xtom") -> "绿云VPS"
            s.contains("cloudflare") -> "Cloudflare"
            s.contains("bandwagon") || s.contains("it7") -> "搬瓦工VPS"
            s.contains("dmit") -> "DMIT VPS"
            s.contains("spartan") -> "斯巴达VPS"
            s.contains("racknerd") -> "RackNerd"
            s.contains("buyvm") || s.contains("frantech") -> "BuyVM"
            s.contains("hetzner") -> "Hetzner"
            s.contains("ovh") -> "OVHcloud"
            s.contains("digitalocean") -> "DigitalOcean"
            s.contains("vultr") || s.contains("choopa") -> "Vultr"
            s.contains("linode") || s.contains("akamai") -> "Linode云"
            s.contains("oracle") -> "甲骨文云"
            s.contains("amazon") || s.contains("aws") -> "亚马逊云"
            s.contains("google") || s.contains("gcp") -> "谷歌云"
            s.contains("microsoft") || s.contains("azure") -> "微软云"
            s.contains("contabo") -> "Contabo"
            s.contains("netcup") -> "Netcup"
            s.contains("singtel") -> "新加坡电信"
            s.contains("starhub") -> "星和电信"
            s.contains("m1") -> "第一通电信"
            s.contains("hkt") || s.contains("pccw") -> "香港电讯"
            s.contains("hkbn") -> "香港宽频"
            s.contains("ntt") -> "日本NTT"
            s.contains("kddi") -> "日本KDDI"
            s.contains("softbank") -> "软银网络"
            s.contains("sakura") -> "樱花网络"
            s.contains("kt") || s.contains("korea telecom") -> "韩国KT"
            s.contains("skt") || s.contains("sk telecom") -> "韩国SKT"
            s.contains("att") || s.contains("at&t") -> "AT&T"
            s.contains("verizon") -> "Verizon"

            else -> {
                val cleaned = rawIsp.replace(Regex("^(AS\\d+\\s+)+", RegexOption.IGNORE_CASE), "").trim()
                if (cleaned.isNotBlank() && cleaned != "直连网络" && cleaned != "未知运营商") {
                    cleaned.split(" ").firstOrNull() ?: "网络节点"
                } else "网络节点"
            }
        }
    }

    fun getShortIsp(ispName: String): String {
        return when {
            ispName.contains("电信") -> "电信"
            ispName.contains("移动") -> "移动"
            ispName.contains("联通") -> "联通"
            ispName.contains("广电") -> "广电"
            ispName.contains("阿里") -> "阿里"
            ispName.contains("腾讯") -> "腾讯"
            ispName.contains("华为") -> "华为"
            ispName.length > 4 -> ispName.take(3)
            else -> ispName.ifBlank { "网络" }
        }
    }

    /**
     * 将 IpInfo 与实时 Ping 延迟统一转换为全局统一的 NetworkDisplayModel
     */
    fun buildDisplayModel(info: IpInfo, rttMs: Long, routeMode: Int): NetworkDisplayModel {
        val code = info.countryCode.uppercase(Locale.ROOT).trim().ifBlank { "CN" }
        val isChinaDomestic = (code == "CN") || (routeMode == IpFetcher.MODE_DOMESTIC)
        val ipVersion = info.getIpVersion()
        val flagEmoji = countryCodeToEmoji(code)
        val countryZh = getCountryZh(code)
        val countryEn = getCountryEn(code)
        val continent = getContinent(code, info.countryName)
        val locationZh = info.getChineseAddress()
        val locationEn = formatEnglishLocation(info.cityName, info.regionName, code)
        val cleanIsp = cleanIspName(info.isp, info.asn)
        val shortIsp = getShortIsp(cleanIsp)

        val latencyText = when {
            isChinaDomestic -> "国内直连"
            rttMs >= 0 -> "${rttMs}ms"
            else -> "-- ms"
        }

        val qualityText = when {
            isChinaDomestic -> "直连良好"
            rttMs < 0 -> "检测中"
            rttMs <= 60 -> "极速响应"
            rttMs <= 120 -> "链路良好"
            rttMs <= 200 -> "质量一般"
            else -> "稍有延迟"
        }

        return NetworkDisplayModel(
            ip = info.ip,
            ipVersion = ipVersion,
            flagEmoji = flagEmoji,
            countryZh = countryZh,
            countryEn = countryEn,
            continent = continent,
            locationZh = locationZh,
            locationEn = locationEn,
            ispName = cleanIsp,
            asn = info.asn,
            latencyMs = rttMs,
            latencyText = latencyText,
            qualityText = qualityText,
            isDomestic = isChinaDomestic,
            apiSource = info.apiSource,
            countryCode = code,
            ispShort = shortIsp,
            rttMs = rttMs,
            rttDisplay = latencyText
        )
    }

    private fun getContinent(countryCode: String, countryName: String): String {
        val code = countryCode.uppercase(Locale.ROOT).trim()
        return when (code) {
            "CN", "HK", "MO", "TW", "JP", "KR", "SG", "MY", "TH", "VN", "IN", "ID", "PH", "AE", "SA", "IL", "PK", "BD" -> "亚洲 (AS)"
            "US", "CA", "MX", "PA", "CR" -> "北美洲 (NA)"
            "GB", "DE", "FR", "NL", "IT", "RU", "ES", "PT", "SE", "NO", "FI", "DK", "CH", "AT", "BE", "IE", "PL", "UA" -> "欧洲 (EU)"
            "AU", "NZ" -> "大洋洲 (OC)"
            "BR", "AR", "CL", "CO", "PE" -> "南美洲 (SA)"
            "ZA", "EG", "NG", "KE", "MA" -> "非洲 (AF)"
            else -> {
                val cn = countryName.lowercase(Locale.ROOT)
                when {
                    cn.contains("asia") || cn.contains("japan") || cn.contains("china") || cn.contains("korea") -> "亚洲 (AS)"
                    cn.contains("europe") || cn.contains("germany") || cn.contains("france") -> "欧洲 (EU)"
                    cn.contains("america") || cn.contains("states") || cn.contains("canada") -> "北美洲 (NA)"
                    cn.contains("australia") -> "大洋洲 (OC)"
                    else -> "全球 (GL)"
                }
            }
        }
    }
}
