package com.sxsy45.app

import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/** 应用锁解锁页：输入 PIN 正确后关闭自身，返回原来的界面 */
class LockActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_lock)

        val etPin = findViewById<EditText>(R.id.etPin)
        val btnUnlock = findViewById<Button>(R.id.btnUnlock)

        val tryUnlock = {
            val pin = etPin.text.toString().trim()
            if (AppLock.verify(this, pin)) {
                AppLock.unlock()
                finish()
            } else {
                etPin.setText("")
                Toast.makeText(this, "PIN 错误", Toast.LENGTH_SHORT).show()
            }
        }
        btnUnlock.setOnClickListener { tryUnlock() }
        etPin.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO) {
                tryUnlock(); true
            } else false
        }
        etPin.requestFocus()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // 不允许用返回键绕过锁屏：直接把任务退到后台
        moveTaskToBack(true)
    }
}
