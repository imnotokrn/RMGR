package dev.rootwatch.app.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap

/** Resolves UIDs, package names and process names to a real app label and icon. */
class AppResolver(context: Context) {

    private val pm: PackageManager = context.applicationContext.packageManager
    private val iconPx: Int =
        (context.resources.displayMetrics.density * 40f).toInt().coerceAtLeast(64)

    private val fallbackIcon: ImageBitmap by lazy {
        pm.defaultActivityIcon.toBitmap(iconPx, iconPx).asImageBitmap()
    }

    private val pkgCache = HashMap<String, AppInfo>()
    private val uidCache = HashMap<Int, AppInfo>()

    @Synchronized
    fun forPackage(pkg: String): AppInfo = pkgCache.getOrPut(pkg) { loadPackage(pkg) }

    @Synchronized
    fun forUid(uid: Int): AppInfo = uidCache.getOrPut(uid) { loadUid(uid) }

    @Synchronized
    fun forProcessName(name: String): AppInfo {
        val base = name.substringBefore(':')
        val exists = runCatching {
            pm.getApplicationInfo(base, PackageManager.ApplicationInfoFlags.of(0))
        }.isSuccess
        return if (exists) forPackage(base) else unnamed(name)
    }

    fun unnamed(label: String): AppInfo = AppInfo(label, null, fallbackIcon, true)

    private fun loadPackage(pkg: String): AppInfo = try {
        val ai = pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
        val label = pm.getApplicationLabel(ai).toString()
        val icon = runCatching {
            pm.getApplicationIcon(ai).toBitmap(iconPx, iconPx).asImageBitmap()
        }.getOrDefault(fallbackIcon)
        val system = (ai.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
        AppInfo(label, pkg, icon, system)
    } catch (e: PackageManager.NameNotFoundException) {
        AppInfo(pkg, pkg, fallbackIcon, false)
    }

    private fun loadUid(uid: Int): AppInfo {
        val userId = uid / 100000
        val appId = uid % 100000
        var pkgs = runCatching { pm.getPackagesForUid(uid) }.getOrNull().orEmpty()
        var suffix = ""
        if (pkgs.isEmpty() && userId > 0) {
            // other user profile: look the app up on user 0 by its app id
            pkgs = runCatching { pm.getPackagesForUid(appId) }.getOrNull().orEmpty()
            suffix = " (user $userId)"
        }
        val special = SYSTEM_UIDS[appId]

        if (pkgs.isNotEmpty()) {
            val primary = if (appId == 1000 && "android" in pkgs) "android" else pkgs.first()
            val base = forPackage(primary)
            val label = special ?: buildString {
                append(base.label)
                if (pkgs.size > 1) append(" +").append(pkgs.size - 1)
            }
            return AppInfo(label + suffix, primary, base.icon, base.isSystem)
        }

        val name = special
            ?: runCatching { pm.getNameForUid(uid) }.getOrNull()
            ?: "UID $uid"
        return AppInfo(name + suffix, null, fallbackIcon, true)
    }

    private companion object {
        val SYSTEM_UIDS = mapOf(
            0 to "Root",
            1000 to "Android System",
            1001 to "Phone / Radio",
            1002 to "Bluetooth",
            1006 to "Camera",
            1010 to "Wi-Fi",
            1013 to "Media server",
            1019 to "DRM server",
            1021 to "GPS",
            1027 to "NFC",
            1041 to "Audio server",
            1047 to "Camera server",
            2000 to "Shell",
            9999 to "Nobody",
        )
    }
}
