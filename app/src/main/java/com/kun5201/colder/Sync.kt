package com.kun5201.colder

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.zip.ZipInputStream

/** 同步 iOS v1.0.81：听歌足迹账本 / 平台等级 / 自动领取 / Folium 模组。
 *  真实数据、拿不到如实标注，不编。日志不记凭证。 */

// ---------- 听歌足迹（全平台真实播放本地整合） ----------
object Footprint {
    private const val PREF = "colder_footprint"
    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)

    fun today(): String = dayFmt.format(Date())

    /** 每 0.5s tick 调一次真实播放增量（秒，分数累积）。 */
    @Synchronized
    fun addSeconds(ctx: Context, song: Song?, sec: Double) {
        if (sec <= 0) return
        val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val day = today()
        val daily = JSONObject(p.getString("daily", "{}") ?: "{}")
        daily.put(day, daily.optDouble(day, 0.0) + sec)
        val e = p.edit()
            .putString("daily", daily.toString())
            .putFloat("totalSec", p.getFloat("totalSec", 0f) + sec.toFloat())
        if (song != null) {
            val songs = JSONObject(p.getString("songs", "{}") ?: "{}")
            val key = "${song.platform}:${song.id}"
            val cur = songs.optJSONObject(key) ?: JSONObject()
            cur.put("song", song.toJson())
            cur.put("sec", cur.optDouble("sec", 0.0) + sec)
            cur.put("plays", cur.optInt("plays", 0))
            cur.put("lastDay", day)
            songs.put(key, cur)
            // 防无限涨：只留时长前 500
            if (songs.length() > 600) {
                val keys = songs.keys().asSequence().toList()
                    .sortedByDescending { songs.optJSONObject(it)?.optDouble("sec", 0.0) ?: 0.0 }
                keys.drop(500).forEach { songs.remove(it) }
            }
            e.putString("songs", songs.toString())
        }
        e.apply()
    }

    @Synchronized
    fun addPlay(ctx: Context, song: Song) {
        val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val songs = JSONObject(p.getString("songs", "{}") ?: "{}")
        val key = "${song.platform}:${song.id}"
        val cur = songs.optJSONObject(key) ?: JSONObject()
        cur.put("song", song.toJson())
        cur.put("plays", cur.optInt("plays", 0) + 1)
        cur.put("lastDay", today())
        songs.put(key, cur)
        p.edit().putString("songs", songs.toString()).apply()
    }

    fun totalSeconds(ctx: Context): Long =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getFloat("totalSec", 0f).toLong()

    fun daily(ctx: Context): Map<String, Long> {
        val o = JSONObject(ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("daily", "{}") ?: "{}")
        return o.keys().asSequence().associateWith { o.optDouble(it, 0.0).toLong() }
    }

    fun periodSeconds(ctx: Context, days: Int): Long {
        val d = daily(ctx); var sum = 0L
        val cal = Calendar.getInstance()
        repeat(days) {
            sum += d[dayFmt.format(cal.time)] ?: 0
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        return sum
    }

    fun listenedDays(ctx: Context): Int = daily(ctx).count { it.value > 0 }

    data class Entry(val song: Song, val sec: Long, val plays: Int)
    fun topSongs(ctx: Context, n: Int = 3): List<Entry> {
        val o = JSONObject(ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("songs", "{}") ?: "{}")
        return o.keys().asSequence().mapNotNull { k ->
            val v = o.optJSONObject(k) ?: return@mapNotNull null
            val s = v.optJSONObject("song") ?: return@mapNotNull null
            Entry(Song.fromJson(s), v.optDouble("sec", 0.0).toLong(), v.optInt("plays", 0))
        }.sortedByDescending { it.sec }.take(n).toList()
    }

    fun topArtists(ctx: Context, n: Int = 3): List<Pair<String, Long>> =
        topSongs(ctx, 500).groupBy { it.song.singer.ifEmpty { "未知歌手" } }
            .mapValues { e -> e.value.sumOf { it.sec } }
            .entries.sortedByDescending { it.value }.take(n).map { it.key to it.value }

    fun fmtDuration(sec: Long): String {
        val h = sec / 3600; val m = (sec % 3600) / 60
        return if (h > 0) "$h 小时 $m 分" else "$m 分 ${sec % 60} 秒"
    }
}

