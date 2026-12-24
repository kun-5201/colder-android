package com.kun5201.colder

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 评论 / 收藏 / 云盘 / 我的歌单 / 歌单增删。需登录平台带加密保存的 cookie；无接口如实返回。 */
object ExtraApi {

    data class Comment(val user: String, val text: String, val liked: Int, val time: String)
    data class Playlist(val id: String, val name: String, val count: Int, val cover: String = "")

    private fun cookie(ctx: Context, platform: String) = Auth.cookie(ctx, platform)

    // ---------- 评论 ----------
    fun comments(ctx: Context, song: Song, page: Int = 1): List<Comment> {
        return try {
            when (song.platform) {
                "netease" -> {
                    val r = Http.get(
                        "https://music.163.com/api/v1/resource/comments/R_SO_4_${song.id}?limit=30&offset=${(page - 1) * 30}",
                        mapOf("Referer" to "https://music.163.com/", "Cookie" to cookie(ctx, "netease")))
                    val arr = JSONObject(r).optJSONArray("hotComments")?.takeIf { it.length() > 0 }
                        ?: JSONObject(r).optJSONArray("comments") ?: return emptyList()
                    (0 until arr.length()).map { i ->
                        val c = arr.getJSONObject(i)
                        Comment(c.optJSONObject("user")?.optString("nickname") ?: "",
                            c.optString("content"), c.optInt("likedCount"),
                            c.optString("timeStr"))
                    }
                }
                "qq" -> {
                    val numericId = qqNumericId(song.id) ?: return emptyList()
                    val url = "https://c.y.qq.com/base/fcgi-bin/fcg_global_comment_h5.fcg?g_tk=5381" +
                        "&biztype=1&topid=$numericId&cmd=8&needmusiccrit=0&pagenum=${page - 1}&pagesize=30" +
                        "&format=json&inCharset=utf8&outCharset=utf-8"
                    val r = Http.get(url, mapOf("Referer" to "https://y.qq.com/",
                        "Cookie" to cookie(ctx, "qq")))
                    val arr = JSONObject(r).optJSONArray("comment")?.let {
                        if (it.length() > 0) it else null
                    } ?: JSONObject(r).optJSONObject("hot_comment")?.optJSONArray("commentlist")
                        ?: return emptyList()
                    (0 until arr.length()).map { i ->
                        val c = arr.getJSONObject(i)
                        Comment(c.optString("nick"), c.optString("rootcommentcontent")
                            .ifEmpty { c.optString("commentcontent") },
                            c.optInt("praisenum"), c.optString("time"))
                    }
                }
                "kugou" -> {
                    val url = "https://comment.kugou.com/index.php?r=commentsV8/getComments&code=[HEX_PLACEHOLDER_1]" +
                        "&clientver=1000&extdata=${song.id}&p=${page}&pagesize=30"
                    val r = Http.get(url, mapOf("Referer" to "https://www.kugou.com/"))
                    val arr = JSONObject(r).optJSONObject("data")?.optJSONArray("list")
                        ?: return emptyList()
                    (0 until arr.length()).map { i ->
                        val c = arr.getJSONObject(i)
                        Comment(c.optString("user_name"), c.optString("content"),
                            c.optInt("like"), c.optString("addtime"))
                    }
                }
                "dj" -> DjApi.comments(song, page)
                else -> emptyList() // 汽水/波点/Apple 无公开评论接口，如实空
            }
        } catch (e: Exception) {
            AppLog.warn("评论", "${song.platform} 读取失败 ${e.message}")
            emptyList()
        }
    }

    fun postComment(ctx: Context, song: Song, text: String): String {
        if (!Auth.isLoggedIn(ctx, song.platform)) return "先登录${Platforms.names[song.platform]}"
        return try {
            when (song.platform) {
                "netease" -> {
                    val csrf = Regex("__csrf=([^;]+)").find(cookie(ctx, "netease"))
                        ?.groupValues?.get(1) ?: ""
                    val body = "threadId=R_SO_4_${song.id}&content=${Http.enc(text)}&csrf_token=$csrf"
                    val r = Http.request("https://music.163.com/api/resource/comments/add?csrf_token=$csrf",
                        "POST", body, mapOf("Cookie" to cookie(ctx, "netease"),
                            "Referer" to "https://music.163.com/",
                            "Content-Type" to "application/x-www-form-urlencoded"))
                    val code = JSONObject(r.body).optInt("code")
                    AppLog.info("评论", "网易发表 code=$code")
                    if (code == 200) "已发表" else "发表失败 code=$code（接口可能要求加密签名）"
                }
                else -> "${Platforms.names[song.platform]}暂无可用的发评论接口"
            }
        } catch (e: Exception) {
            AppLog.warn("评论", "发表失败 ${e.message}")
            "发表失败：${e.message}"
        }
    }

