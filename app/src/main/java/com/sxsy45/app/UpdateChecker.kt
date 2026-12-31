package com.sxsy45.app

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

/** 检查更新：从 GitHub Releases 拉取最新版本信息并与当前版本比较 */
object UpdateChecker {
    private const val API = "https://api.github.com/repos/Mogvl/sxsy-app/releases/latest"

    data class Info(
        val tag: String,
        val name: String,
        val body: String,
        val downloadUrl: String?,
        val pageUrl: String
    )

    fun currentVersion(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
    } catch (e: Exception) { "" }

    fun isNewer(latest: String, current: String): Boolean {
        val a = latest.trim().removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
        val b = current.trim().removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    fun fetchLatest(ctx: Context): Info? {
        return try {
            val cfg = Prefs.getProxyCfg(ctx)
            val u = URL(API)
            val raw = if (cfg != null) {
                u.openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress(cfg.host, cfg.port)))
            } else u.openConnection()
            val conn = raw as HttpURLConnection
            try {
                conn.connectTimeout = 12000
                conn.readTimeout = 15000
                conn.setRequestProperty("User-Agent", "sxsy-app-update-check")
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                if (conn.responseCode !in 200..299) return null
                val text = conn.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
                val o = JSONObject(text)
                val tag = o.optString("tag_name")
                if (tag.isBlank()) return null
                val name = o.optString("name").ifBlank { tag }
                val body = o.optString("body")
                val page = o.optString("html_url")
                var dl: String? = null
                val assets = o.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val url = assets.getJSONObject(i).optString("browser_download_url")
                        if (url.endsWith(".apk", ignoreCase = true)) { dl = url; break }
                    }
                }
                Info(tag, name, body, dl, page)
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) { null }
    }
}
