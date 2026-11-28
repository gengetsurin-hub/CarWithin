package com.example.carwithin

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * 手机端车联组件目录。
 *
 * 上游只支持 OPPO Car+；这里补上小米 CarWith，并在 [launch] 中按
 * 「公开入口 Activity → 启动 Intent → 设置页」的顺序回退。
 * 两个组件的 CarLife 会话都监听本机 127.0.0.1 的七个端口，
 * 所以 CarLifeLink 不需要按来源分叉。
 */
enum class SourceApp(
    val id: String,
    val title: String,
    val packageName: String,
    val entryActivity: String?,
    val settingsActivity: String,
    val carlifePackage: String,
) {
    OPPO_CARPLUS(
        id = "oppo",
        title = "OPPO Car+",
        packageName = "com.oplus.ocar",
        entryActivity = "com.oplus.ocar.CarlifeActivity",
        settingsActivity = "com.oplus.ocar.CarlifeActivity",
        carlifePackage = "com.baidu.carlife.oppo",
    ),
    XIAOMI_CARWITH(
        id = "xiaomi",
        title = "小米 CarWith",
        packageName = "com.miui.carlink",
        // CarWith 3.1.2+ 的公开 CarLife 入口；名字里有 Adb，但普通应用 Intent 即可拉起。
        // 4.0.2x 上这个类可能不存在（实测 4.0.23 只有未导出的 CarlifeDialogActivity），
        // 此时回退到已导出的设置页，由用户点「无线 CarLife」。
        entryActivity = "com.miui.carlink.castfwk.usb.CarlifeAdbActivity",
        settingsActivity = "com.carwith.launcher.settings.phone.UCarScreenSettingsActivity",
        carlifePackage = "com.baidu.carlife.xiaomi",
    ),
    ;

    fun isInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getApplicationInfo(packageName, 0)
        true
    }.getOrDefault(false)

    fun launch(context: Context): String {
        entryActivity?.let { activity ->
            try {
                val component = ComponentName(packageName, activity)
                val info = context.packageManager.getActivityInfo(component, 0)
                if (!info.exported) return "入口未导出：$activity（请在系统车联界面手动进入 CarLife）"
                if (!info.enabled) return "入口已禁用：$activity"
                context.startActivity(Intent().setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return "已请求打开 $title"
            } catch (error: SecurityException) {
                return "系统拒绝打开 $title 的入口（后台弹窗限制？）"
            } catch (error: Exception) {
                // 入口不存在（旧版 CarWith / 不同 ROM）时继续走通用回退
            }
        }
        val menu = context.packageManager.getLaunchIntentForPackage(packageName)
        if (menu != null) {
            return runCatching {
                context.startActivity(menu.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                "已打开 $title，请进入 CarLife 连接界面"
            }.getOrElse { "打开 $title 失败：" + it.message }
        }
        return try {
            context.startActivity(
                Intent().setComponent(ComponentName(packageName, settingsActivity))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            "已打开 $title 设置页，请手动进入 CarLife 无线连接"
        } catch (error: Exception) {
            "无法打开 $title，请手动进入车联界面"
        }
    }

    companion object {
        fun fromId(id: String?): SourceApp = entries.find { it.id == id } ?: OPPO_CARPLUS
    }
}
