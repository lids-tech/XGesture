package com.slideindex.app.util

import android.content.Context
import android.content.Intent
import com.slideindex.app.MainActivity

/**
 * 从浮层 / 服务 / 列表等非 Activity 场景回到主界面的统一入口。
 *
 * 图标主题会把桌面入口切换到 `MainActivityArm` / `MainActivityHole` 等子类，
 * 基础 [MainActivity] 在 PackageManager 里可能是 disabled 状态；写死
 * `Intent(context, MainActivity::class.java)` 会得到 ActivityNotFoundException
 * （系统日志 result code=-92），表现就是点击配置/设置按钮无反应。
 * 因此必须用当前启用的 LAUNCHER 入口解析目标 Activity。
 */
object MainActivityLaunch {
    fun routeIntent(
        context: Context,
        route: String,
    ): Intent {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(Intent.ACTION_MAIN)
                .setPackage(context.packageName)
                .addCategory(Intent.CATEGORY_LAUNCHER)
        intent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TASK,
        )
        intent.putExtra(MainActivity.EXTRA_NAV_ROUTE, route)
        return intent
    }

    fun startRoute(context: Context, route: String): Result<Unit> =
        runCatching { context.startActivity(routeIntent(context, route)) }
}
