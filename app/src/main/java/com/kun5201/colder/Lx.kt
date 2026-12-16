package com.kun5201.colder

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

data class LxMeta(
    var id: String, var name: String, var version: String, var author: String,
    var platforms: List<String>, var origin: String, // builtin/url/local
    var sourceUrl: String?, var enabled: Boolean,
    var builtinKey: String?, var updatedAt: Long
) {
    fun toJson() = JSONObject().apply {
        put("id", id); put("name", name); put("version", version); put("author", author)
        put("platforms", JSONArray(platforms)); put("origin", origin)
        put("sourceUrl", sourceUrl ?: ""); put("enabled", enabled)
        put("builtinKey", builtinKey ?: ""); put("updatedAt", updatedAt)
    }
    companion object {
        fun fromJson(o: JSONObject): LxMeta {
            val arr = o.optJSONArray("platforms") ?: JSONArray()
            return LxMeta(
                o.optString("id"), o.optString("name"), o.optString("version"),
                o.optString("author"),
                (0 until arr.length()).map { arr.optString(it) },
                o.optString("origin"), o.optString("sourceUrl").ifEmpty { null },
                o.optBoolean("enabled", true),
                o.optString("builtinKey").ifEmpty { null }, o.optLong("updatedAt")
            )
        }
    }
}

/** 落雪源存储：清单 + 脚本文件；内置 pdone 17 源最新优先。 */
object LxStore {
    data class Builtin(val key: String, val name: String, val seedUpdatedAt: Long) {
        val url get() = "https://raw.githubusercontent.com/pdone/lx-music-source/main/$key/latest.js"
    }

    // 与 iOS 版同一目录/种子时间（2026-12-16 核查），最新优先
    val builtinCatalog = listOf(
        Builtin("xinghai", "XingHai", 1796881014),
        Builtin("xinglan", "XingLan", 1794120458),
        Builtin("feichangdao", "FeiChangDao", 1794120457),
        Builtin("qingliang", "QingLiang", 1794120457),
        Builtin("suyin", "SuYin", 1794120457),
        Builtin("yuningxi", "YuNingXi", 1794120457),
        Builtin("fish", "Fish", 1793249839),
        Builtin("helloworld", "HelloWorld", 1793249839),
        Builtin("hyw", "HYW", 1793249839),
        Builtin("jiexiang", "JieXiang", 1793249839),
        Builtin("changqing", "ChangQing", 1789353934),
        Builtin("huanyin", "HuanYin", 1789353934),
        Builtin("qdy", "QDY", 1789353934),
        Builtin("huibq", "Huibq", 1769068554),
        Builtin("juhe", "JuheApi", 1762939666),
        Builtin("grass", "Grass", 1745223655),
        Builtin("flower", "Flower", 1731656886)
    )

    private fun dir(ctx: Context) = File(ctx.filesDir, "lx-sources").apply { mkdirs() }
    private fun manifestFile(ctx: Context) = File(dir(ctx), "manifest.json")
    fun scriptFile(ctx: Context, id: String) = File(dir(ctx), "$id.js")

    @Synchronized
    fun load(ctx: Context): MutableList<LxMeta> {
        return try {
            val f = manifestFile(ctx)
            if (!f.exists()) return mutableListOf()
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { LxMeta.fromJson(arr.getJSONObject(it)) }.toMutableList()
        } catch (_: Exception) { mutableListOf() }
    }

    @Synchronized
    fun save(ctx: Context, list: List<LxMeta>) {
        try {
            val arr = JSONArray()
            list.forEach { arr.put(it.toJson()) }
            manifestFile(ctx).writeText(arr.toString())
        } catch (e: Exception) { AppLog.warn("LX源", "清单保存失败 ${e.message}") }
    }

    /** 展示/取链顺序：用户自加源在前，内置源按更新时间降序（最新优先）。 */
    fun ordered(ctx: Context): List<LxMeta> {
        val all = load(ctx)
        return all.filter { it.origin != "builtin" } +
            all.filter { it.origin == "builtin" }.sortedByDescending { it.updatedAt }
    }

