package com.kun5201.colder

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.app.DownloadManager
import android.os.Build
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.JavascriptInterface
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.text.InputType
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
    private var djChartsLoading = false // DJ 分类异步拉取中，防重复拉
    private var djChartsFailed = false // 拉失败后停自动重试，点重试才再拉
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
    private var currentUrl = ""
    private var sleepAtMs = 0L
    private var sleepAfterSong = false
    private var stageOverlay: FrameLayout? = null
    private var stageWeb: WebView? = null
    private var stageReady = false
    private var stageId = "001"
    private var lastStageLine = -1
    private var splashShown = false
    private val cmdReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.getStringExtra(PlaybackService.EXTRA_CMD)) {
                "play" -> if (!isPlaying) togglePlay()
                "pause" -> if (isPlaying) togglePlay()
                "next" -> next(auto = false)
                "prev" -> prev()
                "stop" -> { try { player?.pause() } catch (_: Exception) {}
                    isPlaying = false; refreshPlayerUi(); stopService(
                        Intent(this@MainActivity, PlaybackService::class.java)
                            .setAction(PlaybackService.ACTION_STOP)) }
                "seek" -> try { player?.seekTo(intent.getLongExtra("pos", 0).toInt()) }
                    catch (_: Exception) {}
            }
        }
    }
    val stages = listOf(
        "001" to ("粒子歌词" to "001-particle-lyrics.html"),
        "002" to ("星际歌词" to "002-starfield-lyrics.html"),
        "008" to ("静雪" to "008-snow-lyrics.html"),
        "010" to ("余烬" to "010-embers-lyrics.html"),
        "012" to ("光行洞穴" to "012-cave-lyrics.html"),
        "020" to ("网格地平线" to "020-grid-horizon-lyrics.html"),
        "027" to ("代码雨" to "027-code-rain-lyrics.html"),
        "519" to ("琉璃幻境" to "519-prism-euphoria.html"),
        "664" to ("歌词散字" to "664-lyric-scatter.html"))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.init(this)
        DjApi.init(this)
        AppLog.info("启动", "colder Android v1.2.2（DJ串烧接入，同步 iOS）")
        stageId = getSharedPreferences("settings", MODE_PRIVATE).getString("stage", "001") ?: "001"
        if (Build.VERSION.SDK_INT >= 33) {
            try { requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7) }
            catch (_: Exception) {}
        }
        val filter = IntentFilter(PlaybackService.ACTION_CMD)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(cmdReceiver, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(cmdReceiver, filter)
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
            runOnUiThread { playWallpaper(next = false); showSplash() }
        }
        startTicker()
        thread { AutoClaim.run(this, "启动") }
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
        stageOverlay = buildStageOverlay()
        stageOverlay?.visibility = View.GONE
        root.addView(stageOverlay, FrameLayout.LayoutParams(-1, -1))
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
            numColumns = if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) 6 else 3; horizontalSpacing = dp(12); verticalSpacing = dp(16)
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
        col.addView(platformChips { showTab("playlists") })
        val myBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(myBox)
        buildMyPlaylists(myBox)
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
        if (platform == "dj" && charts.isEmpty() && !djChartsLoading && !djChartsFailed) {
            djChartsLoading = true
            thread {
                val tabs = DjApi.tabs()
                runOnUiThread {
                    djChartsLoading = false
                    djChartsFailed = tabs.isEmpty()
                    if (tab == "charts" && platform == "dj") showTab("charts")
                    if (tabs.isEmpty()) toast("DJ分类加载失败，点重试")
                }
            }
        }
        val cards = ArrayList<Triple<String, String, String>>() // 标题/类型/封面
        cards.add(Triple(Platforms.roamingName[platform] ?: "私人漫游", "roaming", ""))
        charts.forEachIndexed { i, c -> cards.add(Triple(c.name, "chart:$i", c.cover)) }
        val grid = GridView(this).apply {
            numColumns = if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) 6 else 3; horizontalSpacing = dp(12); verticalSpacing = dp(16)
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
                if (cards[p].third.isNotEmpty()) {
                    val iv = ImageView(this@MainActivity).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        layoutParams = FrameLayout.LayoutParams(-1, -1)
                    }
                    cover.addView(iv)
                    loadImage(iv, cards[p].third)
                } else {
                    cover.addView(text(if (p == 0) "♾" else "♫", 34f, Color.WHITE, bold = true).apply {
                        layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)
                    })
                }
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
            if (platform == "dj") {
                col.addView(text(if (djChartsLoading) "DJ分类加载中…" else "DJ分类加载失败，点我重试",
                    13f, Color.parseColor("#9A9AA5")).apply {
                    setPadding(dp(16), 0, dp(16), dp(12))
                    setOnClickListener { if (!djChartsLoading) { djChartsFailed = false; showTab("charts") } }
                })
            } else {
                col.addView(text("${Platforms.names[platform]}无官方排行榜接口，只有私人漫游",
                    13f, Color.parseColor("#9A9AA5")).apply { setPadding(dp(16), 0, dp(16), dp(12)) })
            }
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
                setOnClickListener { accountAction(key) }
            }
            row.addView(text(Platforms.names[key] ?: key, 15f).apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            val logged = Auth.isLoggedIn(this, key)
            val acctText = text(if (logged) Auth.name(this, key).ifEmpty { "已登录" } else "未登录",
                13f, if (logged) Color.parseColor("#7BD88F") else Color.parseColor("#9A9AA5"))
            row.addView(acctText)
            col.addView(row)
            if (logged) thread {
                val lv = Levels.fetch(this, key)
                if (lv != null) runOnUiThread {
                    acctText.text = acctText.text.toString() + " · Lv$lv"
                }
            }
        }
        col.addView(text("音源与设置", 16f, Color.WHITE, bold = true).apply {
            setPadding(dp(16), dp(16), dp(16), dp(6))
        })
        col.addView(menuRow("模组", "Folium 市场 · 已装 ${Mods.installed(this).size} 个，自己挑着下") { openModsPage() })
        col.addView(menuRow("听歌足迹", "总时长 ${Footprint.fmtDuration(Footprint.totalSeconds(this))} · 已听 ${Footprint.listenedDays(this)} 天") { openFootprintPage() })
        val claimRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = rounded(Color.parseColor("#1C1C24"), 14)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            val lp = LinearLayout.LayoutParams(-1, -2)
            lp.setMargins(dp(16), dp(4), dp(16), dp(4)); layoutParams = lp
        }
        val claimInfo = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        claimInfo.addView(text("自动领取", 15f))
        val claimStatus = text("概念版+网易签到 · ${AutoClaim.status(this)}", 12f, Color.parseColor("#9A9AA5"))
        claimInfo.addView(claimStatus)
        claimRow.addView(claimInfo)
        claimRow.addView(Switch(this).apply {
            isChecked = AutoClaim.enabled(this@MainActivity)
            setOnCheckedChangeListener { _, v ->
                AutoClaim.setEnabled(this@MainActivity, v)
                if (v) thread {
                    val st = AutoClaim.run(this@MainActivity, "手动开开关")
                    runOnUiThread { claimStatus.text = "概念版+网易签到 · $st" }
                }
            }
        })
        col.addView(claimRow)
        val lxCount = LxStore.load(this).size
        col.addView(menuRow("落雪自定义源", "已加 $lxCount 个 · 内置 pdone 17 源") { openSourceManage() })
        col.addView(menuRow("我的收藏", "本地收藏 ${Favorites.all(this).size} 首 · 官方同步") {
            val favs = Favorites.all(this)
            if (favs.isEmpty()) toast("还没有收藏，播放器点喜欢收藏")
            else openSongListPage("我的收藏") { favs }
        })
        listOf("netease", "qq", "kugou").forEach { key ->
            col.addView(menuRow("${Platforms.names[key]}云盘",
                if (Auth.isLoggedIn(this, key)) "点开加载云盘歌曲" else "先登录${Platforms.names[key]}") {
                if (!Auth.isLoggedIn(this, key)) accountAction(key)
                else openSongListPage("${Platforms.names[key]}云盘") {
                    ExtraApi.cloudSongs(this, key)
                }
            })
        }
        col.addView(menuRow("音质选择", "当前 ${qualityLabel()}") { qualityDialog() })
        col.addView(menuRow("定时关闭", sleepLabel()) { sleepDialog() })
        col.addView(menuRow("清理缓存", "图片缓存与临时文件") {
            imgCache.clear()
            thread {
                try { cacheDir.listFiles()?.forEach { it.deleteRecursively() } } catch (_: Exception) {}
                runOnUiThread { toast("缓存已清理") }
            }
        })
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
        col.addView(menuRow("关于 colder 安卓版", "v1.2.2 · DJ串烧接入") {
            AlertDialog.Builder(this).setTitle("colder 安卓版 v1.2.2")
                .setMessage("网易/QQ/酷狗/汽水/波点/Apple Music/DJ串烧 七平台，落雪源含内置 pdone 17 源最新优先。DJ串烧 37 分类在排行榜，手机号验证码登录。\n\n" +
                    "安卓差异如实标注：网页登录+粘贴 Cookie；Apple Music 只有 30 秒试听（无整首接口）；通知栏代灵动岛；波点无官方排行榜与云盘接口。模组/足迹/等级/汽水榜/自动领取已同步 iOS v1.0.81。")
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


    // ---------- 模组市场（Folium，同 iOS v1.0.80/81） ----------
    private fun pageHead(title: String, back: () -> Unit): LinearLayout {
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(14), dp(16), dp(8))
        }
        head.addView(text("‹", 30f).apply {
            setPadding(dp(10), 0, dp(10), 0); setOnClickListener { back() }
        })
        head.addView(text(title, 20f, Color.WHITE, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        return head
    }

    private fun openModsPage() {
        pageBox.removeAllViews()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = pageHead("模组") { showTab("me") }
        head.addView(btn("本地 zip") {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            }
            startActivityForResult(intent, 1002)
        })
        col.addView(head)
        val installed = Mods.installed(this)
        col.addView(text("已安装 ${installed.size} 个", 16f, Color.WHITE, bold = true).apply {
            setPadding(dp(16), dp(8), dp(16), dp(4))
        })
        val stageIdNow = Mods.stageModId(this)
        installed.forEach { mod ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = rounded(Color.parseColor("#1C1C24"), 14)
                setPadding(dp(16), dp(12), dp(16), dp(12))
                val lp = LinearLayout.LayoutParams(-1, -2)
                lp.setMargins(dp(16), dp(4), dp(16), dp(4)); layoutParams = lp
            }
            val info = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            }
            info.addView(text(mod.name, 15f))
            info.addView(text("v${mod.version} · ${mod.category}" +
                if (mod.id == stageIdNow) " · 当前舞台" else "",
                12f, Color.parseColor("#9A9AA5")))
            row.addView(info)
            row.addView(btn("设舞台") {
                Mods.setStageModId(this, mod.id); toast("已设为舞台模组"); openModsPage()
            })
            row.addView(Switch(this).apply {
                isChecked = mod.enabled
                setOnCheckedChangeListener { _, v -> Mods.setEnabled(this@MainActivity, mod.id, v) }
            })
            row.addView(text("卸载", 13f, Color.parseColor("#FF7B7B")).apply {
                setPadding(dp(8), dp(6), dp(4), dp(6))
                setOnClickListener { Mods.uninstall(this@MainActivity, mod.id); openModsPage() }
            })
            col.addView(row)
        }
        col.addView(text("市场 · 自己想要哪个下载哪个", 16f, Color.WHITE, bold = true).apply {
            setPadding(dp(16), dp(14), dp(16), dp(4))
        })
        val box = FrameLayout(this)
        box.addView(loadingPage("市场加载中…"), FrameLayout.LayoutParams(-1, -1))
        col.addView(box, LinearLayout.LayoutParams(-1, 0, 1f))
        pageBox.addView(col, FrameLayout.LayoutParams(-1, -1))
        thread {
            val catalog = try { Mods.catalog() } catch (e: Exception) {
                AppLog.warn("模组", "市场拉取失败 ${e.message}"); emptyList()
            }
            runOnUiThread {
                box.removeAllViews()
                if (catalog.isEmpty()) {
                    box.addView(loadingPage("市场拉取失败，看日志"), FrameLayout.LayoutParams(-1, -1))
                    return@runOnUiThread
                }
                val installedIds = Mods.installed(this).map { it.id }.toSet()
                val list = ListView(this)
                list.adapter = object : BaseAdapter() {
                    override fun getCount() = catalog.size
                    override fun getItem(p: Int) = catalog[p]
                    override fun getItemId(p: Int) = p.toLong()
                    override fun getView(p: Int, convert: View?, parent: ViewGroup): View {
                        val m = catalog[p]
                        val row = LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(16), dp(12), dp(16), dp(12))
                        }
                        val info = LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                        }
                        info.addView(text(m.name, 15f))
                        info.addView(text("${m.version} · ${m.author} · ${m.category}" +
                            if (m.hasMain) " · 含桌面部分（手机该部分不可用）" else "",
                            12f, Color.parseColor("#9A9AA5")))
                        if (m.desc.isNotEmpty()) info.addView(text(m.desc.take(80), 12f,
                            Color.parseColor("#9A9AA5")).apply { maxLines = 2 })
                        if (m.permissions.isNotEmpty()) info.addView(text(
                            "权限：${m.permissions.joinToString("、")}", 11f,
                            Color.parseColor("#E8A13A")))
                        row.addView(info)
                        val done = m.id in installedIds
                        row.addView(btn(if (done) "已装" else "安装") {
                            if (!done) {
                                toast("下载 ${m.name}…")
                                thread {
                                    val msg = Mods.install(this@MainActivity, m)
                                    runOnUiThread { toast(msg); openModsPage() }
                                }
                            }
                        })
                        return row
                    }
                }
                box.addView(list, FrameLayout.LayoutParams(-1, -1))
            }
        }
    }

    // ---------- 听歌足迹（同 iOS v1.0.76-78） ----------
    private fun openFootprintPage() {
        pageBox.removeAllViews()
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(pageHead("听歌足迹") { showTab("me") })
        fun stat(title: String, value: String) {
            col.addView(menuRow(title, value) {})
        }
        stat("总听歌时长（colder 全平台整合）",
            Footprint.fmtDuration(Footprint.totalSeconds(this)))
        stat("本周 / 本月 / 本年",
            "${Footprint.fmtDuration(Footprint.periodSeconds(this, 7))} / " +
            "${Footprint.fmtDuration(Footprint.periodSeconds(this, 30))} / " +
            Footprint.fmtDuration(Footprint.periodSeconds(this, 365)))
        stat("已听天数", "${Footprint.listenedDays(this)} 天（自本版起记，重启保留）")
        // 每日柱状（最近 7 天文字柱）
        val daily = Footprint.daily(this)
        val cal = java.util.Calendar.getInstance()
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA)
        val days = (0 until 7).map {
            val d = fmt.format(cal.time); cal.add(java.util.Calendar.DAY_OF_YEAR, -1); d
        }.reversed()
        val maxSec = days.maxOfOrNull { daily[it] ?: 0 }?.coerceAtLeast(1) ?: 1
        col.addView(text("每日听歌（最近 7 天）", 16f, Color.WHITE, bold = true).apply {
            setPadding(dp(16), dp(14), dp(16), dp(6))
        })
        days.forEach { d ->
            val sec = daily[d] ?: 0
            val bar = "█".repeat(((sec * 20) / maxSec).toInt().coerceIn(0, 20))
            col.addView(text("${d.takeLast(5)} $bar ${Footprint.fmtDuration(sec)}", 13f,
                Color.parseColor("#C9C9D4")).apply { setPadding(dp(16), dp(2), dp(16), dp(2)) })
        }
        val tops = Footprint.topSongs(this, 3)
        col.addView(text("单曲 TOP3（点播整列连播）", 16f, Color.WHITE, bold = true).apply {
            setPadding(dp(16), dp(14), dp(16), dp(6))
        })
        if (tops.isEmpty()) col.addView(text("还没有播放记录，播几首再来", 13f,
            Color.parseColor("#9A9AA5")).apply { setPadding(dp(16), 0, dp(16), dp(8)) })
        tops.forEachIndexed { i, e ->
            col.addView(menuRow("${i + 1}. ${e.song.name} · ${e.song.singer}",
                "${e.plays} 次 · ${Footprint.fmtDuration(e.sec)}") {
                playQueue(tops.map { it.song }, i, false); openPlayer()
            })
        }
        col.addView(text("音乐人 TOP3", 16f, Color.WHITE, bold = true).apply {
            setPadding(dp(16), dp(14), dp(16), dp(6))
        })
        Footprint.topArtists(this, 3).forEachIndexed { i, (name, sec) ->
            col.addView(menuRow("${i + 1}. $name", Footprint.fmtDuration(sec)) {
                val songs = Footprint.topSongs(this, 100).filter { it.song.singer == name }
                    .map { it.song }
                if (songs.isNotEmpty()) { playQueue(songs, 0, false); openPlayer() }
            })
        }
        col.addView(text("唱片墙（点封面播放）", 16f, Color.WHITE, bold = true).apply {
            setPadding(dp(16), dp(14), dp(16), dp(6))
        })
        val wall = Footprint.topSongs(this, 30)
        if (wall.isNotEmpty()) {
            val grid = GridView(this).apply {
                numColumns = 3; horizontalSpacing = dp(12); verticalSpacing = dp(16)
                setPadding(dp(16), dp(4), dp(16), dp(16)); clipToPadding = false
                layoutParams = LinearLayout.LayoutParams(-1, dp(420))
            }
            grid.adapter = object : BaseAdapter() {
                override fun getCount() = wall.size
                override fun getItem(p: Int) = wall[p]
                override fun getItemId(p: Int) = p.toLong()
                override fun getView(p: Int, convert: View?, parent: ViewGroup): View {
                    val cell = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL
                    }
                    val iv = ImageView(this@MainActivity).apply {
                        layoutParams = LinearLayout.LayoutParams(-1, dp(104))
                        scaleType = ImageView.ScaleType.CENTER_CROP
                    }
                    loadImage(iv, wall[p].song.cover)
                    cell.addView(iv)
                    cell.addView(text(wall[p].song.name, 12f).apply { maxLines = 1 })
                    return cell
                }
            }
            grid.setOnItemClickListener { _, _, pos, _ ->
                playQueue(wall.map { it.song }, pos, false); openPlayer()
            }
            col.addView(grid)
        }
        col.addView(text("曲风/年代/语言：安卓无网易官方足迹报告接口凭证时如实不显示，不编数据。",
            12f, Color.parseColor("#9A9AA5")).apply { setPadding(dp(16), dp(8), dp(16), dp(20)) })
        scroll.addView(col)
        pageBox.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        AppLog.info("听歌足迹", "打开足迹 总秒=${Footprint.totalSeconds(this)} 天数=${Footprint.listenedDays(this)}")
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
        if (requestCode == 1002 && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            toast("模组导入中…")
            thread {
                val msg = try {
                    val bytes = contentResolver.openInputStream(uri)?.readBytes()
                        ?: throw Exception("读不到文件")
                    Mods.installZip(this, bytes)
                } catch (e: Exception) { "导入失败：${e.message}" }
                runOnUiThread { toast(msg); openModsPage() }
            }
            return
        }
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

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(dp(16), 0, dp(16), dp(10))
        }
        listOf<Pair<String, () -> Unit>>(
            "♡ 喜欢" to { likeCurrent() },
            "💬 评论" to { openComments() },
            "👕 舞台" to { openStage() },
            "⏰ 定时" to { sleepDialog() },
            "⬇ 下载" to { downloadCurrent() }
        ).forEach { (label, act) ->
            actionRow.addView(btn(label) { act() }.apply {
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                    setMargins(dp(3), 0, dp(3), 0)
                }
            })
        }
        col.addView(actionRow)
        val bottomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(dp(24), 0, dp(24), dp(24))
        }
        bottomRow.addView(btn("播放队列") { showQueue() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        bottomRow.addView(Space(this).apply { layoutParams = LinearLayout.LayoutParams(dp(12), 1) })
        bottomRow.addView(btn("音质") { qualityDialog() }
            .apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        bottomRow.addView(Space(this).apply { layoutParams = LinearLayout.LayoutParams(dp(12), 1) })
        bottomRow.addView(btn("加入歌单") { addCurrentToPlaylist() }
            .apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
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
        updateNotification(song)
        if (stageOverlay?.visibility == View.VISIBLE) pushStageInit()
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
        Footprint.addPlay(this, song)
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
                    if (stageOverlay?.visibility == View.VISIBLE) pushStageInit()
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
            val res = LxResolver.resolveQ(this, song, preferredQuality())
            runOnUiThread {
                if (queue.getOrNull(queueIndex) != song) return@runOnUiThread
                if (res != null) {
                    currentQualityLabel = "落雪 ${res.second}"
                    playUrl(song, res.first, fromLx = true)
                } else {
                    toast("取链失败，跳下一首")
                    AppLog.warn("播放", "《${song.name}》官方+落雪都失败")
                    next(auto = true)
                }
            }
        }
    }

    private fun playUrl(song: Song, url: String, fromLx: Boolean) {
        currentUrl = url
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
                if (sleepAfterSong) {
                    sleepAfterSong = false
                    toast("定时关闭：已播完当前歌曲")
                    refreshPlayerUi(); return@setOnCompletionListener
                }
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
                        Footprint.addSeconds(this@MainActivity, queue.getOrNull(queueIndex), 0.5)
                        ticks++
                        if (ticks % 10 == 0) saveMemory() // 每 5 秒落盘
                        if (stageOverlay?.visibility == View.VISIBLE && stageReady) {
                            pushStageTick(pos / 1000.0)
                        }
                    }
                } catch (_: Exception) {}
                if (sleepAtMs > 0 && System.currentTimeMillis() >= sleepAtMs) {
                    sleepAtMs = 0
                    try { player?.pause() } catch (_: Exception) {}
                    isPlaying = false; refreshPlayerUi()
                    toast("定时关闭已到时")
                }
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
        try { unregisterReceiver(cmdReceiver) } catch (_: Exception) {}
        try { stopService(Intent(this, PlaybackService::class.java)
            .setAction(PlaybackService.ACTION_STOP)) } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (stageOverlay?.visibility == View.VISIBLE) {
            stageOverlay?.visibility = View.GONE
        } else if (playerOverlay.visibility == View.VISIBLE) {
            playerOverlay.visibility = View.GONE
        } else {
            super.onBackPressed()
        }
    }

    // ---------- 账号登录 ----------
    private fun accountAction(platformKey: String) {
        val name = Platforms.names[platformKey] ?: platformKey
        if (platformKey == "dj") {
            if (Auth.isLoggedIn(this, "dj")) {
                AlertDialog.Builder(this)
                    .setTitle("DJ串烧 · " + Auth.name(this, "dj").ifEmpty { "已登录" })
                    .setItems(arrayOf("重新登录", "退出登录")) { _, which ->
                        if (which == 0) djLoginDialog()
                        else { Auth.logout(this, "dj"); showTab("me") }
                    }.show()
            } else djLoginDialog()
            return
        }
        if (platformKey == "apple") {
            val input = EditText(this).apply { hint = "粘贴 Music-User-Token（只存本机加密）" }
            AlertDialog.Builder(this).setTitle("Apple Music 登录")
                .setMessage("安卓无 Apple Music 整首播放接口，登录后仍是 30 秒试听；token 只存本机。")
                .setView(input)
                .setPositiveButton("保存") { _, _ ->
                    val v = input.text.toString().trim()
                    if (v.isNotEmpty()) {
                        Auth.saveCookie(this, "apple", v)
                        toast("已保存"); showTab("me")
                    }
                }
                .setNeutralButton("退出登录") { _, _ -> Auth.logout(this, "apple"); showTab("me") }
                .setNegativeButton("取消", null).show()
            return
        }
        val logged = Auth.isLoggedIn(this, platformKey)
        val items = if (logged) arrayOf("重新网页登录", "粘贴 Cookie 登录", "退出登录")
            else arrayOf("网页登录（推荐）", "粘贴 Cookie 登录")
        AlertDialog.Builder(this)
            .setTitle("$name${if (logged) " · " + Auth.name(this, platformKey).ifEmpty { "已登录" } else " · 未登录"}")
            .setItems(items) { _, which ->
                when (items[which]) {
                    "退出登录" -> { Auth.logout(this, platformKey); showTab("me") }
                    "粘贴 Cookie 登录" -> pasteCookieDialog(platformKey)
                    else -> webLogin(platformKey)
                }
            }.show()
    }

    /** DJ串烧手机号验证码登录：发码不关弹窗，登录成功 token 加密落盘。 */
    private fun djLoginDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val phoneInput = EditText(this).apply {
            hint = "手机号"
            inputType = InputType.TYPE_CLASS_PHONE
        }
        val codeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val codeInput = EditText(this).apply {
            hint = "验证码"
            inputType = InputType.TYPE_CLASS_NUMBER
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        val sendBtn = btn("发送验证码") {}
        sendBtn.setOnClickListener {
            val phone = phoneInput.text.toString().trim()
            if (phone.length != 11) { toast("手机号填 11 位"); return@setOnClickListener }
            sendBtn.isEnabled = false
            sendBtn.text = "发送中…"
            thread {
                val (ok, msg) = DjApi.sendSms(phone)
                runOnUiThread {
                    toast(msg)
                    if (ok) {
                        var left = 60
                        sendBtn.text = "${left}s 后重发"
                        val tick = object : Runnable {
                            override fun run() {
                                left--
                                if (left <= 0) {
                                    sendBtn.isEnabled = true
                                    sendBtn.text = "发送验证码"
                                } else {
                                    sendBtn.text = "${left}s 后重发"
                                    main.postDelayed(this, 1000)
                                }
                            }
                        }
                        main.postDelayed(tick, 1000)
                    } else {
                        sendBtn.isEnabled = true
                        sendBtn.text = "发送验证码"
                    }
                }
            }
        }
        codeRow.addView(codeInput)
        codeRow.addView(sendBtn)
        box.addView(phoneInput)
        box.addView(codeRow)
        AlertDialog.Builder(this).setTitle("DJ串烧登录").setView(box)
            .setPositiveButton("登录") { _, _ ->
                val phone = phoneInput.text.toString().trim()
                val code = codeInput.text.toString().trim()
                if (phone.length != 11 || code.isEmpty()) {
                    toast("手机号和验证码都填好")
                    return@setPositiveButton
                }
                thread {
                    val (ok, msg) = DjApi.loginBySms(phone, code)
                    runOnUiThread {
                        toast(msg)
                        if (ok) showTab("me")
                    }
                }
            }.setNegativeButton("取消", null).show()
    }

    private fun pasteCookieDialog(platformKey: String) {
        val input = EditText(this).apply {
            hint = "粘贴 ${Platforms.names[platformKey]} Cookie（只存本机加密，不外发）"
            minLines = 3
        }
        AlertDialog.Builder(this).setTitle("粘贴 Cookie").setView(input)
            .setPositiveButton("保存并验证") { _, _ ->
                val v = input.text.toString().trim()
                if (v.isEmpty()) return@setPositiveButton
                Auth.saveCookie(this, platformKey, v)
                thread {
                    val nick = Auth.fetchAccount(this, platformKey)
                    runOnUiThread {
                        toast(if (nick != null) "登录成功：$nick" else "已保存，账号校验未通过（可能已过期）")
                        showTab("me")
                    }
                }
            }.setNegativeButton("取消", null).show()
    }

    private fun webLogin(platformKey: String) {
        val url = Auth.loginUrls[platformKey] ?: return
        val box = FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }
        val web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = Http.UA
            webChromeClient = WebChromeClient()
            webViewClient = WebViewClient()
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        box.addView(web, FrameLayout.LayoutParams(-1, -1))
        val doneBtn = btn("登录好了，保存") { }
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(12), dp(16), dp(8)); setBackgroundColor(Color.parseColor("#121218"))
        }
        head.addView(text("‹", 30f).apply {
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { showTab("me") }
        })
        head.addView(text("${Platforms.names[platformKey]}登录", 19f, Color.WHITE, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        head.addView(doneBtn)
        wrap.addView(head)
        wrap.addView(box, LinearLayout.LayoutParams(-1, 0, 1f))
        pageBox.removeAllViews()
        pageBox.addView(wrap, FrameLayout.LayoutParams(-1, -1))
        web.loadUrl(url)
        doneBtn.setOnClickListener {
            CookieManager.getInstance().flush()
            val parts = (Auth.cookieUrls[platformKey] ?: emptyList())
                .mapNotNull { CookieManager.getInstance().getCookie(it) }
            val merged = parts.joinToString("; ").split(";").map { it.trim() }
                .filter { it.contains("=") }.distinctBy { it.substringBefore("=") }
                .joinToString("; ")
            if (merged.isEmpty()) {
                toast("没读到登录 Cookie，先在网页里完成登录再点保存")
                return@setOnClickListener
            }
            Auth.saveCookie(this, platformKey, merged)
            thread {
                val nick = Auth.fetchAccount(this, platformKey)
                runOnUiThread {
                    toast(if (nick != null) "登录成功：$nick"
                        else "已保存登录态，账号校验未通过（可重试或粘贴 Cookie）")
                    showTab("me")
                }
            }
        }
    }

    // ---------- 我的歌单 ----------
    private fun buildMyPlaylists(box: LinearLayout) {
        val p = platform
        box.addView(text("我的歌单（${Platforms.names[p]}）", 16f, Color.WHITE, bold = true).apply {
            setPadding(dp(16), dp(6), dp(16), dp(6))
        })
        if (!Auth.isLoggedIn(this, p)) {
            box.addView(menuRow("未登录${Platforms.names[p]}", "点我登录后同步我的歌单") {
                accountAction(p)
            })
            return
        }
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(listBox)
        listBox.addView(text("加载中…", 13f, Color.parseColor("#9A9AA5")).apply {
            setPadding(dp(16), dp(6), dp(16), dp(6))
        })
        box.addView(btn("＋ 新建歌单") {
            val input = EditText(this).apply { hint = "歌单名" }
            AlertDialog.Builder(this).setTitle("新建歌单").setView(input)
                .setPositiveButton("新建") { _, _ ->
                    val name = input.text.toString().trim()
                    if (name.isEmpty()) return@setPositiveButton
                    thread {
                        val msg = ExtraApi.createPlaylist(this, p, name)
                        runOnUiThread { toast(msg); showTab("playlists") }
                    }
                }.setNegativeButton("取消", null).show()
        }.apply {
            val lp = LinearLayout.LayoutParams(-1, -2)
            lp.setMargins(dp(16), dp(6), dp(16), dp(6)); layoutParams = lp
        })
        thread {
            val playlists = ExtraApi.myPlaylists(this, p)
            runOnUiThread {
                listBox.removeAllViews()
                if (playlists.isEmpty()) {
                    listBox.addView(text("暂无我的歌单（接口无数据或该平台暂不支持）",
                        13f, Color.parseColor("#9A9AA5")).apply {
                        setPadding(dp(16), dp(6), dp(16), dp(6))
                    })
                }
                playlists.forEach { pl ->
                    val row = menuRow(pl.name, "${pl.count} 首 · 长按删除") {
                        if (p == "netease") {
                            openSongListPage(pl.name) { neteasePlaylistSongsPublic(pl.id) }
                        } else toast("${Platforms.names[p]}歌单详情暂未接")
                    }
                    row.setOnLongClickListener {
                        AlertDialog.Builder(this).setTitle("删除歌单《${pl.name}》？")
                            .setPositiveButton("删除") { _, _ ->
                                thread {
                                    val msg = ExtraApi.deletePlaylist(this, p, pl.id)
                                    runOnUiThread { toast(msg); showTab("playlists") }
                                }
                            }.setNegativeButton("取消", null).show()
                        true
                    }
                    listBox.addView(row)
                }
            }
        }
    }

    private fun neteasePlaylistSongsPublic(id: String): List<Song> {
        val songs = ArrayList<Song>()
        try {
            val r = Http.get("https://music.163.com/api/playlist/detail?id=$id",
                mapOf("Referer" to "https://music.163.com/",
                    "Cookie" to Auth.cookie(this, "netease")))
            val tracks = JSONObject(r).optJSONObject("result")?.optJSONArray("tracks")
            if (tracks != null) for (i in 0 until tracks.length()) {
                val s = tracks.getJSONObject(i)
                val artists = s.optJSONArray("artists")
                val singer = if (artists != null) (0 until artists.length())
                    .joinToString("、") { artists.getJSONObject(it).optString("name") } else ""
                songs.add(Song("netease", s.optLong("id").toString(), s.optString("name"),
                    singer, s.optJSONObject("album")?.optString("name") ?: "",
                    s.optJSONObject("album")?.optString("picUrl") ?: "",
                    s.optInt("duration") / 1000))
            }
        } catch (e: Exception) { AppLog.warn("歌单", "详情失败 ${e.message}") }
        return songs
    }

    // ---------- 喜欢 / 评论 / 加入歌单 / 下载 ----------
    private fun likeCurrent() {
        val song = queue.getOrNull(queueIndex) ?: run { toast("先选一首歌"); return }
        val like = !Favorites.contains(this, song)
        toast(if (like) "收藏中…" else "取消收藏中…")
        thread {
            val msg = ExtraApi.toggleLike(this, song, like)
            runOnUiThread { toast(msg) }
        }
    }

    private fun openComments() {
        val song = queue.getOrNull(queueIndex) ?: run { toast("先选一首歌"); return }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val list = ListView(this)
        col.addView(text("《${song.name}》评论", 17f, Color.WHITE, bold = true).apply {
            setPadding(dp(16), dp(14), dp(16), dp(8))
        })
        col.addView(list, LinearLayout.LayoutParams(-1, dp(380)))
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(12))
        }
        val input = EditText(this).apply {
            hint = "写评论（需登录该平台）"
            setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#9A9AA5"))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        inputRow.addView(input)
        inputRow.addView(btn("发表") {
            val text = input.text.toString().trim()
            if (text.isEmpty()) return@btn
            thread {
                val msg = ExtraApi.postComment(this, song, text)
                runOnUiThread { toast(msg) }
            }
        })
        col.addView(inputRow)
        val dialog = AlertDialog.Builder(this).setView(col)
            .setNegativeButton("关闭", null).show()
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1,
            listOf("评论加载中…"))
        thread {
            val comments = ExtraApi.comments(this, song)
            runOnUiThread {
                list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1,
                    if (comments.isEmpty())
                        listOf("暂无评论（${Platforms.names[song.platform]}无公开评论接口或接口空）")
                    else comments.map { "${it.user}：${it.text}  ♥${it.liked}" })
            }
        }
    }

    private fun addCurrentToPlaylist() {
        val song = queue.getOrNull(queueIndex) ?: run { toast("先选一首歌"); return }
        if (!Auth.isLoggedIn(this, song.platform)) {
            toast("先登录${Platforms.names[song.platform]}"); accountAction(song.platform); return
        }
        toast("加载我的歌单…")
        thread {
            val playlists = ExtraApi.myPlaylists(this, song.platform)
            runOnUiThread {
                if (playlists.isEmpty()) { toast("没有可加入的歌单"); return@runOnUiThread }
                AlertDialog.Builder(this).setTitle("加入歌单")
                    .setItems(playlists.map { it.name }.toTypedArray()) { _, pos ->
                        thread {
                            val msg = ExtraApi.addToPlaylist(this, song, playlists[pos].id)
                            runOnUiThread { toast(msg) }
                        }
                    }.setNegativeButton("取消", null).show()
            }
        }
    }

    private fun downloadCurrent() {
        val song = queue.getOrNull(queueIndex) ?: run { toast("先选一首歌"); return }
        if (currentUrl.isEmpty()) { toast("还没取到播放直链，先播放再下载"); return }
        try {
            val ext = when {
                currentUrl.contains(".flac", true) -> "flac"
                currentUrl.contains(".m4a", true) -> "m4a"
                else -> "mp3"
            }
            val req = DownloadManager.Request(Uri.parse(currentUrl))
                .setTitle("${song.name} - ${song.singer}")
                .setDescription("colder 下载")
                .setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_MUSIC,
                    "colder/${song.name}-${song.singer}.$ext")
            (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
            toast("已开始下载到 Music/colder")
            AppLog.info("下载", "《${song.name}》已加入下载队列")
        } catch (e: Exception) {
            AppLog.warn("下载", "失败 ${e.message}")
            toast("下载失败：${e.message}")
        }
    }

    // ---------- 音质 / 定时 ----------
    private fun qualityOptions() = listOf(
        "128k" to "标准 128K", "192k" to "高品质 192K", "320k" to "极高 320K",
        "flac" to "无损 FLAC", "hires" to "高解析 Hi-Res",
        "master" to "臻品母带", "atmos" to "全景声")
    private fun preferredQuality(): String =
        getSharedPreferences("settings", MODE_PRIVATE).getString("quality", "flac") ?: "flac"
    private fun qualityLabel(): String =
        qualityOptions().firstOrNull { it.first == preferredQuality() }?.second ?: "无损 FLAC"

    private fun qualityDialog() {
        // DJ 独立音质：只标准/超高HQ 两档。
        if (queue.getOrNull(queueIndex)?.platform == "dj") {
            val cur = if (DjApi.qualityHQ()) 1 else 0
            AlertDialog.Builder(this).setTitle("DJ音质")
                .setSingleChoiceItems(arrayOf("标准", "超高HQ"), cur) { d, pos ->
                    DjApi.setQualityHQ(pos == 1)
                    toast("已选${if (pos == 1) "超高HQ" else "标准"}，当前歌重新取链")
                    d.dismiss()
                    if (queue.getOrNull(queueIndex) != null && isPlaying) {
                        pendingSeekMs = try { player?.currentPosition ?: 0 } catch (_: Exception) { 0 }
                        startCurrent()
                    }
                }.setNegativeButton("取消", null).show()
            return
        }
        val opts = qualityOptions()
        val cur = opts.indexOfFirst { it.first == preferredQuality() }
        AlertDialog.Builder(this).setTitle("音质（当前实际：${currentQualityLabel.ifEmpty { "未播放" }}）")
            .setSingleChoiceItems(opts.map { it.second }.toTypedArray(), cur) { d, pos ->
                getSharedPreferences("settings", MODE_PRIVATE).edit()
                    .putString("quality", opts[pos].first).apply()
                toast("已选${opts[pos].second}，切歌生效；当前歌重新取链")
                d.dismiss()
                if (queue.getOrNull(queueIndex) != null && isPlaying) {
                    pendingSeekMs = try { player?.currentPosition ?: 0 } catch (_: Exception) { 0 }
                    startCurrent()
                }
            }.setNegativeButton("取消", null).show()
    }

    private fun sleepLabel(): String = when {
        sleepAfterSong -> "播完当前歌曲后停"
        sleepAtMs > System.currentTimeMillis() ->
            "剩余 ${(sleepAtMs - System.currentTimeMillis()) / 60000} 分钟"
        else -> "未开启"
    }

    private fun sleepDialog() {
        val opts = listOf("15 分钟", "30 分钟", "45 分钟", "60 分钟", "90 分钟",
            "播完当前歌曲", "取消定时")
        AlertDialog.Builder(this).setTitle("定时关闭（${sleepLabel()}）")
            .setItems(opts.toTypedArray()) { _, pos ->
                when (pos) {
                    5 -> { sleepAfterSong = true; sleepAtMs = 0; toast("播完当前歌曲后停") }
                    6 -> { sleepAfterSong = false; sleepAtMs = 0; toast("定时已取消") }
                    else -> {
                        val mins = listOf(15, 30, 45, 60, 90)[pos]
                        sleepAfterSong = false
                        sleepAtMs = System.currentTimeMillis() + mins * 60_000L
                        toast("$mins 分钟后停")
                    }
                }
            }.show()
    }

    // ---------- 通知栏 ----------
    private fun updateNotification(song: Song) {
        try {
            val pos = try { player?.currentPosition ?: 0 } catch (_: Exception) { 0 }
            val dur = try { player?.duration ?: 0 } catch (_: Exception) { 0 }
            val intent = Intent(this, PlaybackService::class.java)
                .setAction(PlaybackService.ACTION_UPDATE)
                .putExtra("title", song.name).putExtra("singer", song.singer)
                .putExtra("cover", song.cover).putExtra("playing", isPlaying)
                .putExtra("pos", pos.toLong()).putExtra("dur", dur.toLong())
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent)
            else startService(intent)
        } catch (e: Exception) {
            AppLog.warn("通知栏", "更新失败 ${e.message}")
        }
    }

    // ---------- 开幕 ----------
    private fun showSplash() {
        if (splashShown || wallpaperPool.isEmpty()) return
        splashShown = true
        val root = window.decorView as? ViewGroup ?: return
        val splash = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val video = VideoView(this)
        splash.addView(video, FrameLayout.LayoutParams(-1, -1))
        root.addView(splash, ViewGroup.LayoutParams(-1, -1))
        try {
            video.setVideoURI(Uri.parse(wallpaperPool.random()))
            video.setOnPreparedListener { mp ->
                mp.isLooping = true; mp.setVolume(0f, 0f); video.start()
            }
        } catch (_: Exception) {}
        val dismiss = {
            try { video.stopPlayback() } catch (_: Exception) {}
            root.removeView(splash)
        }
        splash.setOnClickListener { dismiss() }
        main.postDelayed({ if (splash.parent != null) dismiss() }, 2600)
    }

    // ---------- 舞台 ----------
    private inner class StageBridgeJs {
        @JavascriptInterface
        fun postMessage(json: String) {
            try {
                val o = JSONObject(json)
                when (o.optString("type")) {
                    "ready" -> runOnUiThread {
                        if (!stageReady) {
                            stageReady = true
                            pushStageInit()
                            AppLog.info("舞台", "$stageId ready")
                        }
                    }
                    "key" -> runOnUiThread { togglePlay() }
                    "error" -> AppLog.warn("舞台", "JS 错误")
                }
            } catch (_: Exception) {}
        }
    }

    private fun buildStageOverlay(): FrameLayout {
        val overlay = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            @Suppress("DEPRECATION")
            settings.allowFileAccessFromFileURLs = true
            @Suppress("DEPRECATION")
            settings.allowUniversalAccessFromFileURLs = true
            settings.mediaPlaybackRequiresUserGesture = true
            setBackgroundColor(Color.BLACK)
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    view.evaluateJavascript(
                        "window.__liziAndroid=true;" +
                        "(function(){if(window.__colderFwd)return;window.__colderFwd=1;" +
                        "window.addEventListener('message',function(e){var d=e.data;" +
                        "if(!d||d.__c100!==1)return;" +
                        "if(['ready','activity','key','error'].indexOf(d.type)<0)return;" +
                        "try{colderStage.postMessage(JSON.stringify({type:d.type,payload:d.payload||null}))}catch(_){}});})();" +
                        "(function(){var st=document.createElement('style');" +
                        "st.textContent='#hint,#meta,.meta,#boot,#panel{display:none!important}'+" +
                        "'.screen>.sbar,.screen>.nav,.screen>.hd,.screen>.rec,.screen>.bar,.screen>.home{display:none!important}';" +
                        "document.head.appendChild(st);})();", null)
                    // ready 兜底：2 秒没收到当 ready
                    main.postDelayed({
                        if (!stageReady && stageOverlay?.visibility == View.VISIBLE) {
                            stageReady = true; pushStageInit()
                        }
                    }, 2000)
                }
            }
            addJavascriptInterface(StageBridgeJs(), "colderStage")
        }
        stageWeb = web
        overlay.addView(web, FrameLayout.LayoutParams(-1, -1))
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(14), dp(12), dp(8))
            layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.TOP)
        }
        head.addView(text("‹", 30f).apply {
            setPadding(dp(10), 0, dp(10), 0)
            setShadowLayer(6f, 0f, 2f, Color.BLACK)
            setOnClickListener { stageOverlay?.visibility = View.GONE }
        })
        head.addView(text("舞台", 18f, Color.WHITE, bold = true).apply {
            setShadowLayer(6f, 0f, 2f, Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        head.addView(btn("⏮") { prev() })
        head.addView(btn("⏯") { togglePlay() }.apply {
            (layoutParams as? LinearLayout.LayoutParams)?.setMargins(dp(6), 0, dp(6), 0)
        })
        head.addView(btn("⏭") { next(auto = false) })
        head.addView(btn("九宫格") { stagePicker() }.apply {
            (layoutParams as? LinearLayout.LayoutParams)?.setMargins(dp(6), 0, 0, 0)
        })
        overlay.addView(head)
        return overlay
    }

    private fun stagePicker() {
        val modStages = Mods.installed(this).filter { it.enabled }
        val names = (stages.map { "${it.first} ${it.second.first}" } +
            modStages.map { "模组 · ${it.name}" }).toTypedArray()
        val curMod = Mods.stageModId(this)
        val cur = if (curMod.isNotEmpty())
            stages.size + modStages.indexOfFirst { it.id == curMod }
            else stages.indexOfFirst { it.first == stageId }
        AlertDialog.Builder(this).setTitle("选择舞台")
            .setSingleChoiceItems(names, cur) { d, pos ->
                if (pos < stages.size) {
                    stageId = stages[pos].first
                    Mods.setStageModId(this, "")
                    getSharedPreferences("settings", MODE_PRIVATE).edit()
                        .putString("stage", stageId).apply()
                } else {
                    Mods.setStageModId(this, modStages[pos - stages.size].id)
                }
                d.dismiss()
                loadStage()
            }.setNegativeButton("关闭舞台") { _, _ ->
                stageOverlay?.visibility = View.GONE
            }.show()
    }

    private fun openStage() {
        if (queue.getOrNull(queueIndex) == null) { toast("先选一首歌"); return }
        stageOverlay?.visibility = View.VISIBLE
        loadStage()
    }

    private fun loadStage() {
        stageReady = false
        lastStageLine = -1
        val modId = Mods.stageModId(this)
        val mod = Mods.installed(this).firstOrNull { it.id == modId && it.enabled }
        if (mod != null) {
            AppLog.info("模组", "舞台模组挂载 ${mod.id} client=${mod.client} 歌词下发条数=${lyricLines.size}")
            val dir = java.io.File(Mods.root(this), mod.id)
            val host = MOD_HOST_HTML.replace("__CLIENT__", mod.client)
            stageWeb?.loadDataWithBaseURL("file://${dir.absolutePath}/", host,
                "text/html", "utf-8", null)
            // 歌词异步到达/切歌后 pushStageInit 会重挂（同 iOS v1.0.81）
            main.postDelayed({ if (stageOverlay?.visibility == View.VISIBLE) {
                stageReady = true; pushStageInit() } }, 1200)
            return
        }
        val file = stages.firstOrNull { it.first == stageId }?.second?.second
            ?: stages.first().second.second
        AppLog.info("舞台", "加载 $stageId $file")
        stageWeb?.loadUrl("file:///android_asset/stages/$file")
    }

    private fun stagePost(type: String, payload: JSONObject) {
        val web = stageWeb ?: return
        val envelope = JSONObject().apply {
            put("__c100", 1); put("type", type); put("payload", payload)
        }.toString()
        val b64 = android.util.Base64.encodeToString(
            envelope.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
        web.evaluateJavascript(
            "window.dispatchEvent(new MessageEvent('message',{data:JSON.parse(" +
                "new TextDecoder().decode(Uint8Array.from(atob('$b64')," +
                "function(c){return c.charCodeAt(0)})))}));", null)
    }

    private fun pushStageInit() {
        val song = queue.getOrNull(queueIndex) ?: return
        val lines = org.json.JSONArray()
        lyricLines.forEachIndexed { i, (t, text) ->
            val nextT = lyricLines.getOrNull(i + 1)?.first
            val dur = if (nextT != null) maxOf(0.4, (nextT - t) / 1000.0) else 6.0
            lines.put(JSONObject().apply {
                put("t", t / 1000.0); put("dur", dur); put("text", text)
            })
        }
        val payload = JSONObject().apply {
            put("song", JSONObject().apply {
                put("id", song.id); put("name", song.name)
                put("album", song.album); put("artists", song.singer); put("cover", "")
            })
            put("accent", org.json.JSONArray(listOf(150, 165, 255)))
            put("lines", lines)
            put("duration", song.durationSec)
        }
        stagePost("init", payload)
        // 封面 data URI 补发（504/519/664 用）
        if (song.cover.isNotEmpty()) {
            thread {
                try {
                    val bytes = java.net.URL(song.cover).openStream().readBytes()
                    if (bytes.size in 1..600_000) {
                        val uri = "data:image/jpeg;base64," +
                            android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                        runOnUiThread {
                            if (stageOverlay?.visibility == View.VISIBLE &&
                                queue.getOrNull(queueIndex) == song) {
                                payload.getJSONObject("song").put("cover", uri)
                                stagePost("init", payload)
                            }
                        }
                    }
                } catch (_: Exception) {}
            }
        }
    }

    private fun pushStageTick(timeSec: Double) {
        stagePost("tick", JSONObject().apply {
            put("time", timeSec); put("playing", isPlaying)
        })
        val posMs = (timeSec * 1000).toLong()
        val idx = lyricLines.indexOfLast { it.first <= posMs }
        if (idx != lastStageLine && idx >= 0) {
            lastStageLine = idx
            stagePost("beat", JSONObject().apply {
                put("index", idx); put("level", if (isPlaying) 1 else 0)
            })
            stagePost("live", JSONObject().apply {
                put("bpm", 0); put("level", 0); put("bass", 0)
                put("mid", 0); put("treble", 0); put("playing", isPlaying)
            })
        }
    }


    companion object {
        // Folium 模组宿主：folium.registries/sources register + ctx 接口
        // （getSurface 等，iOS v1.0.81 补齐口径），歌词经 init/tick 下发。
        const val MOD_HOST_HTML = """<!DOCTYPE html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}#root{position:fixed;inset:0}</style>
</head><body><div id="root"></div><script>
window.__mods={visualizers:[],sources:[]};
function reg(bucket){return{register:function(x){window.__mods[bucket].push(x);
  try{if(x&&typeof x.mount==='function')x.mount(window.__ctx);}catch(e){console.error(e)}
  return{params:{get:function(k){return undefined},set:function(){},subscribe:function(){}}}}}}
window.folium={
 registries:{visualizers:reg('visualizers'),lyrics:reg('visualizers'),
  backgrounds:reg('visualizers'),stageLayers:reg('visualizers'),
  settingsSections:reg('visualizers'),commands:reg('visualizers')},
 sources:{register:function(x){window.__mods.sources.push(x);
   return{params:{get:function(){},set:function(){},subscribe:function(){}}}}}},
 ui:{toast:function(m){console.log(m)}},
 storage:{get:function(){return null},set:function(){},has:function(){return false},delete:function(){}},
 internals:{}
};
window.__state={lines:[],time:0,playing:false,duration:0,song:null};
window.__ctx={
 getSurface:function(){return document.getElementById('root')},
 getDuration:function(){return window.__state.duration},
 isPaused:function(){return !window.__state.playing},
 lyricTime:{get:function(){return window.__state.time}},
 currentTime:function(){return window.__state.time},
 audio:{getPower:function(){return 0},getBands:function(){return[]}},
 onFrame:function(cb){var loop=function(){cb(window.__state.time);requestAnimationFrame(loop)};requestAnimationFrame(loop)},
 every:function(ms,cb){return setInterval(cb,ms)},
 isPreview:false,seed:1,
 subscribe:function(){},getSubtitleTheme:function(){return{}},
 params:{get:function(){return undefined},set:function(){},subscribe:function(){}},
 get lines(){return window.__state.lines},
 getLineIndex:function(){var t=window.__state.time,idx=0;
   window.__state.lines.forEach(function(l,i){if(l.t<=t)idx=i});return idx},
 onLyricTime:function(cb){window.__lyricCb=cb}
};
window.addEventListener('message',function(e){var d=e.data;if(!d||d.__c100!==1)return;
 if(d.type==='init'){window.__state.lines=(d.payload&&d.payload.lines)||[];
   window.__state.duration=(d.payload&&d.payload.duration)||0;
   window.__state.song=d.payload&&d.payload.song;
   window.__mods.visualizers.forEach(function(v){try{
     if(v&&typeof v.mount==='function')v.mount(window.__ctx);
     if(v&&typeof v.onInit==='function')v.onInit(d.payload);}catch(err){console.error(err)}});}
 if(d.type==='tick'){window.__state.time=d.payload.time;window.__state.playing=d.payload.playing;
   if(window.__lyricCb)try{window.__lyricCb(d.payload.time)}catch(_){}}
});
</script><script type="module">
import('./__CLIENT__').catch(function(e){console.error('mod load fail',e);
 document.getElementById('root').innerHTML='<div style="color:#fff;padding:80px 20px;font:14px sans-serif">模组加载失败：'+e+'</div>'});
</script></body></html>"""
    }
}
