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
    val simplifiedLocation: String = "", // 精简去重归属地（例如：四川 成都、河南 郑州、广东 深圳、东京、首尔）赋默认值彻底防报错！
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
            simplifiedLocation = "中国",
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
 * 全局统一格式化引擎
 */
object NetworkFormatter {

    private val PROVINCE_MAP = mapOf(
        "beijing" to "北京", "tianjin" to "天津", "shanghai" to "上海", "chongqing" to "重庆",
        "hebei" to "河北", "shanxi" to "山西", "liaoning" to "辽宁", "jilin" to "吉林",
        "heilongjiang" to "黑龙江", "jiangsu" to "江苏", "zhejiang" to "浙江", "anhui" to "安徽",
        "fujian" to "福建", "jiangxi" to "江西", "shandong" to "山东", "henan" to "河南",
        "hubei" to "湖北", "hunan" to "湖南", "guangdong" to "广东", "hainan" to "海南",
        "sichuan" to "四川", "guizhou" to "贵州", "yunnan" to "云南", "shaanxi" to "陕西",
        "gansu" to "甘肃", "qinghai" to "青海", "taiwan" to "台湾",
        "neimenggu" to "内蒙古", "inner mongolia" to "内蒙古", "guangxi" to "广西",
        "xizang" to "西藏", "tibet" to "西藏", "ningxia" to "宁夏", "xinjiang" to "新疆",
        "hong kong" to "香港", "hongkong" to "香港", "macau" to "澳门", "macao" to "澳门"
    )

    private val CITY_MAP = mapOf(
        "chengdu" to "成都", "zhengzhou" to "郑州", "guangzhou" to "广州", "shenzhen" to "深圳",
        "hangzhou" to "杭州", "nanjing" to "南京", "wuhan" to "武汉", "xian" to "西安", "xi'an" to "西安",
        "changsha" to "长沙", "suzhou" to "苏州", "dongguan" to "东莞", "foshan" to "佛山",
        "ningbo" to "宁波", "qingdao" to "青岛", "wuxi" to "无锡", "jinan" to "济南",
        "dalian" to "大连", "shenyang" to "沈阳", "harbin" to "哈尔滨", "changchun" to "长春",
        "hefei" to "合肥", "fuzhou" to "福州", "xiamen" to "厦门", "kunming" to "昆明",
        "guiyang" to "贵阳", "nanning" to "南宁", "shijiazhuang" to "石家庄", "taiyuan" to "太原",
        "nanchang" to "南昌", "haikou" to "海口", "sanya" to "三亚", "urumqi" to "乌鲁木齐",
        "lanzhou" to "兰州", "xining" to "西宁", "yinchuan" to "银川", "hohhot" to "呼和浩特",
        "lasa" to "拉萨", "lhasa" to "拉萨", "wenzhou" to "温州", "jinhua" to "金华",
        "shaoxing" to "绍兴", "jiaxing" to "嘉兴", "huzhou" to "湖州", "taizhou" to "台州",
        "quzhou" to "衢州", "zhoushan" to "舟山", "lishui" to "丽水", "nantong" to "南通",
        "changzhou" to "常州", "xuzhou" to "徐州", "yangzhou" to "扬州", "yancheng" to "盐城",
        "zhenjiang" to "镇江", "huaian" to "淮安", "lianyungang" to "连云港", "suqian" to "宿迁",
        "mianyang" to "绵阳", "nanchong" to "南充", "yibin" to "宜宾", "luzhou" to "泸州",
        "deyang" to "德阳", "dazhou" to "达州", "leshan" to "乐山", "luoyang" to "洛阳",
        "nanyang" to "南阳", "xinxiang" to "新乡", "kaifeng" to "开封", "zhuhai" to "珠海",
        "zhongshan" to "中山", "huizhou" to "惠州", "shantou" to "汕头", "jiangmen" to "江门",
        "zhanjiang" to "湛江", "zhaoqing" to "肇庆", "tangshan" to "唐山", "baoding" to "保定",
        "langfang" to "廊坊", "yantai" to "烟台", "weifang" to "潍坊", "linyi" to "临沂",
        "zibo" to "淄博", "jining" to "济宁", "weihai" to "威海", "xiangyang" to "襄阳",
        "yichang" to "宜昌", "jingzhou" to "荆州", "zhuzhou" to "株洲", "hengyang" to "衡阳",
        "xiangtan" to "湘潭", "yueyang" to "岳阳", "changde" to "常德", "ganzhou" to "赣州",
        "jiujiang" to "九江", "shangrao" to "上饶", "wuhu" to "芜湖", "bengbu" to "蚌埠",
        "anqing" to "安庆", "quanzhou" to "泉州", "zhangzhou" to "漳州", "longyan" to "龙岩",
        "guilin" to "桂林", "liuzhou" to "柳州", "zunyi" to "遵义", "liupanshui" to "六盘水",
        "qujing" to "曲靖", "yuxi" to "玉溪", "baoji" to "宝鸡", "xianyang" to "咸阳",
        "yulin" to "榆林", "yanan" to "延安", "tianshui" to "天水", "datong" to "大同",
        "yuncheng" to "运城", "anshan" to "鞍山", "jinzhou" to "锦州", "daqing" to "大庆",
        "qiqihar" to "齐齐哈尔", "baotou" to "包头", "ordos" to "鄂尔多斯"
    )