    private fun tombstones(ctx: Context): MutableSet<String> =
        ctx.getSharedPreferences("lx", Context.MODE_PRIVATE)
            .getStringSet("tombstones", emptySet())?.toMutableSet() ?: mutableSetOf()

    fun addTombstone(ctx: Context, key: String) {
        val s = tombstones(ctx); s.add(key)
        ctx.getSharedPreferences("lx", Context.MODE_PRIVATE).edit()
            .putStringSet("tombstones", s).apply()
    }

    fun headerValue(script: String, key: String): String {
        val head = script.take(4096)
        val idx = head.indexOf("@$key")
        if (idx < 0) return ""
        val line = head.substring(idx + key.length + 1).lineSequence().firstOrNull() ?: ""
        return line.trim().removeSuffix("*/").trim()
    }

    fun decodeScript(bytes: ByteArray): String? {
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte())
            return String(bytes, Charsets.UTF_16LE)
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte())
            return String(bytes, Charsets.UTF_16BE)
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte())
            return String(bytes.copyOfRange(3, bytes.size), Charsets.UTF_8)
        if (bytes.size >= 64) {
            val sample = bytes.take(512)
            val oddZeros = sample.withIndex().count { it.index % 2 == 1 && it.value == 0.toByte() }
            val evenZeros = sample.withIndex().count { it.index % 2 == 0 && it.value == 0.toByte() }
            val pairs = sample.size / 2
            if (oddZeros > pairs * 3 / 4 && evenZeros < pairs / 4) return String(bytes, Charsets.UTF_16LE)
            if (evenZeros > pairs * 3 / 4 && oddZeros < pairs / 4) return String(bytes, Charsets.UTF_16BE)
        }
        return try {
            val s = String(bytes, Charsets.UTF_8)
            if (s.contains('\uFFFD')) String(bytes, charset("GB18030")) else s
        } catch (_: Exception) {
            try { String(bytes, charset("GB18030")) } catch (_: Exception) { null }
        }
    }

    /** 导入脚本（已下载/已读文件）：落盘 + 清单；同名原地更新保启用状态。 */
    @Synchronized
    fun importScript(ctx: Context, script: String, origin: String, sourceUrl: String?,
                     builtinKey: String? = null, updatedAt: Long = System.currentTimeMillis() / 1000): LxMeta {
        val name = headerValue(script, "name").ifEmpty { builtinKey ?: "未命名源" }
        val list = load(ctx)
        val existing = list.firstOrNull {
            (builtinKey != null && it.builtinKey == builtinKey) ||
                (origin != "builtin" && it.name == name && it.origin != "builtin")
        }
        val meta = existing ?: LxMeta(UUID.randomUUID().toString(), name, "", "",
            emptyList(), origin, sourceUrl, true, builtinKey, updatedAt)
        meta.name = name
        meta.version = headerValue(script, "version")
        meta.author = headerValue(script, "author")
        meta.origin = origin
        meta.sourceUrl = sourceUrl
        meta.updatedAt = updatedAt
        scriptFile(ctx, meta.id).writeText(script)
        if (existing == null) list.add(meta)
        save(ctx, list)
        AppLog.info("LX源", "导入《$name》v${meta.version} origin=$origin")
        return meta
    }

    /** 首次启动播种内置 17 源（后台线程调用）；删过的墓碑不复活。 */
    fun ensureBuiltin(ctx: Context) {
        val existing = load(ctx)
        val tombs = tombstones(ctx)
        var ok = 0; var fail = 0
        for (item in builtinCatalog) {
            if (tombs.contains(item.key)) continue
            if (existing.any { it.builtinKey == item.key || it.sourceUrl == item.url }) continue
            try {
                val r = Http.request(item.url, timeoutMs = 20000)
                val script = decodeScript(r.body.toByteArray(Charsets.UTF_8))
                if (r.code == 200 && script != null && script.length > 100) {
                    importScript(ctx, script, "builtin", item.url, item.key, item.seedUpdatedAt)
                    ok++
                } else fail++
            } catch (e: Exception) {
                fail++
                AppLog.warn("LX源", "内置《${item.name}》下载失败 ${e.message}")
            }
        }
        if (ok + fail > 0) AppLog.info("LX源", "内置源播种 成功=$ok 失败=$fail（失败下次启动重试）")
    }

    /** URL/内置源检查更新：内容变了才替换，updatedAt 刷新自动排前。 */
    fun refreshAll(ctx: Context) {
        for (meta in load(ctx)) {
            val url = meta.sourceUrl ?: continue
            try {
                val r = Http.request(url, timeoutMs = 20000)
                if (r.code != 200) continue
                val old = scriptFile(ctx, meta.id).takeIf { it.exists() }?.readText()
                if (old != r.body && r.body.length > 100) {
                    importScript(ctx, r.body, meta.origin, url, meta.builtinKey)
                    AppLog.info("LX源", "《${meta.name}》已更新")
                }
            } catch (_: Exception) {}
        }
    }
}

