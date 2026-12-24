package com.kun5201.colder

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Random

object Http {
    const val UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    data class Resp(val code: Int, val body: String, val headers: Map<String, String>)

    fun request(url: String, method: String = "GET", body: String? = null,
                headers: Map<String, String> = emptyMap(), timeoutMs: Int = 15000): Resp {
        var conn: HttpURLConnection? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = method
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", UA)
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..399) conn.inputStream else conn.errorStream
            val text = stream?.let {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() }
            } ?: ""
            val hs = HashMap<String, String>()
            conn.headerFields.forEach { (k, v) -> if (k != null && v.isNotEmpty()) hs[k.lowercase()] = v.joinToString(",") }
            return Resp(code, text, hs)
        } finally {
            conn?.disconnect()
        }
    }

    fun get(url: String, headers: Map<String, String> = emptyMap()): String =
        request(url, "GET", null, headers).body

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}

object Api {

    // ---------- 搜索 ----------
    fun search(platform: String, keyword: String, page: Int = 1): List<Song> {
        return try {
            when (platform) {
                "netease" -> neteaseSearch(keyword, page)
                "qq" -> qqSearch(keyword, page)
                "kugou" -> kugouSearch(keyword, page)
                "qishui" -> qishuiSearch(keyword)
                "bodian" -> bodianSearch(keyword, page)
                "apple" -> appleSearch(keyword)
                "dj" -> DjApi.search(keyword)
                else -> emptyList()
            }
        } catch (e: Exception) {
            AppLog.warn("搜索", "$platform 失败 ${e.message}")
            emptyList()
        }
    }

    private fun neteaseSearch(kw: String, page: Int): List<Song> {
        val body = "s=${Http.enc(kw)}&type=1&offset=${(page - 1) * 30}&limit=30"
        val r = Http.request("https://music.163.com/api/search/get/web?csrf_token=", "POST", body,
            mapOf("Referer" to "https://music.163.com/", "Content-Type" to "application/x-www-form-urlencoded"))
        val songs = JSONObject(r.body).optJSONObject("result")?.optJSONArray("songs") ?: return emptyList()
        return (0 until songs.length()).map { i ->
            val s = songs.getJSONObject(i)
            val artists = s.optJSONArray("artists")
            val singer = if (artists != null) (0 until artists.length())
                .joinToString("、") { artists.getJSONObject(it).optString("name") } else ""
            val album = s.optJSONObject("album")
            Song("netease", s.optLong("id").toString(), s.optString("name"), singer,
                album?.optString("name") ?: "", album?.optString("picUrl") ?: "",
                s.optInt("duration") / 1000)
        }
    }

    private fun qqSearch(kw: String, page: Int): List<Song> {
        val url = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp?ct=24&qqmusic_ver=1298&new_json=1" +
            "&remoteplace=txt.yqq.song&searchid=1&t=0&aggr=1&cr=1&catZhida=1&lossless=0&flag_qc=0" +
            "&p=$page&n=30&w=${Http.enc(kw)}&g_tk=5381&loginUin=0&hostUin=0&format=json" +
            "&inCharset=utf8&outCharset=utf-8&notice=0&platform=yqq.json&needNewCode=0"
        val r = Http.get(url, mapOf("Referer" to "https://y.qq.com/"))
        val list = JSONObject(r).optJSONObject("data")?.optJSONObject("song")
            ?.optJSONArray("list") ?: return emptyList()
        return (0 until list.length()).map { i -> qqSong(list.getJSONObject(i)) }
    }

    private fun qqSong(s: JSONObject): Song {
        val singerArr = s.optJSONArray("singer")
        val singer = if (singerArr != null) (0 until singerArr.length())
            .joinToString("、") { singerArr.getJSONObject(it).optString("name") } else ""
        val album = s.optJSONObject("album")
        val albumMid = album?.optString("mid") ?: s.optString("albummid")
        val cover = if (albumMid.isNotEmpty())
            "https://y.gtimg.cn/music/photo_new/T002R300x300M000$albumMid.jpg" else ""
        return Song("qq", s.optString("mid").ifEmpty { s.optString("songmid") },
            s.optString("name").ifEmpty { s.optString("songname") }, singer,
            album?.optString("name") ?: s.optString("albumname"), cover,
            s.optInt("interval"), albumMid)
    }

