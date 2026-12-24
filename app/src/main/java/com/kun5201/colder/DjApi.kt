package com.kun5201.colder

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
import kotlin.random.Random

/**
 * DJ串烧集（y2002）接口。签名已解（砸壳 IPA 逆向，60 条抓包样本验证）：
 * canonical = "METHOD path?query\nHost: app-i-csj.y2002.com\ntimestamp: {ms}\nnonce: {12位}"
 * POST body 追加 "\nContent-Type: application/json\n\n{body}"
 * sign 头 = md5(key + ":" + md5(canonical))
 * 公共 query 与 iOS 同款；deviceid/regid 本机持久化，token/uid 走 Auth 加密落盘。
 */
object DjApi {
    private const val HOST = "app-i-csj.y2002.com"
    private const val KEY = "cYxq1CnqH%AcP#W9cgy4ozSITQ^bJTje"
    private const val PLAY_HOST = "https://fd-djcsj-i-p.y2002.com"
    private const val HPLAY_HOST = "https://fd-djcsj-i-o.y2002.com"
    // DJ 独立音质：只标准/超高HQ 两档，不跟其他平台共用。
    fun qualityHQ(): Boolean =
        ctx()?.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            ?.getBoolean("qualityHQ", false) ?: false
    fun setQualityHQ(hq: Boolean) {
        ctx()?.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            ?.edit()?.putBoolean("qualityHQ", hq)?.apply()
        AppLog.info("DJ", "音质切换 ${if (hq) "超高HQ" else "标准"}")
    }
    private fun hqPath(songUrl: String): String {
        var path = if (songUrl.startsWith("/")) songUrl else "/$songUrl"
        val dot = path.lastIndexOf('.')
        if (dot > 0) path = path.substring(0, dot)
        return path.replace(Regex("_[6-9]_"), ".").replace("_", ".")
    }
    private const val IMG_HOST = "https://djcsj-img.y2002.com"
    private const val UA = "chuanShaoJi/2.7.1 (iPhone; iOS 27.0; Scale/3.00)"
    private const val PREF = "dj_device"