    private val WORLD_CITY_MAP = mapOf(
        "tokyo" to "东京", "osaka" to "大阪", "kyoto" to "京都", "nagoya" to "名古屋",
        "yokohama" to "横滨", "fukuoka" to "福冈", "sapporo" to "札幌", "kobe" to "神户",
        "okinawa" to "冲绳", "seoul" to "首尔", "busan" to "釜山", "incheon" to "仁川",
        "singapore" to "新加坡", "hong kong" to "香港", "hongkong" to "香港",
        "macau" to "澳门", "macao" to "澳门", "taipei" to "台北", "kaohsiung" to "高雄",
        "taichung" to "台中", "london" to "伦敦", "manchester" to "曼彻斯特",
        "birmingham" to "伯明翰", "paris" to "巴黎", "marseille" to "马赛", "lyon" to "里昂",
        "berlin" to "柏林", "frankfurt" to "法兰克福", "frankfurt am main" to "法兰克福",
        "munich" to "慕尼黑", "hamburg" to "汉堡", "amsterdam" to "阿姆斯特丹",
        "rotterdam" to "鹿特丹", "rome" to "罗马", "milan" to "米兰", "madrid" to "马德里",
        "barcelona" to "巴塞罗那", "moscow" to "莫斯科", "saint petersburg" to "圣彼得堡",
        "st petersburg" to "圣彼得堡", "warsaw" to "华沙", "vienna" to "维也纳",
        "zurich" to "苏黎世", "geneva" to "日内瓦", "brussels" to "布鲁塞尔",
        "stockholm" to "斯德哥尔摩", "oslo" to "奥斯陆", "copenhagen" to "哥本哈根",
        "helsinki" to "赫尔辛基", "dublin" to "都柏林", "new york" to "纽约",
        "los angeles" to "洛杉矶", "san francisco" to "旧金山", "san jose" to "圣何塞",
        "silicon valley" to "硅谷", "seattle" to "西雅图", "chicago" to "芝加哥",
        "dallas" to "达拉斯", "houston" to "休斯顿", "miami" to "迈阿密",
        "atlanta" to "亚特兰大", "boston" to "波士顿", "washington" to "华盛顿",
        "washington dc" to "华盛顿", "las vegas" to "拉斯维加斯", "phoenix" to "菲尼克斯",
        "denver" to "丹佛", "austin" to "奥斯汀", "toronto" to "多伦多",
        "vancouver" to "温哥华", "montreal" to "蒙特利尔", "sydney" to "悉尼",
        "melbourne" to "墨尔本", "brisbane" to "布里斯班", "auckland" to "奥克兰",
        "dubai" to "迪拜", "abu dhabi" to "阿布扎比", "doha" to "多哈", "riyadh" to "利雅得",
        "bangkok" to "曼谷", "kuala lumpur" to "吉隆坡", "jakarta" to "雅加达",
        "manila" to "马尼拉", "hanoi" to "河内", "ho chi minh" to "胡志明市",
        "mumbai" to "孟买", "delhi" to "德里", "new delhi" to "新德里",
        "bangalore" to "班加罗尔", "johannesburg" to "约翰内斯堡", "cairo" to "开罗",
        "sao paulo" to "圣保罗", "são paulo" to "圣保罗", "buenos aires" to "布宜诺斯艾利斯",
        "mexico city" to "墨西哥城"
    )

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