    private fun kugouSearch(kw: String, page: Int): List<Song> {
        val url = "https://mobilecdn.kugou.com/api/v3/search/song?format=json&keyword=${Http.enc(kw)}" +
            "&page=$page&pagesize=30&showtype=1"
        val r = Http.get(url)
        val info = JSONObject(r).optJSONObject("data")?.optJSONArray("info") ?: return emptyList()
        return (0 until info.length()).map { i -> kugouSong(info.getJSONObject(i)) }
    }

    private fun kugouSong(s: JSONObject): Song {
        val cover = s.optString("imgurl").replace("{size}", "240")
        return Song("kugou", s.optString("hash"), s.optString("songname"),
            s.optString("singername"), s.optString("album_name"), cover,
            s.optInt("duration"), s.optString("album_id"))
    }

    private fun qishuiSearch(kw: String): List<Song> {
        // 汽水 luna/pc 搜索（匿名构造，服务端可能要求登录，如实返回空）
        val url = "https://api.qishui.com/luna/pc/search/track?aid=386088&q=${Http.enc(kw)}" +
            "&cursor=&search_id=&search_method=input"
        val r = Http.get(url, mapOf("Referer" to "https://www.qishui.com/"))
        val root = JSONObject(r)
        val tracks = root.optJSONObject("result_groups")?.let { g ->
            val keys = g.keys()
            var arr: JSONArray? = null
            while (keys.hasNext()) {
                val v = g.optJSONArray(keys.next())
                if (v != null && v.length() > 0) { arr = v; break }
            }
            arr
        } ?: root.optJSONArray("tracks") ?: return emptyList()
        val out = ArrayList<Song>()
        for (i in 0 until tracks.length()) {
            val t = tracks.getJSONObject(i).optJSONObject("track") ?: tracks.getJSONObject(i)
            val artists = t.optJSONArray("artists")
            val singer = if (artists != null) (0 until artists.length())
                .joinToString("、") { artists.getJSONObject(it).optString("name") } else ""
            val cover = t.optJSONObject("album")?.optJSONObject("url_cover")
                ?.optJSONArray("urls")?.optString(0) ?: ""
            out.add(Song("qishui", t.optString("id"), t.optString("name"), singer,
                t.optJSONObject("album")?.optString("name") ?: "", cover,
                t.optInt("duration") / 1000))
        }
        return out
    }

    private fun bodianSearch(kw: String, page: Int): List<Song> {
        // 波点无公开匿名接口，走同系酷我接口（界面如实标注来源为酷我系）
        val url = "http://search.kuwo.cn/r.s?all=${Http.enc(kw)}&ft=music&itemset=web_2013" +
            "&client=kt&pn=${page - 1}&rn=30&rformat=json&encoding=utf8"
        val r = Http.get(url)
        val list = JSONObject(r).optJSONArray("abslist") ?: return emptyList()
        return (0 until list.length()).map { i ->
            val s = list.getJSONObject(i)
            val pic = s.optString("web_albumpic_short")
            Song("bodian", s.optString("MUSICRID").removePrefix("MUSIC_"),
                s.optString("SONGNAME"), s.optString("ARTIST"), s.optString("ALBUM"),
                if (pic.isNotEmpty()) "https://img1.kuwo.cn/star/albumcover/240/$pic" else "",
                s.optInt("DURATION"))
        }
    }

    private fun appleSearch(kw: String): List<Song> {
        val url = "https://itunes.apple.com/search?term=${Http.enc(kw)}&entity=song&country=CN&limit=30"
        val r = Http.get(url)
        val results = JSONObject(r).optJSONArray("results") ?: return emptyList()
        return (0 until results.length()).map { i ->
            val s = results.getJSONObject(i)
            Song("apple", s.optLong("trackId").toString(), s.optString("trackName"),
                s.optString("artistName"), s.optString("collectionName"),
                s.optString("artworkUrl100").replace("100x100", "300x300"),
                s.optLong("trackTimeMillis").toInt() / 1000, s.optString("previewUrl"))
        }
    }

