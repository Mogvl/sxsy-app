package com.sxsy45.app

import android.content.Context
import android.content.SharedPreferences

/**
 * 配置持久化：论坛网址 + 下载目录 + 桌面模式开关
 */
object Prefs {
    /**
     * 论坛默认网址（首次进入设置页时预填，用户确认后保存）。
     *
     * 站点换域名后这个值可能马上过期，真正决定「进哪」的是 [ENTRY_URL] 发布页
     * 里「最新地址」指向的域名（运行期自动发现并写回本项）。
     */
    const val DEFAULT_FORUM_URL = "https://sxsy33.com"

    /**
     * 发布页入口（固定不动的入口地址）。
     *
     * 站点现在把老域名 301 到这个「最新地址」导航页：页面上给出当前论坛域名，
     * 需要点「进入」才进得去论坛。论坛域名轮换时这个入口依然有效，
     * 所以 App 用「入口页 → 最新地址 → 论坛」这条链路自愈，不写死论坛域名。
     */
    const val ENTRY_URL = "https://sxsy45.com"

    /** 已知的发布页域名（进入论坛链路上的中间页，不是论坛本体） */
    private val SEED_ENTRY_HOSTS = listOf("sxsy45.com", "sxsy.pw")

    private const val NAME = "sxsy_reader_prefs"

    private const val KEY_URL = "forum_url"
    private const val KEY_AD_BLOCK = "ad_block"
    // v2：旧版把桌面模式写死为 true 并存进 desktop_mode，升级后会被旧值带偏；
    // 换新键，默认手机版
    private const val KEY_DESKTOP = "desktop_mode_v2"
    private const val KEY_DOWNLOAD_DIR = "download_dir"
    private const val KEY_HISTORY_RETENTION = "history_retention"
    private const val KEY_DEBUG_MENU = "debug_menu"
    /** 用户自定义 JS 脚本（网页加载完成后注入执行） */
    private const val KEY_CUSTOM_JS = "custom_js"
    private const val KEY_READER_THEME = "reader_theme"
    private const val KEY_READER_FONT_SIZE = "reader_font_size"
    private const val KEY_READER_POS_PREFIX = "reader_pos_"
    private const val KEY_READER_LINE_SPACING = "reader_line_spacing"
    /** 阅读器翻页方式：simulate（仿真）/ cover（覆盖）/ slide（平移）/ scroll（上下）/ none（无动画） */
    private const val KEY_READER_PAGE_MODE = "reader_page_mode"
    /** 阅读器字体：default / serif / medium / mono */
    private const val KEY_READER_FONT = "reader_font"
    /** 阅读器段间距（段落间额外空行数 0..2，默认 1 = 适中） */
    private const val KEY_READER_PARA_SPACING = "reader_para_spacing"
    /** 段首缩进（两个全角空格） */
    private const val KEY_READER_INDENT = "reader_indent"
    /** 护眼模式（暖色滤光遮罩） */
    private const val KEY_READER_EYE_CARE = "reader_eye_care"
    /** 阅读器背景纹理：0 纯色 / 1 竹影 / 2 云雾 / 3 绿叶 */
    private const val KEY_READER_BG_PATTERN = "reader_bg_pattern"
    /** 书架（本地 TXT 书名集合） */
    private const val KEY_READER_SHELF = "reader_shelf"
    /** 阅读页亮度（0.02..1.0，默认 0.8） */
    private const val KEY_READER_BRIGHTNESS = "reader_brightness"
    /** 阅读时保持屏幕常亮 */
    private const val KEY_READER_KEEP_SCREEN = "reader_keep_screen"
    /** 阅读时隐藏状态栏（沉浸全屏） */
    private const val KEY_READER_FULLSCREEN = "reader_fullscreen"
    /** 自动阅读速度：0 慢 / 1 中 / 2 快 */
    private const val KEY_READER_AUTO_SPEED = "reader_auto_speed"
    /** 音量键翻页 */
    private const val KEY_READER_VOLUME_KEYS = "reader_volume_keys"
    /** 左右点击翻页区域：default / reverse / off */
    private const val KEY_READER_TAP_MODE = "reader_tap_mode"
    /** 阅读器搜索历史（JSON 数组） */
    private const val KEY_READER_SEARCH_HISTORY = "reader_search_history"
    /** 自定义阅读背景色（#RRGGBB，空 = 无） */
    private const val KEY_READER_CUSTOM_BG = "reader_custom_bg"
    /** 自定义背景图片 URI（空 = 无） */
    private const val KEY_READER_BG_IMAGE = "reader_bg_image"
    /** 自定义字体文件路径 / 名称 */
    private const val KEY_READER_FONT_FILE = "reader_font_file"
    private const val KEY_READER_FONT_NAME = "reader_font_name"
    /** 阅读进度：章内位置比例（0..1，默认 -1 无记录）与总章节数 */
    private const val KEY_READER_SUB_PREFIX = "reader_sub_"
    private const val KEY_READER_TOTAL_PREFIX = "reader_total_"
    /** 朗读语速（0.5..2.0，默认 1.0） */
    private const val KEY_READER_TTS_RATE = "reader_tts_rate"
    /** 启动时静默检查更新 / 上次检查时间 / 上次提醒的版本 */
    private const val KEY_AUTO_CHECK_UPDATE = "auto_check_update"
    private const val KEY_LAST_UPDATE_CHECK = "last_update_check"
    private const val KEY_LAST_UPDATE_NOTIFIED = "last_update_notified"
    /** 自动购买时单次售价上限（超过此价格的附件不买，留给用户手动确认） */
    private const val KEY_AUTO_PAY_MAX = "auto_pay_max_price"
    /** 可信论坛域名（发布页跳转命中过的真实论坛域名，论坛换域名后仍需认得） */
    private const val KEY_TRUSTED_HOSTS = "trusted_hosts"
    /** 发布页域名（跳转链路上的中间页，与论坛本体区分开） */
    private const val KEY_ENTRY_HOSTS = "entry_hosts"
    /** 应用内 HTTP 代理（host:port，空 = 不使用） */
    private const val KEY_PROXY = "http_proxy"
    /** 无图模式（不加载网页图片） */
    private const val KEY_NO_IMAGE = "no_image"
    /** 深色模式（网页内容深色） */
    private const val KEY_DARK_WEB = "dark_web"
    /** 应用锁 PIN（salt:sha256，空 = 未开启） */
    private const val KEY_APP_LOCK_PIN = "app_lock_pin"
    /** 搜索历史（JSON 数组） */
    private const val KEY_SEARCH_HISTORY = "search_history"