    private fun qqNumericId(mid: String): String? {
        return try {
            val body = JSONObject().apply {
                put("comm", JSONObject().apply { put("ct", 24); put("cv", 0) })
                put("req_1", JSONObject().apply {
                    put("module", "music.pf_song_detail_svr"); put("method", "get_song_detail_yqq")
                    put("param", JSONObject().apply { put("song_mid", mid) })
                })
            }.toString()
            val r = Http.request("https://u.y.qq.com/cgi-bin/musicu.fcg", "POST", body,
                mapOf("Referer" to "https://y.qq.com/", "Content-Type" to "application/json"))
            val id = JSONObject(r.body).optJSONObject("req_1")?.optJSONObject("data")
                ?.optJSONObject("track_info")?.optLong("id") ?: 0
            if (id > 0) id.toString() else null
        } catch (_: Exception) { null }
    }

    // ---------- 收藏 / 喜欢 ----------
    /** 本地收藏 + 官方同步尝试，返回说明。 */
    fun toggleLike(ctx: Context, song: Song, like: Boolean): String {
        Favorites.set(ctx, song, like)
        if (!Auth.isLoggedIn(ctx, song.platform)) {
            return if (like) "已收藏到本地（未登录${Platforms.names[song.platform]}，未同步官方）"
            else "已取消本地收藏"
        }
        return try {
            val ok = when (song.platform) {
                "netease" -> {
                    val r = Http.get(
                        "https://music.163.com/api/song/like?trackId=${song.id}&like=$like&time=${System.currentTimeMillis()}",
                        mapOf("Cookie" to cookie(ctx, "netease"),
                            "Referer" to "https://music.163.com/"))
                    JSONObject(r).optInt("code") == 200
                }
                "qq" -> {
                    val numericId = qqNumericId(song.id)
                    if (numericId == null) false else {
                        val uin = Auth.qqUin(ctx)
                        val body = JSONObject().apply {
                            put("comm", JSONObject().apply {
                                put("ct", 24); put("cv", 0); put("uin", uin)
                            })
                            put("req_1", JSONObject().apply {
                                put("module", "music.musicasset.PlaylistDetailWrite")
                                put("method", if (like) "AddSonglist" else "DelSonglist")
                                put("param", JSONObject().apply {
                                    put("dirId", 201)
                                    put("v_songInfo", JSONArray().put(JSONObject().apply {
                                        put("songId", numericId.toLong()); put("songType", 0)
                                    }))
                                })
                            })
                        }.toString()
                        val r = Http.request("https://u.y.qq.com/cgi-bin/musicu.fcg", "POST", body,
                            mapOf("Cookie" to cookie(ctx, "qq"),
                                "Referer" to "https://y.qq.com/",
                                "Content-Type" to "application/json"))
                        JSONObject(r.body).optJSONObject("req_1")?.optInt("code") == 0
                    }
                }
                "dj" -> DjApi.setLiked(song, like).isEmpty()
                else -> false
            }
            AppLog.info("收藏", "${song.platform} like=$like 官方同步=$ok")
            when {
                ok && like -> "已收藏并同步到${Platforms.names[song.platform]}我喜欢"
                ok -> "已取消收藏并同步官方"
                like -> "已收藏到本地，官方同步失败（见日志）"
                else -> "已取消本地收藏，官方同步失败"
            }
        } catch (e: Exception) {
            AppLog.warn("收藏", "同步失败 ${e.message}")
            if (like) "已收藏到本地，官方同步异常" else "已取消本地收藏"
        }
    }