// ---------- 平台等级（真实接口，拿不到回 null） ----------
object Levels {
    fun fetch(ctx: Context, platform: String): Int? {
        if (!Auth.isLoggedIn(ctx, platform)) return null
        return try {
            when (platform) {
                "netease" -> {
                    val uid = Auth.uid(ctx, "netease"); if (uid == 0L) return null
                    val r = Http.get("https://music.163.com/api/v1/user/detail/$uid",
                        mapOf("Cookie" to Auth.cookie(ctx, "netease"),
                            "Referer" to "https://music.163.com/"))
                    val lv = JSONObject(r).optInt("level", 0)
                    AppLog.info("会员", "网易平台等级 level=$lv")
                    if (lv > 0) lv else null
                }
                "qq" -> {
                    val uin = Auth.qqUin(ctx)
                    val body = JSONObject().apply {
                        put("comm", JSONObject().apply { put("ct", 24); put("cv", 0); put("uin", uin) })
                        put("req_0", JSONObject().apply {
                            put("module", "music.soundPower.SoundPowerSvr")
                            put("method", "QueryLevelDetailPage")
                            put("param", JSONObject())
                        })
                    }.toString()
                    val r = Http.request("https://u.y.qq.com/cgi-bin/musicu.fcg", "POST", body,
                        mapOf("Cookie" to Auth.cookie(ctx, "qq"),
                            "Referer" to "https://y.qq.com/",
                            "Content-Type" to "application/json"))
                    val req = JSONObject(r.body).optJSONObject("req_0")
                    val power = req?.optJSONObject("data")?.optJSONObject("powerInfo")
                    val lv = power?.optInt("level", 0) ?: 0
                    AppLog.info("会员", "QQ音响力等级 code=${req?.optInt("code", -1)} level=$lv")
                    if (lv > 0) lv else null
                }
                "kugou" -> {
                    // 酷狗网页 cookie 无 grade 接口凭证时如实无；有 userid/token 才试
                    val c = Auth.cookie(ctx, "kugou")
                    val token = Regex("(?:^|;\\s*)token=([^;]+)").find(c)?.groupValues?.get(1) ?: ""
                    val userid = Regex("(?:^|;\\s*)userid=(\\d+)").find(c)?.groupValues?.get(1) ?: ""
                    if (token.isEmpty() || userid.isEmpty()) {
                        AppLog.info("会员", "酷狗等级无 token/userid 凭证，不显示")
                        return null
                    }
                    val r = Http.request(
                        "http://userinfo.user.kugou.com/v2/get_grade_info?dfid=-",
                        "POST", JSONObject().apply {
                            put("userid", userid); put("token", token)
                        }.toString(),
                        mapOf("Content-Type" to "application/json"))
                    val lv = JSONObject(r.body).optJSONObject("data")?.optInt("p_grade", 0) ?: 0
                    AppLog.info("会员", "酷狗等级 p_grade=$lv http=${r.code}")
                    if (lv > 0) lv else null
                }
                else -> null // 汽水/波点/Apple 无等级接口，如实不显示
            }
        } catch (e: Exception) {
            AppLog.warn("会员", "$platform 等级失败 ${e.message}")
            null
        }
    }
}

