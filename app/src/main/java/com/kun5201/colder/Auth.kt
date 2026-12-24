package com.kun5201.colder

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/** 账号凭证：AndroidKeyStore AES-GCM 加密落盘，只存本机，日志绝不记值。 */
object Auth {
    private const val PREF = "colder_auth"
    private const val ALIAS = "colder_auth_key"

    val loginUrls = mapOf(
        "netease" to "https://music.163.com/#/login",
        "qq" to "https://y.qq.com/",
        "kugou" to "https://www.kugou.com/",
        "qishui" to "https://www.qishui.com/",
        "bodian" to "https://music.kuwo.cn/"
    )
    val cookieUrls = mapOf(
        "netease" to listOf("https://music.163.com"),
        "qq" to listOf("https://y.qq.com", "https://c.y.qq.com", "https://qq.com"),
        "kugou" to listOf("https://www.kugou.com", "https://kugou.com"),
        "qishui" to listOf("https://www.qishui.com", "https://qishui.com"),
        "bodian" to listOf("https://music.kuwo.cn", "https://kuwo.cn")
    )
    /** 登录成功标志 cookie 名（任一命中视为已登录） */
    val loginMarks = mapOf(
        "netease" to listOf("MUSIC_U"),
        "qq" to listOf("qm_keyst", "qqmusic_key", "p_skey"),
        "kugou" to listOf("KuGoo", "kg_mid", "userid"),
        "qishui" to listOf("sessionid", "sid_tt"),
        "bodian" to listOf("kw_token", "userid", "t3"),
        "dj" to listOf("token") // DJ串烧 token 以 cookie 形式加密落盘
    )

    private fun key(): javax.crypto.SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(ct, Base64.NO_WRAP)
    }

    private fun decrypt(raw: String): String? = try {
        val parts = raw.split(":", limit = 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(),
            GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
        String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
    } catch (_: Exception) { null }

    fun saveCookie(ctx: Context, platform: String, cookie: String) {
        val clean = cookie.replace("\n", " ").trim()
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("cookie_$platform", encrypt(clean)).apply()
        AppLog.info("登录", "${Platforms.names[platform]} 凭证已保存（加密落盘）")
    }

    fun cookie(ctx: Context, platform: String): String {
        val raw = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("cookie_$platform", null) ?: return ""
        return decrypt(raw) ?: ""
    }

    fun isLoggedIn(ctx: Context, platform: String): Boolean {
        val c = cookie(ctx, platform)
        if (c.isEmpty()) return false
        val marks = loginMarks[platform] ?: return true
        return marks.any { c.contains("$it=") }
    }

    fun logout(ctx: Context, platform: String) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .remove("cookie_$platform").remove("name_$platform").apply()
        AppLog.info("登录", "${Platforms.names[platform]} 已退出")
    }

    fun saveName(ctx: Context, platform: String, name: String) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("name_$platform", name).apply()
    }

    fun name(ctx: Context, platform: String): String =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("name_$platform", "") ?: ""

    /** 拉账号信息验证登录态，成功返回昵称。 */
    fun fetchAccount(ctx: Context, platform: String): String? {
        val cookie = cookie(ctx, platform)
        if (cookie.isEmpty()) return null
        return try {
            when (platform) {
                "netease" -> {
                    val r = Http.request("https://music.163.com/api/nuser/account/get",
                        headers = mapOf("Cookie" to cookie, "Referer" to "https://music.163.com/"))
                    val o = JSONObject(r.body)
                    val profile = o.optJSONObject("profile")
                    val nick = profile?.optString("nickname") ?: ""
                    if (nick.isNotEmpty()) {
                        saveName(ctx, platform, nick)
                        val uid = profile?.optLong("userId") ?: 0
                        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                            .putLong("uid_$platform", uid).apply()
                        nick
                    } else null
                }
                "qq" -> {
                    val uin = Regex("(?:^|;\\s*)uin=o?(\\d+)").find(cookie)?.groupValues?.get(1) ?: ""
                    if (uin.isEmpty()) return if (isLoggedIn(ctx, platform)) "QQ用户" else null
                    ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                        .putString("uin_qq", uin).apply()
                    val r = Http.get(
                        "https://c.y.qq.com/rsc/fcgi-bin/fcg_get_profile_homepage.fcg?g_tk=5381&uin=$uin&format=json&inCharset=utf8&outCharset=utf-8",
                        mapOf("Cookie" to cookie, "Referer" to "https://y.qq.com/"))
                    val nick = JSONObject(r).optJSONObject("data")?.optJSONObject("creator")
                        ?.optString("nick") ?: ""
                    val name = nick.ifEmpty { "QQ用户$uin" }
                    saveName(ctx, platform, name); name
                }
                "kugou" -> {
                    val nick = Regex("NickName=([^;]+)").find(cookie)?.groupValues?.get(1)
                        ?.let { java.net.URLDecoder.decode(it, "UTF-8") } ?: ""
                    val name = nick.ifEmpty { if (isLoggedIn(ctx, platform)) "酷狗用户" else "" }
                    if (name.isEmpty()) null else { saveName(ctx, platform, name); name }
                }
                "qishui" -> if (isLoggedIn(ctx, platform)) {
                    saveName(ctx, platform, "汽水用户"); "汽水用户"
                } else null
                "bodian" -> if (isLoggedIn(ctx, platform)) {
                    saveName(ctx, platform, "波点用户"); "波点用户"
                } else null
                "dj" -> if (isLoggedIn(ctx, platform)) {
                    val n = name(ctx, platform).ifEmpty { "DJ用户" }
                    saveName(ctx, platform, n); n
                } else null
                "apple" -> if (cookie.isNotEmpty()) {
                    saveName(ctx, platform, "Apple Music"); "Apple Music"
                } else null
                else -> null
            }
        } catch (e: Exception) {
            AppLog.warn("登录", "${Platforms.names[platform]} 账号校验失败 ${e.message}")
            null
        }
    }

    fun saveUid(ctx: Context, platform: String, uid: Long) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putLong("uid_$platform", uid).apply()
    }

    fun uid(ctx: Context, platform: String): Long =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getLong("uid_$platform", 0)

    fun qqUin(ctx: Context): String =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("uin_qq", "") ?: ""
}