/** 单个源脚本的 WebView JS 宿主（lx 协议 2.0.0）。 */
class LxHost(private val ctx: Context, private val meta: LxMeta, private val script: String) {
    @Volatile var platforms: List<String> = emptyList()
    @Volatile var qualitys: Map<String, List<String>> = emptyMap()
    @Volatile private var ready = false
    private val readyLatch = CountDownLatch(1)
    private var webView: WebView? = null
    private val pending = ConcurrentHashMap<String, Pair<CountDownLatch, Array<String?>>>()
    private val main = Handler(Looper.getMainLooper())

    inner class Bridge {
        @JavascriptInterface
        fun inited(json: String) {
            try {
                val sources = JSONObject(json).optJSONObject("sources") ?: JSONObject()
                val plats = ArrayList<String>()
                val quals = HashMap<String, List<String>>()
                val keys = sources.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = sources.optJSONObject(k) ?: continue
                    val actions = v.optJSONArray("actions")
                    val hasMusic = actions != null &&
                        (0 until actions.length()).any { actions.optString(it) == "musicUrl" }
                    if (hasMusic && k != "local") {
                        plats.add(k)
                        val q = v.optJSONArray("qualitys")
                        quals[k] = if (q != null) (0 until q.length()).map { q.optString(it) } else emptyList()
                    }
                }
                platforms = plats; qualitys = quals
                AppLog.info("LX源", "《${meta.name}》inited 平台=${plats.joinToString(",")}")
            } catch (e: Exception) {
                AppLog.warn("LX源", "《${meta.name}》inited 解析失败 ${e.message}")
            }
            ready = true
            readyLatch.countDown()
        }

        @JavascriptInterface
        fun result(token: String, json: String) {
            pending[token]?.let { it.second[0] = json; it.first.countDown() }
        }

        @JavascriptInterface
        fun error(token: String, msg: String) {
            pending[token]?.let { it.second[1] = msg; it.first.countDown() }
        }

        @JavascriptInterface
        fun http(id: String, url: String, optsJson: String) {
            Thread {
                var code = 0; var body = ""; var err = ""
                val headers = JSONObject()
                try {
                    val opts = JSONObject(optsJson)
                    val method = opts.optString("method", "GET").uppercase()
                    val hdrs = HashMap<String, String>()
                    opts.optJSONObject("headers")?.let { h ->
                        val ks = h.keys()
                        while (ks.hasNext()) { val k = ks.next(); hdrs[k] = h.optString(k) }
                    }
                    var reqBody: String? = null
                    when {
                        opts.has("body") && !opts.isNull("body") -> {
                            val b = opts.get("body")
                            reqBody = if (b is JSONObject || b is JSONArray) b.toString() else b.toString()
                            if (hdrs.keys.none { it.equals("Content-Type", true) } && b is JSONObject)
                                hdrs["Content-Type"] = "application/json"
                        }
                        opts.has("form") && !opts.isNull("form") -> {
                            val f = opts.optJSONObject("form")
                            if (f != null) {
                                val ks = f.keys(); val parts = ArrayList<String>()
                                while (ks.hasNext()) { val k = ks.next(); parts.add("${Http.enc(k)}=${Http.enc(f.optString(k))}") }
                                reqBody = parts.joinToString("&")
                                hdrs["Content-Type"] = "application/x-www-form-urlencoded"
                            }
                        }
                    }
                    val timeout = opts.optInt("timeout", 15000).coerceIn(2000, 30000)
                    val r = Http.request(url, method, reqBody, hdrs, timeout)
                    code = r.code; body = r.body
                    r.headers.forEach { (k, v) -> headers.put(k, v) }
                } catch (e: Exception) {
                    err = e.message ?: "http error"
                }
                val resp = JSONObject().apply {
                    put("statusCode", code); put("headers", headers); put("body", body); put("url", url)
                }
                val js = "window.__lxHttpDone(" + JSONObject.quote(id) + "," +
                    (if (err.isEmpty()) "null" else JSONObject.quote(err)) + "," +
                    JSONObject.quote(resp.toString()) + ")"
                main.post { webView?.evaluateJavascript(js, null) }
            }.start()
        }

