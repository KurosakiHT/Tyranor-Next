package com.tyranor.next.core.settings

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.tyranor.next.R

enum class AppIcon(val storageValue: String, val alias: String, val resource: Int) {
    DEFAULT("default", ".LauncherDefault", R.mipmap.ic_launcher),
    CLASSIC("classic", ".LauncherClassic", R.mipmap.ic_launcher_classic),
    CHRISTMAS("christmas", ".LauncherChristmas", R.mipmap.ic_launcher_xmas);

    companion object {
        internal fun resolve(value: String?, legacyClassic: Boolean): AppIcon =
            if (value == null && legacyClassic) CLASSIC
            else entries.firstOrNull { it.storageValue == value } ?: DEFAULT
    }
}

object AppIconSwitcher {
    fun iconResource(context: Context): Int = AppSettingsStore.getAppIcon(context).resource

    /** Enable the chosen entry first so older launchers never lose every entry during a switch. */
    fun apply(context: Context, icon: AppIcon) {
        val packageName = context.packageName
        fun component(choice: AppIcon) = ComponentName(packageName, packageName + choice.alias)
        setEnabled(context, component(icon), true)
        for (other in AppIcon.entries) {
            if (other != icon) setEnabled(context, component(other), false)
        }
    }

    private fun setEnabled(context: Context, component: ComponentName, enabled: Boolean) {
        val packageManager = context.packageManager
        val state = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        // 只在状态确实需要变化时写入，避免每次启动都触发桌面刷新
        if (packageManager.getComponentEnabledSetting(component) != state) {
            packageManager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
        }
    }
}