    // ---------- 推荐 / 私人漫游 ----------
    fun recommend(platform: String, page: Int = 1): List<Song> {
        return try {
            when (platform) {
                "netease" -> neteasePlaylistSongs("3778678").shuffled()
                "qq" -> qqToplist(26)
                "kugou" -> kugouRank(8888)
                "qishui" -> qishuiSearch("热门").ifEmpty { search("netease", "热门歌曲").map { it.copy(platform = "qishui") } }
                "bodian" -> bodianSearch("热门歌曲", page)
                "apple" -> appleTop()
                "dj" -> DjApi.recommend()
                else -> emptyList()
            }
        } catch (e: Exception) {
            AppLog.warn("推荐", "$platform 失败 ${e.message}")
            emptyList()
        }
    }

    /** 私人漫游一批：推荐打乱 + 热门搜索补齐，去重由调用方做。 */
    fun roamingBatch(platform: String): List<Song> {
        val base = recommend(platform).shuffled()
        if (base.size >= 20) return base
        val extra = search(platform, listOf("新歌", "热歌", "流行", "经典").random())
        return (base + extra).distinctBy { it.id }
    }

    private fun neteasePlaylistSongs(id: String): List<Song> {
        val r = Http.get("https://music.163.com/api/playlist/detail?id=$id",
            mapOf("Referer" to "https://music.163.com/"))
        val tracks = JSONObject(r).optJSONObject("result")?.optJSONArray("tracks") ?: return emptyList()
        return (0 until tracks.length()).map { i ->
            val s = tracks.getJSONObject(i)
            val artists = s.optJSONArray("artists")
            val singer = if (artists != null) (0 until artists.length())
                .joinToString("、") { artists.getJSONObject(it).optString("name") } else ""
            val album = s.optJSONObject("album")
            Song("netease", s.optLong("id").toString(), s.optString("name"), singer,
                album?.optString("name") ?: "", album?.optString("picUrl") ?: "",
                s.optInt("duration") / 1000)
        }
    }

    private fun qqToplist(topId: Int): List<Song> {
        val url = "https://c.y.qq.com/v8/fcg-bin/fcg_v8_toplist_cp.fcg?tpl=3&page=detail" +
            "&topid=$topId&type=top&song_begin=0&song_num=30&g_tk=5381&format=json" +
            "&inCharset=utf8&outCharset=utf-8"
        val r = Http.get(url, mapOf("Referer" to "https://y.qq.com/"))
        val list = JSONObject(r).optJSONArray("songlist") ?: return emptyList()
        return (0 until list.length()).map { i ->
            qqSong(list.getJSONObject(i).optJSONObject("data") ?: JSONObject())
        }.filter { it.id.isNotEmpty() }
    }

    private fun kugouRank(rankId: Int): List<Song> {
        val url = "http://mobilecdn.kugou.com/api/v3/rank/song?version=9108&ranktype=1&plat=0" +
            "&pagesize=30&area_code=1&page=1&rankid=$rankId&with_res_tag=1"
        val r = Http.get(url)
        val info = JSONObject(r).optJSONObject("data")?.optJSONArray("info") ?: return emptyList()
        return (0 until info.length()).map { i -> kugouSong(info.getJSONObject(i)) }
    }

    private fun appleTop(): List<Song> {
        val r = Http.get("https://rss.applemarketingtools.com/api/v2/cn/music/most-played/30/songs.json")
        val results = JSONObject(r).optJSONObject("feed")?.optJSONArray("results") ?: return emptyList()
        return (0 until results.length()).map { i ->
            val s = results.getJSONObject(i)
            Song("apple", s.optString("id"), s.optString("name"), s.optString("artistName"),
                "", s.optString("artworkUrl100").replace("100x100", "300x300"), 0, "")
        }
    }

    // ---------- 排行榜 ----------
    data class Chart(val name: String, val cover: String = "", val songs: () -> List<Song>)