        @JavascriptInterface
        fun md5(s: String): String =
            MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        @JavascriptInterface
        fun randomBytesB64(size: Int): String {
            val b = ByteArray(size.coerceIn(0, 1024))
            SecureRandom().nextBytes(b)
            return Base64.encodeToString(b, Base64.NO_WRAP)
        }

        @JavascriptInterface
        fun aesEncryptB64(dataB64: String, mode: String, keyB64: String, ivB64: String): String {
            return try {
                val data = Base64.decode(dataB64, Base64.DEFAULT)
                val key = Base64.decode(keyB64, Base64.DEFAULT)
                val transformation = when {
                    mode.contains("ecb", true) -> "AES/ECB/PKCS5Padding"
                    mode.contains("cfb", true) -> "AES/CFB/NoPadding"
                    mode.contains("ofb", true) -> "AES/OFB/NoPadding"
                    else -> "AES/CBC/PKCS5Padding"
                }
                val cipher = Cipher.getInstance(transformation)
                val keySpec = SecretKeySpec(key, "AES")
                if (transformation.contains("ECB")) cipher.init(Cipher.ENCRYPT_MODE, keySpec)
                else cipher.init(Cipher.ENCRYPT_MODE, keySpec,
                    IvParameterSpec(Base64.decode(ivB64, Base64.DEFAULT)))
                Base64.encodeToString(cipher.doFinal(data), Base64.NO_WRAP)
            } catch (_: Exception) { "" }
        }

