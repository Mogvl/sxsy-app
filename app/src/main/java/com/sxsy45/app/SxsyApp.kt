package com.sxsy45.app

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle

/**
 * 应用级生命周期回调：
 *  - 所有 Activity 都退到后台（startedCount 归零）→ 通知 AppLock 上锁；
 *  - 有 Activity 回到前台且处于锁定状态 → 拉起 LockActivity 解锁。
 */
class SxsyApp : Application() {

    private var startedCount = 0

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) { startedCount++ }

            override fun onActivityStopped(activity: Activity) {
                startedCount--
                if (startedCount <= 0) {
                    startedCount = 0
                    AppLock.onBackground(this@SxsyApp)
                }
            }

            override fun onActivityResumed(activity: Activity) {
                if (activity is LockActivity) return
                if (!AppLock.isEnabled(activity) || !AppLock.locked) return
                if (!AppLock.markPromptShowing()) return
                try {
                    activity.startActivity(Intent(activity, LockActivity::class.java))
                } catch (e: Exception) {
                    AppLock.clearPromptFlag()
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
}
