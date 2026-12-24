package com.kun5201.colder

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 软件内日志：落盘保留，重启不丢；不记凭证，URL 只记域名+路径。 */
object AppLog {
    private var file: File? = null
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA)

    @Synchronized
    fun init(ctx: Context) {
        if (file == null) file = File(ctx.filesDir, "colder.log")
    }

    @Synchronized
    fun log(tag: String, msg: String) {
        val line = "${fmt.format(Date())} [$tag] $msg\n"
        try {
            val f = file ?: return
            if (f.exists() && f.length() > 2_000_000) {
                val tail = f.readText().takeLast(500_000)
                f.writeText(tail)
            }
            f.appendText(line)
        } catch (_: Exception) {
        }
    }

    fun info(tag: String, msg: String) = log(tag, msg)
    fun warn(tag: String, msg: String) = log(tag, "WARN $msg")

    @Synchronized
    fun readAll(): String = try {
        file?.takeIf { it.exists() }?.readText() ?: "（暂无日志）"
    } catch (e: Exception) {
        "读取日志失败：${e.message}"
    }

    @Synchronized
    fun clear() {
        try { file?.writeText("") } catch (_: Exception) {}
    }

    fun safeUrl(url: String): String = try {
        val u = java.net.URL(url)
        "${u.protocol}://${u.host}${u.path}"
    } catch (_: Exception) {
        "(url)"
    }
}

data class Song(
    val platform: String,      // netease/qq/kugou/qishui/bodian/apple/dj
    val id: String,            // 平台歌曲 id / mid / hash
    val name: String,
    val singer: String,
    val album: String = "",
    val cover: String = "",
    val durationSec: Int = 0,
    val extra: String = ""     // albumId / albumMid 等
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("platform", platform); put("id", id); put("name", name)
        put("singer", singer); put("album", album); put("cover", cover)
        put("durationSec", durationSec); put("extra", extra)
    }

    companion object {
        fun fromJson(o: JSONObject): Song = Song(
            o.optString("platform"), o.optString("id"), o.optString("name"),
            o.optString("singer"), o.optString("album"), o.optString("cover"),
            o.optInt("durationSec"), o.optString("extra")
        )
    }
}

object Platforms {
    val keys = listOf("netease", "qq", "kugou", "qishui", "bodian", "apple", "dj")
    val names = mapOf(
        "netease" to "网易", "qq" to "QQ", "kugou" to "酷狗",
        "qishui" to "汽水", "bodian" to "波点", "apple" to "Apple Music", "dj" to "DJ串烧"
    )
    val lxSource = mapOf(
        "netease" to "wy", "qq" to "tx", "kugou" to "kg",
        "qishui" to "qs", "bodian" to "bd"
    )
    val roamingName = mapOf(
        "netease" to "私人漫游", "qq" to "私人漫游", "kugou" to "猜你喜欢",
        "qishui" to "算法推荐", "bodian" to "为你推荐", "apple" to "为你推荐", "dj" to "为你推荐"
    )
}

/** 播放记忆 + 设置，SharedPreferences 落盘。 */
object Memory {
    private const val PREF = "colder_memory"

    fun save(ctx: Context, queue: List<Song>, index: Int, positionMs: Int,
             platform: String, loopMode: Int, shuffle: Boolean) {
        try {
            val arr = JSONArray()
            queue.take(1000).forEach { arr.put(it.toJson()) }
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString("queue", arr.toString())
                .putInt("index", index)
                .putInt("positionMs", positionMs)
                .putString("platform", platform)
                .putInt("loopMode", loopMode)
                .putBoolean("shuffle", shuffle)
                .apply()
        } catch (e: Exception) {
            AppLog.warn("记忆", "保存失败 ${e.message}")
        }
    }

    data class State(val queue: List<Song>, val index: Int, val positionMs: Int,
                     val platform: String, val loopMode: Int, val shuffle: Boolean)

    fun load(ctx: Context): State? {
        return try {
            val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            val raw = p.getString("queue", null) ?: return null
            val arr = JSONArray(raw)
            val queue = (0 until arr.length()).map { Song.fromJson(arr.getJSONObject(it)) }
            if (queue.isEmpty()) return null
            State(queue, p.getInt("index", 0).coerceIn(0, queue.size - 1),
                p.getInt("positionMs", 0), p.getString("platform", "netease") ?: "netease",
                p.getInt("loopMode", 0), p.getBoolean("shuffle", false))
        } catch (_: Exception) {
            null
        }
    }

    fun clear(ctx: Context) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().clear().apply()
    }

    fun enabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean("enabled", true)

    fun setEnabled(ctx: Context, v: Boolean) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", v).apply()
        if (!v) {
            val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            p.edit().remove("queue").remove("index").remove("positionMs").apply()
        }
    }
}