    fun charts(platform: String): List<Chart> = when (platform) {
        "netease" -> listOf(
            Chart("飙升榜") { neteasePlaylistSongs("19723756") },
            Chart("新歌榜") { neteasePlaylistSongs("3779629") },
            Chart("热歌榜") { neteasePlaylistSongs("3778678") },
            Chart("原创榜") { neteasePlaylistSongs("2884035") }
        )
        "qq" -> listOf(
            Chart("热歌榜") { qqToplist(26) },
            Chart("新歌榜") { qqToplist(27) },
            Chart("流行指数榜") { qqToplist(4) },
            Chart("飙升榜") { qqToplist(62) }
        )
        "kugou" -> listOf(
            Chart("TOP500") { kugouRank(8888) },
            Chart("飙升榜") { kugouRank(6666) }
        )
        "apple" -> listOf(Chart("最热歌曲") { appleTop() })
        "qishui" -> listOf(
            Chart("热歌榜") { qishuiChart("7036274230471712007") },
            Chart("新歌榜") { qishuiChart("7060812597884869927") },
            Chart("欧美榜") { qishuiChart("7061475546400005410") },
            Chart("音乐人歌曲榜") { qishuiChart("7415959718721494311") }
        )
        // DJ串烧：37 分类直接作排行榜卡片（只显榜名），分类表由 DjApi 拉取缓存
        "dj" -> DjApi.cachedTabs().map { (id, title, icon) -> Chart(title, icon) { DjApi.listByTabAll(id) } }
        else -> emptyList() // 波点无官方排行榜接口，如实不显示
    }