    fun cleanLocationToken(raw: String): String {
        var s = raw.trim()
        if (s.isBlank()) return ""
        s = s.replace(Regex("(?i)\\b(sheng|province|shi|city|prefecture|county|district|autonomous region|special administrative region)\\b"), "")
        s = s.replace("中华人民共和国", "").replace("中国", "")
            .replace("特别行政区", "").replace("壮族自治区", "").replace("维吾尔自治区", "")
            .replace("回族自治区", "").replace("自治区", "").replace("省", "")
            .replace("市", "").replace("地区", "").replace("盟", "")
        return s.trim().replace(Regex("\\s+"), " ")
    }

    fun formatChineseProvince(raw: String): String {
        val cleaned = cleanLocationToken(raw)
        if (cleaned.isBlank()) return ""
        if (cleaned in listOf("北京", "天津", "上海", "重庆", "香港", "澳门",
                "河北", "山西", "辽宁", "吉林", "黑龙江", "江苏", "浙江", "安徽", "福建", "江西",
                "山东", "河南", "湖北", "湖南", "广东", "海南", "四川", "贵州", "云南", "陕西",
                "甘肃", "青海", "台湾", "内蒙古", "广西", "西藏", "宁夏", "新疆")) {
            return cleaned
        }
        val lower = cleaned.lowercase(Locale.ROOT).trim()
        PROVINCE_MAP[lower]?.let { return it }
        for ((k, v) in PROVINCE_MAP) {
            if (lower == k || lower.startsWith("$k ") || lower.endsWith(" $k") || lower.contains(k)) {
                return v
            }
        }
        return cleaned
    }

    fun formatChineseCity(raw: String): String {
        val cleaned = cleanLocationToken(raw)
        if (cleaned.isBlank()) return ""
        if (cleaned.matches(Regex("^[\\u4e00-\\u9fa5]+$"))) {
            return cleaned
        }
        val lower = cleaned.lowercase(Locale.ROOT).trim()
        WORLD_CITY_MAP[lower]?.let { return it }
        for ((k, v) in WORLD_CITY_MAP) {
            if (lower == k || lower.startsWith("$k ") || lower.endsWith(" $k") || lower.contains(k)) {
                return v
            }
        }
        CITY_MAP[lower]?.let { return it }
        for ((k, v) in CITY_MAP) {
            if (lower == k || lower.startsWith("$k ") || lower.endsWith(" $k") || lower.contains(k)) {
                return v
            }
        }
        val cleanEn = cleaned.filter { it in 'a'..'z' || it in 'A'..'Z' || it == ' ' }.trim()
        return if (cleanEn.isNotBlank()) {
            cleanEn.split(" ").lastOrNull { it.isNotBlank() }
                ?.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
                ?: cleanEn
        } else cleaned
    }

    fun formatSimplifiedLocation(countryCode: String, region: String, city: String): String {
        val code = countryCode.uppercase(Locale.ROOT).trim()
        val provZh = formatChineseProvince(region)
        val cityZh = formatChineseCity(city)

        if (code == "CN") {
            if (provZh in listOf("北京", "天津", "上海", "重庆", "香港", "澳门")) return provZh
            if (cityZh in listOf("北京", "天津", "上海", "重庆", "香港", "澳门")) return cityZh
            if (provZh.isNotBlank() && cityZh.isNotBlank()) {
                if (provZh == cityZh) return provZh
                return "$provZh $cityZh"
            }
            if (cityZh.isNotBlank()) return cityZh
            if (provZh.isNotBlank()) return provZh
            return "中国"
        } else {
            val countryZh = getCountryZh(code)
            val resolvedCity = if (cityZh.isNotBlank() && cityZh.matches(Regex("^[\\u4e00-\\u9fa5]+$"))) cityZh else ""
            val resolvedProv = if (provZh.isNotBlank() && provZh.matches(Regex("^[\\u4e00-\\u9fa5]+$"))) provZh else ""

            val candidateZh = when {
                resolvedCity.isNotBlank() && resolvedProv.isNotBlank() -> {
                    if (resolvedCity == resolvedProv || resolvedProv.contains(resolvedCity) || resolvedCity.contains(resolvedProv)) {
                        resolvedCity
                    } else {
                        resolvedCity
                    }
                }
                resolvedCity.isNotBlank() -> resolvedCity
                resolvedProv.isNotBlank() && resolvedProv != countryZh -> resolvedProv
                else -> ""
            }

            if (candidateZh.isNotBlank()) return candidateZh

            val rawEn = (city.ifBlank { region }).trim()
            val cleanEn = cleanLocationToken(rawEn).filter { it in 'a'..'z' || it in 'A'..'Z' || it == ' ' }.trim()
            val singleWordEn = if (cleanEn.isNotBlank()) {
                cleanEn.split(" ").lastOrNull { it.isNotBlank() }
                    ?.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
                    ?: cleanEn
            } else ""

            return singleWordEn.ifBlank { countryZh.ifBlank { code } }
        }
    }