// ---------- 自动领取：概念版 + 网易签到，一个开关默认开 ----------
object AutoClaim {
    private const val PREF = "colder_autoclaim"
    fun enabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean("enabled", true)
    fun setEnabled(ctx: Context, v: Boolean) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean("enabled", v).apply()
        AppLog.info("自动领取", "开关=${if (v) "开" else "关"}（概念版领会员+网易签到共用）")
    }
    fun status(ctx: Context): String =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("status", "尚未执行") ?: "尚未执行"

    /** 后台线程调用。返回状态文案。 */
    fun run(ctx: Context, reason: String): String {
        if (!enabled(ctx)) return "自动领取已关"
        val parts = ArrayList<String>()
        parts.add(neteaseSign(ctx))
        parts.add(conceptClaim(ctx))
        val s = parts.joinToString("；")
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("status", s).apply()
        AppLog.info("自动领取", "执行（$reason）：$s")
        return s
    }

    private fun neteaseSign(ctx: Context): String {
        if (!Auth.isLoggedIn(ctx, "netease")) return "网易未登录跳过签到"
        val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        if (p.getString("signDay", "") == Footprint.today()) return "网易今日已签到"
        return try {
            val csrf = Regex("__csrf=([^;]+)").find(Auth.cookie(ctx, "netease"))
                ?.groupValues?.get(1) ?: ""
            var msg = ""
            for (type in listOf(0, 1)) {
                val r = Http.request(
                    "https://music.163.com/api/point/dailyTask?type=$type&csrf_token=$csrf",
                    "POST", "type=$type&csrf_token=$csrf",
                    mapOf("Cookie" to Auth.cookie(ctx, "netease"),
                        "Referer" to "https://music.163.com/",
                        "Content-Type" to "application/x-www-form-urlencoded"))
                val o = JSONObject(r.body)
                val code = o.optInt("code", -1)
                msg = o.optString("msg").ifEmpty { o.optString("message") }
                AppLog.info("网易签到", "dailyTask type=$type code=$code msg=$msg")
                if (code == 200 || msg.contains("已签") || msg.contains("重复")) {
                    p.edit().putString("signDay", Footprint.today()).apply()
                    return "网易今日已签到"
                }
            }
            "网易签到未成功（$msg）"
        } catch (e: Exception) {
            AppLog.warn("网易签到", "失败 ${e.message}")
            "网易签到失败"
        }
    }

    private fun conceptClaim(ctx: Context): String {
        // 概念版领取需概念版扫码凭证（token+userid+网关签名），安卓网页
        // Cookie 登录拿不到时如实说明，不伪造领取。
        val todaySec = Footprint.daily(ctx)[Footprint.today()] ?: 0
        val c = Auth.cookie(ctx, "kugou")
        val token = Regex("(?:^|;\\s*)token=([^;]+)").find(c)?.groupValues?.get(1) ?: ""
        val userid = Regex("(?:^|;\\s*)userid=(\\d+)").find(c)?.groupValues?.get(1) ?: ""
        if (token.isEmpty() || userid.isEmpty()) {
            AppLog.info("概念版会员", "无概念版凭证 今日听歌=${todaySec}s，未领取")
            return "概念版未登录（今日听歌 ${todaySec}s/180s，安卓需概念版凭证才能领）"
        }
        val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        if (p.getString("claimDay", "") == Footprint.today()) return "概念版今日已领"
        if (todaySec < 180) return "概念版听歌未达标 ${todaySec}s/180s"
        return try {
            val day = Footprint.today().replace("-", "")
            val url = "https://gateway.kugou.com/youth/v1/recharge/receive_vip_listen_song" +
                "?source_id=90139&receive_day=$day&userid=$userid&token=${Http.enc(token)}" +
                "&appid=3116&clienttime=${System.currentTimeMillis() / 1000}"
            val r = Http.request(url, "POST", "",
                mapOf("User-Agent" to "Android15-1070-11083-46-0-DiscoveryDRADprotocol-wifi"))
            val o = JSONObject(r.body)
            val err = o.optInt("error_code", o.optInt("err", -1))
            AppLog.info("概念版会员", "领取 http=${r.code} err=$err 键=${o.keys().asSequence().joinToString(",")}")
            if (err == 0 || err == 131001) {
                p.edit().putString("claimDay", Footprint.today()).apply()
                "概念版今日已领"
            } else "概念版领取未成功 err=$err（以官方回包为准）"
        } catch (e: Exception) {
            AppLog.warn("概念版会员", "领取失败 ${e.message}")
            "概念版领取失败"
        }
    }
}

// ---------- Folium 模组市场 ----------
object Mods {
    const val CATALOG = "https://folium-compound.cielaniska.top/catalog.json"

    data class CatalogMod(val id: String, val name: String, val version: String,
        val author: String, val desc: String, val category: String,
        val permissions: List<String>, val hasMain: Boolean, val hasClient: Boolean,
        val url: String, val sha256: String, val size: Long, val preview: String)
    data class Installed(val id: String, val name: String, val version: String,
        val category: String, val client: String, var enabled: Boolean)

    fun root(ctx: Context): File = File(ctx.filesDir, "mods").apply { mkdirs() }

    fun catalog(): List<CatalogMod> {
        val r = Http.get(CATALOG)
        val mods = JSONObject(r).optJSONArray("mods") ?: return emptyList()
        val out = ArrayList<CatalogMod>()
        for (i in 0 until mods.length()) {
            val m = mods.getJSONObject(i)
            val dl = m.optJSONObject("download") ?: continue
            val perms = m.optJSONArray("permissions")
            out.add(CatalogMod(
                m.optString("id"), m.optString("name"), m.optString("version"),
                m.optString("author"), m.optString("description"), m.optString("category"),
                if (perms != null) (0 until perms.length()).map { perms.optString(it) } else emptyList(),
                m.optBoolean("hasMain"), m.optBoolean("hasClient"),
                dl.optString("url"), dl.optString("sha256"), dl.optLong("size"),
                m.optJSONObject("preview")?.optString("url") ?: ""))
        }
        // 手机用不了的纯桌面模组（有 main 无 client）隐藏，同 iOS v1.0.81
        val visible = out.filter { it.hasClient || !it.hasMain }
        AppLog.info("模组", "市场目录 ${out.size} 个，手机可见 ${visible.size} 个")
        return visible
    }