    /** 汽水榜单匿名取数（带 cookie 回 1000006，iOS v1.0.79 实证）。 */
    private fun qishuiChart(id: String): List<Song> {
        val r = Http.request("https://api.qishui.com/luna/pc/charts/$id", headers = mapOf(
            "User-Agent" to "LunaPC/3.3.0(359450208)",
            "Referer" to "https://www.qishui.com/", "Accept" to "application/json"))
        val root = JSONObject(r.body)
        val code = root.optInt("status_code", -1)
        AppLog.info("排行榜", "汽水榜单 $id 匿名 http=${r.code} status_code=$code")
        val data = root.optJSONObject("data") ?: root
        var rows = data.optJSONObject("chart")?.optJSONArray("track_ranks")
            ?: data.optJSONArray("track_ranks")
        if (rows == null) {
            for (k in listOf("tracks", "track_list", "media_resources", "media_entities", "list", "items")) {
                rows = data.optJSONArray(k); if (rows != null) break
            }
        }
        if (rows == null) return emptyList()
        val out = ArrayList<Song>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val t = row.optJSONObject("track") ?: row.optJSONObject("track_entity") ?: row
            val artists = t.optJSONArray("artists")
            val singer = if (artists != null) (0 until artists.length())
                .joinToString("、") { artists.optJSONObject(it)?.optString("name") ?: "" } else ""
            val cover = t.optJSONObject("album")?.optJSONObject("url_cover")
                ?.optJSONArray("urls")?.optString(0) ?: ""
            val sid = t.optString("id")
            if (sid.isEmpty() || t.optString("name").isEmpty()) continue
            out.add(Song("qishui", sid, t.optString("name"), singer,
                t.optJSONObject("album")?.optString("name") ?: "", cover,
                t.optInt("duration") / 1000))
        }
        AppLog.info("排行榜", "汽水榜单 $id 歌曲 ${out.size} 首")
        return out
    }

    // ---------- 官方取链 ----------
    /** 返回直链或 null（失败走落雪兜底）。 */
    fun officialUrl(song: Song): String? {
        return try {
            when (song.platform) {
                "netease" -> "https://music.163.com/song/media/outer/url?id=${song.id}.mp3"
                "qq" -> qqPlayUrl(song.id)
                "kugou" -> kugouPlayUrl(song)
                "bodian" -> kuwoPlayUrl(song.id)
                "apple" -> song.extra.ifEmpty { null } // 30 秒试听
                "dj" -> DjApi.playUrl(song) // songurl 直链
                else -> null // 汽水官方链需登录，走落雪
            }
        } catch (e: Exception) {
            AppLog.warn("取链", "${song.platform} 官方失败 ${e.message}")
            null
        }
    }

    private fun qqPlayUrl(mid: String): String? {
        val guid = (1000000000L + Random().nextInt(900000000)).toString()
        val body = JSONObject().apply {
            put("comm", JSONObject().apply { put("ct", 24); put("cv", 0) })
            put("req_1", JSONObject().apply {
                put("module", "vkey.GetVkeyServer"); put("method", "CgiGetVkey")
                put("param", JSONObject().apply {
                    put("guid", guid)
                    put("songmid", JSONArray().put(mid))
                    put("songtype", JSONArray().put(0))
                    put("uin", "0"); put("loginflag", 1); put("platform", "20")
                })
            })
        }.toString()
        val r = Http.request("https://u.y.qq.com/cgi-bin/musicu.fcg", "POST", body,
            mapOf("Referer" to "https://y.qq.com/", "Content-Type" to "application/json"))
        val info = JSONObject(r.body).optJSONObject("req_1")?.optJSONObject("data")
            ?.optJSONArray("midurlinfo")?.optJSONObject(0) ?: return null
        val purl = info.optString("purl")
        return if (purl.isNotEmpty()) "https://ws.stream.qqmusic.qq.com/$purl" else null
    }

    private fun kugouPlayUrl(song: Song): String? {
        val url = "https://www.kugou.com/yy/index.php?r=play/getdata&hash=${song.id}&album_id=${song.extra}"
        val r = Http.get(url, mapOf("Referer" to "https://www.kugou.com/",
            "Cookie" to "kg_mid=${System.currentTimeMillis()}"))
        val data = JSONObject(r).optJSONObject("data") ?: return null
        return data.optString("play_url").ifEmpty { data.optString("play_backup_url") }
            .ifEmpty { null }
    }

    private fun kuwoPlayUrl(mid: String): String? {
        val url = "https://www.kuwo.cn/api/v1/www/music/playUrl?mid=$mid&type=music&httpsStatus=1"
        val r = Http.get(url, mapOf("Referer" to "https://www.kuwo.cn/"))
        return JSONObject(r).optJSONObject("data")?.optString("url")?.ifEmpty { null }
    }

    // ---------- 歌词 ----------
    fun lyric(song: Song): String {
        return try {
            when (song.platform) {
                "netease" -> {
                    val r = Http.get("https://music.163.com/api/song/lyric?id=${song.id}&lv=1&kv=1&tv=-1",
                        mapOf("Referer" to "https://music.163.com/"))
                    JSONObject(r).optJSONObject("lrc")?.optString("lyric") ?: ""
                }
                "qq" -> {
                    val url = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=${song.id}" +
                        "&g_tk=5381&format=json&inCharset=utf8&outCharset=utf-8&nobase64=1"
                    val r = Http.get(url, mapOf("Referer" to "https://y.qq.com/"))
                    var ly = JSONObject(r).optString("lyric")
                    if (ly.isNotEmpty() && !ly.contains("[")) {
                        ly = try {
                            String(android.util.Base64.decode(ly, android.util.Base64.DEFAULT), Charsets.UTF_8)
                        } catch (_: Exception) { ly }
                    }
                    ly
                }
                "kugou" -> {
                    val url = "https://www.kugou.com/yy/index.php?r=play/getdata&hash=${song.id}&album_id=${song.extra}"
                    val r = Http.get(url, mapOf("Referer" to "https://www.kugou.com/"))
                    JSONObject(r).optJSONObject("data")?.optString("lyrics") ?: ""
                }
                else -> ""
            }
        } catch (e: Exception) {
            AppLog.warn("歌词", "${song.platform} 失败 ${e.message}")
            ""
        }
    }

    // ---------- 壁纸（Looksets 主路线） ----------
    /** 拉 Looksets feed 解析 slug，再进详情页取 mp4 直链；失败返回空。 */
    fun wallpaperUrls(limit: Int = 8): List<String> {
        val out = ArrayList<String>()
        try {
            val feed = Http.get("https://www.looksets.com/api/feed?kind=live&device=desktop&page=1",
                mapOf("Referer" to "https://www.looksets.com/"))
            var html = feed
            try {
                val obj = JSONObject(feed)
                html = obj.optString("html").ifEmpty { feed }
            } catch (_: Exception) {}
            val slugs = Regex("""/wallpaper/([a-z0-9\-]+)""").findAll(html)
                .map { it.groupValues[1] }.distinct().shuffled().take(limit * 2)
            for (slug in slugs) {
                if (out.size >= limit) break
                try {
                    val detail = Http.get("https://www.looksets.com/wallpaper/$slug",
                        mapOf("Referer" to "https://www.looksets.com/"))
                    val m = Regex("""(/media/dh/files/[^"]+\.mp4)""").find(detail)
                    if (m != null) out.add("https://www.looksets.com" + m.groupValues[1])
                } catch (_: Exception) {}
            }
            AppLog.info("壁纸", "Looksets 直链 ${out.size} 条")
        } catch (e: Exception) {
            AppLog.warn("壁纸", "Looksets 失败 ${e.message}")
        }
        return out
    }
}