    private fun sp(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun getUrl(ctx: Context): String = sp(ctx).getString(KEY_URL, "") ?: ""

    fun setUrl(ctx: Context, url: String) = sp(ctx).edit().putString(KEY_URL, url.trim()).apply()

    /**
     * 可信论坛域名集合：记录「曾经作为论坛主站进入过」的主机名。
     *
     * 论坛是动态域名（如 sxsy33.com，随发布页轮换），只有运行期跳转命中后才知道；
     * 必须持久化记下来，否则「站外链接转系统浏览器」的拦截会把它当外站踢出去，
     * 表现就是点了「进入」毫无反应、冷启动永远进不了论坛。
     */
    fun getTrustedHosts(ctx: Context): Set<String> =
        sp(ctx).getStringSet(KEY_TRUSTED_HOSTS, emptySet())?.toSet() ?: emptySet()

    fun addTrustedHost(ctx: Context, host: String) {
        val h = host.trim().lowercase()
        if (h.isBlank()) return
        val cur = getTrustedHosts(ctx).toMutableSet()
        if (cur.add(h)) sp(ctx).edit().putStringSet(KEY_TRUSTED_HOSTS, cur).apply()
    }

    fun clearTrustedHosts(ctx: Context) = sp(ctx).edit().remove(KEY_TRUSTED_HOSTS).apply()

    /** 已知发布页域名（含运行期从页面结构里认出来的新发布页） */
    fun getEntryHosts(ctx: Context): Set<String> =
        (sp(ctx).getStringSet(KEY_ENTRY_HOSTS, emptySet())?.toSet() ?: emptySet()) +
            SEED_ENTRY_HOSTS

    fun addEntryHost(ctx: Context, host: String) {
        val h = host.trim().lowercase()
        if (h.isBlank()) return
        val cur = (sp(ctx).getStringSet(KEY_ENTRY_HOSTS, emptySet())?.toSet()
            ?: emptySet()).toMutableSet()
        if (cur.add(h)) sp(ctx).edit().putStringSet(KEY_ENTRY_HOSTS, cur).apply()
    }

    /** 实际首页：设置里配置的网址为空时回落到论坛默认首页 */
    fun getHomeUrl(ctx: Context): String = getUrl(ctx).ifBlank { DEFAULT_FORUM_URL }

    /** 去广告引擎：隐藏开关，始终启用。 */
    fun isAdBlock(ctx: Context): Boolean = true
    fun setAdBlock(ctx: Context, b: Boolean) = sp(ctx).edit().putBoolean(KEY_AD_BLOCK, true).apply()

    /** 桌面模式（电脑版网页）：默认关闭 = 手机版页面；可在设置页切换。 */
    fun isDesktopMode(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_DESKTOP, false)
    fun setDesktopMode(ctx: Context, b: Boolean) = sp(ctx).edit().putBoolean(KEY_DESKTOP, b).apply()

    /** 下载保存目录（位于系统 Download 文件夹内的子目录名，可自定义） */
    fun getDownloadDir(ctx: Context): String =
        sp(ctx).getString(KEY_DOWNLOAD_DIR, "尚香书院")?.trim()?.trim('/')
            ?.ifBlank { "尚香书院" } ?: "尚香书院"
    fun setDownloadDir(ctx: Context, v: String) = sp(ctx).edit().putString(KEY_DOWNLOAD_DIR, v.trim()).apply()

    /** 历史记录保留时长（毫秒），0 = 永久保留 */
    fun getHistoryRetention(ctx: Context): Long = sp(ctx).getLong(KEY_HISTORY_RETENTION, 0L)
    fun setHistoryRetention(ctx: Context, v: Long) = sp(ctx).edit().putLong(KEY_HISTORY_RETENTION, v).apply()

    /**
     * 用户自定义 JS 脚本：每次页面加载完成后（内置脚本之后）注入执行一次。
     * 空串 = 不注入。脚本在页面上下文里跑，可访问 `DiscuzApp` 桥。
     */
    fun getCustomJs(ctx: Context): String = sp(ctx).getString(KEY_CUSTOM_JS, "") ?: ""
    fun setCustomJs(ctx: Context, v: String) = sp(ctx).edit().putString(KEY_CUSTOM_JS, v).apply()

    // —— 应用内 HTTP 代理 ——
    fun getProxy(ctx: Context): String = sp(ctx).getString(KEY_PROXY, "") ?: ""
    fun setProxy(ctx: Context, v: String) = sp(ctx).edit().putString(KEY_PROXY, v.trim()).apply()

    data class ProxyCfg(val host: String, val port: Int)

    /** 解析「host:port」（允许带 http:// 前缀），解析失败返回 null */
    fun getProxyCfg(ctx: Context): ProxyCfg? {
        var s = getProxy(ctx).trim()
        if (s.isEmpty()) return null
        if (s.startsWith("http://", ignoreCase = true)) s = s.substring(7)
        s = s.trimEnd('/')
        val idx = s.lastIndexOf(':')
        if (idx <= 0 || idx >= s.length - 1) return null
        val host = s.substring(0, idx).trim()
        val port = s.substring(idx + 1).trim().toIntOrNull() ?: return null
        if (host.isBlank() || port !in 1..65535) return null
        return ProxyCfg(host, port)
    }

    // —— 无图模式 / 深色模式 ——
    fun isNoImage(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_NO_IMAGE, false)
    fun setNoImage(ctx: Context, b: Boolean) = sp(ctx).edit().putBoolean(KEY_NO_IMAGE, b).apply()

    fun isDarkWeb(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_DARK_WEB, false)
    fun setDarkWeb(ctx: Context, b: Boolean) = sp(ctx).edit().putBoolean(KEY_DARK_WEB, b).apply()

    // —— 应用锁 PIN ——
    fun getAppLockPin(ctx: Context): String = sp(ctx).getString(KEY_APP_LOCK_PIN, "") ?: ""
    fun setAppLockPin(ctx: Context, v: String) = sp(ctx).edit().putString(KEY_APP_LOCK_PIN, v).apply()

    // —— 搜索历史 ——
    fun getSearchHistory(ctx: Context): List<String> = try {
        val raw = sp(ctx).getString(KEY_SEARCH_HISTORY, "[]") ?: "[]"
        val arr = org.json.JSONArray(raw)
        (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
    } catch (e: Exception) { emptyList() }

    fun addSearchHistory(ctx: Context, q: String) {
        val t = q.trim()
        if (t.isEmpty()) return
        val list = getSearchHistory(ctx).toMutableList()
        list.remove(t)
        list.add(0, t)
        while (list.size > 20) list.removeAt(list.size - 1)
        sp(ctx).edit().putString(KEY_SEARCH_HISTORY, org.json.JSONArray(list).toString()).apply()
    }

    fun clearSearchHistory(ctx: Context) = sp(ctx).edit().remove(KEY_SEARCH_HISTORY).apply()

    /** 阅读器翻页方式（默认覆盖翻页，番茄小说默认样式） */
    fun getReaderPageMode(ctx: Context): String =
        sp(ctx).getString(KEY_READER_PAGE_MODE, "cover") ?: "cover"
    fun setReaderPageMode(ctx: Context, v: String) = sp(ctx).edit().putString(KEY_READER_PAGE_MODE, v).apply()

    /** 阅读器字体 */
    fun getReaderFont(ctx: Context): String = sp(ctx).getString(KEY_READER_FONT, "default") ?: "default"
    fun setReaderFont(ctx: Context, v: String) = sp(ctx).edit().putString(KEY_READER_FONT, v).apply()

    /** 段间距（段落间额外空行数 0..2，默认 1） */
    fun getReaderParaSpacing(ctx: Context): Int =
        sp(ctx).getInt(KEY_READER_PARA_SPACING, 1).coerceIn(0, 2)
    fun setReaderParaSpacing(ctx: Context, v: Int) =
        sp(ctx).edit().putInt(KEY_READER_PARA_SPACING, v.coerceIn(0, 2)).apply()

    /** 段首缩进 */
    fun isReaderIndent(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_READER_INDENT, true)
    fun setReaderIndent(ctx: Context, b: Boolean) = sp(ctx).edit().putBoolean(KEY_READER_INDENT, b).apply()

    /** 护眼模式 */
    fun isReaderEyeCare(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_READER_EYE_CARE, false)
    fun setReaderEyeCare(ctx: Context, b: Boolean) = sp(ctx).edit().putBoolean(KEY_READER_EYE_CARE, b).apply()

    /** 背景纹理 */
    fun getReaderBgPattern(ctx: Context): Int =
        sp(ctx).getInt(KEY_READER_BG_PATTERN, 0).coerceIn(0, 3)
    fun setReaderBgPattern(ctx: Context, v: Int) =
        sp(ctx).edit().putInt(KEY_READER_BG_PATTERN, v.coerceIn(0, 3)).apply()

    // —— 阅读器扩展设置 ——
    fun getReaderBrightness(ctx: Context): Float =
        readNumber(ctx, KEY_READER_BRIGHTNESS, 0.8f).coerceIn(0.02f, 1f)
    fun setReaderBrightness(ctx: Context, v: Float) =
        sp(ctx).edit().putFloat(KEY_READER_BRIGHTNESS, v.coerceIn(0.02f, 1f)).apply()

    fun isReaderKeepScreenOn(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_READER_KEEP_SCREEN, true)
    fun setReaderKeepScreenOn(ctx: Context, b: Boolean) = sp(ctx).edit().putBoolean(KEY_READER_KEEP_SCREEN, b).apply()

    fun isReaderFullscreen(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_READER_FULLSCREEN, false)
    fun setReaderFullscreen(ctx: Context, b: Boolean) = sp(ctx).edit().putBoolean(KEY_READER_FULLSCREEN, b).apply()

    fun getReaderAutoSpeed(ctx: Context): Int = sp(ctx).getInt(KEY_READER_AUTO_SPEED, 1).coerceIn(0, 2)
    fun setReaderAutoSpeed(ctx: Context, v: Int) = sp(ctx).edit().putInt(KEY_READER_AUTO_SPEED, v.coerceIn(0, 2)).apply()

    fun isReaderVolumeKeys(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_READER_VOLUME_KEYS, true)
    fun setReaderVolumeKeys(ctx: Context, b: Boolean) = sp(ctx).edit().putBoolean(KEY_READER_VOLUME_KEYS, b).apply()

    fun getReaderTapMode(ctx: Context): String = sp(ctx).getString(KEY_READER_TAP_MODE, "default") ?: "default"
    fun setReaderTapMode(ctx: Context, v: String) = sp(ctx).edit().putString(KEY_READER_TAP_MODE, v).apply()

    fun getReaderSearchHistory(ctx: Context): List<String> = try {
        val raw = sp(ctx).getString(KEY_READER_SEARCH_HISTORY, "[]") ?: "[]"
        val arr = org.json.JSONArray(raw)
        (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
    } catch (e: Exception) { emptyList() }

    fun addReaderSearchHistory(ctx: Context, q: String) {
        val t = q.trim()
        if (t.isEmpty()) return
        val list = getReaderSearchHistory(ctx).toMutableList()
        list.remove(t)
        list.add(0, t)
        while (list.size > 10) list.removeAt(list.size - 1)
        sp(ctx).edit().putString(KEY_READER_SEARCH_HISTORY, org.json.JSONArray(list).toString()).apply()
    }

    fun clearReaderSearchHistory(ctx: Context) = sp(ctx).edit().remove(KEY_READER_SEARCH_HISTORY).apply()

    fun getReaderCustomBg(ctx: Context): String = sp(ctx).getString(KEY_READER_CUSTOM_BG, "") ?: ""
    fun setReaderCustomBg(ctx: Context, hex: String) = sp(ctx).edit().putString(KEY_READER_CUSTOM_BG, hex).apply()

    fun getReaderBgImage(ctx: Context): String = sp(ctx).getString(KEY_READER_BG_IMAGE, "") ?: ""
    fun setReaderBgImage(ctx: Context, uri: String) = sp(ctx).edit().putString(KEY_READER_BG_IMAGE, uri).apply()

    fun getReaderFontFile(ctx: Context): String = sp(ctx).getString(KEY_READER_FONT_FILE, "") ?: ""
    fun setReaderFontFile(ctx: Context, path: String) = sp(ctx).edit().putString(KEY_READER_FONT_FILE, path).apply()

    fun getReaderFontName(ctx: Context): String = sp(ctx).getString(KEY_READER_FONT_NAME, "") ?: ""
    fun setReaderFontName(ctx: Context, name: String) = sp(ctx).edit().putString(KEY_READER_FONT_NAME, name).apply()

    fun getReaderSubPosition(ctx: Context, name: String): Float =
        readNumber(ctx, KEY_READER_SUB_PREFIX + name, -1f)
    fun setReaderSubPosition(ctx: Context, name: String, fraction: Float) =
        sp(ctx).edit().putFloat(KEY_READER_SUB_PREFIX + name, fraction).apply()

    fun getReaderTotalPages(ctx: Context, name: String): Int =
        readNumber(ctx, KEY_READER_TOTAL_PREFIX + name, -1f).toInt()
    fun setReaderTotalPages(ctx: Context, name: String, total: Int) =
        sp(ctx).edit().putInt(KEY_READER_TOTAL_PREFIX + name, total).apply()

    fun getReaderTtsRate(ctx: Context): Float =
        readNumber(ctx, KEY_READER_TTS_RATE, 1.0f).coerceIn(0.5f, 2.0f)
    fun setReaderTtsRate(ctx: Context, v: Float) =
        sp(ctx).edit().putFloat(KEY_READER_TTS_RATE, v.coerceIn(0.5f, 2.0f)).apply()

    // —— 启动时静默检查更新 ——
    fun isAutoCheckUpdate(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_AUTO_CHECK_UPDATE, true)
    fun setAutoCheckUpdate(ctx: Context, b: Boolean) = sp(ctx).edit().putBoolean(KEY_AUTO_CHECK_UPDATE, b).apply()
    fun getLastUpdateCheck(ctx: Context): Long = sp(ctx).getLong(KEY_LAST_UPDATE_CHECK, 0L)
    fun setLastUpdateCheck(ctx: Context, t: Long) = sp(ctx).edit().putLong(KEY_LAST_UPDATE_CHECK, t).apply()
    fun getLastUpdateNotified(ctx: Context): String = sp(ctx).getString(KEY_LAST_UPDATE_NOTIFIED, "") ?: ""
    fun setLastUpdateNotified(ctx: Context, tag: String) = sp(ctx).edit().putString(KEY_LAST_UPDATE_NOTIFIED, tag).apply()

    /** 本地书架 */
    fun isOnShelf(ctx: Context, name: String): Boolean =
        sp(ctx).getStringSet(KEY_READER_SHELF, emptySet())?.contains(name) == true
    fun setOnShelf(ctx: Context, name: String, on: Boolean) {
        if (name.isBlank()) return
        val cur = sp(ctx).getStringSet(KEY_READER_SHELF, emptySet())?.toMutableSet() ?: mutableSetOf()
        if (on) cur.add(name) else cur.remove(name)
        sp(ctx).edit().putStringSet(KEY_READER_SHELF, cur).apply()
    }

    /** 「诊断日志」菜单是否显示（默认关闭，需在设置里开启） */
    fun isDebugMenuVisible(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_DEBUG_MENU, false)
    fun setDebugMenuVisible(ctx: Context, b: Boolean) = sp(ctx).edit().putBoolean(KEY_DEBUG_MENU, b).apply()

    /** 阅读器主题索引（背景配色，默认 0 = 白色）。兼容旧版本可能保存的字符串值。 */
    fun getReaderTheme(ctx: Context): Int = readNumber(ctx, KEY_READER_THEME, 0f).toInt()
    fun setReaderTheme(ctx: Context, themeIndex: Int) = sp(ctx).edit().putInt(KEY_READER_THEME, themeIndex).apply()

    /** 阅读器字体大小（sp，默认 18）。兼容旧版本的整数/字符串值。 */
    fun getReaderFontSize(ctx: Context): Float = readNumber(ctx, KEY_READER_FONT_SIZE, 18f)
    fun setReaderFontSize(ctx: Context, size: Float) = sp(ctx).edit().putFloat(KEY_READER_FONT_SIZE, size).apply()

    /** 阅读进度（按文件名记录字符偏移，-1 表示无记录）。 */
    fun getReaderPosition(ctx: Context, name: String): Int =
        readNumber(ctx, KEY_READER_POS_PREFIX + name, -1f).toInt()
    fun setReaderPosition(ctx: Context, name: String, offset: Int) =
        sp(ctx).edit().putInt(KEY_READER_POS_PREFIX + name, offset).apply()

    /** 阅读器行间距（lineSpacingMultiplier，默认 1.4）。兼容旧版本的整数/字符串值。 */
    fun getReaderLineSpacing(ctx: Context): Float = readNumber(ctx, KEY_READER_LINE_SPACING, 1.4f)
    fun setReaderLineSpacing(ctx: Context, v: Float) = sp(ctx).edit().putFloat(KEY_READER_LINE_SPACING, v).apply()

    /**
     * 是否启用"自动购买附件"：恒为 true（默认开启，不再提供开关）。
     * 点付费附件时自动读取售价与余额，金币够且价格未超上限时自动完成购买。
     */
    fun isAutoPayAttachment(ctx: Context): Boolean = true

    /** 单次售价上限（金币）。超过此价格的附件留给用户手动确认。 */
    fun getAutoPayMaxPrice(ctx: Context): Int = sp(ctx).getInt(KEY_AUTO_PAY_MAX, 10)
    fun setAutoPayMaxPrice(ctx: Context, v: Int) = sp(ctx).edit().putInt(KEY_AUTO_PAY_MAX, v.coerceAtLeast(0)).apply()

    private fun readNumber(ctx: Context, key: String, default: Float): Float {
        return try {
            when (val value = sp(ctx).all[key]) {
                is Number -> value.toFloat()
                is String -> value.toFloatOrNull() ?: default
                else -> default
            }
        } catch (_: Throwable) {
            default
        }
    }

    /** 阅读器段间距已移除（LineHeightSpan 撑行高与行距冲突，导致行距不统一）。 */

    /**
     * 规范化网址：仅补协议。
     * 注意：不补末尾斜杠 —— 若用户填的是 `https://sxsy45.com/index.php`，强制加 `/`
     * 会把它变成 `index.php/`，Discuz 伪静态下会打不开。裸域名不带斜杠浏览器也能正常访问。
     */
    fun normalizeUrl(raw: String): String {
        var url = raw.trim()
        if (url.isEmpty()) return url
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "https://$url"
        }
        return url
    }
}
