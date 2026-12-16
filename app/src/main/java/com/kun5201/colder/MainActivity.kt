package com.kun5201.colder

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import org.json.JSONObject
import java.net.URL
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private var platform = "netease"
    private var tab = "home"

    // 播放状态
    private var player: MediaPlayer? = null
    private var queue: MutableList<Song> = mutableListOf()
    private var queueIndex = -1
    private var isPlaying = false
    private var loopMode = 0 // 0顺序 1列表循环 2单曲循环
    private var shuffle = false
    private var roaming = false
    private var roamingPlatform = ""
    private var pendingSeekMs = 0
    private var triedLxForCurrent = false
    private var currentQualityLabel = ""

    // 歌词
    private var lyricLines: List<Pair<Long, String>> = emptyList()
    private var lyricExpanded = false

    // 壁纸
    private var wallpaperPool: List<String> = emptyList()
    private var wallpaperIndex = 0

    // 视图引用
    private lateinit var pageBox: FrameLayout
    private lateinit var miniBar: LinearLayout
    private lateinit var miniCover: ImageView
    private lateinit var miniTitle: TextView
    private lateinit var miniPlayBtn: TextView
    private lateinit var playerOverlay: FrameLayout
    private var bannerVideo: VideoView? = null
    private var bannerSongText: TextView? = null
    private var bannerPlayBtn: TextView? = null
    private var playerCover: ImageView? = null
    private var playerTitle: TextView? = null
    private var playerSinger: TextView? = null
    private var lyricCurrent: TextView? = null
    private var lyricNext: TextView? = null
    private var lyricScroll: ScrollView? = null
    private var lyricAll: TextView? = null
    private var seekBar: SeekBar? = null
    private var timeText: TextView? = null
    private var playerPlayBtn: TextView? = null
    private var qualityText: TextView? = null

    private val imgCache = HashMap<String, Bitmap>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.init(this)
        AppLog.info("启动", "colder Android v1.0.0")
        buildRoot()
        restoreMemory()
        showTab("home")
        thread {
            LxStore.ensureBuiltin(this)
            LxStore.refreshAll(this)
            runOnUiThread { if (tab == "me") showTab("me") }
        }
        thread {
            wallpaperPool = Api.wallpaperUrls(8)
            runOnUiThread { playWallpaper(next = false) }
        }
        startTicker()
    }

    // ---------- 基础 UI 工具 ----------
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun text(s: String, size: Float = 15f, color: Int = Color.WHITE, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = s; textSize = size; setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun rounded(bg: Int, radius: Int = 16): GradientDrawable =
        GradientDrawable().apply { setColor(bg); cornerRadius = dp(radius).toFloat() }

    private fun btn(s: String, onClick: () -> Unit): TextView = text(s, 15f).apply {
        gravity = Gravity.CENTER
        background = rounded(Color.parseColor("#26262E"), 12)
        setPadding(dp(14), dp(10), dp(14), dp(10))
        setOnClickListener { onClick() }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun loadImage(iv: ImageView, url: String) {
        if (url.isEmpty()) { iv.setImageDrawable(rounded(Color.parseColor("#33333D"), 12)); return }
        imgCache[url]?.let { iv.setImageBitmap(it); return }
        iv.setImageDrawable(rounded(Color.parseColor("#33333D"), 12))
        thread {
            try {
                val bmp = BitmapFactory.decodeStream(URL(url).openStream())
                if (bmp != null) {
                    imgCache[url] = bmp
                    runOnUiThread { iv.setImageBitmap(bmp) }
                }
            } catch (_: Exception) {}
        }
    }

    // ---------- 根布局 ----------
    private fun buildRoot() {
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.parseColor("#0B0B10"))
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pageBox = FrameLayout(this)
        column.addView(pageBox, LinearLayout.LayoutParams(-1, 0, 1f))

        // 迷你播放器
        miniBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = rounded(Color.parseColor("#1C1C24"), 18)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        miniCover = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        miniTitle = text("未播放", 14f).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setPadding(dp(10), 0, dp(6), 0); maxLines = 1
        }
        val miniPrev = text("⏮", 20f).apply { setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnClickListener { prev() } }
        miniPlayBtn = text("▶", 22f).apply { setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnClickListener { togglePlay() } }
        val miniNext = text("⏭", 20f).apply { setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnClickListener { next(auto = false) } }
        miniBar.addView(miniCover); miniBar.addView(miniTitle)
        miniBar.addView(miniPrev); miniBar.addView(miniPlayBtn); miniBar.addView(miniNext)
        miniBar.setOnClickListener { openPlayer() }
        val miniWrap = FrameLayout(this).apply {
            setPadding(dp(12), dp(6), dp(12), dp(6)); addView(miniBar)
        }
        column.addView(miniWrap)

        // 底部 tab
        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#121218"))
            setPadding(0, dp(8), 0, dp(10))
        }
        listOf("home" to "首页", "discover" to "发现", "playlists" to "歌单",
            "charts" to "排行榜", "me" to "我的").forEach { (key, label) ->
            val tv = text(label, 14f, if (key == tab) Color.WHITE else Color.parseColor("#9A9AA5")).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                tag = "tab_$key"
                setOnClickListener { showTab(key) }
            }
            tabBar.addView(tv)
        }
        column.addView(tabBar)
        root.addView(column)

        playerOverlay = buildPlayerOverlay()
        playerOverlay.visibility = View.GONE
        root.addView(playerOverlay, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
    }

    private fun refreshTabColors() {
        val root = window.decorView
        listOf("home", "discover", "playlists", "charts", "me").forEach { key ->
            (root.findViewWithTag<TextView>("tab_$key"))?.setTextColor(
                if (key == tab) Color.WHITE else Color.parseColor("#9A9AA5"))
        }
    }

    private fun showTab(key: String) {
        tab = key
        refreshTabColors()
        pageBox.removeAllViews()
        bannerVideo = null
        val page = when (key) {
            "home" -> homePage()
            "discover" -> discoverPage()
            "playlists" -> playlistsPage()
            "charts" -> chartsPage()
            else -> mePage()
        }
        pageBox.addView(page, FrameLayout.LayoutParams(-1, -1))
    }

    private fun platformChips(onPick: (String) -> Unit): HorizontalScrollView {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        Platforms.keys.forEach { key ->
            val chip = text(Platforms.names[key] ?: key, 14f,
                if (key == platform) Color.BLACK else Color.WHITE).apply {
                background = rounded(
                    if (key == platform) Color.WHITE else Color.parseColor("#26262E"), 20)
                setPadding(dp(16), dp(8), dp(16), dp(8))
                val lp = LinearLayout.LayoutParams(-2, -2); lp.setMargins(dp(4), dp(4), dp(4), dp(4))
                layoutParams = lp
                setOnClickListener { platform = key; onPick(key) }
            }
            row.addView(chip)
        }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; addView(row)
        }
    }

    private fun songGrid(songs: List<Song>, onClick: (List<Song>, Int) -> Unit): GridView {
        val grid = GridView(this).apply {
            numColumns = 3; horizontalSpacing = dp(12); verticalSpacing = dp(16)
            setPadding(dp(16), dp(8), dp(16), dp(16)); clipToPadding = false
        }
        grid.adapter = object : BaseAdapter() {
            override fun getCount() = songs.size
            override fun getItem(p: Int) = songs[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, convert: View?, parent: ViewGroup): View {
                val song = songs[p]
                val cell = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
                val cover = ImageView(this@MainActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(-1, dp(104))
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = rounded(Color.parseColor("#26262E"), 14)
                    clipToOutline = true
                }
                loadImage(cover, song.cover)
                cell.addView(cover)
                cell.addView(text(song.name, 13f).apply { maxLines = 1; setPadding(0, dp(6), 0, 0) })
                cell.addView(text(song.singer, 12f, Color.parseColor("#9A9AA5")).apply { maxLines = 1 })
                return cell
            }
        }
        grid.setOnItemClickListener { _, _, pos, _ -> onClick(songs, pos) }
        return grid
    }

    private fun loadingPage(msg: String): View = FrameLayout(this).apply {
        addView(text(msg, 15f, Color.parseColor("#9A9AA5")).apply {
            layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)
        })
    }

    // ---------- 首页 ----------
    private fun homePage(): View {
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text("colder", 30f, Color.WHITE, bold = true).apply {
            setPadding(dp(16), dp(18), dp(16), dp(8))
        })
        val searchBar = text("搜索歌曲、歌手、歌单", 15f, Color.parseColor("#9A9AA5")).apply {
            background = rounded(Color.parseColor("#1C1C24"), 22)
            setPadding(dp(18), dp(13), dp(18), dp(13))
            val lp = LinearLayout.LayoutParams(-1, -2); lp.setMargins(dp(16), 0, dp(16), dp(12))
            layoutParams = lp
            setOnClickListener { openSearch() }
        }
        col.addView(searchBar)
        col.addView(buildBanner())
        col.addView(platformChips { showTab("home") })
        col.addView(text("推荐歌曲", 19f, Color.WHITE, bold = true).apply {
            setPadding(dp(16), dp(10), dp(16), dp(4))
        })
        val gridBox = FrameLayout(this)
        gridBox.addView(loadingPage("加载中…"), FrameLayout.LayoutParams(-1, dp(240)))
        col.addView(gridBox)
        scroll.addView(col)

        val p = platform
        thread {
            val songs = Api.recommend(p)
            runOnUiThread {
                if (tab != "home" || platform != p) return@runOnUiThread
                gridBox.removeAllViews()
                if (songs.isEmpty()) {
                    gridBox.addView(loadingPage("暂无推荐（接口无数据或需登录）"),
                        FrameLayout.LayoutParams(-1, dp(200)))
                } else {
                    val grid = songGrid(songs) { list, idx -> playQueue(list, idx, roamingMode = false) }
                    gridBox.addView(grid, FrameLayout.LayoutParams(-1, dp(520)))
                    val more = btn("加载更多") {
                        thread {
                            val extra = Api.roamingBatch(p)
                            runOnUiThread {
                                val merged = (songs + extra).distinctBy { it.id }
                                gridBox.removeAllViews()
                                gridBox.addView(songGrid(merged) { list, idx ->
                                    playQueue(list, idx, roamingMode = false)
                                }, FrameLayout.LayoutParams(-1, dp(760)))
                            }
                        }
                    }
                    val lp = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                    lp.bottomMargin = dp(8)
                    gridBox.addView(more, lp)
                }
            }
        }
        return scroll
    }

    private fun buildBanner(): View {
        val banner = FrameLayout(this).apply {
            background = rounded(Color.parseColor("#1C1C24"), 20)
            clipToOutline = true
            val lp = LinearLayout.LayoutParams(-1, dp(210))
            lp.setMargins(dp(16), 0, dp(16), dp(8))
            layoutParams = lp
        }
        val video = VideoView(this)
        bannerVideo = video
        banner.addView(video, FrameLayout.LayoutParams(-1, -1))
        bannerSongText = text("", 15f, Color.WHITE, bold = true).apply {
            setShadowLayer(6f, 0f, 2f, Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
                setMargins(dp(16), 0, dp(16), dp(14))
            }
        }
        banner.addView(bannerSongText)
        bannerPlayBtn = text(if (isPlaying) "⏸" else "▶", 40f, Color.WHITE).apply {
            setShadowLayer(8f, 0f, 2f, Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)
            setPadding(dp(24), dp(16), dp(24), dp(16))
            setOnClickListener { togglePlay() }
        }
        banner.addView(bannerPlayBtn)
        var downX = 0f
        banner.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> downX = ev.x
                MotionEvent.ACTION_UP -> {
                    val dx = ev.x - downX
                    if (kotlin.math.abs(dx) > dp(60)) {
                        val idx = Platforms.keys.indexOf(platform)
                        val nextIdx = if (dx < 0) (idx + 1) % Platforms.keys.size
                        else (idx - 1 + Platforms.keys.size) % Platforms.keys.size
                        platform = Platforms.keys[nextIdx]
                        AppLog.info("壁纸", "滑切换平台=${Platforms.names[platform]}")
                        showTab("home")
                    } else {
                        openPlayer()
                    }
                }
            }
            true
        }
        updateBannerSong()
        playWallpaper(next = false)
        return banner
    }

    private fun playWallpaper(next: Boolean) {
        val video = bannerVideo ?: return
        if (wallpaperPool.isEmpty()) return
        if (next) wallpaperIndex = (wallpaperIndex + 1) % wallpaperPool.size
        try {
            video.setVideoURI(Uri.parse(wallpaperPool[wallpaperIndex]))
            video.setOnPreparedListener { mp ->
                mp.isLooping = true
                mp.setVolume(0f, 0f)
                video.start()
            }
            video.setOnErrorListener { _, _, _ ->
                AppLog.warn("壁纸", "视频播放失败，换下一条")
                if (wallpaperPool.size > 1) playWallpaper(next = true)
                true
            }
        } catch (e: Exception) {
            AppLog.warn("壁纸", "播放异常 ${e.message}")
        }
    }

    private fun updateBannerSong() {
        val song = queue.getOrNull(queueIndex)
        bannerSongText?.text = if (song != null) "${song.name} · ${song.singer}" else ""
        bannerPlayBtn?.text = if (isPlaying) "⏸" else "▶"
    }

    // ---------- 发现 / 歌单 ----------
    private fun discoverPage(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text("发现", 26f, Color.WHITE, bold = true).apply {
            setPadding(dp(16), dp(18), dp(16), dp(8))
        })
        col.addView(platformChips { showTab("discover") })
        val box = FrameLayout(this)
        box.addView(loadingPage("加载中…"), FrameLayout.LayoutParams(-1, -1))
        col.addView(box, LinearLayout.LayoutParams(-1, 0, 1f))
        val p = platform
        thread {
            val songs = (Api.recommend(p) + Api.roamingBatch(p)).distinctBy { it.id }.shuffled()
            runOnUiThread {
                if (tab != "discover" || platform != p) return@runOnUiThread
                box.removeAllViews()
                if (songs.isEmpty()) box.addView(loadingPage("暂无数据"), FrameLayout.LayoutParams(-1, -1))
                else box.addView(songGrid(songs) { list, idx -> playQueue(list, idx, false) },
                    FrameLayout.LayoutParams(-1, -1))
            }
        }
        return col
    }

    private fun playlistsPage(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text("歌单", 26f, Color.WHITE, bold = true).apply {
            setPadding(dp(16), dp(18), dp(16), dp(8))
        })
        col.addView(text("热门歌单（网易）", 16f, Color.WHITE, bold = true).apply {
            setPadding(dp(16), dp(6), dp(16), dp(6))
        })
        val list = ListView(this)
        col.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        thread {
            val playlists = ArrayList<Pair<String, String>>()
            try {
                val r = Http.get(
                    "https://music.163.com/api/playlist/list?cat=${Http.enc("全部")}&order=hot&offset=0&limit=30",
                    mapOf("Referer" to "https://music.163.com/"))
                val arr = JSONObject(r).optJSONArray("playlists")
                if (arr != null) for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    playlists.add(o.optLong("id").toString() to o.optString("name"))
                }
            } catch (e: Exception) {
                AppLog.warn("歌单", "热门歌单失败 ${e.message}")
            }
            runOnUiThread {
                if (tab != "playlists") return@runOnUiThread
                list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1,
                    playlists.map { it.second }.ifEmpty { listOf("暂无歌单") })
                list.setOnItemClickListener { _, _, pos, _ ->
                    val id = playlists.getOrNull(pos)?.first ?: return@setOnItemClickListener
                    openSongListPage(playlists[pos].second) {
                        // 复用排行榜取歌逻辑：网易歌单详情
                        val songs = ArrayList<Song>()
                        try {
                            val r = Http.get("https://music.163.com/api/playlist/detail?id=$id",
                                mapOf("Referer" to "https://music.163.com/"))
                            val tracks = JSONObject(r).optJSONObject("result")?.optJSONArray("tracks")
                            if (tracks != null) for (i in 0 until tracks.length()) {
                                val s = tracks.getJSONObject(i)
                                val artists = s.optJSONArray("artists")
                                val singer = if (artists != null) (0 until artists.length())
                                    .joinToString("、") { artists.getJSONObject(it).optString("name") } else ""
                                songs.add(Song("netease", s.optLong("id").toString(),
                                    s.optString("name"), singer,
                                    s.optJSONObject("album")?.optString("name") ?: "",
                                    s.optJSONObject("album")?.optString("picUrl") ?: "",
                                    s.optInt("duration") / 1000))
                            }
                        } catch (_: Exception) {}
                        songs
                    }
                }
            }
        }
        return col
    }

    // ---------- 排行榜 + 私人漫游 ----------
    private fun chartsPage(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text("排行榜", 26f, Color.WHITE, bold = true).apply {
            setPadding(dp(16), dp(18), dp(16), dp(8))
        })
        col.addView(platformChips { showTab("charts") })
        val charts = Api.charts(platform)
        val cards = ArrayList<Pair<String, String>>() // 标题 to 类型(roaming/chart下标)
        cards.add((Platforms.roamingName[platform] ?: "私人漫游") to "roaming")
        charts.forEachIndexed { i, c -> cards.add(c.name to "chart:$i") }
        val grid = GridView(this).apply {
            numColumns = 3; horizontalSpacing = dp(12); verticalSpacing = dp(16)
            setPadding(dp(16), dp(8), dp(16), dp(16)); clipToPadding = false
        }
        val colors = listOf("#5B4BDB", "#DB4B6E", "#2E9E6B", "#DB8A4B", "#4B7FDB", "#8A4BDB")
        grid.adapter = object : BaseAdapter() {
            override fun getCount() = cards.size
            override fun getItem(p: Int) = cards[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, convert: View?, parent: ViewGroup): View {
                val cell = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
                val cover = FrameLayout(this@MainActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(-1, dp(104))
                    background = rounded(Color.parseColor(colors[p % colors.size]), 14)
                }
                cover.addView(text(if (p == 0) "♾" else "♫", 34f, Color.WHITE, bold = true).apply {
                    layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)
                })
                cell.addView(cover)
                cell.addView(text(cards[p].first, 13f).apply {
                    maxLines = 1; setPadding(0, dp(6), 0, 0)
                })
                return cell
            }
        }
        grid.setOnItemClickListener { _, _, pos, _ ->
            val kind = cards[pos].second
            if (kind == "roaming") {
                startRoaming(platform)
            } else {
                val chart = charts[kind.removePrefix("chart:").toInt()]
                openSongListPage(chart.name) { chart.songs() }
            }
        }
        col.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        if (charts.isEmpty()) {
            col.addView(text("${Platforms.names[platform]}无官方排行榜接口，只有私人漫游",
                13f, Color.parseColor("#9A9AA5")).apply { setPadding(dp(16), 0, dp(16), dp(12)) })
        }
        return col
    }

    private fun startRoaming(p: String) {
        toast("私人漫游加载中…")
        thread {
            val songs = Api.roamingBatch(p)
            runOnUiThread {
                if (songs.isEmpty()) {
                    toast("漫游无数据（接口空或需登录）")
                    AppLog.warn("漫游", "$p 无数据")
                } else {
                    roamingPlatform = p
                    playQueue(songs, 0, roamingMode = true)
                    openPlayer()
                }
            }
        }
    }

    private fun openSongListPage(title: String, loader: () -> List<Song>) {
        pageBox.removeAllViews()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(14), dp(16), dp(8))
        }
        head.addView(text("‹", 30f).apply {
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { showTab(tab) }
        })
        head.addView(text(title, 20f, Color.WHITE, bold = true))
        col.addView(head)
        val box = FrameLayout(this)
        box.addView(loadingPage("加载中…"), FrameLayout.LayoutParams(-1, -1))
        col.addView(box, LinearLayout.LayoutParams(-1, 0, 1f))
        pageBox.addView(col, FrameLayout.LayoutParams(-1, -1))
        thread {
            val songs = try { loader() } catch (_: Exception) { emptyList() }
            runOnUiThread {
                box.removeAllViews()
                if (songs.isEmpty()) box.addView(loadingPage("暂无歌曲"), FrameLayout.LayoutParams(-1, -1))
                else box.addView(songGrid(songs) { list, idx -> playQueue(list, idx, false) },
                    FrameLayout.LayoutParams(-1, -1))
            }
        }
    }

    // ---------- 搜索 ----------
    private fun openSearch() {
        pageBox.removeAllViews()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(14), dp(16), dp(8))
        }
        head.addView(text("‹", 30f).apply {
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { showTab("home") }
        })
        val input = EditText(this).apply {
            hint = "搜索歌曲、歌手、歌单"
            setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#9A9AA5"))
            background = rounded(Color.parseColor("#1C1C24"), 22)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        head.addView(input)
        val box = FrameLayout(this)
        val doSearch = {
            val kw = input.text.toString().trim()
            if (kw.isNotEmpty()) {
                saveSearchHistory(kw)
                box.removeAllViews()
                box.addView(loadingPage("搜索中…"), FrameLayout.LayoutParams(-1, -1))
                val p = platform
                thread {
                    val songs = Api.search(p, kw)
                    runOnUiThread {
                        box.removeAllViews()
                        if (songs.isEmpty()) box.addView(
                            loadingPage("无结果（${Platforms.names[p]}接口空或需登录）"),
                            FrameLayout.LayoutParams(-1, -1))
                        else box.addView(songGrid(songs) { list, idx -> playQueue(list, idx, false) },
                            FrameLayout.LayoutParams(-1, -1))
                    }
                }
            }
        }
        head.addView(btn("搜索") { doSearch() }.apply {
            val lp = LinearLayout.LayoutParams(-2, -2); lp.setMargins(dp(10), 0, 0, 0)
            layoutParams = lp
        })
        col.addView(head)
        col.addView(platformChips { openSearch() })
        // 搜索历史
        val history = searchHistory()
        if (history.isNotEmpty()) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(4))
            }
            row.addView(text("搜索历史", 14f, Color.parseColor("#9A9AA5")).apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            row.addView(text("清空", 14f, Color.parseColor("#9A9AA5")).apply {
                setOnClickListener {
                    getSharedPreferences("search", MODE_PRIVATE).edit().clear().apply()
                    openSearch()
                }
            })
            col.addView(row)
            val histList = ListView(this)
            histList.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, history)
            histList.setOnItemClickListener { _, _, pos, _ ->
                input.setText(history[pos]); doSearch()
            }
            col.addView(histList, LinearLayout.LayoutParams(-1, dp(180)))
        }
        col.addView(box, LinearLayout.LayoutParams(-1, 0, 1f))
        pageBox.addView(col, FrameLayout.LayoutParams(-1, -1))
    }

    private fun searchHistory(): List<String> =
        getSharedPreferences("search", MODE_PRIVATE)
            .getString("history", "")?.split("\n")?.filter { it.isNotEmpty() } ?: emptyList()

    private fun saveSearchHistory(kw: String) {
        val list = (listOf(kw) + searchHistory()).distinct().take(20)
        getSharedPreferences("search", MODE_PRIVATE).edit()
            .putString("history", list.joinToString("\n")).apply()
    }

    // ---------- 我的 ----------
    private fun mePage(): View {
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text("我的", 26f, Color.WHITE, bold = true).apply {
            setPadding(dp(16), dp(18), dp(16), dp(8))
        })
        col.addView(text("账号", 16f, Color.WHITE, bold = true).apply {
            setPadding(dp(16), dp(8), dp(16), dp(6))
        })
        Platforms.keys.forEach { key ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = rounded(Color.parseColor("#1C1C24"), 14)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                val lp = LinearLayout.LayoutParams(-1, -2)
                lp.setMargins(dp(16), dp(4), dp(16), dp(4)); layoutParams = lp
                setOnClickListener {
                    toast("安卓版暂未接${Platforms.names[key]}登录，先用官方免费链+落雪兜底")
                }
            }
            row.addView(text(Platforms.names[key] ?: key, 15f).apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            row.addView(text("未登录", 13f, Color.parseColor("#9A9AA5")))
            col.addView(row)
        }
        col.addView(text("音源与设置", 16f, Color.WHITE, bold = true).apply {
            setPadding(dp(16), dp(16), dp(16), dp(6))
        })
        val lxCount = LxStore.load(this).size
        col.addView(menuRow("落雪自定义源", "已加 $lxCount 个 · 内置 pdone 17 源") { openSourceManage() })
        col.addView(menuRow("软件内日志", "看 / 复制 / 分享 / 清空") { openLogPage() })
        val memRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = rounded(Color.parseColor("#1C1C24"), 14)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            val lp = LinearLayout.LayoutParams(-1, -2)
            lp.setMargins(dp(16), dp(4), dp(16), dp(4)); layoutParams = lp
        }
        memRow.addView(text("播放记忆", 15f).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        memRow.addView(Switch(this).apply {
            isChecked = Memory.enabled(this@MainActivity)
            setOnCheckedChangeListener { _, v ->
                Memory.setEnabled(this@MainActivity, v)
                toast(if (v) "播放记忆已开" else "播放记忆已关并清除")
            }
        })
        col.addView(memRow)
        col.addView(menuRow("关于 colder 安卓版", "v1.0.0 · 六平台+落雪源") {
            AlertDialog.Builder(this).setTitle("colder 安卓版 v1.0.0")
                .setMessage("网易/QQ/酷狗/汽水/波点/Apple Music 六平台，落雪源含内置 pdone 17 源最新优先。\n\n" +
                    "未做：各平台登录、Apple Music 整首（安卓只有 30 秒试听）、舞台、云盘、评论/收藏同步。")
                .setPositiveButton("好", null).show()
        })
        scroll.addView(col)
        return scroll
    }

    private fun menuRow(title: String, sub: String, onClick: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.parseColor("#1C1C24"), 14)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            val lp = LinearLayout.LayoutParams(-1, -2)
            lp.setMargins(dp(16), dp(4), dp(16), dp(4)); layoutParams = lp
            setOnClickListener { onClick() }
        }
        row.addView(text(title, 15f))
        row.addView(text(sub, 12f, Color.parseColor("#9A9AA5")))
        return row
    }

    // ---------- 落雪源管理 ----------
    private fun openSourceManage() {
        pageBox.removeAllViews()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(14), dp(16), dp(8))
        }
        head.addView(text("‹", 30f).apply {
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { showTab("me") }
        })
        head.addView(text("落雪自定义源", 20f, Color.WHITE, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        head.addView(btn("刷新更新") {
            toast("检查更新中…")
            thread {
                LxStore.ensureBuiltin(this)
                LxStore.refreshAll(this)
                runOnUiThread { openSourceManage() }
            }
        })
        col.addView(head)
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(4), dp(16), dp(8))
        }
        actions.addView(btn("粘贴 URL 导入") { importUrlDialog() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        actions.addView(Space(this).apply { layoutParams = LinearLayout.LayoutParams(dp(12), 1) })
        actions.addView(btn("从文件导入 .js") {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            }
            startActivityForResult(intent, 1001)
        }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        col.addView(actions)
        col.addView(text("内置 pdone 17 源按更新时间最新优先取链；用户自加源排最前。可禁用、可删除，删掉不复活。",
            12f, Color.parseColor("#9A9AA5")).apply { setPadding(dp(16), 0, dp(16), dp(8)) })

        val sources = LxStore.ordered(this)
        val list = ListView(this)
        list.adapter = object : BaseAdapter() {
            override fun getCount() = sources.size
            override fun getItem(p: Int) = sources[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, convert: View?, parent: ViewGroup): View {
                val meta = sources[p]
                val row = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                }
                val info = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                }
                info.addView(text(meta.name, 15f))
                val originLabel = when (meta.origin) {
                    "builtin" -> "内置"; "url" -> "URL 导入"; else -> "本地文件"
                }
                info.addView(text("v${meta.version} · $originLabel · 覆盖 ${meta.platforms.joinToString(",").ifEmpty { "未校验" }}",
                    12f, Color.parseColor("#9A9AA5")))
                row.addView(info)
                row.addView(Switch(this@MainActivity).apply {
                    isChecked = meta.enabled
                    setOnCheckedChangeListener { _, v ->
                        val all = LxStore.load(this@MainActivity)
                        all.firstOrNull { it.id == meta.id }?.enabled = v
                        LxStore.save(this@MainActivity, all)
                    }
                })
                row.addView(text("删除", 14f, Color.parseColor("#FF6B6B")).apply {
                    setPadding(dp(12), dp(8), dp(4), dp(8))
                    setOnClickListener {
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("删除《${meta.name}》？")
                            .setPositiveButton("删除") { _, _ ->
                                val all = LxStore.load(this@MainActivity)
                                all.removeAll { it.id == meta.id }
                                LxStore.save(this@MainActivity, all)
                                LxStore.scriptFile(this@MainActivity, meta.id).delete()
                                meta.builtinKey?.let { LxStore.addTombstone(this@MainActivity, it) }
                                LxResolver.invalidate(meta.id)
                                openSourceManage()
                            }
                            .setNegativeButton("取消", null).show()
                    }
                })
                return row
            }
        }
        col.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        pageBox.addView(col, FrameLayout.LayoutParams(-1, -1))
    }

    private fun importUrlDialog() {
        val input = EditText(this).apply { hint = "粘贴自定义源脚本 URL" }
        AlertDialog.Builder(this).setTitle("URL 导入落雪源").setView(input)
            .setPositiveButton("导入") { _, _ ->
                val url = input.text.toString().trim()
                if (url.isEmpty()) return@setPositiveButton
                toast("导入中…")
                thread {
                    try {
                        val raw = rawUrl(url)
                        val r = Http.request(raw, timeoutMs = 20000)
                        val script = LxStore.decodeScript(r.body.toByteArray(Charsets.UTF_8))
                        if (r.code != 200 || script == null || script.length < 100) {
                            runOnUiThread { toast("导入失败：拉不到脚本") }
                        } else {
                            val meta = LxStore.importScript(this, script, "url", raw)
                            validateSource(meta)
                        }
                    } catch (e: Exception) {
                        runOnUiThread { toast("导入失败：${e.message}") }
                    }
                }
            }
            .setNegativeButton("取消", null).show()
    }

    private fun rawUrl(url: String): String {
        val u = try { java.net.URL(url) } catch (_: Exception) { return url }
        if (u.host == "github.com") {
            val parts = u.path.split("/").filter { it.isNotEmpty() }
            if (parts.size >= 5 && (parts[2] == "blob" || parts[2] == "raw")) {
                return "https://raw.githubusercontent.com/${parts[0]}/${parts[1]}/" +
                    parts.drop(3).joinToString("/")
            }
        }
        return url
    }

    /** 导入后跑起来校验 inited；失败删掉并如实提示。 */
    private fun validateSource(meta: LxMeta) {
        thread {
            val script = LxStore.scriptFile(this, meta.id).readText()
            val host = LxHost(applicationContext, meta, script)
            val ok = host.awaitReady(15) && host.platforms.isNotEmpty()
            if (ok) {
                val all = LxStore.load(this)
                all.firstOrNull { it.id == meta.id }?.platforms = host.platforms
                LxStore.save(this, all)
                runOnUiThread {
                    toast("导入成功《${meta.name}》覆盖 ${host.platforms.joinToString(",")}")
                    openSourceManage()
                }
            } else {
                val all = LxStore.load(this)
                all.removeAll { it.id == meta.id }
                LxStore.save(this, all)
                LxStore.scriptFile(this, meta.id).delete()
                AppLog.warn("LX源", "《${meta.name}》校验失败：15 秒内没有 inited 上报平台")
                runOnUiThread {
                    toast("导入失败：脚本没有上报平台（不是有效的落雪源）")
                    openSourceManage()
                }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1001 && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            toast("导入中…")
            thread {
                try {
                    val bytes = contentResolver.openInputStream(uri)?.readBytes()
                        ?: throw Exception("读不到文件")
                    val script = LxStore.decodeScript(bytes)
                        ?: throw Exception("文件编码解不开")
                    val meta = LxStore.importScript(this, script, "local", null)
                    validateSource(meta)
                } catch (e: Exception) {
                    runOnUiThread { toast("本地导入失败：${e.message}") }
                }
            }
        }
    }

    // ---------- 日志页 ----------
    private fun openLogPage() {
        pageBox.removeAllViews()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(14), dp(16), dp(8))
        }
        head.addView(text("‹", 30f).apply {
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { showTab("me") }
        })
        head.addView(text("软件内日志", 20f, Color.WHITE, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        col.addView(head)
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(dp(16), 0, dp(16), dp(8))
        }
        actions.addView(btn("复制") {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("colder-log", AppLog.readAll()))
            toast("已复制")
        }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        actions.addView(Space(this).apply { layoutParams = LinearLayout.LayoutParams(dp(8), 1) })
        actions.addView(btn("分享") {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "colder 日志")
                putExtra(Intent.EXTRA_TEXT, AppLog.readAll().takeLast(100_000))
            }
            startActivity(Intent.createChooser(intent, "分享日志"))
        }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        actions.addView(Space(this).apply { layoutParams = LinearLayout.LayoutParams(dp(8), 1) })
        actions.addView(btn("清空") {
            AppLog.clear(); openLogPage()
        }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        col.addView(actions)
        val scroll = ScrollView(this)
        scroll.addView(text(AppLog.readAll(), 12f, Color.parseColor("#C9C9D4")).apply {
            setPadding(dp(16), dp(8), dp(16), dp(16))
            typeface = Typeface.MONOSPACE
        })
        col.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        pageBox.addView(col, FrameLayout.LayoutParams(-1, -1))
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    // ---------- 播放器页 ----------
    private fun buildPlayerOverlay(): FrameLayout {
        val overlay = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#0B0B10")) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(16), dp(16), dp(4))
        }
        head.addView(text("⌄", 30f).apply {
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener { playerOverlay.visibility = View.GONE }
        })
        qualityText = text("", 13f, Color.parseColor("#9A9AA5"))
        head.addView(qualityText)
        col.addView(head)

        playerCover = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(240), dp(240)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setMargins(0, dp(10), 0, dp(16))
            }
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(Color.parseColor("#26262E"), 20)
            clipToOutline = true
        }
        col.addView(playerCover)

        // 歌词：平时两行，点开多行
        val lyricBox = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(150))
            setOnClickListener {
                lyricExpanded = !lyricExpanded
                lyricScroll?.visibility = if (lyricExpanded) View.VISIBLE else View.GONE
                lyricCurrent?.visibility = if (lyricExpanded) View.GONE else View.VISIBLE
                lyricNext?.visibility = if (lyricExpanded) View.GONE else View.VISIBLE
            }
        }
        lyricCurrent = text("", 21f, Color.parseColor("#C9A7FF"), bold = true).apply {
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
                .apply { setMargins(dp(24), dp(18), dp(24), 0) }
        }
        lyricNext = text("", 16f, Color.parseColor("#9A9AA5")).apply {
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
                .apply { setMargins(dp(24), dp(72), dp(24), 0) }
        }
        lyricAll = text("", 17f, Color.parseColor("#9A9AA5")).apply {
            gravity = Gravity.CENTER; setLineSpacing(0f, 1.6f)
            setPadding(dp(24), dp(10), dp(24), dp(10))
        }
        lyricScroll = ScrollView(this).apply {
            visibility = View.GONE
            addView(lyricAll)
        }
        lyricBox.addView(lyricCurrent); lyricBox.addView(lyricNext); lyricBox.addView(lyricScroll)
        col.addView(lyricBox)

        playerTitle = text("", 22f, Color.WHITE, bold = true).apply {
            setPadding(dp(24), dp(6), dp(24), 0); maxLines = 1
        }
        playerSinger = text("", 15f, Color.parseColor("#9A9AA5")).apply {
            setPadding(dp(24), dp(2), dp(24), dp(8)); maxLines = 1
        }
        col.addView(playerTitle); col.addView(playerSinger)

        seekBar = SeekBar(this).apply {
            max = 1000
            val lp = LinearLayout.LayoutParams(-1, -2)
            lp.setMargins(dp(20), 0, dp(20), 0); layoutParams = lp
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {}
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {
                    val dur = player?.duration ?: 0
                    if (dur > 0) {
                        player?.seekTo(dur * sb.progress / 1000)
                        saveMemory()
                    }
                }
            })
        }
        col.addView(seekBar)
        timeText = text("00:00 / 00:00", 12f, Color.parseColor("#9A9AA5")).apply {
            gravity = Gravity.CENTER
        }
        col.addView(timeText)

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(10))
        }
        val shuffleBtn = text("🔀", 20f).apply {
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnClickListener {
                shuffle = !shuffle
                setTextColor(if (shuffle) Color.parseColor("#C9A7FF") else Color.WHITE)
                toast(if (shuffle) "随机播放开" else "随机播放关")
                saveMemory()
            }
        }
        val prevBtn = text("⏮", 34f).apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setOnClickListener { prev() }
        }
        playerPlayBtn = text("▶", 44f).apply {
            setPadding(dp(18), dp(6), dp(18), dp(6))
            setOnClickListener { togglePlay() }
        }
        val nextBtn = text("⏭", 34f).apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setOnClickListener { next(auto = false) }
        }
        val loopBtn = text("🔁", 20f).apply {
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnClickListener {
                loopMode = (loopMode + 1) % 3
                toast(listOf("顺序播放", "列表循环", "单曲循环")[loopMode])
                saveMemory()
            }
        }
        controls.addView(shuffleBtn); controls.addView(prevBtn)
        controls.addView(playerPlayBtn); controls.addView(nextBtn); controls.addView(loopBtn)
        col.addView(controls)

        val bottomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(dp(24), 0, dp(24), dp(24))
        }
        bottomRow.addView(btn("播放队列") { showQueue() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        bottomRow.addView(Space(this).apply { layoutParams = LinearLayout.LayoutParams(dp(12), 1) })
        bottomRow.addView(btn("音质") {
            AlertDialog.Builder(this)
                .setTitle("音质")
                .setMessage("官方链按平台免费档；落雪兜底按 flac24bit → flac → 320k → 128k 逐档试，" +
                    "实际档位显示在播放器左上角。当前：${currentQualityLabel.ifEmpty { "未播放" }}")
                .setPositiveButton("好", null).show()
        }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        col.addView(bottomRow)

        overlay.addView(col, FrameLayout.LayoutParams(-1, -1))
        return overlay
    }

    private fun openPlayer() {
        if (queue.getOrNull(queueIndex) == null) {
            toast("先选一首歌")
            return
        }
        playerOverlay.visibility = View.VISIBLE
        refreshPlayerUi()
    }

    private fun showQueue() {
        val names = queue.mapIndexed { i, s ->
            (if (i == queueIndex) "▶ " else "") + "${s.name} · ${s.singer}"
        }.toTypedArray()
        AlertDialog.Builder(this).setTitle("播放队列（${queue.size} 首）")
            .setItems(names) { _, pos -> playQueue(queue, pos, roaming) }
            .setNegativeButton("关闭", null).show()
    }

    private fun refreshPlayerUi() {
        val song = queue.getOrNull(queueIndex) ?: return
        playerTitle?.text = song.name
        playerSinger?.text = song.singer
        playerCover?.let { loadImage(it, song.cover) }
        qualityText?.text = currentQualityLabel
        playerPlayBtn?.text = if (isPlaying) "⏸" else "▶"
        miniTitle.text = "${song.name} · ${song.singer}"
        loadImage(miniCover, song.cover)
        miniPlayBtn.text = if (isPlaying) "⏸" else "▶"
        updateBannerSong()
    }

    // ---------- 播放核心 ----------
    private fun playQueue(list: List<Song>, index: Int, roamingMode: Boolean) {
        queue = list.toMutableList()
        queueIndex = index
        roaming = roamingMode
        if (!roamingMode) roamingPlatform = ""
        pendingSeekMs = 0
        startCurrent()
    }

    private fun startCurrent() {
        val song = queue.getOrNull(queueIndex) ?: return
        triedLxForCurrent = false
        currentQualityLabel = "取链中…"
        refreshPlayerUi()
        playWallpaper(next = true)
        AppLog.info("播放", "${Platforms.names[song.platform]}《${song.name}》")
        thread {
            val official = Api.officialUrl(song)
            runOnUiThread {
                if (queue.getOrNull(queueIndex) != song) return@runOnUiThread
                if (official != null) {
                    currentQualityLabel = if (song.platform == "apple") "试听 30 秒" else "官方"
                    playUrl(song, official, fromLx = false)
                } else {
                    resolveLxAndPlay(song)
                }
            }
        }
        // 歌词
        lyricLines = emptyList()
        lyricCurrent?.text = "歌词加载中…"; lyricNext?.text = ""
        thread {
            val raw = Api.lyric(song)
            val lines = parseLrc(raw)
            runOnUiThread {
                if (queue.getOrNull(queueIndex) == song) {
                    lyricLines = lines
                    lyricAll?.text = if (lines.isEmpty()) "暂无歌词"
                    else lines.joinToString("\n") { it.second }
                    if (lines.isEmpty()) lyricCurrent?.text = "暂无歌词"
                }
            }
        }
        maybeRefillRoaming()
        saveMemory()
    }

    private fun resolveLxAndPlay(song: Song) {
        currentQualityLabel = "落雪取链中…"
        refreshPlayerUi()
        thread {
            val url = LxResolver.resolve(this, song)
            runOnUiThread {
                if (queue.getOrNull(queueIndex) != song) return@runOnUiThread
                if (url != null) {
                    currentQualityLabel = "落雪源"
                    playUrl(song, url, fromLx = true)
                } else {
                    toast("取链失败，跳下一首")
                    AppLog.warn("播放", "《${song.name}》官方+落雪都失败")
                    next(auto = true)
                }
            }
        }
    }

    private fun playUrl(song: Song, url: String, fromLx: Boolean) {
        try {
            player?.release()
            val mp = MediaPlayer()
            player = mp
            mp.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            mp.setDataSource(url)
            mp.setOnPreparedListener {
                if (pendingSeekMs > 0) {
                    mp.seekTo(pendingSeekMs)
                    pendingSeekMs = 0
                }
                mp.start()
                isPlaying = true
                refreshPlayerUi()
                saveMemory()
            }
            mp.setOnCompletionListener {
                isPlaying = false
                if (loopMode == 2) {
                    mp.seekTo(0); mp.start(); isPlaying = true
                } else {
                    next(auto = true)
                }
                refreshPlayerUi()
            }
            mp.setOnErrorListener { _, what, extra ->
                AppLog.warn("播放", "MediaPlayer 错误 what=$what extra=$extra fromLx=$fromLx ${AppLog.safeUrl(url)}")
                isPlaying = false
                if (!fromLx && !triedLxForCurrent) {
                    triedLxForCurrent = true
                    resolveLxAndPlay(song)
                } else {
                    toast("播放失败，跳下一首")
                    next(auto = true)
                }
                true
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            AppLog.warn("播放", "起播异常 ${e.message}")
            if (!fromLx && !triedLxForCurrent) {
                triedLxForCurrent = true
                resolveLxAndPlay(song)
            } else next(auto = true)
        }
    }

    private fun togglePlay() {
        val song = queue.getOrNull(queueIndex)
        if (song == null) {
            toast("先选一首歌")
            return
        }
        val mp = player
        if (mp == null) {
            // 播放记忆恢复后点播放续播
            startCurrent()
            return
        }
        try {
            if (isPlaying) {
                mp.pause(); isPlaying = false
            } else {
                mp.start(); isPlaying = true
            }
        } catch (_: Exception) {
            startCurrent()
            return
        }
        refreshPlayerUi()
        saveMemory()
    }

    private fun next(auto: Boolean) {
        if (queue.isEmpty()) return
        if (shuffle && queue.size > 1 && !roaming) {
            var n = queueIndex
            while (n == queueIndex) n = (0 until queue.size).random()
            queueIndex = n
        } else if (queueIndex + 1 < queue.size) {
            queueIndex++
        } else if (roaming) {
            // 漫游到队尾现拉一批续播
            thread {
                val batch = Api.roamingBatch(roamingPlatform)
                    .filter { s -> queue.none { it.id == s.id } }
                runOnUiThread {
                    if (batch.isNotEmpty()) {
                        queue.addAll(batch)
                        queueIndex++
                        startCurrent()
                    } else if (loopMode == 1) {
                        queueIndex = 0; startCurrent()
                    } else {
                        isPlaying = false; refreshPlayerUi()
                    }
                }
            }
            return
        } else if (loopMode == 1 || !auto) {
            queueIndex = 0
        } else {
            isPlaying = false
            refreshPlayerUi()
            saveMemory()
            return
        }
        startCurrent()
    }

    private fun prev() {
        if (queue.isEmpty()) return
        queueIndex = if (queueIndex - 1 >= 0) queueIndex - 1 else queue.size - 1
        startCurrent()
    }

    private fun maybeRefillRoaming() {
        if (!roaming) return
        if (queue.size - queueIndex - 1 > 3) return
        thread {
            val batch = Api.roamingBatch(roamingPlatform)
                .filter { s -> queue.none { it.id == s.id } }
            if (batch.isNotEmpty()) {
                runOnUiThread {
                    queue.addAll(batch)
                    AppLog.info("漫游", "自动续批 +${batch.size} 队列共 ${queue.size}")
                    saveMemory()
                }
            }
        }
    }

    // ---------- 播放记忆 ----------
    private fun saveMemory() {
        if (!Memory.enabled(this) || queue.isEmpty()) return
        val pos = try { player?.currentPosition ?: pendingSeekMs } catch (_: Exception) { pendingSeekMs }
        Memory.save(this, queue, queueIndex, pos,
            queue.getOrNull(queueIndex)?.platform ?: platform, loopMode, shuffle)
    }

    private fun restoreMemory() {
        if (!Memory.enabled(this)) return
        val state = Memory.load(this) ?: return
        queue = state.queue.toMutableList()
        queueIndex = state.index
        pendingSeekMs = state.positionMs
        platform = state.platform
        loopMode = state.loopMode
        shuffle = state.shuffle
        val song = queue.getOrNull(queueIndex)
        if (song != null) {
            AppLog.info("记忆", "恢复《${song.name}》进度 ${state.positionMs / 1000}s 队列 ${queue.size} 首")
            refreshPlayerUi()
        }
    }

    // ---------- 歌词 ----------
    private fun parseLrc(raw: String): List<Pair<Long, String>> {
        if (raw.isEmpty()) return emptyList()
        val out = ArrayList<Pair<Long, String>>()
        val regex = Regex("""\[(\d+):(\d+)(?:\.(\d+))?]""")
        for (line in raw.lineSequence()) {
            val matches = regex.findAll(line).toList()
            if (matches.isEmpty()) continue
            val textPart = line.replace(regex, "").trim()
            if (textPart.isEmpty()) continue
            for (m in matches) {
                val min = m.groupValues[1].toLong()
                val sec = m.groupValues[2].toLong()
                val frac = m.groupValues[3].padEnd(3, '0').take(3).toLongOrNull() ?: 0
                out.add((min * 60 + sec) * 1000 + frac to textPart)
            }
        }
        return out.sortedBy { it.first }
    }

    private fun updateLyric() {
        if (lyricLines.isEmpty()) return
        val pos = try { player?.currentPosition ?: 0 } catch (_: Exception) { 0 }
        var idx = lyricLines.indexOfLast { it.first <= pos }
        if (idx < 0) idx = 0
        lyricCurrent?.text = lyricLines[idx].second
        lyricNext?.text = lyricLines.getOrNull(idx + 1)?.second ?: ""
    }

    private fun startTicker() {
        val runnable = object : Runnable {
            var ticks = 0
            override fun run() {
                try {
                    val mp = player
                    if (mp != null && isPlaying) {
                        val dur = mp.duration
                        val pos = mp.currentPosition
                        if (dur > 0) seekBar?.progress = pos * 1000 / dur
                        timeText?.text = "${fmtTime(pos)} / ${fmtTime(dur)}"
                        updateLyric()
                        ticks++
                        if (ticks % 10 == 0) saveMemory() // 每 5 秒落盘
                    }
                } catch (_: Exception) {}
                main.postDelayed(this, 500)
            }
        }
        main.post(runnable)
    }

    private fun fmtTime(ms: Int): String {
        val s = ms / 1000
        return "%02d:%02d".format(s / 60, s % 60)
    }

    override fun onPause() {
        super.onPause()
        saveMemory()
        try { bannerVideo?.pause() } catch (_: Exception) {}
    }

    override fun onResume() {
        super.onResume()
        try { bannerVideo?.start() } catch (_: Exception) {}
    }

    override fun onDestroy() {
        saveMemory()
        try { player?.release() } catch (_: Exception) {}
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (playerOverlay.visibility == View.VISIBLE) {
            playerOverlay.visibility = View.GONE
        } else {
            super.onBackPressed()
        }
    }
}