        @JavascriptInterface
        fun log(msg: String) { AppLog.info("LX源·${meta.name}", msg.take(300)) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun start() {
        main.post {
            if (webView != null) return@post
            val wv = WebView(ctx)
            wv.settings.javaScriptEnabled = true
            wv.settings.domStorageEnabled = true
            wv.addJavascriptInterface(Bridge(), "Native")
            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    view.evaluateJavascript(bootstrap(), null)
                    view.evaluateJavascript(script, null)
                }
            }
            webView = wv
            wv.loadDataWithBaseURL(null, "<html><body></body></html>", "text/html", "utf-8", null)
        }
    }

    fun awaitReady(timeoutSec: Long): Boolean {
        start()
        return readyLatch.await(timeoutSec, TimeUnit.SECONDS) && ready
    }

    /** 调 handler 取 musicUrl；后台线程调用，超时返回 null。 */
    fun musicUrl(lxPlatform: String, quality: String, song: Song, timeoutSec: Long = 20): String? {
        if (!awaitReady(10)) return null
        val token = UUID.randomUUID().toString()
        val latch = CountDownLatch(1)
        val box = arrayOfNulls<String>(2)
        pending[token] = latch to box
        val info = JSONObject().apply {
            put("name", song.name); put("singer", song.singer)
            put("albumName", song.album); put("interval", song.durationSec)
            put("img", song.cover); put("source", lxPlatform)
            put("songmid", song.id); put("id", song.id); put("mid", song.id)
            put("hash", song.id); put("albumId", song.extra); put("albumMid", song.extra)
        }
        val payload = JSONObject().apply {
            put("source", lxPlatform); put("action", "musicUrl")
            put("info", JSONObject().apply { put("type", quality); put("musicInfo", info) })
        }
        val js = "window.__lxCall(" + JSONObject.quote(token) + "," +
            JSONObject.quote(payload.toString()) + ")"
        main.post { webView?.evaluateJavascript(js, null) }
        val done = latch.await(timeoutSec, TimeUnit.SECONDS)
        pending.remove(token)
        if (!done) { AppLog.warn("LX源", "《${meta.name}》取链超时"); return null }
        val raw = box[0] ?: run {
            AppLog.warn("LX源", "《${meta.name}》取链失败 ${box[1]?.take(120)}")
            return null
        }
        // 返回值可能是字符串或 {url:...} 对象
        val url = try {
            val v = org.json.JSONTokener(raw).nextValue()
            when (v) {
                is String -> v
                is JSONObject -> v.optString("url")
                else -> ""
            }
        } catch (_: Exception) { raw.trim('"') }
        return url.takeIf { it.startsWith("http") && it.length <= 4096 }
    }

    private fun bootstrap(): String {
        val info = JSONObject().apply {
            put("name", meta.name); put("version", meta.version)
            put("author", meta.author); put("description", ""); put("homepage", "")
            put("rawScript", script)
        }
        return """
        window.__lxCbs = {}; window.__lxSeq = 0; window.__lxHandler = null;
        window.__lxHttpDone = function(id, err, respJson) {
          var cb = window.__lxCbs[id]; if (!cb) return; delete window.__lxCbs[id];
          if (err) { cb(new Error(err), null, null); return; }
          var resp = JSON.parse(respJson);
          var body = resp.body;
          try { body = JSON.parse(resp.body); } catch(e) {}
          resp.body = body;
          cb(null, resp, body);
        };
        window.__lxCall = function(token, payloadJson) {
          try {
            var p = JSON.parse(payloadJson);
            var r = window.__lxHandler(p);
            Promise.resolve(r).then(function(v) {
              Native.result(token, JSON.stringify(v === undefined ? null : v));
            }).catch(function(e) { Native.error(token, String(e && e.message || e)); });
          } catch(e) { Native.error(token, String(e && e.message || e)); }
        };
        function b64ToBytes(b64) {
          var bin = atob(b64); var arr = new Uint8Array(bin.length);
          for (var i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
          return arr;
        }
        function bytesToB64(bytes) {
          var bin = ''; var arr = new Uint8Array(bytes);
          for (var i = 0; i < arr.length; i++) bin += String.fromCharCode(arr[i]);
          return btoa(bin);
        }
        function toBytes(data) {
          if (typeof data === 'string') return new TextEncoder().encode(data);
          if (data instanceof Uint8Array) return data;
          if (Array.isArray(data)) return new Uint8Array(data);
          if (data && data.buffer) return new Uint8Array(data.buffer);
          return new TextEncoder().encode(String(data));
        }
        window.Buffer = {
          from: function(data, enc) {
            if (typeof data === 'string') {
              if (enc === 'base64') return b64ToBytes(data);
              if (enc === 'hex') {
                var arr = new Uint8Array(data.length / 2);
                for (var i = 0; i < arr.length; i++) arr[i] = parseInt(data.substr(i * 2, 2), 16);
                return arr;
              }
              return new TextEncoder().encode(data);
            }
            return toBytes(data);
          }
        };
        window.lx = {
          version: '2.0.0', env: 'mobile',
          EVENT_NAMES: { request: 'request', inited: 'inited', updateAlert: 'updateAlert' },
          currentScriptInfo: ${info},
          on: function(event, fn) {
            if (event === 'request') window.__lxHandler = fn;
            return Promise.resolve();
          },
          send: function(event, data) {
            if (event === 'inited') Native.inited(JSON.stringify(data || {}));
            return Promise.resolve();
          },
          request: function(url, options, cb) {
            if (typeof options === 'function') { cb = options; options = {}; }
            var id = 'h' + (++window.__lxSeq);
            window.__lxCbs[id] = cb;
            Native.http(id, url, JSON.stringify(options || {}));
            return function() { delete window.__lxCbs[id]; };
          },
          utils: {
            crypto: {
              md5: function(s) { return Native.md5(String(s)); },
              randomBytes: function(size) { return b64ToBytes(Native.randomBytesB64(size)); },
              aesEncrypt: function(data, mode, key, iv) {
                var out = Native.aesEncryptB64(bytesToB64(toBytes(data)), String(mode),
                  bytesToB64(toBytes(key)), iv ? bytesToB64(toBytes(iv)) : '');
                return b64ToBytes(out);
              },
              rsaEncrypt: function() { return new Uint8Array(0); }
            },
            buffer: {
              from: function(data, enc) { return window.Buffer.from(data, enc); },
              bufToString: function(buf, enc) {
                var bytes = toBytes(buf);
                if (enc === 'base64') return bytesToB64(bytes);
                if (enc === 'hex') {
                  var s = '';
                  for (var i = 0; i < bytes.length; i++) s += ('0' + bytes[i].toString(16)).slice(-2);
                  return s;
                }
                return new TextDecoder().decode(bytes);
              }
            },
            zlib: {
              inflate: function() { return Promise.reject(new Error('zlib unsupported')); },
              deflate: function() { return Promise.reject(new Error('zlib unsupported')); }
            }
          }
        };
        window.console = {
          log: function() { Native.log(Array.prototype.join.call(arguments, ' ')); },
          info: function() { Native.log(Array.prototype.join.call(arguments, ' ')); },
          warn: function() { Native.log(Array.prototype.join.call(arguments, ' ')); },
          error: function() { Native.log(Array.prototype.join.call(arguments, ' ')); },
          debug: function() {}
        };
        """.trimIndent()
    }
}

