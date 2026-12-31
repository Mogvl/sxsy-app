package com.sxsy45.app

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * 内置 TXT 阅读器（连续滚动版，避免大文件 OOM 闪退）。
 *
 * 章节按「章节对齐」切分，但阅读采用「连续滚动窗口」：向下滚近底部自动把下一章拼进
 * 当前文本、向上滚近顶部自动前插上一章，章节之间无缝衔接、无整块重渲染的跳变。
 * 窗口过大时裁掉远离阅读位置的远端章并精确补偿滚动位置，内存恒定。支持背景、字号、
 * 行距、目录定位、阅读位置记忆。支持 UTF-8、UTF-16、GBK。
 */
class ReaderActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_URI = "reader_uri"
        const val EXTRA_FILE = "reader_file"
        const val EXTRA_NAME = "reader_name"
        const val MIN_TEXT_SIZE = 12f
        const val MAX_TEXT_SIZE = 30f
        const val TEXT_SIZE_STEP = 2f
        const val MIN_LINE_SPACING = 0.5f
        const val MAX_LINE_SPACING = 2.0f

        // 源文件大小上限（分块读取下内存恒定，仅限制磁盘/扫描耗时）
        private const val MAX_SOURCE_BYTES = 128L * 1024L * 1024L
        private const val PREFIX_BYTES = 64 * 1024 + 4
        private const val MAX_CHAPTERS = 2000
        // 扫描时单行缓冲上限，防止超长行 OOM
        private const val MAX_LINE_BUF = 4096
        // 前言（第一个章节前的内容）短于此字符数则跳过，避免广告/书名占用独立页
        private const val PREFACE_MIN_CHARS = 2000
        // 章节标题间隔小于此字符数视为「目录」密集排列，跳过目录
        private const val MIN_CHAPTER_GAP = 200
        // 相邻两个「章节标题」间隔小于此字符数，判定前者是「卷/部」级空壳容器
        private const val CONTAINER_MIN_GAP = 60

        // 连续滚动窗口最多保留的页(章)数，超过则裁剪远端
        private const val MAX_WINDOW_PAGES = 20

        private const val PAGE_PADDING_DP = 18
        private const val AUTO_PAGE_INTERVAL_MS = 20000L
    }

    private data class Theme(val name: String, val bg: Int, val text: Int, val isDark: Boolean = false)
    private data class SourceLine(val text: String, val hasLeadingIndent: Boolean)

    /** 翻页模式下打开窗口/刷新分页时要跳到的目标 */
    private sealed class PageTarget {
        object Top : PageTarget()
        object Bottom : PageTarget()
        data class Title(val title: String) : PageTarget()
        data class Offset(val offset: Int) : PageTarget()
    }

    /** 章节：标题 + 所在页号 */
    private data class Chapter(val title: String, val pageIndex: Int)
    private data class CharsetInfo(val charset: Charset)
    private data class RenderedText(val content: CharSequence, val chapterOffsets: List<Pair<String, Int>>)
    private data class ScanResult(
        val totalChars: Long,
        val pageStarts: List<Long>,
        val chapters: List<Chapter>
    )

    /** 分页源：持有缓存文件、编码、总字符数、每页起始偏移（章节对齐分页）、章节目录 */
    private data class ReaderSource(
        val file: File,
        val charset: Charset,
        val totalChars: Long,
        val pageStarts: List<Long>,
        val chapters: List<Chapter>
    )

    private sealed class LoadResult {
        data class Success(val source: ReaderSource) : LoadResult()
        data class Failure(val message: String) : LoadResult()
    }

    private class TextTooLargeException(val limitBytes: Long) : Exception()

    private val themes = listOf(
        Theme("白色", Color.WHITE, 0xFF1E293B.toInt()),
        Theme("羊皮纸", 0xFFF5E9D0.toInt(), 0xFF4A3728.toInt()),
        Theme("护眼绿", 0xFFCCE8CF.toInt(), 0xFF2F4F2F.toInt()),
        Theme("夜间", 0xFF121212.toInt(), 0xFF9AA0A6.toInt(), isDark = true),
        Theme("浅灰", 0xFFE8E8E8.toInt(), 0xFF333333.toInt()),
        Theme("淡蓝", 0xFFDCE9F7.toInt(), 0xFF1F3350.toInt()),
        Theme("淡粉", 0xFFFBE9EF.toInt(), 0xFF4D2E3A.toInt()),
        Theme("深灰", 0xFF2A2A2E.toInt(), 0xFFC9C9CF.toInt(), isDark = true),
        // 取自番茄小说护眼绿截图：#E7F0DB 背景 + 黑字
        Theme("浅绿护眼", 0xFFE7F0DB.toInt(), 0xFF111111.toInt()),
        Theme("纯黑", 0xFF000000.toInt(), 0xFFB0B0B0.toInt(), isDark = true)
    )

    /** 颜色行展示的 7 个主色（对应截图里的圆点顺序：白 / 米 / 浅绿 / 淡蓝 / 夜间 / 深灰 / 纯黑） */
    private val colorOrder = listOf(0, 1, 8, 5, 3, 7, 9)

    private val pageModeDefs = listOf(
        "simulate" to "仿真",
        "cover" to "覆盖",
        "slide" to "平移",
        "scroll" to "上下",
        "none" to "无动画"
    )

    private val fontKeys = listOf("default", "serif", "medium", "mono")
    private val fontNames = listOf("系统默认", "宋体", "黑体", "等宽")
    private val bgPatternNames = listOf("纯色", "竹影", "云雾", "绿叶")

    private val chapterRegex = Regex(
        "(?m)^[ \\t\\u3000]*(第[ \\t\\u3000]*[0-9０-９零〇一二三四五六七八九十百千万两]+[ \\t\\u3000]*[章卷回部节集话篇轮幕折更](?:[ \\t\\u3000]+[^\\n]{0,70})?|Chapter[ \\t\\u3000]*[0-9０-９]+[^\\n]{0,70}|(?:序章|楔子|番外篇?|尾声|后记|前言|引子|终章|大结局)[^\\n]{0,40})[ \\t\\u3000]*$",
        RegexOption.IGNORE_CASE
    )

    /** 行尾章节标记：正文末尾的「第N章/序章/番外」等（如"…沙曼也消失了。第1章"），表示本章至此结束、下一章从下一行开始 */
    private val chapterTailRegex = Regex(
        "(第[ \\t\\u3000]*[0-9０-９零〇一二三四五六七八九十百千万两]+[ \\t\\u3000]*[章卷回部节集话篇轮幕折更]|Chapter[ \\t\\u3000]*[0-9０-９]+|序章|楔子|番外篇?|尾声|后记|前言|引子|终章|大结局)[ \\t\\u3000]*$",
        RegexOption.IGNORE_CASE
    )

    private lateinit var root: View
    private lateinit var scrollView: ScrollView
    private lateinit var tvContent: TextView
    private lateinit var topBar: View
    private lateinit var bottomBar: View
    private lateinit var pageContainer: android.widget.FrameLayout
    private lateinit var tvPageA: TextView
    private lateinit var tvPageB: TextView
    private lateinit var eyeOverlay: View
    private lateinit var btnReaderBack: ImageView
    private lateinit var btnShelf: TextView
    private lateinit var btnReaderDownload: ImageView
    private lateinit var btnReaderComment: ImageView
    private lateinit var btnReaderSearch: ImageView
    private lateinit var btnReaderMore: ImageView

    // 设置面板
    private lateinit var settingsScroll: ScrollView
    private lateinit var settingsPanel: View
    private lateinit var tvLabelBright: TextView
    private lateinit var tvLabelFontSize: TextView
    private lateinit var tvLabelColor: TextView
    private lateinit var tvLabelBg: TextView
    private lateinit var tvLabelMode: TextView
    private lateinit var tvLabelOther: TextView
    private lateinit var brightSeek: SeekBar
    private lateinit var btnEyeCare: View
    private lateinit var tvEyeCare: TextView
    private lateinit var ivEyeCare: ImageView
    private lateinit var btnFontMinus: TextView
    private lateinit var tvFontSize: TextView
    private lateinit var btnFontPlus: TextView
    private lateinit var btnFontFamily: TextView
    private lateinit var colorRow: LinearLayout
    private lateinit var bgRow: LinearLayout
    private lateinit var modeRow: LinearLayout
    private lateinit var spacingGroup: LinearLayout
    private lateinit var btnSpacingSettings: TextView
    private lateinit var spacingDivider: View
    private lateinit var btnIndentSettings: TextView
    private lateinit var btnMore: TextView
    private lateinit var btnAutoRead: TextView
    private lateinit var readerDivider: View
    private lateinit var customBgView: LinearLayout
    private lateinit var customBgPlus: TextView
    private lateinit var customBgLabel: TextView
    private lateinit var navCatalog: View
    private lateinit var navNight: View
    private lateinit var navSettings: View
    private lateinit var navTts: View
    private lateinit var ivNavCatalog: ImageView
    private lateinit var ivNavNight: ImageView
    private lateinit var ivNavSettings: ImageView
    private lateinit var ivNavTts: ImageView
    private lateinit var tvNavCatalog: TextView
    private lateinit var tvNavNight: TextView
    private lateinit var tvNavSettings: TextView
    private lateinit var tvNavTts: TextView
    private val panelLabels = mutableListOf<TextView>()
    private val pillViews = mutableListOf<TextView>()
    private val colorSwatches = mutableListOf<View>()
    private val bgSwatches = mutableListOf<View>()
    private val modeViews = mutableListOf<Pair<TextView, String>>()

    private var tts: android.speech.tts.TextToSpeech? = null
    private var ttsReady = false
    private var ttsPendingText: String? = null
    private var ttsSpeaking = false
    private var bookName: String = "阅读器"
    private var pageLabel = ""

    private val chapters = mutableListOf<Chapter>()
    private var readerSource: ReaderSource? = null
    private var pageCount = 0
    // 当前「主阅读章」：视口顶部所在的页索引（用于进度保存 / 目录高亮 / 标题）
    private var currentPageIndex = 0

    // 连续滚动窗口：[winStart..winEnd] 的页(章)文本已拼接在 windowRaw 中
    private var winStart = 0
    private var winEnd = 0
    private val windowRaw = StringBuilder()
    // 窗口内每页在 windowRaw 中的起始字符偏移（长度 = 窗口页数 + 1，末项为总长）
    private val winPageStarts = mutableListOf<Int>()
    // 窗口渲染后识别到的章节标题及其在渲染文本中的字符偏移
    private var windowChapterOffsets: List<Pair<String, Int>> = emptyList()

    private var loadThread: Thread? = null
    @Volatile private var windowLoading = false
    @Volatile private var pageRequestId = 0L
    @Volatile private var destroyed = false
    private val scrollHandler = Handler(Looper.getMainLooper())
    private var lastPageTime = 0L
    private var lastChapterSyncTime = 0L

    private var currentThemeIndex = 0
    private var textSize = 18f
    private var lineSpacing = 1.4f
    private var paraSpacing = 1
    private var indentEnabled = true
    private var fontKey = "default"
    private var eyeCare = false
    private var bgPattern = 0
    private var lastLightThemeIndex = 0
    private var bottomBarVisible = false

    // —— 自动阅读 / 搜索 ——
    private var autoRead = false
    private var autoScrollAcc = 0f
    private val autoReadHandler = Handler(Looper.getMainLooper())
    private var pendingSearchKeyword: String? = null
    private val autoReadRunnable = object : Runnable {
        override fun run() {
            if (!autoRead || isActivityDead()) return
            if (isPageMode()) {
                if (!pageAnimating && !windowLoading) {
                    val pageCnt = (pagedStarts.size - 1).coerceAtLeast(0)
                    if (pageIdx + 1 < pageCnt || winEnd + 1 <= pageCount) {
                        nextPage()
                    } else {
                        stopAutoRead(true)
                        return
                    }
                }
                autoReadHandler.postDelayed(this, AUTO_PAGE_INTERVAL_MS)
            } else {
                if (windowLoading) {
                    autoReadHandler.postDelayed(this, 100)
                    return
                }
                val maxScroll = (tvContent.height - scrollView.height).coerceAtLeast(0)
                if (scrollView.scrollY >= maxScroll - 2) {
                    if (winEnd + 1 <= pageCount) {
                        appendNext()
                        autoReadHandler.postDelayed(this, 150)
                    } else {
                        stopAutoRead(true)
                    }
                    return
                }
                autoScrollAcc += 0.35f * resources.displayMetrics.density
                val step = autoScrollAcc.toInt()
                if (step > 0) {
                    autoScrollAcc -= step
                    scrollView.scrollBy(0, step)
                }
                autoReadHandler.postDelayed(this, 30)
            }
        }
    }

    // —— 翻页模式状态 ——
    private var pageMode = "cover"            // simulate(仿真) / cover(覆盖) / slide(平移) / scroll(上下) / none(无动画)
    private var renderedContent: CharSequence = ""
    private var pagedContent: CharSequence = ""
    private val pagedStarts = mutableListOf<Int>()   // 每页起始字符偏移，末项 = 总长
    private var pageIdx = 0
    private var frontIsA = true
    private var pageAnimating = false
    private var pendingPageTarget: PageTarget? = null
    private var pendingPageAdvance = false
    private var pendingAdvanceOffset = 0
    private var prevChapterTargetPage = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_reader)

        supportActionBar?.hide()

        root = findViewById(R.id.readerRoot)
        scrollView = findViewById(R.id.readerScroll)
        tvContent = findViewById(R.id.tvContent)
        topBar = findViewById(R.id.topBar)
        bottomBar = findViewById(R.id.bottomBar)
        pageContainer = findViewById(R.id.pageContainer)
        tvPageA = findViewById(R.id.tvPageA)
        tvPageB = findViewById(R.id.tvPageB)
        eyeOverlay = findViewById(R.id.eyeOverlay)
        btnReaderBack = findViewById(R.id.btnReaderBack)
        btnShelf = findViewById(R.id.btnShelf)
        btnReaderDownload = findViewById(R.id.btnReaderDownload)
        btnReaderComment = findViewById(R.id.btnReaderComment)
        btnReaderSearch = findViewById(R.id.btnReaderSearch)
        btnReaderMore = findViewById(R.id.btnReaderMore)
        settingsScroll = findViewById(R.id.settingsScroll)
        settingsPanel = findViewById(R.id.settingsPanel)
        tvLabelBright = findViewById(R.id.tvLabelBright)
        tvLabelFontSize = findViewById(R.id.tvLabelFontSize)
        tvLabelColor = findViewById(R.id.tvLabelColor)
        tvLabelBg = findViewById(R.id.tvLabelBg)
        tvLabelMode = findViewById(R.id.tvLabelMode)
        tvLabelOther = findViewById(R.id.tvLabelOther)
        brightSeek = findViewById(R.id.brightSeek)
        btnEyeCare = findViewById(R.id.btnEyeCare)
        tvEyeCare = findViewById(R.id.tvEyeCare)
        ivEyeCare = findViewById(R.id.ivEyeCare)
        btnFontMinus = findViewById(R.id.btnFontMinus)
        tvFontSize = findViewById(R.id.tvFontSize)
        btnFontPlus = findViewById(R.id.btnFontPlus)
        btnFontFamily = findViewById(R.id.btnFontFamily)
        colorRow = findViewById(R.id.colorRow)
        bgRow = findViewById(R.id.bgRow)
        modeRow = findViewById(R.id.modeRow)
        spacingGroup = findViewById(R.id.spacingGroup)
        btnSpacingSettings = findViewById(R.id.btnSpacingSettings)
        spacingDivider = findViewById(R.id.spacingDivider)
        btnIndentSettings = findViewById(R.id.btnIndentSettings)
        btnMore = findViewById(R.id.btnMore)
        btnAutoRead = findViewById(R.id.btnAutoRead)
        readerDivider = findViewById(R.id.readerDivider)
        navCatalog = findViewById(R.id.navCatalog)
        navNight = findViewById(R.id.navNight)
        navSettings = findViewById(R.id.navSettings)
        navTts = findViewById(R.id.navTts)
        ivNavCatalog = findViewById(R.id.ivNavCatalog)
        ivNavNight = findViewById(R.id.ivNavNight)
        ivNavSettings = findViewById(R.id.ivNavSettings)
        ivNavTts = findViewById(R.id.ivNavTts)
        tvNavCatalog = findViewById(R.id.tvNavCatalog)
        tvNavNight = findViewById(R.id.tvNavNight)
        tvNavSettings = findViewById(R.id.tvNavSettings)
        tvNavTts = findViewById(R.id.tvNavTts)

        panelLabels.clear()
        panelLabels.addAll(listOf(tvLabelBright, tvLabelFontSize, tvLabelColor, tvLabelBg, tvLabelMode, tvLabelOther))
        pillViews.clear()
        pillViews.addAll(listOf(btnFontMinus, btnFontPlus, btnFontFamily, btnMore))

        bookName = intent.getStringExtra(EXTRA_NAME) ?: "阅读器"
        currentThemeIndex = Prefs.getReaderTheme(this).coerceIn(0, themes.size - 1)
        if (!themes[currentThemeIndex].isDark) lastLightThemeIndex = currentThemeIndex
        textSize = Prefs.getReaderFontSize(this).coerceIn(MIN_TEXT_SIZE, MAX_TEXT_SIZE)
        lineSpacing = Prefs.getReaderLineSpacing(this).coerceIn(MIN_LINE_SPACING, MAX_LINE_SPACING)
        paraSpacing = Prefs.getReaderParaSpacing(this)
        indentEnabled = Prefs.isReaderIndent(this)
        fontKey = Prefs.getReaderFont(this).let { if (it in fontKeys) it else "default" }
        eyeCare = Prefs.isReaderEyeCare(this)
        bgPattern = Prefs.getReaderBgPattern(this)
        pageMode = Prefs.getReaderPageMode(this).let { m ->
            if (pageModeDefs.any { it.first == m }) m else "cover"
        }
        if (isPageMode()) {
            scrollView.visibility = View.GONE
            pageContainer.visibility = View.VISIBLE
        }
        setupSettingsPanel()
        updateShelfButton()
        val curBright = window.attributes.screenBrightness
        if (curBright in 0f..1f) brightSeek.progress = (curBright * 100).toInt().coerceIn(0, 100)
        applyTheme()
        applyTextStyle(false)
        cleanupReaderCache()

        btnReaderBack.setOnClickListener { finish() }
        btnShelf.setOnClickListener { toggleShelf() }
        btnReaderDownload.setOnClickListener {
            try {
                startActivity(android.content.Intent(this, DownloadsActivity::class.java))
            } catch (_: Exception) {
            }
        }
        btnReaderComment.setOnClickListener { showBookInfoDialog() }
        btnReaderSearch.setOnClickListener { showSearchDialog() }
        btnReaderMore.setOnClickListener { showMoreMenu() }
        navCatalog.setOnClickListener { showCatalogDialog() }
        navNight.setOnClickListener { toggleNightMode() }
        navSettings.setOnClickListener { onNavSettingsClick() }
        navTts.setOnClickListener { toggleTts() }
        btnEyeCare.setOnClickListener { toggleEyeCare() }
        btnFontMinus.setOnClickListener { adjustTextSize(-1f) }
        btnFontPlus.setOnClickListener { adjustTextSize(1f) }
        btnFontFamily.setOnClickListener { showFontDialog() }
        btnSpacingSettings.setOnClickListener { showSpacingDialog() }
        btnIndentSettings.setOnClickListener { showIndentDialog() }
        btnMore.setOnClickListener { showMoreDialog() }
        btnAutoRead.setOnClickListener { toggleAutoRead() }
        brightSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                setScreenBrightness(progress / 100f)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // 单击呼出/隐藏工具栏：手动检测 down-up，避免 GestureDetector 与系统手势冲突。
        // 注意：必须挂在 scrollView 而不是 tvContent 上——正文 setTextIsSelectable(false) 后
        // tvContent 不再 clickable，不会再消费 ACTION_DOWN，事件会被 ScrollView 接管，
        // 结果 tvContent 收不到 ACTION_UP，单击永远不触发。挂到 scrollView 才能稳定收到整对 down/up。
        var downX = 0f
        var downY = 0f
        var downTime = 0L
        scrollView.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    downTime = System.currentTimeMillis()
                }
                android.view.MotionEvent.ACTION_UP -> {
                    val dx = kotlin.math.abs(event.x - downX)
                    val dy = kotlin.math.abs(event.y - downY)
                    val slop = 24f // 点击滑动容差（px），小于此视为单击而非滑动
                    // 上下滚动模式只有点击屏幕中间 1/3 区域才呼出/隐藏菜单，左右两侧不响应，避免误触打断阅读
                    val w = scrollView.width.coerceAtLeast(1)
                    val inCenter = event.x >= w / 3f && event.x <= w * 2f / 3f
                    if (inCenter && dx < slop && dy < slop && System.currentTimeMillis() - downTime < 300) {
                        toggleBottomBar()
                    }
                }
            }
            false // 不消费事件，交回滚动
        }

        // 禁用长按选择/复制：正文不可选中，并吞掉长按事件（不弹系统选择菜单）
        disableTextSelection()

        // 翻页模式：点击左 1/3 上一页、右 1/3 下一页、中间呼出菜单；左右滑动翻页
        var pDownX = 0f
        var pDownY = 0f
        var pDownTime = 0L
        pageContainer.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    pDownX = event.x
                    pDownY = event.y
                    pDownTime = System.currentTimeMillis()
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    val dx = event.x - pDownX
                    val dy = event.y - pDownY
                    val w = pageContainer.width.coerceAtLeast(1)
                    val density = resources.displayMetrics.density
                    if (kotlin.math.abs(dx) > 48f * density && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.3f) {
                        if (dx < 0) nextPage() else prevPage()
                    } else if (kotlin.math.abs(dx) < 14f * density && kotlin.math.abs(dy) < 14f * density &&
                        System.currentTimeMillis() - pDownTime < 350) {
                        when {
                            event.x < w / 3f -> prevPage()
                            event.x > w * 2f / 3f -> nextPage()
                            else -> toggleBottomBar()
                        }
                    }
                    true
                }
                else -> true
            }
        }

        // 连续滚动：接近窗口底部/顶部时动态加载相邻章，跨章无缝
        scrollView.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            scrollHandler.removeCallbacksAndMessages(null)
            val nearBottom = scrollY + scrollView.height >= tvContent.height - scrollView.height / 2
            val nearTop = scrollY <= scrollView.height / 2
            if (nearBottom || nearTop) {
                scrollHandler.postDelayed({
                    if (windowLoading) return@postDelayed
                    if (System.currentTimeMillis() - lastPageTime < 250) return@postDelayed
                    if (scrollView.scrollY + scrollView.height >= tvContent.height - scrollView.height / 2) {
                        appendNext()
                    } else if (scrollView.scrollY <= scrollView.height / 2) {
                        prependPrev()
                    }
                }, 80)
            }
            // 滚动停止后同步当前章（目录高亮 / 进度）
            scrollHandler.postDelayed({
                if (System.currentTimeMillis() - lastChapterSyncTime > 200) syncCurrentChapter()
            }, 200)
        }

        val uri = intent.getStringExtra(EXTRA_URI)
        val filePath = intent.getStringExtra(EXTRA_FILE)
        loadThread = Thread {
            val result = prepareSource(uri, filePath)
            runOnUiThread {
                if (isActivityDead()) return@runOnUiThread
                when (result) {
                    is LoadResult.Failure -> showReaderError(result.message)
                    is LoadResult.Success -> {
                        readerSource = result.source
                        pageCount = result.source.pageStarts.size - 1
                        chapters.clear()
                        chapters.addAll(result.source.chapters)
                        val saved = Prefs.getReaderPosition(
                            this, intent.getStringExtra(EXTRA_NAME) ?: ""
                        )
                        val startPage = if (saved in 0 until pageCount) saved else 0
                        currentPageIndex = startPage
                        openWindow(startPage, scrollToBottom = false, chapterTitle = null)
                    }
                }
            }
        }.also { it.start() }
    }

    /** 点屏幕中间 1/3：只显示/隐藏底部导航（目录/夜间/设置/听书）+ 顶栏；设置面板需再点「设置」才展开 */
    private fun toggleBottomBar() {
        bottomBarVisible = !bottomBarVisible
        bottomBar.visibility = if (bottomBarVisible) View.VISIBLE else View.GONE
        topBar.visibility = if (bottomBarVisible) View.VISIBLE else View.GONE
        settingsPanel.visibility = View.GONE
        settingsScroll.visibility = View.GONE
        refreshPanelUi()
    }

    /**
     * 禁用长按选择/复制：正文不可被选中，长按不弹系统选择菜单，也不触发 ActionMode。
     * 覆盖 3 个层面，避免不同 ROM 上残留长按菜单：
     * 1) setTextIsSelectable(false)：关掉可选择状态（这是之前被显式打开的那一项）
     * 2) isLongClickable=false：长按不被消费，无菜单也无震动反馈
     * 3) 自定义选择回调返回 false：旧 ROM 走 selection ActionMode 时也一律拦掉
     */
    private fun disableTextSelection() {
        val block = object : android.view.ActionMode.Callback {
            override fun onCreateActionMode(mode: android.view.ActionMode?, menu: android.view.Menu?): Boolean = false
            override fun onPrepareActionMode(mode: android.view.ActionMode?, menu: android.view.Menu?): Boolean = false
            override fun onActionItemClicked(mode: android.view.ActionMode?, item: android.view.MenuItem?): Boolean = false
            override fun onDestroyActionMode(mode: android.view.ActionMode?) {}
        }
        for (v in listOf(tvContent, tvPageA, tvPageB)) {
            v.setTextIsSelectable(false)
            v.isLongClickable = false
            v.customSelectionActionModeCallback = block
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                v.customInsertionActionModeCallback = block
            }
        }
    }

    private fun isActivityDead(): Boolean {
        return destroyed || isFinishing ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && isDestroyed)
    }

    private fun cleanupReaderCache() {
        try {
            cacheDir.listFiles()?.forEach { file ->
                if (file.name.startsWith("reader_") && file.name.endsWith(".cache")) file.delete()
            }
        } catch (_: Throwable) {
        }
    }

    // ---------------- 读取：缓存 + 编码检测 + 扫描 ----------------

    private fun prepareSource(uriString: String?, filePath: String?): LoadResult {
        val temp = File(cacheDir, "reader_${System.nanoTime()}.cache")
        var keep = false
        try {
            val input = when {
                !uriString.isNullOrBlank() -> {
                    val parsed = try {
                        Uri.parse(uriString)
                    } catch (_: Throwable) {
                        return LoadResult.Failure("文件地址无效")
                    }
                    contentResolver.openInputStream(parsed)
                        ?: return LoadResult.Failure("文件不存在或无法访问")
                }
                !filePath.isNullOrBlank() -> {
                    val source = File(filePath)
                    if (!source.isFile || !source.canRead()) {
                        return LoadResult.Failure("文件不存在或无法访问")
                    }
                    if (source.length() > MAX_SOURCE_BYTES) {
                        throw TextTooLargeException(MAX_SOURCE_BYTES)
                    }
                    FileInputStream(source)
                }
                else -> return LoadResult.Failure("文件地址无效")
            }

            input.use { copyToCache(it, temp) }
            if (!temp.isFile || temp.length() == 0L) {
                return LoadResult.Failure("文件为空，无法打开")
            }
            if (temp.length() > MAX_SOURCE_BYTES) {
                return LoadResult.Failure(
                    "文件过大（${formatLimit(temp.length())}），当前最多支持约 ${formatLimit(MAX_SOURCE_BYTES)}"
                )
            }

            val charset = detectCharset(temp).charset
            val scan = scanSource(temp, charset)

            keep = true
            val source = ReaderSource(temp, charset, scan.totalChars, scan.pageStarts, scan.chapters)
            return LoadResult.Success(source)
        } catch (e: TextTooLargeException) {
            return LoadResult.Failure(
                "文件过大，当前最多支持约 ${formatLimit(e.limitBytes)}，请分卷后再打开"
            )
        } catch (_: SecurityException) {
            return LoadResult.Failure("没有读取该文件的权限")
        } catch (_: OutOfMemoryError) {
            return LoadResult.Failure("文件过大，手机内存不足，无法打开")
        } catch (_: Throwable) {
            return LoadResult.Failure("无法读取文件，请确认文件没有损坏")
        } finally {
            if (!keep) temp.delete()
        }
    }

    private fun copyToCache(input: InputStream, target: File): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        java.io.FileOutputStream(target).use { output ->
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                total += count.toLong()
                if (total > MAX_SOURCE_BYTES) throw TextTooLargeException(MAX_SOURCE_BYTES)
                output.write(buffer, 0, count)
            }
            output.flush()
        }
        return total
    }

    /**
     * 流式逐字符扫描：统计总字符数、识别章节标题，并建立「章节对齐」的页边界。
     * 内存恒定（单行缓冲限 4K 字符），不整本读入。
     */
    private fun scanSource(file: File, charset: Charset): ScanResult {
        val chapterStarts = mutableListOf<Long>()
        val chapterTitles = mutableListOf<String>()
        val lineBuf = StringBuilder()
        var total = 0L
        var lineStart = 0L
        var sawCR = false

        fun processLine() {
            if (lineBuf.isEmpty()) return
            val title = lineBuf.toString()
            if (chapterTitles.size < MAX_CHAPTERS) {
                if (isChapterTitle(title)) {
                    // 整行 = 章节标题：分章点在行首
                    chapterStarts.add(lineStart)
                    chapterTitles.add(title.replace('\u00A0', ' ').trim { isIndentChar(it) })
                } else {
                    // 行尾章节标记（正文末尾的"第N章/序章/番外"）：表示本章至此结束、
                    // 下一章从下一行开始，分章点设在该行末尾（标记之后）
                    val m = chapterTailRegex.find(title)
                    if (m != null && title.substring(0, m.range.first).isNotBlank()) {
                        // 分章点 = 标记开始处（窗口从标题开始，跳转才能正确定位）
                        chapterStarts.add(lineStart + m.range.first)
                        chapterTitles.add(m.value.replace('\u00A0', ' ').trim { isIndentChar(it) })
                    }
                }
            }
            lineBuf.setLength(0)
        }

        InputStreamReader(FileInputStream(file), charset).use { reader ->
            val cbuf = CharArray(8192)
            while (true) {
                val n = reader.read(cbuf)
                if (n < 0) break
                for (i in 0 until n) {
                    val ch = cbuf[i]
                    total++
                    when (ch) {
                        '\r' -> {
                            processLine()
                            sawCR = true
                        }
                        '\n' -> {
                            if (!sawCR) processLine()
                            lineStart = total
                        }
                        else -> {
                            if (ch != '\uFEFF' && lineBuf.length < MAX_LINE_BUF) lineBuf.append(ch)
                        }
                    }
                    sawCR = false
                }
            }
        }
        if (lineBuf.isNotEmpty()) processLine()

        // 跳过目录：文件开头连续密集的章节标题（间隔 < MIN_CHAPTER_GAP）是目录，不是正文章节
        var bodyStarts = chapterStarts
        var bodyTitles = chapterTitles
        if (chapterStarts.size >= 3 &&
            chapterStarts[1] - chapterStarts[0] < MIN_CHAPTER_GAP &&
            chapterStarts[2] - chapterStarts[1] < MIN_CHAPTER_GAP
        ) {
            var bodyStartIndex = chapterStarts.size
            for (j in 2 until chapterStarts.size) {
                if (chapterStarts[j] - chapterStarts[j - 1] >= MIN_CHAPTER_GAP) {
                    bodyStartIndex = j
                    break
                }
            }
            bodyStarts = chapterStarts.subList(bodyStartIndex, chapterStarts.size)
            bodyTitles = chapterTitles.subList(bodyStartIndex, chapterTitles.size)
        }

        // 剔除「卷/部」级空壳容器标题
        var bs = bodyStarts
        var bt = bodyTitles
        if (bs.size >= 2) {
            var changed: Boolean
            do {
                changed = false
                val keptS = mutableListOf<Long>()
                val keptT = mutableListOf<String>()
                var i = 0
                while (i < bs.size) {
                    if (i < bs.size - 1 && bs[i + 1] - bs[i] < CONTAINER_MIN_GAP) {
                        i++
                        changed = true
                        continue
                    }
                    keptS.add(bs[i]); keptT.add(bt[i])
                    i++
                }
                bs = keptS; bt = keptT
            } while (changed)
        }
        bodyStarts = bs
        bodyTitles = bt

        // 章节对齐分页
        val pageStarts = mutableListOf<Long>()
        val chapters = mutableListOf<Chapter>()
        val firstStart = bodyStarts.firstOrNull()

        if (firstStart == null) {
            pageStarts.add(0L)
            pageStarts.add(total)
        } else if (firstStart >= PREFACE_MIN_CHARS) {
            pageStarts.add(0L)
            pageStarts.addAll(bodyStarts)
            pageStarts.add(total)
            bodyTitles.forEachIndexed { j, t -> chapters.add(Chapter(t, j + 1)) }
        } else {
            pageStarts.addAll(bodyStarts)
            pageStarts.add(total)
            bodyTitles.forEachIndexed { j, t -> chapters.add(Chapter(t, j)) }
        }
        return ScanResult(total, pageStarts, chapters)
    }

    private fun detectCharset(file: File): CharsetInfo {
        val bytes = readPrefix(file, PREFIX_BYTES)
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) {
            return CharsetInfo(Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return CharsetInfo(Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return CharsetInfo(Charsets.UTF_16BE)
        }
        val sampleLength = completeUtf8PrefixLength(bytes)
        return try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes, 0, sampleLength))
            CharsetInfo(Charsets.UTF_8)
        } catch (_: CharacterCodingException) {
            CharsetInfo(Charset.forName("GBK"))
        }
    }

    private fun readPrefix(file: File, maxBytes: Int): ByteArray {
        val result = ByteArray(maxBytes)
        var size = 0
        FileInputStream(file).use { input ->
            while (size < result.size) {
                val count = input.read(result, size, result.size - size)
                if (count < 0) break
                if (count == 0) continue
                size += count
            }
        }
        return if (size == result.size) result else result.copyOf(size)
    }

    private fun completeUtf8PrefixLength(bytes: ByteArray): Int {
        if (bytes.isEmpty()) return 0
        val maxCut = minOf(4, bytes.size - 1)
        for (cut in 0..maxCut) {
            val length = bytes.size - cut
            try {
                val decoder = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                decoder.decode(ByteBuffer.wrap(bytes, 0, length))
                return length
            } catch (_: CharacterCodingException) {
            }
        }
        return bytes.size
    }

    /** 读取第 pageIndex 页的字符块（章节对齐分页，长度 = pageStarts 相邻差）。 */
    private fun readPage(source: ReaderSource, pageIndex: Int): String {
        if (pageIndex < 0 || pageIndex >= source.pageStarts.size - 1) return ""
        val startChar = source.pageStarts[pageIndex]
        val endChar = source.pageStarts[pageIndex + 1]
        val length = (endChar - startChar).toInt()
        if (length <= 0) return ""
        val cbuf = CharArray(length)
        val reader = InputStreamReader(FileInputStream(source.file), source.charset)
        try {
            skipChars(reader, startChar)
            var filled = 0
            while (filled < length) {
                val n = reader.read(cbuf, filled, length - filled)
                if (n < 0) break
                if (n == 0) {
                    if (reader.read() < 0) break
                    continue
                }
                filled += n
            }
            if (filled == 0) return ""
            return String(cbuf, 0, filled).removePrefix("\uFEFF")
        } finally {
            reader.close()
        }
    }

    /** 跳过 count 个字符：优先 Reader.skip，回退逐字符读取。 */
    private fun skipChars(reader: Reader, count: Long) {
        var remaining = count
        while (remaining > 0) {
            val skipped = reader.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
            } else {
                if (reader.read() < 0) break
                remaining--
            }
        }
    }

    // ---------------- 连续窗口加载 ----------------

    /** 以 centerPage 为中心建立窗口（初始含 center 与下一章），后台读、主线程渲染。 */
    private fun openWindow(centerPage: Int, scrollToBottom: Boolean, chapterTitle: String?) {
        val source = readerSource ?: return
        if (windowLoading) return
        val center = centerPage.coerceIn(0, pageCount.coerceAtLeast(0))
        val end = (center + 1).coerceAtMost(pageCount.coerceAtLeast(0))
        windowLoading = true
        currentPageIndex = center
        updatePageLabel(center)
        val requestId = ++pageRequestId
        Thread {
            val sb = StringBuilder()
            val starts = mutableListOf<Int>()
            for (p in center..end) {
                val t = readPage(source, p)
                if (t.isEmpty()) continue
                if (sb.isNotEmpty()) sb.append('\n')
                starts.add(sb.length)
                sb.append(t)
            }
            starts.add(sb.length)
            runOnUiThread {
                windowLoading = false
                if (isActivityDead() || requestId != pageRequestId) return@runOnUiThread
                winStart = center
                winEnd = center + starts.size - 2
                windowRaw.setLength(0)
                windowRaw.append(sb)
                winPageStarts.clear()
                winPageStarts.addAll(starts)
                val searchKw = pendingSearchKeyword
                if (isPageMode()) {
                    if (prevChapterTargetPage < 0) {
                        pendingPageTarget = when {
                            chapterTitle != null -> PageTarget.Title(chapterTitle)
                            scrollToBottom -> PageTarget.Bottom
                            searchKw != null -> null
                            else -> PageTarget.Top
                        }
                    }
                    renderWindow()
                } else {
                    renderWindow()
                    lastPageTime = System.currentTimeMillis()
                    if (searchKw == null) {
                        if (chapterTitle != null) {
                            scrollView.post { scrollToChapterTitle(chapterTitle) }
                        } else if (scrollToBottom) {
                            scrollView.post { scrollView.fullScroll(View.FOCUS_DOWN) }
                        } else {
                            scrollView.post { scrollView.scrollTo(0, 0) }
                        }
                    }
                }
                if (searchKw != null) {
                    pendingSearchKeyword = null
                    val idx = renderedContent.toString().indexOf(searchKw, ignoreCase = true)
                    if (idx >= 0) {
                        jumpToRenderedOffset(idx)
                    } else {
                        Toast.makeText(this, "已定位到匹配章节附近", Toast.LENGTH_SHORT).show()
                    }
                }
                savePosition()
            }
        }.start()
    }

    /** 向下续读：把下一章拼进窗口末尾（无缝，无需滚动补偿）。 */
    private fun appendNext() {
        val source = readerSource ?: return
        if (windowLoading) return
        val next = winEnd + 1
        if (next > pageCount.coerceAtLeast(0)) return
        windowLoading = true
        val requestId = ++pageRequestId
        Thread {
            val text = readPage(source, next)
            runOnUiThread {
                windowLoading = false
                if (isActivityDead() || requestId != pageRequestId) return@runOnUiThread
                if (text.isEmpty()) return@runOnUiThread
                if (windowRaw.isNotEmpty()) windowRaw.append('\n')
                val newStart = windowRaw.length
                windowRaw.append(text)
                winEnd = next
                winPageStarts[winPageStarts.size - 1] = newStart
                winPageStarts.add(windowRaw.length)
                if (isPageMode() && pendingPageAdvance) {
                    pendingPageAdvance = false
                    pendingPageTarget = PageTarget.Offset(pendingAdvanceOffset + 1)
                }
                renderWindow()
                lastPageTime = System.currentTimeMillis()
                if (!isPageMode()) trimWindowIfNeeded()
            }
        }.start()
    }

    /** 向上回读：把上一章前插到窗口开头，并用高度差补偿滚动位置保持视觉不跳。 */
    private fun prependPrev() {
        val source = readerSource ?: return
        if (windowLoading) return
        val prev = winStart - 1
        if (prev < 0) return
        windowLoading = true
        val requestId = ++pageRequestId
        Thread {
            val text = readPage(source, prev)
            runOnUiThread {
                windowLoading = false
                if (isActivityDead() || requestId != pageRequestId) return@runOnUiThread
                if (text.isEmpty()) return@runOnUiThread
                val oldH = tvContent.height
                windowRaw.insert(0, text + "\n")
                winStart = prev
                // 平移已有各页起始偏移 + 新页起始 0
                val added = text.length + 1
                for (i in winPageStarts.indices) winPageStarts[i] = winPageStarts[i] + added
                winPageStarts.add(0, 0)
                renderWindow()
                lastPageTime = System.currentTimeMillis()
                tvContent.post {
                    val newH = tvContent.height
                    scrollView.scrollBy(0, (newH - oldH).coerceAtLeast(0))
                }
                trimWindowIfNeeded()
            }
        }.start()
    }

    /** 窗口过大时裁掉远离阅读位置的远端页，并精确补偿滚动位置。 */
    private fun trimWindowIfNeeded() {
        if (isPageMode()) return
        val pages = winEnd - winStart + 1
        if (pages <= MAX_WINDOW_PAGES) return
        val contentH = tvContent.height
        if (contentH <= 0) return
        val viewCenter = scrollView.scrollY + scrollView.height / 2
        if (viewCenter < contentH / 2) {
            // 阅读位置偏上：裁掉末尾一页
            val lastStart = winPageStarts[winPageStarts.size - 2]
            if (lastStart <= 0 || lastStart >= windowRaw.length) return
            windowRaw.setLength(lastStart)
            winEnd--
            winPageStarts.removeAt(winPageStarts.size - 2)
            winPageStarts[winPageStarts.size - 1] = windowRaw.length
            renderWindow()
        } else {
            // 阅读位置偏下：裁掉开头一页，补偿滚动
            val cutEnd = winPageStarts[1]
            if (cutEnd <= 0 || cutEnd >= windowRaw.length) return
            val oldH = contentH
            windowRaw.delete(0, cutEnd)
            winStart++
            winPageStarts.removeAt(0)
            for (i in winPageStarts.indices) winPageStarts[i] = winPageStarts[i] - cutEnd
            winPageStarts[winPageStarts.size - 1] = windowRaw.length
            renderWindow()
            tvContent.post {
                scrollView.scrollBy(0, -(oldH - tvContent.height).coerceAtLeast(0))
            }
        }
    }

    // ---------------- 渲染 ----------------

    private fun renderWindow() {
        if (windowRaw.isEmpty()) {
            renderedContent = ""
            windowChapterOffsets = emptyList()
            if (isPageMode()) {
                pagedContent = ""
                pagedStarts.clear()
                showPageImmediate(0)
            } else {
                tvContent.text = if (pageCount == 0) "文件为空" else ""
            }
            return
        }
        val rendered = addParagraphIndent(windowRaw.toString())
        windowChapterOffsets = rendered.chapterOffsets
        renderedContent = rendered.content
        if (isPageMode()) {
            setupPageModeContent(rendered.content)
        } else {
            tvContent.setText(rendered.content, TextView.BufferType.SPANNABLE)
        }
    }

    // ---------------- 翻页模式（左右分页 + 平移 / 覆盖 / 无动画） ----------------

    private fun isPageMode(): Boolean = pageMode != "scroll"

    private fun frontTextView(): TextView = if (frontIsA) tvPageA else tvPageB
    private fun backTextView(): TextView = if (frontIsA) tvPageB else tvPageA

    /** 当前屏幕显示的文字（滚动模式取 tvContent，翻页模式取当前页） */
    private fun currentDisplayedText(): String =
        (if (isPageMode()) frontTextView().text?.toString() else tvContent.text?.toString()).orEmpty()

    private fun pageSlice(i: Int): CharSequence {
        if (pagedStarts.size < 2) return ""
        val start = pagedStarts[i].coerceIn(0, pagedContent.length)
        val end = pagedStarts[i + 1].coerceIn(start, pagedContent.length)
        return pagedContent.subSequence(start, end)
    }

    private fun pageIndexForOffset(offset: Int): Int {
        val n = pagedStarts.size - 1
        if (n <= 0) return 0
        var lo = 0
        var hi = n - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (pagedStarts[mid] <= offset) lo = mid else hi = mid - 1
        }
        return lo.coerceIn(0, n - 1)
    }

    /** 把渲染后的文本按可用宽高切成若干页，返回每页起始字符偏移（末项 = 总长）。 */
    private fun paginateContent(text: CharSequence, widthPx: Int, heightPx: Int): MutableList<Int> {
        val starts = mutableListOf<Int>()
        if (text.isEmpty()) return starts
        val paint = android.text.TextPaint()
        paint.textSize = tvPageA.textSize
        paint.typeface = tvPageA.typeface
        paint.isAntiAlias = true
        val layout: android.text.StaticLayout = if (Build.VERSION.SDK_INT >= 23) {
            android.text.StaticLayout.Builder.obtain(text, 0, text.length, paint, widthPx)
                .setAlignment(android.text.Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, lineSpacing)
                .setIncludePad(false)
                .setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE)
                .setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE)
                .build()
        } else {
            @Suppress("DEPRECATION")
            android.text.StaticLayout(
                text, paint, widthPx, android.text.Layout.Alignment.ALIGN_NORMAL, lineSpacing, 0f, false
            )
        }
        val count = layout.lineCount
        if (count <= 0) {
            starts.add(0)
            starts.add(text.length)
            return starts
        }
        var line = 0
        while (line < count) {
            starts.add(layout.getLineStart(line))
            val top = layout.getLineTop(line)
            var last = line
            while (last + 1 < count && (layout.getLineBottom(last + 1) - top) <= heightPx) last++
            line = last + 1
        }
        starts.add(text.length)
        return starts
    }

    private fun setupPageModeContent(content: CharSequence) {
        pagedContent = content
        // 视图还没布局完成时等一次布局再分页
        if (pageContainer.width <= 0 || pageContainer.height <= 0) {
            pageContainer.post {
                if (isPageMode() && renderedContent === content) setupPageModeContent(content)
            }
            return
        }
        val padPx = (PAGE_PADDING_DP * resources.displayMetrics.density).toInt()
        val w = (pageContainer.width - padPx * 2).coerceAtLeast(1)
        val h = (pageContainer.height - padPx * 2).coerceAtLeast(1)
        pagedStarts.clear()
        pagedStarts.addAll(paginateContent(content, w, h))
        val pageCnt = (pagedStarts.size - 1).coerceAtLeast(0)
        var target = 0
        if (prevChapterTargetPage >= 0) {
            val title = chapters.firstOrNull { it.pageIndex == prevChapterTargetPage }?.title
            val off = title?.let { t -> windowChapterOffsets.firstOrNull { it.first == t }?.second }
            prevChapterTargetPage = -1
            pendingPageTarget = null
            if (off != null && off > 0) {
                var i = 0
                while (i + 1 < pageCnt && pagedStarts[i + 1] < off) i++
                target = i
            } else {
                target = (pageCnt - 1).coerceAtLeast(0)
            }
        } else {
            when (val t = pendingPageTarget) {
                is PageTarget.Title -> {
                    val off = windowChapterOffsets.firstOrNull { it.first == t.title }?.second
                        ?: content.indexOf(t.title)
                    target = if (off >= 0) pageIndexForOffset(off) else 0
                }
                is PageTarget.Bottom -> target = (pageCnt - 1).coerceAtLeast(0)
                is PageTarget.Offset -> target = pageIndexForOffset(t.offset)
                else -> target = 0
            }
            pendingPageTarget = null
        }
        showPageImmediate(target.coerceIn(0, (pageCnt - 1).coerceAtLeast(0)))
    }

    /** 直接显示某一页（无动画） */
    private fun showPageImmediate(idx: Int) {
        val pageCnt = (pagedStarts.size - 1).coerceAtLeast(0)
        if (pageCnt <= 0) {
            pageIdx = 0
            frontIsA = true
            tvPageA.text = ""
            tvPageB.text = ""
            tvPageA.visibility = View.VISIBLE
            tvPageB.visibility = View.INVISIBLE
            resetPageTransforms(tvPageA)
            resetPageTransforms(tvPageB)
            return
        }
        pageIdx = idx.coerceIn(0, pageCnt - 1)
        frontIsA = true
        pageAnimating = false
        tvPageA.setText(pageSlice(pageIdx), TextView.BufferType.SPANNABLE)
        tvPageB.text = ""
        tvPageA.visibility = View.VISIBLE
        tvPageB.visibility = View.INVISIBLE
        resetPageTransforms(tvPageA)
        resetPageTransforms(tvPageB)
        updateChapterFromPageOffset()
        savePosition()
    }

    private fun resetPageTransforms(v: TextView) {
        v.animate().cancel()
        v.translationX = 0f
        v.translationY = 0f
        v.rotationY = 0f
        v.alpha = 1f
        if (v.width > 0) {
            v.pivotX = v.width / 2f
            v.pivotY = v.height / 2f
        }
    }

    /** 翻到指定页，带翻页动画（simulate 仿真 / cover 覆盖 / slide 平移 / none 无动画） */
    private fun turnToPage(target: Int, forward: Boolean) {
        val pageCnt = (pagedStarts.size - 1).coerceAtLeast(0)
        if (target < 0 || target >= pageCnt || pageAnimating) return
        val from = frontTextView()
        val to = backTextView()
        to.setText(pageSlice(target), TextView.BufferType.SPANNABLE)
        to.visibility = View.VISIBLE
        resetPageTransforms(to)
        pageIdx = target
        updateChapterFromPageOffset()
        savePosition()
        if (pageMode == "none") {
            from.visibility = View.INVISIBLE
            from.text = ""
            frontIsA = !frontIsA
            to.translationX = 0f
            return
        }
        val w = pageContainer.width.toFloat().coerceAtLeast(1f)
        val h = pageContainer.height.toFloat().coerceAtLeast(1f)
        pageAnimating = true
        fun finishSwitch() {
            pageAnimating = false
            from.visibility = View.INVISIBLE
            from.text = ""
            resetPageTransforms(from)
            resetPageTransforms(to)
            frontIsA = !frontIsA
        }
        when (pageMode) {
            "cover" -> {
                // 覆盖翻页：新页从侧边滑入盖在旧页上
                to.translationX = if (forward) w else -w
                to.bringToFront()
                to.animate().translationX(0f).setDuration(220).withEndAction { finishSwitch() }.start()
            }
            "simulate" -> {
                // 仿真翻页：旧页沿左侧书脊 3D 翻起 / 上一页从左侧翻回
                val density = resources.displayMetrics.density
                if (forward) {
                    to.alpha = 0.85f
                    to.translationX = w * 0.04f
                    from.bringToFront()
                    from.setPivotX(0f)
                    from.setPivotY(h / 2f)
                    from.cameraDistance = 14000f * density
                    from.animate().rotationY(-72f).translationX(-w * 0.10f).alpha(0.35f)
                        .setDuration(320).withEndAction { finishSwitch() }.start()
                } else {
                    to.alpha = 0.35f
                    to.translationX = -w * 0.10f
                    to.setPivotX(0f)
                    to.setPivotY(h / 2f)
                    to.cameraDistance = 14000f * density
                    to.rotationY = -72f
                    to.bringToFront()
                    from.animate().translationX(w * 0.06f).alpha(0.85f).setDuration(320).start()
                    to.animate().rotationY(0f).translationX(0f).alpha(1f)
                        .setDuration(320).withEndAction { finishSwitch() }.start()
                }
            }
            else -> {
                // 平移翻页：两页一起滑动
                to.translationX = if (forward) w else -w
                from.animate().translationX(if (forward) -w else w).setDuration(220).withEndAction { finishSwitch() }.start()
                to.animate().translationX(0f).setDuration(220).start()
            }
        }
    }

    private fun nextPage() {
        if (!isPageMode() || windowLoading) return
        val pageCnt = (pagedStarts.size - 1).coerceAtLeast(0)
        if (pageIdx + 1 < pageCnt) {
            turnToPage(pageIdx + 1, forward = true)
            return
        }
        if (winEnd + 1 <= pageCount) {
            pendingAdvanceOffset = renderedContent.length
            pendingPageAdvance = true
            appendNext()
        } else {
            Toast.makeText(this, "已经是最后一章", Toast.LENGTH_SHORT).show()
        }
    }

    private fun prevPage() {
        if (!isPageMode() || windowLoading) return
        if (pageIdx > 0) {
            turnToPage(pageIdx - 1, forward = false)
            return
        }
        if (winStart > 0) {
            prevChapterTargetPage = winStart
            openWindow(winStart - 1, scrollToBottom = false, chapterTitle = null)
        } else {
            Toast.makeText(this, "已经是第一章", Toast.LENGTH_SHORT).show()
        }
    }

    /** 根据当前页起始偏移更新当前章（用于进度保存 / 顶部栏章节号） */
    private fun updateChapterFromPageOffset() {
        if (windowChapterOffsets.isEmpty()) return
        val off = pagedStarts.getOrNull(pageIdx) ?: 0
        var crossed = 0
        for ((_, o) in windowChapterOffsets) {
            if (o <= off) crossed++ else break
        }
        val newPage = (if (crossed == 0) winStart else (winStart + crossed - 1))
            .coerceIn(0, pageCount.coerceAtLeast(0))
        if (newPage != currentPageIndex) {
            currentPageIndex = newPage
            updatePageLabel(newPage)
        }
    }

    /** 滚动模式下当前滚动位置对应的字符偏移 */
    private fun scrollOffsetAt(): Int {
        val layout = tvContent.layout ?: return 0
        if (layout.lineCount <= 0) return 0
        val line = layout.getLineForVertical(scrollView.scrollY.coerceIn(0, layout.height.coerceAtLeast(0)))
        return layout.getLineStart(line.coerceIn(0, layout.lineCount - 1))
    }

    /** 切换翻页方式（设置面板里调用）：两种模式之间尽量保持当前阅读位置 */
    private fun setPageMode(newMode: String) {
        if (newMode == pageMode) return
        val wasPage = isPageMode()
        pageAnimating = false
        if (newMode == "scroll") {
            val off = if (wasPage) pagedStarts.getOrNull(pageIdx) ?: 0 else 0
            pageMode = newMode
            Prefs.setReaderPageMode(this, newMode)
            pageContainer.visibility = View.GONE
            pageContainer.animate().cancel()
            resetPageTransforms(tvPageA)
            resetPageTransforms(tvPageB)
            scrollView.visibility = View.VISIBLE
            renderWindow()
            scrollView.post {
                val layout = tvContent.layout
                if (layout != null && off > 0) {
                    val target = off.coerceIn(0, tvContent.text.length)
                    val line = layout.getLineForOffset(target)
                    scrollView.scrollTo(0, (layout.getLineTop(line) + tvContent.paddingTop).coerceAtLeast(0))
                } else {
                    scrollView.scrollTo(0, 0)
                }
            }
        } else {
            val off = if (wasPage) (pagedStarts.getOrNull(pageIdx) ?: 0) else scrollOffsetAt()
            pageMode = newMode
            Prefs.setReaderPageMode(this, newMode)
            scrollView.visibility = View.GONE
            pageContainer.visibility = View.VISIBLE
            applyTextStyle(false)
            pendingPageTarget = PageTarget.Offset(off)
            renderWindow()
        }
    }

    /** 目录 / 上下章按钮在翻页模式下的章内跳转 */
    private fun jumpToChapterInPageMode(title: String): Boolean {
        val off = windowChapterOffsets.firstOrNull { it.first == title }?.second ?: return false
        showPageImmediate(pageIndexForOffset(off))
        return true
    }

    /** 段落处理 + 正文缩进 + 段间距 + 记录章节标题在渲染文本中的偏移，返回渲染内容。 */
    private fun addParagraphIndent(text: String): RenderedText {
        val paragraphs = splitIntoParagraphs(text)
        val sb = SpannableStringBuilder()
        val offsets = mutableListOf<Pair<String, Int>>()
        // 段落之间的换行：1 个换行 + 段间距额外空行（0 = 紧凑，1 = 适中，2 = 宽松）
        val sep = "\n" + "\n".repeat(paraSpacing.coerceIn(0, 2))
        val indent = if (indentEnabled) "　　" else ""
        for (para in paragraphs) {
            if (para.isEmpty()) continue
            val trimmed = para.trim { it == ' ' || it == '\t' || it == '\u3000' }
            if (isChapterTitle(trimmed)) {
                // 整段 = 章节标题
                if (sb.isNotEmpty()) sb.append(sep)
                offsets.add(trimmed to sb.length)
                sb.append(trimmed)
                continue
            }
            // 行尾章节标记：把"正文…第N章"拆成「正文段落 + 标题行」，标题独立成行便于跳转定位
            val m = chapterTailRegex.find(para)
            if (m != null && para.substring(0, m.range.first).isNotBlank()) {
                val body = para.substring(0, m.range.first).trimEnd()
                val tailTitle = m.value.trim { it == ' ' || it == '\t' || it == '\u3000' }
                if (sb.isNotEmpty()) sb.append(sep)
                sb.append(indent).append(body)
                sb.append('\n')
                offsets.add(tailTitle to sb.length)
                sb.append(tailTitle)
                continue
            }
            if (sb.isNotEmpty()) sb.append(sep)
            sb.append(indent).append(para)
        }
        return RenderedText(sb, offsets)
    }

    /** 把文本按物理行/空行预处理成自然段；空行作为段落分隔标记（空字符串）保留。 */
    private fun splitIntoParagraphs(text: String): List<String> {
        val paragraphs = mutableListOf<String>()
        val lines = mutableListOf<String>()
        var start = 0
        var index = 0
        while (index < text.length) {
            val ch = text[index]
            if (ch == '\n' || ch == '\r') {
                lines.add(text.substring(start, index))
                if (ch == '\r' && index + 1 < text.length && text[index + 1] == '\n') index++
                start = index + 1
            }
            index++
        }
        if (start < text.length) lines.add(text.substring(start))

        val block = mutableListOf<String>()
        fun flushBlock() {
            if (block.isEmpty()) return
            val sourceLines = block.map { s ->
                SourceLine(
                    s.replace('\u00A0', ' ').replace('\u3000', '　').trim { isIndentChar(it) },
                    s.replace('\u00A0', ' ').replace('\u3000', '　').firstOrNull()?.let { isIndentChar(it) } == true
                )
            }
            paragraphs.addAll(splitBlock(sourceLines))
            block.clear()
        }
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) {
                flushBlock()
                if (paragraphs.isNotEmpty() && paragraphs.last().isNotEmpty()) {
                    paragraphs.add("")
                }
            } else {
                block.add(line)
            }
        }
        flushBlock()
        return paragraphs
    }

    // ---------------- 段落处理 ----------------

    private fun splitBlock(lines: List<SourceLine>): List<String> {
        if (lines.size == 1) return listOf(lines.first().text)
        val mergeWrappedLines = shouldMergeHardWrappedLines(lines)
        val preservePhysicalLines = shouldPreservePhysicalLines(lines)
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var previous: SourceLine? = null

        fun flush() {
            val value = current.toString().trim()
            if (value.isNotEmpty()) result.add(value)
            current.setLength(0)
        }
        for (line in lines) {
            val value = line.text
            val forceNewParagraph = current.isNotEmpty() && (
                preservePhysicalLines || !mergeWrappedLines ||
                    isChapterTitle(value) || isChapterTitle(previous?.text.orEmpty()) ||
                    isStandaloneLine(value) || isStandaloneLine(previous?.text.orEmpty()) ||
                    line.hasLeadingIndent ||
                    (!mergeWrappedLines && (startsDialogue(value) ||
                        (endsSentence(previous?.text) && looksLikeNewSentence(value)) ||
                        shouldKeepLineBreak(previous?.text, value)))
                )
            if (forceNewParagraph) flush()
            appendWrappedLine(current, value)
            previous = line
        }
        flush()
        return result.flatMap { splitLongParagraph(it) }
    }

    private fun shouldMergeHardWrappedLines(lines: List<SourceLine>): Boolean {
        val content = lines.filter {
            it.text.isNotBlank() && !it.hasLeadingIndent &&
                !isChapterTitle(it.text) && !isStandaloneLine(it.text)
        }
        if (content.size < 3) return false
        val originalLengths = content.map { it.text.length }
        val sortedLengths = originalLengths.sorted()
        val median = sortedLengths[sortedLengths.size / 2]
        val tolerance = maxOf(3, median / 10)
        val similarLengthRatio = originalLengths.count { kotlin.math.abs(it - median) <= tolerance }
            .toDouble() / originalLengths.size
        val unfinishedLineRatio = content.count { !endsSentence(it.text) }.toDouble() / content.size
        val hasShortTail = content.last().text.length <= median * 0.78
        val hasHardWrapLength = median >= 18
        return hasHardWrapLength && similarLengthRatio >= 0.55 &&
            unfinishedLineRatio >= 0.45 && (hasShortTail || unfinishedLineRatio >= 0.65)
    }

    private fun splitLongParagraph(paragraph: String): List<String> {
        val maxLength = 520
        if (paragraph.length <= maxLength || isChapterTitle(paragraph)) return listOf(paragraph)
        val result = mutableListOf<String>()
        var start = 0
        while (start < paragraph.length) {
            val end = (start + maxLength).coerceAtMost(paragraph.length)
            if (end == paragraph.length) {
                result += paragraph.substring(start).trim()
                break
            }
            val window = paragraph.substring(start, end)
            val punctuationCut = window.lastIndexOfAny(
                charArrayOf('。', '！', '？', '!', '?', '…', '；', ';')
            ).takeIf { it >= maxLength / 2 }
            val commaCut = window.lastIndexOf('，').takeIf { it >= maxLength / 2 }
            val cut = punctuationCut ?: commaCut
            val pieceEnd = if (cut != null) start + cut + 1 else end
            result += paragraph.substring(start, pieceEnd).trim()
            start = pieceEnd
        }
        return result.filter { it.isNotEmpty() }
    }

    private fun shouldPreservePhysicalLines(lines: List<SourceLine>): Boolean {
        if (lines.size < 3) return false
        val content = lines.filter { it.text.isNotBlank() }
        if (content.isEmpty()) return false
        val hasIndent = content.any { it.hasLeadingIndent }
        val standaloneCount = content.count { isStandaloneLine(it.text) }
        val sentenceEndRatio = content.count { endsSentence(it.text) }.toDouble() / content.size
        val similarShortLines = content.count { it.text.length in 1..24 }.toDouble() / content.size
        return hasIndent || standaloneCount >= 2 ||
            (sentenceEndRatio >= 0.75 && similarShortLines >= 0.6)
    }

    private fun appendWrappedLine(target: StringBuilder, line: String) {
        if (target.isEmpty()) {
            target.append(line)
            return
        }
        val left = target.lastOrNull() ?: return
        val right = line.firstOrNull() ?: return
        val brokenEnglishWord = left == '-' && right.isLetter()
        if (brokenEnglishWord) {
            target.deleteCharAt(target.length - 1)
        } else if (needsJoinSpace(left, right)) {
            target.append(' ')
        }
        target.append(line)
    }

    private fun isIndentChar(ch: Char): Boolean = ch == ' ' || ch == '\t' || ch == '　'
    private fun isChapterTitle(value: String): Boolean = chapterRegex.matches(value.trim())
    private fun isStandaloneLine(value: String): Boolean {
        val trimmed = value.trim()
        return trimmed.matches(Regex("(?:[-*•●▪]|\\d+[.)、]|[一二三四五六七八九十]+、)\\s*.+"))
    }
    private fun startsDialogue(value: String): Boolean =
        value.firstOrNull() in setOf('“', '"', '‘', '\'', '「', '『', '【', '〈', '《')
    private fun endsSentence(value: String?): Boolean =
        value?.trimEnd()?.lastOrNull() in setOf(
            '。', '！', '？', '!', '?', '…', '：', ':', '”', '"', '’', '\'', '」', '』'
        )
    private fun looksLikeNewSentence(value: String): Boolean =
        value.firstOrNull()?.let {
            it in setOf('“', '"', '‘', '\'', '「', '『') || it.isUpperCase()
        } == true
    private fun shouldKeepLineBreak(previous: String?, current: String): Boolean {
        if (previous.isNullOrBlank() || current.isBlank()) return false
        val previousLast = previous.last()
        val currentFirst = current.first()
        return previousLast in setOf('。', '！', '？', '!', '?', '…') &&
            (currentFirst in setOf('“', '"', '‘', '\'', '「', '『') || currentFirst.isUpperCase())
    }
    private fun needsJoinSpace(left: Char, right: Char): Boolean =
        left.isLetterOrDigit() && right.isLetterOrDigit() && (left.code < 128 || right.code < 128)

    // ---------------- 章节定位 ----------------

    /** 滚动到指定章节标题所在行，让章节名显示在屏幕顶部。 */
    private fun scrollToChapterTitle(title: String) {
        scrollToChapterTitleInternal(title, 0)
    }

    private fun scrollToChapterTitleInternal(title: String, retry: Int) {
        val layout = tvContent.layout
        if (layout == null) {
            if (retry < 10) {
                tvContent.post { scrollToChapterTitleInternal(title, retry + 1) }
            }
            return
        }
        val recorded = windowChapterOffsets.firstOrNull { it.first == title }?.second
        val index = recorded ?: tvContent.text.indexOf(title)
        if (index < 0) {
            scrollView.scrollTo(0, 0)
            return
        }
        val line = layout.getLineForOffset(index)
        val y = layout.getLineTop(line) + tvContent.paddingTop
        scrollView.scrollTo(0, y.coerceAtLeast(0))
    }

    private fun updatePageLabel(page: Int) {
        pageLabel = if (pageCount > 1) "第 ${page + 1} / $pageCount 章" else ""
    }

    private fun gotoPrevChapter() {
        if (currentPageIndex <= 0) {
            Toast.makeText(this, "已经是第一章", Toast.LENGTH_SHORT).show()
            return
        }
        val target = currentPageIndex - 1
        val title = chapters.firstOrNull { it.pageIndex == target }?.title
        if (title != null && target in winStart..winEnd && windowChapterOffsets.any { it.first == title }) {
            if (isPageMode()) {
                if (jumpToChapterInPageMode(title)) return
            } else {
                scrollView.post { scrollToChapterTitle(title) }
                return
            }
        }
        openWindow(target, scrollToBottom = false, chapterTitle = title)
    }

    private fun gotoNextChapter() {
        if (currentPageIndex + 1 >= pageCount) {
            Toast.makeText(this, "已经是最后一章", Toast.LENGTH_SHORT).show()
            return
        }
        val target = currentPageIndex + 1
        val title = chapters.firstOrNull { it.pageIndex == target }?.title
        if (title != null && target in winStart..winEnd && windowChapterOffsets.any { it.first == title }) {
            if (isPageMode()) {
                if (jumpToChapterInPageMode(title)) return
            } else {
                scrollView.post { scrollToChapterTitle(title) }
                return
            }
        }
        openWindow(target, scrollToBottom = false, chapterTitle = title)
    }

    /** 滚动停止后：根据视口中部所在位置同步当前章（用于目录高亮与进度保存）。 */
    private fun syncCurrentChapter() {
        val layout = tvContent.layout ?: return
        if (windowChapterOffsets.isEmpty()) return
        // 用视口中部（而非顶部）判断当前章，避免下一章标题刚滑到顶部就被误判为已进入下一章
        val midY = scrollView.scrollY + scrollView.height / 2
        val line = layout.getLineForVertical(midY)
        val midOffset = layout.getLineStart(line)
        var crossed = 0
        for ((_, off) in windowChapterOffsets) {
            if (off <= midOffset) crossed++ else break
        }
        // 每页一个章节标题：视口中部越过 crossed 个标题，当前章 = winStart + crossed - 1
        val newPage = (if (crossed == 0) winStart else (winStart + crossed - 1))
            .coerceIn(0, pageCount.coerceAtLeast(0))
        if (newPage != currentPageIndex) {
            currentPageIndex = newPage
            updatePageLabel(newPage)
            savePosition()
        }
        lastChapterSyncTime = System.currentTimeMillis()
    }

    // ---------------- 设置（番茄小说风格底部面板） ----------------

    private fun setupSettingsPanel() {
        // A- / A+ 用上标 Span 渲染，避免个别字体缺字
        btnFontMinus.text = superText("A", "-")
        btnFontPlus.text = superText("A", "+")
        // 颜色圆圈
        colorRow.removeAllViews()
        colorSwatches.clear()
        for (themeIdx in colorOrder) {
            val v = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply { rightMargin = dp(10) }
                setOnClickListener { setThemeIndex(themeIdx, clearPattern = true) }
            }
            colorSwatches.add(v)
            colorRow.addView(v)
        }
        // 背景纹理
        bgRow.removeAllViews()
        bgSwatches.clear()
        for (i in bgPatternNames.indices) {
            val v = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(64), dp(36)).apply { rightMargin = dp(8) }
                setOnClickListener {
                    bgPattern = i
                    Prefs.setReaderBgPattern(this@ReaderActivity, i)
                    applyTheme()
                }
            }
            bgSwatches.add(v)
            bgRow.addView(v)
        }
        // 自定义颜色
        customBgView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(58), dp(36)).apply { rightMargin = dp(8) }
            setOnClickListener { showCustomColorDialog() }
        }
        customBgPlus = TextView(this).apply {
            text = "+"
            textSize = 14f
            gravity = Gravity.CENTER
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        customBgLabel = TextView(this).apply {
            text = "自定义"
            textSize = 8f
            gravity = Gravity.CENTER
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        customBgView.addView(customBgPlus)
        customBgView.addView(customBgLabel)
        bgRow.addView(customBgView)

        // 翻页方式分段
        modeRow.removeAllViews()
        modeViews.clear()
        for ((m, label) in pageModeDefs) {
            val tv = TextView(this).apply {
                text = label
                textSize = 13f
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f)
                setOnClickListener {
                    setPageMode(m)
                    refreshPanelUi()
                }
            }
            modeViews.add(tv to m)
            modeRow.addView(tv)
        }
    }

    private fun refreshPanelUi() {
        val theme = themes[currentThemeIndex]
        val text = theme.text
        val bg = theme.bg
        val pill = mixColor(bg, text, 0.10f)
        val pillSel = if (theme.isDark) mixColor(bg, text, 0.30f) else mixColor(bg, 0xFFFFFFFF.toInt(), 0.65f)
        val accent = if (theme.isDark) 0xFF9CCC8F.toInt() else 0xFF3E8E41.toInt()

        for (l in panelLabels) l.setTextColor(text)
        for (v in pillViews) {
            v.background = pillDrawable(pill)
            v.setTextColor(text)
        }
        tvFontSize.setTextColor(text)
        tvFontSize.text = textSize.toInt().toString()
        btnFontFamily.text = currentFontName() + " ›"

        // 护眼模式
        val eyeColor = if (eyeCare) accent else text
        tvEyeCare.setTextColor(eyeColor)
        tvEyeCare.typeface = if (eyeCare) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        ivEyeCare.setColorFilter(eyeColor, android.graphics.PorterDuff.Mode.SRC_IN)

        // SeekBar 配色
        brightSeek.progressTintList = ColorStateList.valueOf(mixColor(bg, text, 0.18f))
        brightSeek.progressBackgroundTintList = ColorStateList.valueOf(mixColor(bg, text, 0.07f))
        brightSeek.thumbTintList = ColorStateList.valueOf(
            if (theme.isDark) mixColor(bg, 0xFFFFFFFF.toInt(), 0.82f) else Color.WHITE
        )

        // 颜色圆圈
        colorSwatches.forEachIndexed { i, v ->
            val idx = colorOrder[i]
            v.background = circleSwatchDrawable(themes[idx].bg, idx == currentThemeIndex, text)
        }

        // 背景纹理
        bgSwatches.forEachIndexed { i, v ->
            val selected = bgPattern == i
            val strokeColor = if (selected) text else mixColor(bg, text, 0.20f)
            v.background = if (i == 0) {
                plainBgSwatch(theme, selected, text)
            } else {
                PatternDrawable(
                    bg, i, text, dpF(8f),
                    if (selected) dpF(2f) else dpF(1f), strokeColor
                )
            }
        }
        customBgView.background = pillDrawable(mixColor(bg, text, 0.04f), 8f, mixColor(bg, text, 0.20f), 1f)
        customBgPlus.setTextColor(text)
        customBgLabel.setTextColor(mixColor(text, bg, 0.25f))

        // 翻页分段
        modeRow.background = pillDrawable(mixColor(bg, text, 0.10f), 20f)
        modeViews.forEach { (v, m) ->
            val sel = m == pageMode
            v.background = if (sel) pillDrawable(pillSel, 17f) else null
            v.setTextColor(if (sel) text else mixColor(text, bg, 0.35f))
            v.typeface = if (sel) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }

        // 其他
        spacingGroup.background = pillDrawable(pill)
        btnSpacingSettings.setTextColor(text)
        btnIndentSettings.setTextColor(text)
        spacingDivider.setBackgroundColor(mixColor(bg, text, 0.18f))

        // 自动阅读
        btnAutoRead.text = if (autoRead) "停止自动阅读" else "开启自动阅读 ▷"
        btnAutoRead.setTextColor(if (autoRead) accent else text)
        btnAutoRead.typeface = if (autoRead) Typeface.DEFAULT_BOLD else Typeface.DEFAULT

        // 底部分割线与导航
        readerDivider.setBackgroundColor(mixColor(bg, text, 0.12f))
        updateNavUi()
    }

    private fun updateNavUi() {
        val theme = themes[currentThemeIndex]
        val text = theme.text
        val inactive = mixColor(text, theme.bg, 0.22f)
        fun item(iv: ImageView, tv: TextView, active: Boolean) {
            val c = if (active) text else inactive
            iv.setColorFilter(c, android.graphics.PorterDuff.Mode.SRC_IN)
            tv.setTextColor(c)
            tv.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        item(ivNavCatalog, tvNavCatalog, false)
        item(ivNavNight, tvNavNight, theme.isDark)
        item(ivNavSettings, tvNavSettings, bottomBarVisible)
        item(ivNavTts, tvNavTts, ttsSpeaking)
        tvNavTts.text = if (ttsSpeaking) "停止" else "听书"
    }

    private fun setThemeIndex(idx: Int, clearPattern: Boolean = false) {
        currentThemeIndex = idx.coerceIn(0, themes.size - 1)
        Prefs.setReaderTheme(this, currentThemeIndex)
        if (!themes[currentThemeIndex].isDark) lastLightThemeIndex = currentThemeIndex
        if (clearPattern && bgPattern != 0) {
            bgPattern = 0
            Prefs.setReaderBgPattern(this, 0)
        }
        applyTheme()
    }

    private fun toggleNightMode() {
        if (themes[currentThemeIndex].isDark) {
            setThemeIndex(lastLightThemeIndex)
        } else {
            lastLightThemeIndex = currentThemeIndex
            val nightIdx = themes.indexOfFirst { it.name == "夜间" }.coerceAtLeast(0)
            setThemeIndex(nightIdx)
        }
    }

    private fun toggleEyeCare() {
        eyeCare = !eyeCare
        Prefs.setReaderEyeCare(this, eyeCare)
        applyTheme()
    }

    private fun updateShelfButton() {
        val on = Prefs.isOnShelf(this, bookName)
        btnShelf.text = if (on) "已加书架" else "加入书架"
    }

    private fun toggleShelf() {
        val on = !Prefs.isOnShelf(this, bookName)
        Prefs.setOnShelf(this, bookName, on)
        updateShelfButton()
        Toast.makeText(this, if (on) "已加入书架" else "已移出书架", Toast.LENGTH_SHORT).show()
    }

    private fun onNavSettingsClick() {
        if (!bottomBarVisible) {
            bottomBarVisible = true
            bottomBar.visibility = View.VISIBLE
            topBar.visibility = View.VISIBLE
            settingsScroll.visibility = View.VISIBLE
            settingsPanel.visibility = View.VISIBLE
            refreshPanelUi()
        } else if (settingsPanel.visibility == View.VISIBLE) {
            bottomBarVisible = false
            bottomBar.visibility = View.GONE
            topBar.visibility = View.GONE
            refreshPanelUi()
        } else {
            settingsScroll.visibility = View.VISIBLE
            settingsPanel.visibility = View.VISIBLE
            refreshPanelUi()
        }
    }

    private fun toggleAutoRead() {
        if (autoRead) {
            stopAutoRead(false)
            Toast.makeText(this, "已停止自动阅读", Toast.LENGTH_SHORT).show()
        } else {
            autoRead = true
            autoScrollAcc = 0f
            refreshPanelUi()
            autoReadHandler.removeCallbacks(autoReadRunnable)
            autoReadHandler.post(autoReadRunnable)
            Toast.makeText(
                this,
                if (isPageMode()) "已开启自动阅读，每 ${AUTO_PAGE_INTERVAL_MS / 1000} 秒自动翻页" else "已开启自动阅读",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun stopAutoRead(showToast: Boolean) {
        if (!autoRead) return
        autoRead = false
        autoReadHandler.removeCallbacks(autoReadRunnable)
        if (!isActivityDead()) refreshPanelUi()
        if (showToast) Toast.makeText(this, "已读到末尾，自动阅读已停止", Toast.LENGTH_SHORT).show()
    }

    private fun setScreenBrightness(v: Float) {
        try {
            window.attributes = window.attributes.apply { screenBrightness = v.coerceIn(0.02f, 1f) }
        } catch (_: Exception) {
        }
    }

    private fun typefaceFor(key: String): Typeface = when (key) {
        "serif" -> Typeface.SERIF
        "medium" -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
        "mono" -> Typeface.MONOSPACE
        else -> Typeface.DEFAULT
    }

    private fun currentFontName(): String {
        val i = fontKeys.indexOf(fontKey)
        return if (i >= 0) fontNames[i] else fontNames[0]
    }

    private fun showFontDialog() {
        val checked = fontKeys.indexOf(fontKey).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("字体")
            .setSingleChoiceItems(fontNames.toTypedArray(), checked) { dialog, which ->
                fontKey = fontKeys[which]
                Prefs.setReaderFont(this, fontKey)
                applyTextStyle()
                refreshPanelUi()
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showCustomColorDialog() {
        val names = themes.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("更多颜色")
            .setSingleChoiceItems(names, currentThemeIndex) { dialog, which ->
                setThemeIndex(which, clearPattern = true)
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showSpacingDialog() {
        val labelColor = 0xFF332B4D.toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val lsLabel = TextView(this).apply { textSize = 13f; setTextColor(labelColor) }
        fun lsText(v: Float) = "行距  " + String.format(java.util.Locale.US, "%.1f", v) + " 倍"
        lsLabel.text = lsText(lineSpacing)
        val lsSeek = SeekBar(this).apply {
            max = 15
            progress = (((lineSpacing - MIN_LINE_SPACING) / 0.1f) + 0.5f).toInt().coerceIn(0, max)
        }
        lsSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                lineSpacing = (MIN_LINE_SPACING + progress * 0.1f).coerceIn(MIN_LINE_SPACING, MAX_LINE_SPACING)
                Prefs.setReaderLineSpacing(this@ReaderActivity, lineSpacing)
                lsLabel.text = lsText(lineSpacing)
                applyTextStyle()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        val psLabel = TextView(this).apply {
            textSize = 13f
            setTextColor(labelColor)
            setPadding(0, dp(12), 0, 0)
        }
        fun psText(v: Int) = "段间距  " + when (v) {
            0 -> "无"
            1 -> "适中"
            else -> "宽松"
        }
        psLabel.text = psText(paraSpacing)
        val psSeek = SeekBar(this).apply {
            max = 2
            progress = paraSpacing
        }
        psSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                if (progress == paraSpacing) return
                paraSpacing = progress.coerceIn(0, 2)
                Prefs.setReaderParaSpacing(this@ReaderActivity, paraSpacing)
                psLabel.text = psText(paraSpacing)
                reRenderKeepingPosition()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        box.addView(lsLabel)
        box.addView(lsSeek)
        box.addView(psLabel)
        box.addView(psSeek)
        AlertDialog.Builder(this)
            .setTitle("间距设置")
            .setView(box)
            .setPositiveButton("完成", null)
            .show()
    }

    private fun showIndentDialog() {
        AlertDialog.Builder(this)
            .setTitle("缩进设置")
            .setSingleChoiceItems(arrayOf("段首缩进两字符（默认）", "段首不缩进"), if (indentEnabled) 0 else 1) { dialog, which ->
                val on = which == 0
                if (on != indentEnabled) {
                    indentEnabled = on
                    Prefs.setReaderIndent(this, on)
                    reRenderKeepingPosition()
                    refreshPanelUi()
                }
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showMoreMenu() {
        val popup = PopupMenu(this, btnReaderMore)
        popup.menu.add(0, 1, 0, "上一章")
        popup.menu.add(0, 2, 1, "下一章")
        popup.menu.add(0, 3, 2, "目录")
        popup.menu.add(0, 4, 3, if (ttsSpeaking) "停止听书" else "听书（朗读）")
        popup.menu.add(0, 5, 4, if (autoRead) "停止自动阅读" else "开启自动阅读")
        popup.menu.add(0, 6, 5, "书籍信息")
        popup.menu.add(0, 7, 6, "重置阅读设置")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> gotoPrevChapter()
                2 -> gotoNextChapter()
                3 -> showCatalogDialog()
                4 -> toggleTts()
                5 -> toggleAutoRead()
                6 -> showBookInfoDialog()
                7 -> resetReaderSettings()
            }
            true
        }
        popup.show()
    }

    private fun showMoreDialog() {
        val items = arrayOf("上一章", "下一章", "听书（朗读）", "开启自动阅读", "书籍信息", "重置阅读设置")
        AlertDialog.Builder(this)
            .setTitle("更多")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> gotoPrevChapter()
                    1 -> gotoNextChapter()
                    2 -> toggleTts()
                    3 -> toggleAutoRead()
                    4 -> showBookInfoDialog()
                    5 -> resetReaderSettings()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showBookInfoDialog() {
        val sb = StringBuilder()
        sb.append("书名：").append(bookName).append("\n")
        sb.append("章节：").append(if (chapters.isEmpty()) "未检测到目录" else "${chapters.size} 章").append("\n")
        if (pageLabel.isNotEmpty()) sb.append("进度：").append(pageLabel).append("\n")
        val src = readerSource
        if (src != null) {
            val sizeMb = try {
                src.file.length() / (1024f * 1024f)
            } catch (_: Exception) {
                0f
            }
            sb.append("大小：").append(String.format(java.util.Locale.US, "%.1f MB", sizeMb)).append("\n")
            sb.append("编码：").append(src.charset.name()).append("\n")
        }
        sb.append("格式：TXT（本地文件）")
        AlertDialog.Builder(this)
            .setTitle("书籍信息")
            .setMessage(sb.toString())
            .setPositiveButton("知道了", null)
            .show()
    }

    private fun resetReaderSettings() {
        val wasPage = isPageMode()
        textSize = 18f
        lineSpacing = 1.4f
        paraSpacing = 1
        indentEnabled = true
        fontKey = "default"
        eyeCare = false
        bgPattern = 0
        pageMode = "cover"
        currentThemeIndex = 0
        lastLightThemeIndex = 0
        Prefs.setReaderFontSize(this, textSize)
        Prefs.setReaderLineSpacing(this, lineSpacing)
        Prefs.setReaderParaSpacing(this, paraSpacing)
        Prefs.setReaderIndent(this, indentEnabled)
        Prefs.setReaderFont(this, fontKey)
        Prefs.setReaderEyeCare(this, eyeCare)
        Prefs.setReaderBgPattern(this, 0)
        Prefs.setReaderPageMode(this, pageMode)
        Prefs.setReaderTheme(this, currentThemeIndex)
        if (!wasPage) {
            scrollView.visibility = View.GONE
            pageContainer.visibility = View.VISIBLE
        }
        applyTheme()
        applyTextStyle(false)
        val curTitle = chapters.firstOrNull { it.pageIndex == currentPageIndex }?.title
        if (isPageMode()) {
            pendingPageTarget = if (curTitle != null) PageTarget.Title(curTitle) else PageTarget.Top
            renderWindow()
        } else {
            renderWindow()
            if (curTitle != null) {
                scrollView.post { scrollToChapterTitle(curTitle) }
            } else {
                scrollView.post { scrollView.scrollTo(0, 0) }
            }
        }
        brightSeek.progress = 80
        setScreenBrightness(0.8f)
        refreshPanelUi()
        Toast.makeText(this, "已恢复默认阅读设置", Toast.LENGTH_SHORT).show()
    }

    // ---------------- 搜索本书 ----------------

    private fun showSearchDialog() {
        val theme = themes[currentThemeIndex]
        val input = EditText(this).apply {
            hint = "输入关键词，搜索本书内容"
            setSingleLine(true)
            setTextColor(theme.text)
            setHintTextColor(mixColor(theme.text, theme.bg, 0.5f))
        }
        val wrap = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(
                input,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)
            )
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("搜索本书")
            .setView(wrap)
            .setPositiveButton("搜索", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val kw = input.text.toString().trim()
                if (kw.isEmpty()) {
                    Toast.makeText(this, "请输入关键词", Toast.LENGTH_SHORT).show()
                } else {
                    dialog.dismiss()
                    searchBook(kw)
                }
            }
        }
        dialog.show()
    }

    private fun searchBook(keyword: String) {
        val content = renderedContent
        val hits = mutableListOf<Pair<Int, String>>()
        if (content.isNotEmpty()) {
            val text = content.toString()
            var from = 0
            while (hits.size < 50) {
                val idx = text.indexOf(keyword, from, ignoreCase = true)
                if (idx < 0) break
                val s = (idx - 12).coerceAtLeast(0)
                val e = (idx + keyword.length + 12).coerceAtMost(text.length)
                val snippet = text.substring(s, e).replace('\n', ' ')
                hits.add(idx to "…$snippet…")
                from = idx + keyword.length.coerceAtLeast(1)
            }
        }
        if (hits.isNotEmpty()) {
            showSearchResults(keyword, hits)
            return
        }
        val src = readerSource
        if (src == null) {
            Toast.makeText(this, "未找到「$keyword」", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "当前章节未找到，正在搜索全书…", Toast.LENGTH_SHORT).show()
        Thread {
            val pos = searchInFile(src, keyword)
            runOnUiThread {
                if (isActivityDead()) return@runOnUiThread
                if (pos < 0) {
                    Toast.makeText(this, "全书未找到「$keyword」", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val page = pageIndexForGlobalOffset(pos)
                val title = chapters.firstOrNull { it.pageIndex == page }?.title
                    ?: chapters.lastOrNull { it.pageIndex <= page }?.title
                val inWindow = page in winStart..winEnd && title != null &&
                    windowChapterOffsets.any { it.first == title }
                if (inWindow) {
                    val off = renderedContent.toString().indexOf(keyword, ignoreCase = true)
                    if (off >= 0) {
                        jumpToRenderedOffset(off)
                    } else if (title != null) {
                        jumpToChapterTitle(title)
                    }
                } else {
                    pendingSearchKeyword = keyword
                    openWindow(page, scrollToBottom = false, chapterTitle = null)
                }
            }
        }.start()
    }

    private fun showSearchResults(keyword: String, hits: List<Pair<Int, String>>) {
        val dialog = AlertDialog.Builder(this)
            .setTitle("「$keyword」共找到 ${hits.size} 处（当前范围）")
            .setNegativeButton("关闭", null)
            .create()
        dialog.setOnShowListener {
            val list = ListView(this).apply {
                adapter = ArrayAdapter(this@ReaderActivity, android.R.layout.simple_list_item_1, hits.map { it.second })
                setOnItemClickListener { _, _, position, _ ->
                    dialog.dismiss()
                    jumpToRenderedOffset(hits[position].first)
                }
            }
            dialog.setContentView(list)
        }
        dialog.show()
    }

    private fun jumpToRenderedOffset(offset: Int) {
        if (isPageMode()) {
            if (pagedStarts.size >= 2) {
                showPageImmediate(pageIndexForOffset(offset))
            }
        } else {
            scrollView.post {
                val layout = tvContent.layout ?: return@post
                val textLen = tvContent.text?.length ?: 0
                val line = layout.getLineForOffset(offset.coerceIn(0, textLen))
                scrollView.scrollTo(0, (layout.getLineTop(line) + tvContent.paddingTop).coerceAtLeast(0))
            }
        }
    }

    private fun jumpToChapterTitle(title: String) {
        if (isPageMode()) {
            jumpToChapterInPageMode(title)
        } else {
            scrollView.post { scrollToChapterTitle(title) }
        }
    }

    private fun searchInFile(source: ReaderSource, keyword: String): Long {
        if (keyword.isEmpty()) return -1
        val keepLen = (keyword.length - 1).coerceAtLeast(0)
        try {
            InputStreamReader(FileInputStream(source.file), source.charset).use { reader ->
                val buf = CharArray(16384)
                val sb = StringBuilder()
                var base = 0L
                while (true) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    sb.append(buf, 0, n)
                    val idx = sb.toString().indexOf(keyword, 0, ignoreCase = true)
                    if (idx >= 0) return base + idx
                    val drop = sb.length - keepLen
                    if (drop > 0) {
                        sb.delete(0, drop)
                        base += drop
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return -1
    }

    private fun pageIndexForGlobalOffset(offset: Long): Int {
        val starts = readerSource?.pageStarts ?: return 0
        val pages = starts.size - 1
        if (pages <= 0) return 0
        var lo = 0
        var hi = pages - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (starts[mid] <= offset) lo = mid else hi = mid - 1
        }
        return lo
    }

    // ---------------- 主题 / 样式 ----------------

    private fun applyTheme() {
        val theme = themes[currentThemeIndex]
        if (bgPattern == 0) {
            root.setBackgroundColor(theme.bg)
        } else {
            root.background = PatternDrawable(theme.bg, bgPattern, theme.text)
        }
        scrollView.setBackgroundColor(Color.TRANSPARENT)
        pageContainer.setBackgroundColor(Color.TRANSPARENT)
        tvContent.setTextColor(theme.text)
        tvPageA.setTextColor(theme.text)
        tvPageB.setTextColor(theme.text)
        eyeOverlay.visibility = if (eyeCare) View.VISIBLE else View.GONE

        // 顶栏
        topBar.setBackgroundColor(theme.bg)
        val icons = listOf(btnReaderBack, btnReaderDownload, btnReaderComment, btnReaderSearch, btnReaderMore)
        for (iv in icons) iv.setColorFilter(theme.text, android.graphics.PorterDuff.Mode.SRC_IN)
        btnShelf.setTextColor(theme.text)

        // 底部面板
        bottomBar.background = topRoundedDrawable(theme.bg, 16f)
        refreshPanelUi()
        try {
            window.statusBarColor = theme.bg
            window.navigationBarColor = theme.bg
            val c = androidx.core.view.WindowCompat.getInsetsController(window, root)
            c.isAppearanceLightStatusBars = !theme.isDark
            c.isAppearanceLightNavigationBars = !theme.isDark
        } catch (_: Exception) {
        }
    }

    private fun applyTextStyle(repaginate: Boolean = true) {
        val tf = typefaceFor(fontKey)
        tvContent.typeface = tf
        tvContent.textSize = textSize
        tvContent.setLineSpacing(0f, lineSpacing)
        tvPageA.typeface = tf
        tvPageA.textSize = textSize
        tvPageA.setLineSpacing(0f, lineSpacing)
        tvPageB.typeface = tf
        tvPageB.textSize = textSize
        tvPageB.setLineSpacing(0f, lineSpacing)
        if (!repaginate) return
        if (isPageMode() && renderedContent.isNotEmpty()) {
            val curOff = pagedStarts.getOrNull(pageIdx) ?: 0
            pendingPageTarget = PageTarget.Offset(curOff)
            setupPageModeContent(renderedContent)
        }
    }

    private fun adjustTextSize(delta: Float) {
        textSize = (textSize + delta).coerceIn(MIN_TEXT_SIZE, MAX_TEXT_SIZE)
        Prefs.setReaderFontSize(this, textSize)
        applyTextStyle()
        refreshPanelUi()
    }

    private fun reRenderKeepingPosition() {
        if (windowRaw.isEmpty()) return
        val curTitle = chapters.firstOrNull { it.pageIndex == currentPageIndex }?.title
        if (isPageMode()) {
            pendingPageTarget = if (curTitle != null) PageTarget.Title(curTitle)
            else PageTarget.Offset(pagedStarts.getOrNull(pageIdx) ?: 0)
            renderWindow()
        } else {
            renderWindow()
            if (curTitle != null) {
                scrollView.post { scrollToChapterTitle(curTitle) }
            } else {
                scrollView.post { scrollView.scrollTo(0, 0) }
            }
        }
    }

    // ---------------- 绘制小工具 ----------------

    private fun superText(base: String, sup: String): CharSequence {
        val sb = SpannableStringBuilder()
        sb.append(base)
        val start = sb.length
        sb.append(sup)
        sb.setSpan(
            android.text.style.SuperscriptSpan(), start, sb.length,
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        sb.setSpan(
            android.text.style.RelativeSizeSpan(0.72f), start, sb.length,
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        return sb
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun dpF(v: Float): Float = v * resources.displayMetrics.density
    private fun mixColor(a: Int, b: Int, f: Float): Int = mixArgb(a, b, f)

    private fun pillDrawable(
        color: Int,
        radiusDp: Float = 19f,
        strokeColor: Int? = null,
        strokeDp: Float = 1f
    ): GradientDrawable {
        val d = resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * d
            setColor(color)
            if (strokeColor != null) setStroke((strokeDp * d).toInt().coerceAtLeast(1), strokeColor)
        }
    }

    private fun topRoundedDrawable(color: Int, radiusDp: Float): GradientDrawable {
        val r = radiusDp * resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setCornerRadii(floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f))
            setColor(color)
        }
    }

    private fun circleSwatchDrawable(bg: Int, selected: Boolean, ringColor: Int): Drawable {
        val d = resources.displayMetrics.density
        val inner = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(bg)
            if (!selected) setStroke((1 * d).toInt().coerceAtLeast(1), 0x26000000)
        }
        if (!selected) return inner
        val outer = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.TRANSPARENT)
            setStroke((1.6f * d).toInt().coerceAtLeast(1), ringColor)
        }
        return LayerDrawable(arrayOf(outer, inner)).apply {
            val inset = (3.5f * d).toInt()
            setLayerInset(1, inset, inset, inset, inset)
        }
    }

    private fun plainBgSwatch(theme: Theme, selected: Boolean, ringColor: Int): Drawable {
        val d = resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 8f * d
            setColor(theme.bg)
            setStroke(
                ((if (selected) 2f else 1f) * d).toInt().coerceAtLeast(1),
                if (selected) ringColor else mixColor(theme.bg, theme.text, 0.22f)
            )
        }
    }

    // ---------------- 目录 ----------------

    private fun showCatalogDialog() {
        if (chapters.isEmpty()) {
            Toast.makeText(this, "未检测到章节目录", Toast.LENGTH_SHORT).show()
            return
        }
        val currentChapterIndex = chapters.indexOfLast { it.pageIndex <= currentPageIndex }
            .coerceAtLeast(0)

        val dialog = AlertDialog.Builder(this)
            .setTitle("目录（${chapters.size} 章）" + if (pageLabel.isNotEmpty()) " · $pageLabel" else "")
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            val labels = chapters.map { it.title.take(50) }.toTypedArray()
            val listView = ListView(this).apply {
                adapter = object : ArrayAdapter<String>(
                    this@ReaderActivity, android.R.layout.simple_list_item_1, labels
                ) {
                    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                        val v = super.getView(position, convertView, parent) as TextView
                        if (position == currentChapterIndex) {
                            v.setBackgroundColor(0x33000000.toInt())
                            v.setTextColor(0xFF000000.toInt())
                            v.typeface = Typeface.DEFAULT_BOLD
                            v.text = "▶ ${labels[position]}"
                        } else {
                            v.setBackgroundColor(0x00000000)
                            v.setTextColor(0xFF333333.toInt())
                            v.typeface = Typeface.DEFAULT
                            v.text = labels[position]
                        }
                        return v
                    }
                }
                setOnItemClickListener { _, _, position, _ ->
                    dialog.dismiss()
                    val target = chapters[position]
                    val inWindow = target.pageIndex in winStart..winEnd
                    val titleInWindow = inWindow && windowChapterOffsets.any { it.first == target.title }
                    if (isPageMode()) {
                        if (titleInWindow && jumpToChapterInPageMode(target.title)) {
                            // 已在当前窗口内跳转
                        } else {
                            openWindow(target.pageIndex, scrollToBottom = false, chapterTitle = target.title)
                        }
                    } else if (titleInWindow) {
                        scrollView.post { scrollToChapterTitle(target.title) }
                    } else {
                        openWindow(target.pageIndex, scrollToBottom = false, chapterTitle = target.title)
                    }
                }
                post {
                    setSelectionFromTop(currentChapterIndex.coerceAtLeast(0), height / 3)
                }
            }
            dialog.setContentView(listView)
        }
        dialog.show()
    }

    // ---------------- 生命周期 ----------------

    private fun showReaderError(message: String) {
        chapters.clear()
        pageLabel = ""
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        if (isPageMode()) {
            pagedContent = ""
            pagedStarts.clear()
            frontIsA = true
            tvPageA.text = message
            tvPageA.gravity = Gravity.CENTER
            tvPageB.text = ""
            tvPageA.visibility = View.VISIBLE
            tvPageB.visibility = View.INVISIBLE
        } else {
            tvContent.text = message
            tvContent.gravity = Gravity.CENTER
        }
    }

    private fun formatLimit(bytes: Long): String {
        val mb = bytes / (1024L * 1024L)
        return if (mb >= 1) "$mb MB" else "${bytes / 1024L} KB"
    }

    override fun onPause() {
        super.onPause()
        stopAutoRead(false)
        stopTtsIfActive()
        savePosition()
        saveReaderSettings()
    }

    // ---------------------------------------------------------------- TTS 朗读

    private fun toggleTts() {
        if (ttsSpeaking) {
            stopTtsIfActive()
            return
        }
        val text = currentDisplayedText().trim()
        if (text.isEmpty()) {
            Toast.makeText(this, "没有可朗读的内容", Toast.LENGTH_SHORT).show()
            return
        }
        val t = tts
        if (t != null && ttsReady) {
            speakText(t, text)
            return
        }
        ttsPendingText = text
        tts = android.speech.tts.TextToSpeech(this) { status ->
            runOnUiThread {
                if (isFinishing || destroyed) return@runOnUiThread
                if (status == android.speech.tts.TextToSpeech.SUCCESS) {
                    ttsReady = true
                    try {
                        tts?.language = java.util.Locale.CHINA
                        tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) {
                                runOnUiThread {
                                    if (isActivityDead()) return@runOnUiThread
                                    ttsSpeaking = true
                                    refreshPanelUi()
                                }
                            }
                            override fun onDone(utteranceId: String?) {
                                // 只有最后一段读完才把按钮复位（utteranceId 格式 sxsy_序号_总数）
                                val parts = utteranceId?.split("_")
                                val isLast = parts != null && parts.size == 3 &&
                                    parts[1].toIntOrNull() == (parts[2].toIntOrNull() ?: 0) - 1
                                if (isLast) runOnUiThread {
                                    if (isActivityDead()) return@runOnUiThread
                                    ttsSpeaking = false
                                    refreshPanelUi()
                                }
                            }
                            @Deprecated("Deprecated in Java")
                            override fun onError(utteranceId: String?) {
                                runOnUiThread {
                                    if (isActivityDead()) return@runOnUiThread
                                    ttsSpeaking = false
                                    refreshPanelUi()
                                }
                            }
                        })
                    } catch (_: Exception) {}
                    val pending = ttsPendingText
                    ttsPendingText = null
                    val engine = tts
                    if (pending != null && engine != null) speakText(engine, pending)
                } else {
                    Toast.makeText(this, "TTS 初始化失败（设备可能未安装语音引擎）", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun speakText(t: android.speech.tts.TextToSpeech, text: String) {
        try {
            t.stop()
            val chunks = ArrayList<String>()
            var i = 0
            while (i < text.length) {
                val end = minOf(i + 3000, text.length)
                chunks.add(text.substring(i, end))
                i = end
            }
            val total = chunks.size
            ttsSpeaking = true
            refreshPanelUi()
            for ((k, chunk) in chunks.withIndex()) {
                t.speak(chunk, android.speech.tts.TextToSpeech.QUEUE_ADD, null, "sxsy_${k}_${total}")
            }
        } catch (e: Exception) {
            ttsSpeaking = false
            refreshPanelUi()
            Toast.makeText(this, "朗读失败：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopTtsIfActive() {
        if (!ttsSpeaking && ttsPendingText == null) return
        ttsSpeaking = false
        ttsPendingText = null
        try { tts?.stop() } catch (_: Exception) {}
        if (!isActivityDead()) refreshPanelUi()
    }

    private fun savePosition() {
        if (pageCount <= 0 || currentPageIndex < 0) return
        val name = intent.getStringExtra(EXTRA_NAME) ?: return
        Prefs.setReaderPosition(this, name, currentPageIndex)
    }

    /** 关闭/切后台时兜底保存阅读设置，下次打开自动恢复。 */
    private fun saveReaderSettings() {
        Prefs.setReaderFontSize(this, textSize)
        Prefs.setReaderLineSpacing(this, lineSpacing)
        Prefs.setReaderTheme(this, currentThemeIndex)
        Prefs.setReaderParaSpacing(this, paraSpacing)
        Prefs.setReaderIndent(this, indentEnabled)
        Prefs.setReaderFont(this, fontKey)
        Prefs.setReaderEyeCare(this, eyeCare)
        Prefs.setReaderBgPattern(this, bgPattern)
        Prefs.setReaderPageMode(this, pageMode)
    }

    override fun onDestroy() {
        destroyed = true
        autoRead = false
        autoReadHandler.removeCallbacksAndMessages(null)
        loadThread?.interrupt()
        try { tts?.stop() } catch (_: Exception) {}
        try { tts?.shutdown() } catch (_: Exception) {}
        tts = null
        ttsReady = false
        try {
            readerSource?.file?.delete()
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (bottomBarVisible) {
            toggleBottomBar()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}

// ---------------- 背景纹理绘制 ----------------

private fun mixArgb(a: Int, b: Int, f: Float): Int {
    val t = f.coerceIn(0f, 1f)
    val ar = Color.red(a)
    val ag = Color.green(a)
    val ab = Color.blue(a)
    val br = Color.red(b)
    val bg = Color.green(b)
    val bb = Color.blue(b)
    return Color.rgb(
        (ar + (br - ar) * t).toInt().coerceIn(0, 255),
        (ag + (bg - ag) * t).toInt().coerceIn(0, 255),
        (ab + (bb - ab) * t).toInt().coerceIn(0, 255)
    )
}

private fun withAlpha(color: Int, alpha: Int): Int = (alpha.coerceIn(0, 255) shl 24) or (color and 0xFFFFFF)

private fun drawPatternFill(canvas: Canvas, b: Rect, base: Int, pattern: Int, ink: Int) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.color = base
    canvas.drawRect(b, p)
    if (pattern == 0) return
    val w = b.width().toFloat()
    val h = b.height().toFloat()
    if (w <= 0f || h <= 0f) return
    val dark = (Color.red(base) * 0.299f + Color.green(base) * 0.587f + Color.blue(base) * 0.114f) < 128f
    val green = if (dark) 0xFF8FBF8F.toInt() else 0xFF5B8758.toInt()
    when (pattern) {
        1 -> {
            // 竹影：右侧几竿细竹 + 散落竹叶
            val stalk = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(green, if (dark) 46 else 56)
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeWidth = (w * 0.010f).coerceAtLeast(1.2f)
            }
            val leaf = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(green, if (dark) 52 else 70)
                style = Paint.Style.FILL
            }
            val stalkXs = floatArrayOf(0.84f, 0.91f, 0.97f)
            for ((i, fx) in stalkXs.withIndex()) {
                val x0 = b.left + w * fx
                val x1 = x0 - w * (0.02f + i * 0.012f)
                var y = b.top - h * 0.05f
                while (y < b.bottom + h * 0.05f) {
                    val seg = h * (0.11f + i * 0.012f)
                    canvas.drawLine(x0, y, x1, y + seg, stalk)
                    y += seg + h * 0.014f
                }
                for (k in 0 until 5) {
                    val ly = b.top + h * (0.08f + 0.17f * k) + i * h * 0.03f
                    val lx = x0 - w * 0.02f
                    val angle = if ((k + i) % 2 == 0) -32f else 28f
                    canvas.save()
                    canvas.translate(lx, ly)
                    canvas.rotate(angle)
                    canvas.drawOval(-w * 0.075f, -w * 0.014f, w * 0.075f, w * 0.014f, leaf)
                    canvas.restore()
                }
            }
        }
        2 -> {
            // 云雾：柔和白色光斑 + 底部远山
            val white = 0xFFFFFFFF.toInt()
            val blobs = arrayOf(
                floatArrayOf(0.22f, 0.14f, 0.42f),
                floatArrayOf(0.78f, 0.30f, 0.36f),
                floatArrayOf(0.38f, 0.72f, 0.46f),
                floatArrayOf(0.86f, 0.86f, 0.34f),
                floatArrayOf(0.08f, 0.52f, 0.28f)
            )
            val alpha = if (dark) 20 else 130
            val mistPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            for (bl in blobs) {
                val cx = b.left + w * bl[0]
                val cy = b.top + h * bl[1]
                val radius = w * bl[2]
                mistPaint.shader = RadialGradient(
                    cx, cy, radius,
                    intArrayOf(withAlpha(white, alpha), withAlpha(white, 0)),
                    null, Shader.TileMode.CLAMP
                )
                canvas.drawCircle(cx, cy, radius, mistPaint)
            }
            mistPaint.shader = null
            val hill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(mixArgb(base, green, 0.25f), if (dark) 60 else 40)
                style = Paint.Style.FILL
            }
            val path = android.graphics.Path()
            path.moveTo(b.left.toFloat(), b.bottom.toFloat())
            path.cubicTo(
                b.left + w * 0.20f, b.bottom - h * 0.16f,
                b.left + w * 0.38f, b.bottom - h * 0.04f,
                b.left + w * 0.55f, b.bottom - h * 0.10f
            )
            path.cubicTo(
                b.left + w * 0.72f, b.bottom - h * 0.18f,
                b.left + w * 0.86f, b.bottom - h * 0.02f,
                b.right.toFloat(), b.bottom - h * 0.08f
            )
            path.lineTo(b.right.toFloat(), b.bottom.toFloat())
            path.close()
            canvas.drawPath(path, hill)
        }
        3 -> {
            // 绿叶：右上 / 左下两簇叶片
            val leaf = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(green, if (dark) 46 else 62)
                style = Paint.Style.FILL
            }
            val leaf2 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(green, if (dark) 32 else 42)
                style = Paint.Style.FILL
            }
            val clusters = arrayOf(
                floatArrayOf(0.90f, 0.06f, -28f, 0.13f),
                floatArrayOf(0.08f, 0.94f, 24f, 0.12f)
            )
            for (c in clusters) {
                val cx = b.left + w * c[0]
                val cy = b.top + h * c[1]
                val baseRot = c[2]
                val len = w * c[3]
                for (k in -2..2) {
                    canvas.save()
                    canvas.translate(cx, cy)
                    canvas.rotate(baseRot + k * 22f)
                    canvas.drawOval(-len * 0.9f, -len * 0.16f, len * 0.9f, len * 0.16f, if (k % 2 == 0) leaf else leaf2)
                    canvas.restore()
                }
            }
        }
    }
}

private class PatternDrawable(
    private val baseColor: Int,
    private val pattern: Int,
    private val inkColor: Int,
    private val cornerRadius: Float = 0f,
    private val strokeWidth: Float = 0f,
    private val strokeColor: Int = 0
) : Drawable() {
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val save = canvas.save()
        if (cornerRadius > 0f) {
            val path = android.graphics.Path()
            path.addRoundRect(
                b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(),
                cornerRadius, cornerRadius, android.graphics.Path.Direction.CW
            )
            canvas.clipPath(path)
        }
        drawPatternFill(canvas, b, baseColor, pattern, inkColor)
        canvas.restoreToCount(save)
        if (strokeWidth > 0f) {
            borderPaint.style = Paint.Style.STROKE
            borderPaint.strokeWidth = strokeWidth
            borderPaint.color = strokeColor
            val inset = strokeWidth / 2f
            canvas.drawRoundRect(
                b.left + inset, b.top + inset, b.right - inset, b.bottom - inset,
                cornerRadius, cornerRadius, borderPaint
            )
            borderPaint.style = Paint.Style.FILL
        }
    }

    override fun setAlpha(alpha: Int) {
        borderPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        borderPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