    fun formatChineseAddress(countryCode: String, region: String, city: String, district: String): String {
        val code = countryCode.uppercase(Locale.ROOT).trim()
        val isChina = (code == "CN")
        val parts = mutableListOf<String>()
        val countryZh = getCountryZh(code)

        val cleanRegion = formatChineseProvince(region)
        val cleanCity = formatChineseCity(city)

        if (!isChina && countryZh.isNotBlank()) parts.add(countryZh)
        if (cleanRegion.isNotBlank()) parts.add(cleanRegion)
        if (cleanCity.isNotBlank()) parts.add(cleanCity)
        if (district.isNotBlank()) parts.add(cleanLocationToken(district))

        val deduplicated = mutableListOf<String>()
        for (item in parts) {
            val t = item.trim()
            if (t.isBlank() || deduplicated.contains(t)) continue
            if (deduplicated.any { existing ->
                    val c1 = cleanLocationToken(existing)
                    val c2 = cleanLocationToken(t)
                    c1.isNotBlank() && (c1 == c2 || c1.contains(c2) || c2.contains(c1))
                }) continue
            deduplicated.add(t)
        }
        val res = deduplicated.joinToString(" ").trim()
        return if (res.isBlank()) (if (countryZh.isNotBlank()) countryZh else "未知归属地") else res
    }

    fun formatEnglishLocation(cityName: String, regionName: String, countryCode: String): String {
        val code = countryCode.uppercase(Locale.ROOT).trim().ifBlank { "CN" }
        val rawCity = cleanLocationToken(cityName)
        val rawRegion = cleanLocationToken(regionName)
        val cleanCityEn = rawCity.filter { it in 'a'..'z' || it in 'A'..'Z' || it == ' ' }.trim()
        val cleanRegionEn = rawRegion.filter { it in 'a'..'z' || it in 'A'..'Z' || it == ' ' }.trim()

        val candidate = when {
            cleanCityEn.isNotBlank() -> cleanCityEn.split(" ").lastOrNull { it.isNotBlank() } ?: ""
            cleanRegionEn.isNotBlank() -> cleanRegionEn.split(" ").lastOrNull { it.isNotBlank() } ?: ""
            else -> ""
        }.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }

        return if (candidate.isNotBlank()) "$candidate, $code" else getCountryEn(code)
    }

    fun parseChineseLocation(text: String): Triple<String, String, String> {
        val cleaned = text.replace("中华人民共和国", "").replace("中国", "").trim()
        if (cleaned.isBlank()) return Triple("", "", "")

        val provRegex = Regex("([\\u4e00-\\u9fa5]{2,5}(?:省|自治区|特别行政区)|北京|天津|上海|重庆)")
        val matchProv = provRegex.find(cleaned)
        val prov = matchProv?.value?.let { formatChineseProvince(it) } ?: ""
        val remaining = if (matchProv != null) cleaned.substring(matchProv.range.last + 1).trim() else cleaned

        if (prov in listOf("北京", "天津", "上海", "重庆")) {
            val dist = Regex("([\\u4e00-\\u9fa5]{2,4}区)").find(remaining)?.value ?: ""
            return Triple(prov, prov, dist)
        }

        val city = Regex("([\\u4e00-\\u9fa5]{2,6}(?:市|自治州|地区|盟))").find(remaining)?.value?.let { formatChineseCity(it) } ?: ""
        val afterCity = if (city.isNotBlank()) remaining.substringAfter(city).trim() else remaining
        val dist = Regex("([\\u4e00-\\u9fa5]{2,6}(?:区|县|旗))").find(afterCity)?.value ?: ""

        return Triple(prov, city, dist)
    }

    fun cleanIspName(rawIsp: String, asn: String = ""): String {
        val s = "$rawIsp $asn".lowercase(Locale.ROOT).trim()

        return when {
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
                val cleaned = rawIsp.replace(Regex("^(?i)(AS\\d+\\s+)+"), "").trim()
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
        val simplifiedLocation = formatSimplifiedLocation(code, info.regionName, info.cityName)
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
            simplifiedLocation = simplifiedLocation,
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
                    else -> "国际网络"
                }
            }
        }
    }
}
