package dev.rootwatch.app.data

import androidx.compose.ui.graphics.ImageBitmap

data class AppInfo(
    val label: String,
    val packageName: String?,
    val icon: ImageBitmap,
    val isSystem: Boolean,
)

data class TabState<T>(
    val loading: Boolean = false,
    val data: T? = null,
    val error: String? = null,
)

data class BatteryItem(
    val app: AppInfo,
    val uid: Int?,
    val token: String,
    /** estimated real mAh: raw plus this app's share of the unattributed drain */
    val mah: Double,
    /** mAh exactly as batterystats reported it */
    val rawMah: Double,
    /** estimated real percent of battery capacity */
    val percent: Double,
    val fgMs: Long,
    val bgMs: Long,
    /** real kernel cpu time (user + system), 0 when the dump had none for this uid */
    val cpuMs: Long,
) {
    val key: String get() = uid?.toString() ?: token
}

data class BatteryReport(
    val capacityMah: Double?,
    val computedMah: Double?,
    val actualLowMah: Double?,
    val actualHighMah: Double?,
    val dischargeMah: Double?,
    val screenOnMah: Double?,
    val screenOffMah: Double?,
    val items: List<BatteryItem>,
    val hiddenCount: Int,
    val diagnostics: String,
)

data class Connection(
    val proto: String,
    val state: String,
    val local: String,
    val remote: String,
    val app: AppInfo,
    val process: String?,
    val pid: Int?,
) {
    val isLoopback: Boolean
        get() = remote.startsWith("127.") || remote.startsWith("[::1]") ||
            remote.startsWith("::1") || remote.startsWith("[::ffff:127.")
}

data class AuditEntry(
    val app: AppInfo,
    val packageName: String,
    val component: String?,
    val role: String?,
)

data class AuditReport(
    val accessibility: List<AuditEntry>,
    val listeners: List<AuditEntry>,
    val admins: List<AuditEntry>,
)