    // ---------- 云盘 ----------
    fun cloudSongs(ctx: Context, platform: String): List<Song> {
        if (!Auth.isLoggedIn(ctx, platform)) return emptyList()
        return try {
            when (platform) {
                "netease" -> {
                    val out = ArrayList<Song>()
                    var offset = 0
                    while (offset < 1000) {
                        val r = Http.get(
                            "https://music.163.com/api/v1/cloud/get?limit=200&offset=$offset",
                            mapOf("Cookie" to cookie(ctx, "netease"),
                                "Referer" to "https://music.163.com/"))
                        val arr = JSONObject(r).optJSONArray("data") ?: break
                        if (arr.length() == 0) break
                        for (i in 0 until arr.length()) {
                            val item = arr.getJSONObject(i)
                            val s = item.optJSONObject("simpleSong") ?: continue
                            val artists = s.optJSONArray("ar")
                            val singer = if (artists != null) (0 until artists.length())
                                .joinToString("、") { artists.getJSONObject(it).optString("name") } else ""
                            out.add(Song("netease", s.optLong("id").toString(),
                                s.optString("name").ifEmpty { item.optString("songName") }, singer,
                                s.optJSONObject("al")?.optString("name") ?: "",
                                s.optJSONObject("al")?.optString("picUrl") ?: "",
                                s.optInt("dt") / 1000))
                        }
                        if (arr.length() < 200) break
                        offset += 200
                    }
                    AppLog.info("云盘", "网易云盘 ${out.size} 首")
                    out
                }
                "qq" -> {
                    val uin = Auth.qqUin(ctx)
                    val body = JSONObject().apply {
                        put("comm", JSONObject().apply { put("ct", 24); put("cv", 0); put("uin", uin) })
                        put("req_1", JSONObject().apply {
                            put("module", "music.cloud.CloudSongServer")
                            put("method", "GetCloudSongList")
                            put("param", JSONObject().apply {
                                put("uin", uin); put("start", 0); put("count", 200)
                            })
                        })
                    }.toString()
                    val r = Http.request("https://u.y.qq.com/cgi-bin/musicu.fcg", "POST", body,
                        mapOf("Cookie" to cookie(ctx, "qq"), "Referer" to "https://y.qq.com/",
                            "Content-Type" to "application/json"))
                    val arr = JSONObject(r.body).optJSONObject("req_1")?.optJSONObject("data")
                        ?.optJSONArray("songlist") ?: return emptyList()
                    AppLog.info("云盘", "QQ云盘 ${arr.length()} 首")
                    (0 until arr.length()).map { i ->
                        val s = arr.getJSONObject(i)
                        Song("qq", s.optString("mid"), s.optString("name"),
                            s.optJSONArray("singer")?.optJSONObject(0)?.optString("name") ?: "",
                            s.optJSONObject("album")?.optString("name") ?: "", "",
                            s.optInt("interval"))
                    }.filter { it.id.isNotEmpty() }
                }
                "kugou" -> {
                    val r = Http.get("https://cloud.kugou.com/index.php?r=cloud/getList&page=1&pagesize=200",
                        mapOf("Cookie" to cookie(ctx, "kugou"),
                            "Referer" to "https://www.kugou.com/"))
                    val arr = JSONObject(r).optJSONObject("data")?.optJSONArray("list")
                        ?: return emptyList()
                    AppLog.info("云盘", "酷狗云盘 ${arr.length()} 首")
                    (0 until arr.length()).map { i ->
                        val s = arr.getJSONObject(i)
                        Song("kugou", s.optString("hash"), s.optString("name")
                            .ifEmpty { s.optString("filename") },
                            s.optString("singername"), "", "", s.optInt("duration"))
                    }.filter { it.id.isNotEmpty() }
                }
                else -> emptyList() // 汽水/波点/Apple 无云盘入口
            }
        } catch (e: Exception) {
            AppLog.warn("云盘", "$platform 失败 ${e.message}")
            emptyList()
        }
    }

    // ---------- 我的歌单 / 新建删除 / 加入歌单 ----------
    fun myPlaylists(ctx: Context, platform: String): List<Playlist> {
        if (!Auth.isLoggedIn(ctx, platform)) return emptyList()
        return try {
            when (platform) {
                "netease" -> {
                    val uid = Auth.uid(ctx, "netease")
                    if (uid == 0L) return emptyList()
                    val r = Http.get("https://music.163.com/api/user/playlist?offset=0&limit=100&uid=$uid",
                        mapOf("Cookie" to cookie(ctx, "netease"),
                            "Referer" to "https://music.163.com/"))
                    val arr = JSONObject(r).optJSONArray("playlist") ?: return emptyList()
                    (0 until arr.length()).map { i ->
                        val p = arr.getJSONObject(i)
                        Playlist(p.optLong("id").toString(), p.optString("name"),
                            p.optInt("trackCount"), p.optString("coverImgUrl"))
                    }
                }
                "qq" -> {
                    val uin = Auth.qqUin(ctx)
                    val r = Http.get(
                        "https://c.y.qq.com/rsc/fcgi-bin/fcg_user_created_diss?hostuin=$uin&sin=0&size=100&g_tk=5381&format=json&inCharset=utf8&outCharset=utf-8",
                        mapOf("Cookie" to cookie(ctx, "qq"), "Referer" to "https://y.qq.com/"))
                    val arr = JSONObject(r).optJSONObject("data")?.optJSONArray("disslist")
                        ?: return emptyList()
                    (0 until arr.length()).map { i ->
                        val p = arr.getJSONObject(i)
                        Playlist(p.optLong("tid").toString(), p.optString("diss_name"),
                            p.optInt("song_cnt"), p.optString("diss_cover"))
                    }
                }
                else -> emptyList()
            }
        } catch (e: Exception) {
            AppLog.warn("歌单", "$platform 我的歌单失败 ${e.message}")
            emptyList()
        }
    }