    private var appCtx: Context? = null
    private var tabsCache: List<Triple<Long, String, String>> = emptyList()

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
    }

    private fun ctx(): Context? = appCtx

    /** deviceid（32 位 hex）/ regid（20 位 hex）首次生成后持久化。 */
    private fun deviceIds(): Pair<String, String> {
        val c = ctx() ?: return "" to ""
        val p = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        var deviceId = p.getString("deviceid", "") ?: ""
        var regId = p.getString("regid", "") ?: ""
        if (deviceId.isEmpty() || regId.isEmpty()) {
            if (deviceId.isEmpty()) deviceId = UUID.randomUUID().toString().replace("-", "")
            if (regId.isEmpty()) regId = UUID.randomUUID().toString().replace("-", "").take(20)
            p.edit().putString("deviceid", deviceId).putString("regid", regId).apply()
            AppLog.info("DJ", "deviceid/regid 已生成并持久化")
        }
        return deviceId to regId
    }

    /** 登录凭证存 Auth（cookie_dj = "token=..;uid=.."，加密落盘），这里解析回来。 */
    private fun credentials(): Pair<String, String> {
        val c = ctx() ?: return "" to "0"
        val raw = Auth.cookie(c, "dj")
        val token = Regex("(?:^|;\\s*)token=([^;]+)").find(raw)?.groupValues?.get(1) ?: ""
        val uid = Regex("(?:^|;\\s*)uid=(\\d+)").find(raw)?.groupValues?.get(1) ?: "0"
        return token to uid
    }

    private fun md5(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun sign(method: String, pathQuery: String, ts: String, nonce: String, body: String): String {
        var canonical = "$method $pathQuery\nHost: $HOST\ntimestamp: $ts\nnonce: $nonce"
        if (body.isNotEmpty()) canonical += "\nContent-Type: application/json\n\n$body"
        return md5("$KEY:${md5(canonical)}")
    }

    /** params 值须已按需 URL 编码（与签名串、实际请求保持同一份）。 */
    private fun call(path: String, params: List<Pair<String, String>> = emptyList(),
                     method: String = "GET", body: String = ""): JSONObject? {
        val (deviceId, regId) = deviceIds()
        var q = "os_type=ios&os_version=27.0&app_version=2.7.1&app_code=271&net=0" +
            "&device_name=iPhone18,3&deviceid=$deviceId" +
            "&sign=QUYwM0Y5QUEzQTRGQzUxMDBDNjU3RDFDMTJFNDRFMzc1RTY5NUE5Qw==&regid=$regId"
        params.forEach { (k, v) -> q += "&$k=$v" }
        val pathQuery = "$path?$q"
        val ts = System.currentTimeMillis().toString()
        val nonce = (1..12).map { "abcdefghijklmnopqrstuvwxyz0123456789"[Random.nextInt(36)] }
            .joinToString("")
        val (token, uid) = credentials()
        val headers = mapOf(
            "uid" to uid, "token" to token, "product" to "2",
            "timestamp" to ts, "nonce" to nonce,
            "sign" to sign(method, pathQuery, ts, nonce, body),
            "Content-Type" to "application/json", "User-Agent" to UA
        )
        val r = Http.request("https://$HOST$pathQuery", method,
            if (body.isEmpty()) null else body, headers)
        if (r.body.isEmpty()) {
            AppLog.warn("DJ", "$path http=${r.code} 空响应")
            return null
        }
        return try {
            JSONObject(r.body)
        } catch (e: Exception) {
            AppLog.warn("DJ", "$path http=${r.code} 解析失败 ${e.message}")
            null
        }
    }

    private fun parseSongs(arr: JSONArray?): List<Song> {
        if (arr == null) return emptyList()
        val out = ArrayList<Song>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val songUrl = s.optString("songurl")
            val name = s.optString("songname")
            if (songUrl.isEmpty() || name.isEmpty()) continue
            val avatar = s.optString("avatar")
            val cover = when {
                avatar.isEmpty() -> ""
                avatar.startsWith("http") -> avatar
                avatar.startsWith("/") -> IMG_HOST + avatar
                else -> "$IMG_HOST/$avatar"
            }
            out.add(Song("dj", s.optLong("id").toString(), name,
                s.optString("nickname"), "DJ串烧", cover,
                (s.optLong("duration") / 1000).toInt(), songUrl))
        }
        return out
    }

    // CDN 防盗链 key：Init 返回值，种子为官方包内默认值（2026-12-24 逆向实测 206）
    @Volatile private var protectKey = "de8a88aba6bb499883a839b8c0aad3abefab41ab"
    @Volatile private var protectKeyFetched = false

    fun playUrl(song: Song): String? {
        val u = song.extra
        if (u.isEmpty()) return null
        val raw = when {
            u.startsWith("http") -> u
            qualityHQ() -> HPLAY_HOST + hqPath(u)
            u.startsWith("/") -> PLAY_HOST + u
            else -> "$PLAY_HOST/$u"
        }
        if (!protectKeyFetched) {
            protectKeyFetched = true
            try {
                val k = call("/api/System/Init")?.optJSONObject("result")?.optString("key") ?: ""
                if (k.isNotEmpty()) { protectKey = k; AppLog.info("DJ", "播放签名 key 已从 Init 更新") }
            } catch (e: Exception) { AppLog.warn("DJ", "Init 拉播放 key 失败，用种子值 ${e.message}") }
        }
        // 防盗链签名：t=过期时间（现时+1天小写hex），sign=md5(key+path+t)
        val path = try { java.net.URI(raw).path.ifEmpty { "/" } } catch (_: Exception) { "/" }
        val t = (System.currentTimeMillis() / 1000 + 86400).toString(16)
        val sign = md5(protectKey + path + t)
        val sep = if (raw.contains("?")) "&" else "?"
        return "$raw${sep}sign=$sign&t=$t"
    }

    // ---------- 分类（排行榜卡片） ----------
    /** 已缓存的分类（内存/落盘），排行榜页先用它出卡片，空则异步拉 tabs()。 */
    fun cachedTabs(): List<Triple<Long, String, String>> {
        if (tabsCache.isNotEmpty()) return tabsCache
        val c = ctx() ?: return emptyList()
        val raw = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("tabs", "") ?: ""
        if (raw.isEmpty()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            tabsCache = (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Triple(o.optLong("id"), o.optString("title"), o.optString("icon"))
            }.filter { it.second.isNotEmpty() }
            tabsCache
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** 拉 37 个分类并缓存；失败返回已有缓存。须在后台线程调用。 */
    fun tabs(): List<Triple<Long, String, String>> {
        return try {
            val r = call("/api/Music/TabList", listOf("tabType" to "1"))
            val code = r?.optInt("retcode", -1) ?: -1
            val arr = r?.optJSONArray("result")
            if (code != 1 || arr == null) {
                AppLog.warn("DJ", "TabList retcode=$code retmsg=${r?.optString("retmsg")}")
                return cachedTabs()
            }
            val list = ArrayList<Triple<Long, String, String>>()
            for (i in 0 until arr.length()) {
                val t = arr.optJSONObject(i) ?: continue
                if (!t.optBoolean("display", true)) continue
                val title = t.optString("title")
                if (title.isNotEmpty()) {
                    val iconRaw = t.optString("iconurl")
                    val icon = when {
                        iconRaw.isEmpty() -> ""
                        iconRaw.startsWith("http") -> iconRaw
                        iconRaw.startsWith("/") -> IMG_HOST + iconRaw
                        else -> "$IMG_HOST/$iconRaw"
                    }
                    list.add(Triple(t.optLong("id"), title, icon))
                }
            }
            if (list.isNotEmpty()) {
                tabsCache = list
                val save = JSONArray()
                list.forEach { (id, title, icon) ->
                    save.put(JSONObject().apply { put("id", id); put("title", title); put("icon", icon) })
                }
                ctx()?.getSharedPreferences(PREF, Context.MODE_PRIVATE)?.edit()
                    ?.putString("tabs", save.toString())?.apply()
            }
            AppLog.info("DJ", "分类 ${list.size} 个 带图标 ${list.count { it.third.isNotEmpty() }} 个")
            list.ifEmpty { cachedTabs() }
        } catch (e: Exception) {
            AppLog.warn("DJ", "TabList 失败 ${e.message}")
            cachedTabs()
        }
    }

    /** 单页：分页游标制，pi 恒 1，上一页 result.cursor 以 Cursor 带回。 */
    private fun listByTabPage(tabId: Long, cursor: String?, pz: Int = 200): Pair<List<Song>, String?> {
        val params = mutableListOf("tabId" to tabId.toString(), "pi" to "1", "pz" to pz.toString())
        if (!cursor.isNullOrEmpty()) params.add("Cursor" to cursor)
        val r = call("/api/Music/ListByTab", params)
        val result = r?.optJSONObject("result")
        val songs = parseSongs(result?.optJSONArray("datalist"))
        val next = result?.optString("cursor")?.ifEmpty { null }
        return songs to next
    }

    fun listByTab(tabId: Long, pi: Int = 1, pz: Int = 200): List<Song> {
        return try {
            val (songs, _) = listByTabPage(tabId, null, pz)
            AppLog.info("DJ", "ListByTab tabId=$tabId 歌曲 ${songs.size} 首")
            songs
        } catch (e: Exception) {
            AppLog.warn("DJ", "ListByTab tabId=$tabId 失败 ${e.message}")
            emptyList()
        }
    }

    /** 分类全部：游标逐页拉满去重，无新增/空页停，上限 30 页。 */
    fun listByTabAll(tabId: Long): List<Song> {
        val all = ArrayList<Song>(); val seen = HashSet<String>(); var cursor: String? = null
        try {
            for (page in 1..30) {
                val (songs, next) = listByTabPage(tabId, cursor)
                var added = 0
                for (s in songs) if (seen.add(s.id)) { all.add(s); added++ }
                AppLog.info("DJ", "ListByTab tabId=$tabId 第${page}页 ${songs.size} 首 新增 $added 累计 ${all.size}")
                if (songs.isEmpty() || added == 0 || next == null) break
                cursor = next
            }
        } catch (e: Exception) {
            AppLog.warn("DJ", "ListByTabAll tabId=$tabId 失败 ${e.message} 已有 ${all.size} 首")
        }
        AppLog.info("DJ", "ListByTab tabId=$tabId 拉满共 ${all.size} 首")
        return all
    }

    /** 首页推荐/漫游：最新分类（tabId=-1），空则落单曲专区（59）。 */
    fun recommend(): List<Song> {
        val songs = listByTab(-1, 1, 60)
        return songs.ifEmpty { listByTab(59, 1, 60) }
    }

    fun search(keyword: String): List<Song> {
        return try {
            val r = call("/api/Music/SearchWithWord",
                listOf("keyWords" to Http.enc(keyword), "pi" to "1", "pz" to "50"))
            val code = r?.optInt("retcode", -1) ?: -1
            val songs = parseSongs(r?.optJSONObject("result")?.optJSONArray("datalist"))
            AppLog.info("DJ", "搜索 retcode=$code retmsg=${r?.optString("retmsg")} 结果 ${songs.size} 首")
            songs
        } catch (e: Exception) {
            AppLog.warn("DJ", "搜索失败 ${e.message}")
            emptyList()
        }
    }

    // ---------- 手机号验证码登录 ----------
    fun sendSms(phone: String): Pair<Boolean, String> {
        return try {
            val body = JSONObject().apply { put("Phone", phone); put("Type", 1); put("deviceid", deviceIds().first); put("NetWork", 0); put("Device", "Android") }.toString()
            val r = call("/api/SMS/Send", method = "POST", body = body)
            val code = r?.optInt("retcode", -1) ?: -1
            val msg = r?.optString("retmsg") ?: "无响应"
            AppLog.info("DJ", "发送验证码 retcode=$code retmsg=$msg")
            if (code == 1) true to "验证码已发送" else false to msg.ifEmpty { "发送失败" }
        } catch (e: Exception) {
            AppLog.warn("DJ", "发送验证码失败 ${e.message}")
            false to "发送失败：${e.message}"
        }
    }

    fun loginBySms(phone: String, code: String): Pair<Boolean, String> {
        val c = ctx() ?: return false to "未初始化"
        return try {
            val body = JSONObject().apply {
                put("Phone", phone); put("Code", code)
                put("deviceid", deviceIds().first); put("NetWork", 0); put("device", "Android")
            }.toString()
            val r = call("/api/User/LoginBySms", method = "POST", body = body)
            val ret = r?.optInt("retcode", -1) ?: -1
            val msg = r?.optString("retmsg") ?: "无响应"
            // 返回 id/token/nickname 可能在 result 里，也可能在根上，两种都认
            val data = r?.optJSONObject("result") ?: r
            val token = data?.optString("token")?.ifEmpty { data?.optString("auth_token") ?: "" } ?: ""
            val uid = data?.optLong("id", 0) ?: 0
            val nickname = data?.optString("nickname") ?: ""
            AppLog.info("DJ", "验证码登录 retcode=$ret retmsg=$msg 有token=${token.isNotEmpty()}")
            if (ret == 1 && token.isNotEmpty()) {
                Auth.saveCookie(c, "dj", "token=$token;uid=$uid")
                Auth.saveUid(c, "dj", uid)
                Auth.saveName(c, "dj", nickname.ifEmpty { "DJ用户" })
                true to "登录成功：${nickname.ifEmpty { "DJ用户" }}"
            } else {
                false to msg.ifEmpty { "登录失败" }
            }
        } catch (e: Exception) {
            AppLog.warn("DJ", "验证码登录失败 ${e.message}")
            false to "登录失败：${e.message}"
        }
    }

    /** DJ 评论（CmtList，字段多备选归一）。 */
    fun comments(song: Song, page: Int = 1): List<ExtraApi.Comment> {
        val r = call("/api/Music/CmtList", listOf(
            "musicId" to song.id, "pi" to page.toString(), "pz" to "20"))
        if (r?.optInt("retcode") != 1) {
            AppLog.warn("DJ", "评论 retcode=${r?.optInt("retcode")} ${r?.optString("retmsg")}")
            return emptyList()
        }
        val arr = r.optJSONArray("result") ?: return emptyList()
        val out = ArrayList<ExtraApi.Comment>()
        for (i in 0 until arr.length()) {
            val c = arr.optJSONObject(i) ?: continue
            val text = listOf("content", "cmtcontent", "comment", "text")
                .map { c.optString(it) }.firstOrNull { it.isNotEmpty() } ?: continue
            val user = listOf("nickname", "nick", "username", "name")
                .map { c.optString(it) }.firstOrNull { it.isNotEmpty() } ?: "DJ用户"
            val liked = listOf("likecount", "lovecount", "zan", "likes")
                .map { c.optInt(it) }.firstOrNull { it > 0 } ?: 0
            out.add(ExtraApi.Comment(user, text, liked, ""))
        }
        AppLog.info("DJ", "评论 《${song.name}》${out.size}条")
        return out
    }

    /** DJ 喜欢同步（POST Music/Love，须登录，如实回结果）。 */
    fun setLiked(song: Song, liked: Boolean): String {
        val (token, _) = credentials()
        if (token.isEmpty()) return "DJ串烧未登录，喜欢同步不了，先登录"
        val body = "{\"MusicId\":${song.id.toLongOrNull() ?: 0},\"IsLove\":$liked}"
        val r = call("/api/Music/Love", method = "POST", body = body)
        return if (r?.optInt("retcode") == 1) {
            AppLog.info("DJ", "喜欢同步 《${song.name}》liked=$liked")
            ""
        } else "DJ喜欢同步失败：${r?.optString("retmsg") ?: "无响应"}"
    }
}
