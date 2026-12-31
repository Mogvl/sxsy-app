package com.sxsy45.app

import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.Button
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

/** 图片查看器：WebView 直接加载图片（支持双指缩放），底部可保存到下载目录 */
class ImageViewerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_URL = "img_url"
    }

    private var imgUrl = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_image_viewer)

        supportActionBar?.title = "查看图片"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        imgUrl = intent.getStringExtra(EXTRA_URL) ?: ""
        val web = findViewById<WebView>(R.id.ivWeb)
        web.setBackgroundColor(android.graphics.Color.BLACK)
        web.settings.javaScriptEnabled = true
        web.settings.useWideViewPort = true
        web.settings.loadWithOverviewMode = true
        web.settings.builtInZoomControls = true
        web.settings.displayZoomControls = false
        web.settings.setSupportZoom(true)
        if (imgUrl.isNotBlank()) web.loadUrl(imgUrl)

        findViewById<Button>(R.id.btnSaveImage).setOnClickListener { saveImage() }
        findViewById<Button>(R.id.btnCloseImage).setOnClickListener { finish() }
    }

    private fun saveImage() {
        if (imgUrl.isBlank()) return
        Toast.makeText(this, "正在保存图片…", Toast.LENGTH_SHORT).show()
        val url = imgUrl
        Thread {
            try {
                val cfg = Prefs.getProxyCfg(this)
                val u = URL(url)
                val raw = if (cfg != null) {
                    u.openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress(cfg.host, cfg.port)))
                } else u.openConnection()
                val conn = raw as HttpURLConnection
                conn.connectTimeout = 12000
                conn.readTimeout = 30000
                conn.setRequestProperty("User-Agent", if (Prefs.isDesktopMode(this))
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
                else
                    "Mozilla/5.0 (Linux; Android 13; SM-G991B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
                CookieManager.getInstance().getCookie(url)?.let { conn.setRequestProperty("Cookie", it) }
                val code = conn.responseCode
                if (code !in 200..299) {
                    conn.disconnect()
                    runOnUiThread { Toast.makeText(this, "保存失败：HTTP $code", Toast.LENGTH_SHORT).show() }
                    return@Thread
                }
                val ct = conn.contentType ?: ""
                val bytes = conn.inputStream.use { it.readBytes() }
                conn.disconnect()
                val ext = when {
                    ct.contains("png", true) -> ".png"
                    ct.contains("gif", true) -> ".gif"
                    ct.contains("webp", true) -> ".webp"
                    else -> ".jpg"
                }
                val temp = File(cacheDir, "img_${System.currentTimeMillis()}$ext")
                temp.writeBytes(bytes)
                val name = "img_${System.currentTimeMillis()}$ext"
                val saved = DownloadHelper.saveFromFile(applicationContext, temp, name, preserveName = true)
                temp.delete()
                runOnUiThread {
                    Toast.makeText(this, "已保存：$saved", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "保存失败：${e.message}", Toast.LENGTH_SHORT).show() }
            }
        }.start()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