    fun createPlaylist(ctx: Context, platform: String, name: String): String {
        if (!Auth.isLoggedIn(ctx, platform)) return "先登录${Platforms.names[platform]}"
        return try {
            when (platform) {
                "netease" -> {
                    val csrf = Regex("__csrf=([^;]+)").find(cookie(ctx, "netease"))
                        ?.groupValues?.get(1) ?: ""
                    val r = Http.request(
                        "https://music.163.com/api/playlist/create?csrf_token=$csrf", "POST",
                        "name=${Http.enc(name)}&privacy=0&type=NORMAL&csrf_token=$csrf",
                        mapOf("Cookie" to cookie(ctx, "netease"),
                            "Referer" to "https://music.163.com/",
                            "Content-Type" to "application/x-www-form-urlencoded"))
                    val code = JSONObject(r.body).optInt("code")
                    AppLog.info("歌单", "网易新建 code=$code")
                    if (code == 200) "已新建《$name》" else "新建失败 code=$code"
                }
                else -> "${Platforms.names[platform]}暂无可用的新建歌单接口"
            }
        } catch (e: Exception) { "新建失败：${e.message}" }
    }

    fun deletePlaylist(ctx: Context, platform: String, id: String): String {
        if (!Auth.isLoggedIn(ctx, platform)) return "先登录${Platforms.names[platform]}"
        return try {
            when (platform) {
                "netease" -> {
                    val csrf = Regex("__csrf=([^;]+)").find(cookie(ctx, "netease"))
                        ?.groupValues?.get(1) ?: ""
                    val r = Http.request(
                        "https://music.163.com/api/playlist/delete?csrf_token=$csrf", "POST",
                        "id=$id&csrf_token=$csrf",
                        mapOf("Cookie" to cookie(ctx, "netease"),
                            "Referer" to "https://music.163.com/",
                            "Content-Type" to "application/x-www-form-urlencoded"))
                    val code = JSONObject(r.body).optInt("code")
                    if (code == 200) "已删除" else "删除失败 code=$code"
                }
                else -> "${Platforms.names[platform]}暂无可用的删除歌单接口"
            }
        } catch (e: Exception) { "删除失败：${e.message}" }
    }

    fun addToPlaylist(ctx: Context, song: Song, playlistId: String): String {
        if (!Auth.isLoggedIn(ctx, song.platform)) return "先登录${Platforms.names[song.platform]}"
        return try {
            when (song.platform) {
                "netease" -> {
                    val csrf = Regex("__csrf=([^;]+)").find(cookie(ctx, "netease"))
                        ?.groupValues?.get(1) ?: ""
                    val r = Http.request(
                        "https://music.163.com/api/playlist/manipulate/tracks?csrf_token=$csrf", "POST",
                        "op=add&pid=$playlistId&trackIds=%5B${song.id}%5D&csrf_token=$csrf",
                        mapOf("Cookie" to cookie(ctx, "netease"),
                            "Referer" to "https://music.163.com/",
                            "Content-Type" to "application/x-www-form-urlencoded"))
                    val code = JSONObject(r.body).optInt("code")
                    AppLog.info("歌单", "网易加入歌单 code=$code")
                    if (code == 200) "已加入歌单" else "加入失败 code=$code"
                }
                else -> "${Platforms.names[song.platform]}暂无可用的加入歌单接口"
            }
        } catch (e: Exception) { "加入失败：${e.message}" }
    }
}

/** 本地收藏（全平台），与官方同步并行。 */
object Favorites {
    private const val PREF = "colder_favorites"

    fun all(ctx: Context): List<Song> {
        val raw = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("songs", "[]") ?: "[]"
        val arr = JSONArray(raw)
        return (0 until arr.length()).map { Song.fromJson(arr.getJSONObject(it)) }
    }

    fun contains(ctx: Context, song: Song): Boolean =
        all(ctx).any { it.platform == song.platform && it.id == song.id }

    fun set(ctx: Context, song: Song, fav: Boolean) {
        val list = all(ctx).filterNot { it.platform == song.platform && it.id == song.id }
            .toMutableList()
        if (fav) list.add(0, song)
        val arr = JSONArray()
        list.take(2000).forEach { arr.put(it.toJson()) }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("songs", arr.toString()).apply()
    }
}
