package com.sxsy45.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 收藏夹：列出本地收藏的帖子
 *  - 点击：打开帖子（同时把回复数标为已读）；
 *  - 长按：取消收藏；
 *  - 顶部「检查更新」：拉取每个收藏帖的回复数，比上次多就标「有新回复」。
 */
class FavoritesActivity : AppCompatActivity() {

    private val items = mutableListOf<FavoritesStore.Item>()
    private lateinit var listView: ListView
    private lateinit var emptyView: TextView
    private lateinit var tvStatus: TextView
    private lateinit var btnCheck: Button
    private var checking = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_favorites)

        supportActionBar?.title = "收藏夹"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        listView = findViewById(R.id.listView)
        emptyView = findViewById(R.id.emptyView)
        tvStatus = findViewById(R.id.tvStatus)
        btnCheck = findViewById(R.id.btnCheck)

        btnCheck.setOnClickListener { checkUpdates() }
        listView.setOnItemClickListener { _, _, position, _ ->
            val item = items[position]
            FavoritesStore.markSeen(this, item.tid)
            openUrl(item.url)
        }
        listView.setOnItemLongClickListener { _, _, position, _ ->
            val item = items[position]
            AlertDialog.Builder(this)
                .setTitle("取消收藏")
                .setMessage("把「${item.title}」从收藏夹移除？")
                .setPositiveButton("移除") { _, _ ->
                    FavoritesStore.remove(this, item.tid)
                    load()
                }
                .setNegativeButton("取消", null)
                .show()
            true
        }
    }

    override fun onResume() {
        super.onResume()
        load()
        if (items.isNotEmpty() && !checking) checkUpdates()
    }

    private fun load() {
        items.clear()
        items.addAll(FavoritesStore.load(this))
        emptyView.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE

        val adapter = object : ArrayAdapter<FavoritesStore.Item>(this, 0, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView ?: layoutInflater.inflate(R.layout.item_favorite, parent, false)
                val item = getItem(position)!!
                val hasNew = item.replies >= 0 && item.replies > item.seenReplies
                row.setBackgroundResource(if (hasNew) R.drawable.bg_list_item_highlight else R.drawable.bg_list_item)
                row.findViewById<TextView>(R.id.itemName).text = item.title.ifBlank { item.url }
                val parts = ArrayList<String>()
                if (item.replies >= 0) {
                    parts.add("回复 ${item.replies}" + if (hasNew) "（有新回复）" else "")
                }
                if (item.checkedAt > 0) parts.add("检查于 " + formatTime(item.checkedAt))
                parts.add("收藏于 " + formatTime(item.addedAt))
                row.findViewById<TextView>(R.id.itemInfo).text = parts.joinToString(" ｜ ")
                return row
            }
        }
        listView.adapter = adapter
    }

    private fun checkUpdates() {
        if (checking) return
        val snapshot = FavoritesStore.load(this)
        if (snapshot.isEmpty()) { tvStatus.text = ""; return }
        checking = true
        tvStatus.text = "正在检查更新…"
        btnCheck.isEnabled = false
        Thread {
            var found = 0
            snapshot.forEach { item ->
                val r = FavoritesStore.fetchReplies(this, item.url)
                if (r != null) {
                    if (item.seenReplies >= 0 && r > item.seenReplies) found++
                    FavoritesStore.updateCheck(this, item.tid, r, System.currentTimeMillis())
                }
            }
            val newlyUpdated = found
            runOnUiThread {
                checking = false
                btnCheck.isEnabled = true
                if (isFinishing || isDestroyed) return@runOnUiThread
                tvStatus.text = if (newlyUpdated > 0) "有 $newlyUpdated 个帖子有新回复" else "检查完成"
                load()
            }
        }.start()
    }

    private fun openUrl(url: String) {
        val intent = Intent(this, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_OPEN_URL, url)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivity(intent)
        finish()
    }

    private fun formatTime(t: Long): String {
        if (t <= 0) return ""
        return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(t))
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
