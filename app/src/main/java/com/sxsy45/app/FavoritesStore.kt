package com.sxsy45.app

import android.content.Context
import android.webkit.CookieManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

/**
 * 本地收藏 / 追更：
 *  - 收藏列表存本地 SharedPreferences（JSON）；
 *  - 每条记录存帖子 tid、标题、URL、添加时间；
 *  - seenReplies：用户最后一次浏览/确认时的回复数；replies：最近一次检查到的回复数；
 *    replies > seenReplies 即视为「有新回复」。
 */
object FavoritesStore {
    private const val NAME = "discuz_favorites"
    private const val KEY = "favorites_list"

    data class Item(
        val tid: String,
        val title: String,
        val url: String,
        val addedAt: Long,
        val seenReplies: Int,
        val replies: Int,
        val checkedAt: Long
    )

    private fun sp(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun load(ctx: Context): List<Item> {
        val raw = sp(ctx).getString(KEY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Item(
                    tid = o.optString("tid"),
                    title = o.optString("title"),
                    url = o.optString("url"),
                    addedAt = o.optLong("addedAt"),
                    seenReplies = o.optInt("seenReplies", -1),
                    replies = o.optInt("replies", -1),
                    checkedAt = o.optLong("checkedAt")
                )
            }
        } catch (e: Exception) { emptyList() }
    }

    private fun save(ctx: Context, list: List<Item>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().apply {
                put("tid", it.tid); put("title", it.title); put("url", it.url)
                put("addedAt", it.addedAt); put("seenReplies", it.seenReplies)
                put("replies", it.replies); put("checkedAt", it.checkedAt)
            })
        }
        sp(ctx).edit().putString(KEY, arr.toString()).apply()
    }

    fun find(ctx: Context, tid: String): Item? = load(ctx).firstOrNull { it.tid == tid }

    fun add(ctx: Context, item: Item) {
        val list = load(ctx).filter { it.tid != item.tid }.toMutableList()
        list.add(0, item)
        save(ctx, list)
    }

    fun remove(ctx: Context, tid: String) {
        save(ctx, load(ctx).filter { it.tid != tid })
    }

    /** 检查更新后写入最新回复数；首次检查（seenReplies<0）把当前回复数当作已读基线 */
    fun updateCheck(ctx: Context, tid: String, replies: Int, now: Long) {
        val list = load(ctx).map { item ->
            if (item.tid != tid) item else {
                val seen = if (item.seenReplies < 0) replies else item.seenReplies
                item.copy(replies = replies, seenReplies = seen, checkedAt = now)
            }
        }
        save(ctx, list)
    }

    /** 用户打开帖子后，把当前回复数标为已读 */
    fun markSeen(ctx: Context, tid: String) {
        val list = load(ctx).map {
            if (it.tid == tid && it.replies >= 0) it.copy(seenReplies = it.replies) else it
        }
        save(ctx, list)
    }

    /**
     * 从帖子页 HTML 解析「浏览 / 回复」数。
     * 手机版模板（touch viewthread.htm 首楼）：
     *   <span class="y"><i class="dm-eye"></i><em>浏览数</em><i class="dm-chat-s"></i><em>回复数</em></span>
     */
    fun parseReplies(html: String): Int? {
        val m = Regex(
            "<span[^>]*class=\"y\"[^>]*>.*?<em[^>]*>(\\d+)</em>.*?<em[^>]*>(\\d+)</em>",
            RegexOption.DOT_MATCHES_ALL
        ).find(html)
        if (m != null) return m.groupValues[2].toIntOrNull()
        return null
    }

    /** 用当前登录 Cookie 拉帖子页并解析回复数（失败返回 null） */
    fun fetchReplies(ctx: Context, url: String): Int? {
        return try {
            val cfg = Prefs.getProxyCfg(ctx)
            val u = URL(url)
            val raw = if (cfg != null) {
                u.openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress(cfg.host, cfg.port)))
            } else u.openConnection()
            val conn = raw as HttpURLConnection
            try {
                conn.connectTimeout = 12000
                conn.readTimeout = 15000
                conn.setRequestProperty("User-Agent", if (Prefs.isDesktopMode(ctx))
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
                else
                    "Mozilla/5.0 (Linux; Android 13; SM-G991B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
                CookieManager.getInstance().getCookie(url)?.let { conn.setRequestProperty("Cookie", it) }
                if (conn.responseCode !in 200..299) return null
                val bytes = conn.inputStream.use { it.readBytes() }
                if (bytes.isEmpty()) null else parseReplies(String(bytes, Charsets.UTF_8))
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) { null }
    }
}
