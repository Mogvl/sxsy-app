package com.sxsy45.app

import android.content.Context
import java.security.MessageDigest
import java.util.UUID

/**
 * 应用锁：4-8 位数字 PIN。
 * PIN 只存「盐 + SHA-256 哈希」在本地 SharedPreferences，不保存明文、不上传。
 * 锁定状态在内存里：冷启动默认锁定（若已开启），App 退到后台时重新锁定。
 */
object AppLock {

    /** 是否处于锁定状态（仅当 isEnabled 时有意义） */
    @Volatile var locked: Boolean = true

    /** 防止 onActivityResumed 里重复拉起锁屏页 */
    @Volatile private var promptShowing: Boolean = false

    fun isEnabled(ctx: Context): Boolean = Prefs.getAppLockPin(ctx).isNotEmpty()

    fun setPin(ctx: Context, pin: String) {
        val salt = UUID.randomUUID().toString().replace("-", "").take(12)
        Prefs.setAppLockPin(ctx, salt + ":" + sha256(salt + pin))
        // 刚设置完就处在解锁状态，不立刻弹锁屏
        locked = false
        promptShowing = false
    }

    fun clear(ctx: Context) {
        Prefs.setAppLockPin(ctx, "")
        locked = false
        promptShowing = false
    }

    fun verify(ctx: Context, pin: String): Boolean {
        val raw = Prefs.getAppLockPin(ctx)
        val idx = raw.indexOf(':')
        if (idx <= 0) return false
        val salt = raw.substring(0, idx)
        val hash = raw.substring(idx + 1)
        return hash == sha256(salt + pin)
    }

    /** App 整体退到后台：若开启应用锁则标记为锁定 */
    fun onBackground(ctx: Context) {
        if (isEnabled(ctx)) locked = true
    }

    fun unlock() {
        locked = false
        promptShowing = false
    }

    /** 尝试占用「正在弹锁屏」标记，成功返回 true */
    fun markPromptShowing(): Boolean {
        if (promptShowing) return false
        promptShowing = true
        return true
    }

    fun clearPromptFlag() {
        promptShowing = false
    }

    private fun sha256(s: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