/** 落雪兜底取链：用户源优先，内置源最新优先逐个试。 */
object LxResolver {
    private val hosts = ConcurrentHashMap<String, LxHost>()

    fun resolve(ctx: Context, song: Song): String? = resolveQ(ctx, song, null)?.first

    /** 返回 直链 to 实际档位；preferred 为用户所选档，优先试该档再逐档降。 */
    fun resolveQ(ctx: Context, song: Song, preferred: String?): Pair<String, String>? {
        val lxPlatform = Platforms.lxSource[song.platform] ?: return null
        val sources = LxStore.ordered(ctx).filter { it.enabled }
        if (sources.isEmpty()) return null
        val deadline = System.currentTimeMillis() + 90_000
        for (meta in sources) {
            if (System.currentTimeMillis() > deadline) break
            val scriptFile = LxStore.scriptFile(ctx, meta.id)
            if (!scriptFile.exists()) continue
            val host = hosts.getOrPut(meta.id) {
                LxHost(ctx.applicationContext, meta, scriptFile.readText())
            }
            if (!host.awaitReady(10)) {
                AppLog.warn("LX源", "《${meta.name}》未就绪（inited 超时），跳过")
                continue
            }
            if (host.platforms.isNotEmpty() && lxPlatform !in host.platforms) continue
            // 同步清单里的覆盖平台，方便管理页显示
            if (meta.platforms != host.platforms) {
                val list = LxStore.load(ctx)
                list.firstOrNull { it.id == meta.id }?.platforms = host.platforms
                LxStore.save(ctx, list)
            }
            val declared = host.qualitys[lxPlatform] ?: emptyList()
            val all = listOf("master", "atmos", "flac24bit", "hires", "flac", "320k", "192k", "128k")
            val ordered = if (preferred != null && preferred in all)
                listOf(preferred) + all.filter { it != preferred } else all
            val qualities = ordered.filter { declared.isEmpty() || it in declared }
            for (q in qualities) {
                if (System.currentTimeMillis() > deadline) break
                val url = host.musicUrl(lxPlatform, q, song)
                if (url != null) {
                    AppLog.info("LX源", "《${meta.name}》取链成功 平台=$lxPlatform 档位=$q ${AppLog.safeUrl(url)}")
                    return url to q
                }
            }
        }
        AppLog.warn("LX源", "全部源取链失败 ${song.name}")
        return null
    }

    fun invalidate(id: String) { hosts.remove(id) }
}
