package com.novapilot.agent.system

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import androidx.core.app.NotificationManagerCompat
import com.novapilot.agent.accessibility.NovaAccessibilityService

/** 系统状态查询与各厂商设置页跳转（任何跳转失败都回退到应用详情页，不会崩溃）。 */
object AccessibilityUtils {

    fun isServiceEnabled(context: Context): Boolean {
        val app = context.applicationContext
        val enabled = runCatching {
            Settings.Secure.getString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull().orEmpty()
        if (enabled.isBlank()) return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabled)
        while (splitter.hasNext()) {
            val component = ComponentName.unflattenFromString(splitter.next().trim()) ?: continue
            if (component.packageName == app.packageName &&
                component.className.endsWith("NovaAccessibilityService")
            ) {
                return true
            }
        }
        return false
    }

    fun openAccessibilitySettings(context: Context): Boolean {
        val app = context.applicationContext
        val ok = tryStart(app, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return ok || tryStart(app, Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun areNotificationsEnabled(context: Context): Boolean =
        runCatching { NotificationManagerCompat.from(context.applicationContext).areNotificationsEnabled() }
            .getOrDefault(false)

    fun openNotificationSettings(context: Context): Boolean {
        val app = context.applicationContext
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return tryStart(app, intent) || openAppDetails(app)
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val app = context.applicationContext
        val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return runCatching { pm.isIgnoringBatteryOptimizations(app.packageName) }.getOrDefault(false)
    }

    // 本应用为侧载工具类软件，按用户主动点击申请加入电池优化白名单，用于任务执行期间防止被系统冻结
    @SuppressLint("BatteryLife")
    fun requestIgnoreBatteryOptimization(context: Context): Boolean {
        val app = context.applicationContext
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.parse("package:${app.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (tryStart(app, direct)) return true
        val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return tryStart(app, list) || openAppDetails(app)
    }

    fun openAppDetails(context: Context): Boolean {
        val app = context.applicationContext
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(Uri.parse("package:${app.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return tryStart(app, intent) || tryStart(app, Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /**
     * 打开各厂商的自启动/后台管理页面。成功打开厂商页面返回 true；
     * 全部失败时回退到系统应用详情页并返回 false。
     */
    fun openAutoStartSettings(context: Context): Boolean {
        val app = context.applicationContext
        for (component in autoStartCandidates()) {
            val intent = Intent().apply {
                this.component = component
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStart(app, intent)) return true
        }
        openAppDetails(app)
        return false
    }

    private fun autoStartCandidates(): List<ComponentName> {
        val brand = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()
        val list = ArrayList<ComponentName>()
        fun add(pkg: String, cls: String) {
            list.add(ComponentName(pkg, cls))
        }
        when {
            brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco") -> {
                add("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
                add("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartListActivity")
                add("com.miui.securitycenter", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
            }
            brand.contains("huawei") || brand.contains("honor") -> {
                add("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
                add("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity")
                add("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity")
                add("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
                add("com.hihonor.systemmanager", "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity")
            }
            brand.contains("oppo") || brand.contains("realme") || brand.contains("oneplus") || brand.contains("oplus") -> {
                add("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity")
                add("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")
                add("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.FakeActivity")
                add("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity")
                add("com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity")
                add("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity")
            }
            brand.contains("vivo") || brand.contains("iqoo") -> {
                add("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity")
                add("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager")
                add("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")
            }
            brand.contains("meizu") -> {
                add("com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity")
                add("com.meizu.safe", "com.meizu.safe.security.SHOW_APPSEC")
            }
            brand.contains("samsung") -> {
                add("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")
                add("com.samsung.android.sm_cn", "com.samsung.android.sm.ui.battery.BatteryActivity")
                add("com.samsung.android.sm", "com.samsung.android.sm.ui.battery.BatteryActivity")
            }
        }
        // 部分系统把这些页面放在通用“应用信息”的电池/省电入口；失败时会统一回退到应用详情。
        return list
    }

    fun deviceName(): String =
        "${Build.MANUFACTURER} ${Build.MODEL}".trim().replaceFirstChar { it.uppercase() }

    private fun tryStart(context: Context, intent: Intent): Boolean {
        return try {
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }
}