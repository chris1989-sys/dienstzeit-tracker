package io.github.chris1989sys.dienstzeittracker.util

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import java.util.Locale

/** Abkürzungen zu den Android-Einstellungen, die für zuverlässiges Arbeiten im Hintergrund wichtig sind. */
object SystemSettings {

    fun isIgnoringBatteryOptimizations(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(context.packageName) ?: false

    /** Systemdialog "Akku-Optimierung ignorieren?" – dort genügt ein Tipp auf "Zulassen". */
    @SuppressLint("BatteryLife")
    fun batteryExemptionIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))

    /** Springt direkt zu den Benachrichtigungs-Einstellungen dieser App. */
    fun openNotificationSettings(context: Context) {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        if (!tryStart(context, intent)) openAppDetails(context)
    }

    fun openAppDetails(context: Context): Boolean = tryStart(
        context,
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
    )

    internal fun tryStart(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) {
        // Seite gibt es auf diesem Gerät nicht oder sie ist gesperrt.
        false
    }
}

/**
 * Hersteller mit eigenen Akku-/Autostart-Sperren. Die Seiten sind nicht offiziell dokumentiert
 * und ändern sich je nach Gerät – deshalb werden mehrere Kandidaten der Reihe nach probiert.
 */
object OemSettings {

    enum class Maker(val label: String) {
        XIAOMI("Xiaomi"), SAMSUNG("Samsung"), HUAWEI("Huawei"), OPPO("Oppo")
    }

    fun maker(manufacturer: String = Build.MANUFACTURER.orEmpty(), brand: String = Build.BRAND.orEmpty()): Maker? {
        val name = "$manufacturer $brand".lowercase(Locale.ROOT)
        return when {
            listOf("xiaomi", "redmi", "poco").any { it in name } -> Maker.XIAOMI
            "samsung" in name -> Maker.SAMSUNG
            "huawei" in name || "honor" in name -> Maker.HUAWEI
            listOf("oppo", "realme", "oneplus").any { it in name } -> Maker.OPPO
            else -> null
        }
    }

    /** Öffnet die herstellereigene Seite. false = keine gefunden (Aufrufer nimmt die App-Einstellungen). */
    fun open(context: Context): Boolean {
        val maker = maker() ?: return false
        return candidates(context, maker).any { SystemSettings.tryStart(context, it) }
    }

    private fun candidates(context: Context, maker: Maker): List<Intent> = when (maker) {
        Maker.XIAOMI -> listOf(
            component("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT),
            component("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
                .putExtra("package_name", context.packageName)
                .putExtra("package_label", context.applicationInfo.loadLabel(context.packageManager).toString()),
        )
        Maker.SAMSUNG -> listOf(
            component("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
            component("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"),
            component("com.samsung.android.sm", "com.samsung.android.sm.ui.battery.BatteryActivity"),
        )
        Maker.HUAWEI -> listOf(
            component("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            component("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"),
            component("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
            component("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        )
        Maker.OPPO -> listOf(
            component("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            component("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            component("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
            component("com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity"),
        )
    }

    private fun component(pkg: String, cls: String): Intent = Intent().setComponent(ComponentName(pkg, cls))
}