    fun installed(ctx: Context): List<Installed> {
        val raw = ctx.getSharedPreferences("colder_mods", Context.MODE_PRIVATE)
            .getString("installed", "[]") ?: "[]"
        val arr = JSONArray(raw)
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Installed(o.optString("id"), o.optString("name"), o.optString("version"),
                o.optString("category"), o.optString("client"), o.optBoolean("enabled", true))
        }.filter { File(root(ctx), "${it.id}/mod.json").exists() }
    }

    private fun saveInstalled(ctx: Context, list: List<Installed>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().apply {
            put("id", it.id); put("name", it.name); put("version", it.version)
            put("category", it.category); put("client", it.client); put("enabled", it.enabled)
        }) }
        ctx.getSharedPreferences("colder_mods", Context.MODE_PRIVATE).edit()
            .putString("installed", arr.toString()).apply()
    }

    fun setEnabled(ctx: Context, id: String, v: Boolean) {
        val list = installed(ctx); list.firstOrNull { it.id == id }?.enabled = v
        saveInstalled(ctx, list)
        AppLog.info("模组", "$id ${if (v) "启用" else "停用"}")
    }

    fun uninstall(ctx: Context, id: String) {
        File(root(ctx), id).deleteRecursively()
        saveInstalled(ctx, installed(ctx).filter { it.id != id })
        AppLog.info("模组", "卸载 $id")
    }

    fun stageModId(ctx: Context): String =
        ctx.getSharedPreferences("colder_mods", Context.MODE_PRIVATE).getString("stageId", "") ?: ""
    fun setStageModId(ctx: Context, id: String) {
        ctx.getSharedPreferences("colder_mods", Context.MODE_PRIVATE).edit()
            .putString("stageId", id).apply()
    }

    /** 下载验 SHA256、解 zip、校验 mod.json。后台线程调用，返回结果文案。 */
    fun install(ctx: Context, mod: CatalogMod): String {
        return try {
            val bytes = java.net.URL(mod.url).openStream().use { it.readBytes() }
            val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
            if (mod.sha256.isNotEmpty() && !sha.equals(mod.sha256, true)) {
                AppLog.warn("模组", "${mod.id} SHA 校验失败")
                return "安装失败：SHA256 校验不过"
            }
            AppLog.info("模组", "下载完成 ${mod.id} ${mod.version} 字节=${bytes.size} SHA校验通过")
            installZip(ctx, bytes, mod.category)
        } catch (e: Exception) {
            AppLog.warn("模组", "${mod.id} 安装失败 ${e.message}")
            "安装失败：${e.message}"
        }
    }

    fun installZip(ctx: Context, bytes: ByteArray, category: String = ""): String {
        val tmp = File(root(ctx), ".tmp-${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            ZipInputStream(bytes.inputStream()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val name = entry.name.replace("\\", "/")
                    if (!name.contains("..") && !entry.isDirectory) {
                        val f = File(tmp, name)
                        f.parentFile?.mkdirs()
                        f.outputStream().use { zip.copyTo(it) }
                    }
                    entry = zip.nextEntry
                }
            }
            // mod.json 可能在根或一层子目录
            var manifestFile = File(tmp, "mod.json")
            if (!manifestFile.exists()) {
                manifestFile = tmp.walkTopDown().firstOrNull { it.name == "mod.json" }
                    ?: return "安装失败：包里没有 mod.json"
            }
            val base = manifestFile.parentFile ?: tmp
            val man = JSONObject(manifestFile.readText())
            val id = man.optString("id")
            val client = man.optString("client")
            if (id.isEmpty()) return "安装失败：mod.json 缺 id"
            if (client.isEmpty()) return "手机上用不了：纯桌面模组（无 client 入口）"
            val dest = File(root(ctx), id)
            dest.deleteRecursively(); dest.mkdirs()
            base.walkTopDown().forEach { f ->
                if (f.isFile) {
                    val rel = f.relativeTo(base).path
                    val out = File(dest, rel); out.parentFile?.mkdirs()
                    f.copyTo(out, overwrite = true)
                }
            }
            val list = installed(ctx).filter { it.id != id }.toMutableList()
            list.add(Installed(id, man.optString("name").ifEmpty { id },
                man.optString("version"), category, client, true))
            saveInstalled(ctx, list)
            AppLog.info("模组", "安装成功 $id ${man.optString("name")} ${man.optString("version")} 分类=$category")
            return "已安装 ${man.optString("name").ifEmpty { id }}"
        } catch (e: Exception) {
            AppLog.warn("模组", "解包失败 ${e.message}")
            return "安装失败：${e.message}"
        } finally {
            tmp.deleteRecursively()
        }
    }
}
