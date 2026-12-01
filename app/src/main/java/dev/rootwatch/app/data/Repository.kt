package dev.rootwatch.app.data

import java.util.Locale

class RootDeniedException :
    Exception("Root access was denied or is unavailable. Grant superuser to RootWatch in your root manager, then tap Refresh.")

object Repository {

    private const val MIN_PERCENT = 0.05
    // bg time is deliberately not a weight: persistent services (Gboard, microG, launcher, System UI)
    // sit bound for 12h+ while using almost no cpu
    private const val CPU_WEIGHT = 3.0
    private const val FG_WEIGHT = 1.5
    private const val RAW_WEIGHT = 1000.0

    suspend fun ensureRoot() {
        if (!RootShell.hasRoot()) throw RootDeniedException()
    }

    // ───────── battery ─────────

    suspend fun loadBattery(resolver: AppResolver): BatteryReport {
        val res = RootShell.run("dumpsys batterystats --charged")
        if (res.out.isEmpty()) {
            throw IllegalStateException("dumpsys batterystats returned no output (${res.errorText()})")
        }
        val raw = BatteryParser.parse(res.out)
        val cap = raw.capacityMah?.takeIf { it > 0 }

        // merge duplicate uid lines
        class Acc(val first: UidPower) {
            var raw = 0.0
            var fg = 0L
            var bg = 0L
            var cpu = 0L
            val rawMah get() = raw
        }
        val merged = LinkedHashMap<String, Acc>()
        for (u in raw.uidPower) {
            val acc = merged.getOrPut(u.uid?.toString() ?: u.token) { Acc(u) }
            acc.raw += u.mah
            acc.fg += u.fgMs
            acc.bg += u.bgMs
            acc.cpu = maxOf(acc.cpu, u.cpuMs)
        }
        val accs = merged.values.toList()

        // LineageOS power_profile leaves cpu/gpu uncalibrated, so real drain is far above the per-app sum.
        // Spread the gap over every uid by active runtime weight.
        val rawSum = accs.sumOf { it.raw }
        val target = raw.actualLowMah ?: raw.dischargeMah
        val unattributed = if (target != null) (target - rawSum).coerceAtLeast(0.0) else 0.0
        fun weightOf(g: Acc): Double =
            (g.cpu.toDouble() * CPU_WEIGHT) + (g.fg.toDouble() * FG_WEIGHT) + (g.rawMah * RAW_WEIGHT)
        val weights = accs.map { weightOf(it) }
        val weightSum = weights.sum()

        val all = accs.mapIndexed { i, acc ->
            val share = if (weightSum > 0.0) unattributed * weights[i] / weightSum else 0.0
            val est = acc.raw + share
            val app = acc.first.uid?.let { resolver.forUid(it) } ?: resolver.unnamed("UID ${acc.first.token}")
            val pct = if (cap != null) est / cap * 100.0 else 0.0
            BatteryItem(app, acc.first.uid, acc.first.token, est, acc.raw, pct, acc.fg, acc.bg, acc.cpu)
        }

        val shown = if (cap == null) emptyList()
        else all.filter { it.percent >= MIN_PERCENT }.sortedByDescending { it.percent }

        return BatteryReport(
            capacityMah = cap,
            computedMah = raw.computedMah,
            actualLowMah = raw.actualLowMah,
            actualHighMah = raw.actualHighMah,
            dischargeMah = raw.dischargeMah,
            screenOnMah = raw.screenOnMah,
            screenOffMah = raw.screenOffMah,
            items = shown,
            hiddenCount = all.size - shown.size,
            diagnostics = raw.diagnostics +
                "\n--- repository ---\ncap=$cap target=$target rawSum=${"%.2f".format(rawSum)} " +
                "unattributed=${"%.2f".format(unattributed)} uids=${accs.size} shown=${shown.size}",
        )
    }

    suspend fun resetBattery(): ShellOutput = RootShell.run("dumpsys batterystats --reset")

    // ───────── network ─────────

    suspend fun loadNetwork(resolver: AppResolver): List<Connection> {
        val res = RootShell.run("ss -tunap")
        if (res.out.isEmpty()) {
            throw IllegalStateException("ss returned no output (${res.errorText()})")
        }
        val raw = NetworkParser.parse(res.out)

        // ss -p gives pid but not always uid, so map each pid to its owner uid in one root call
        val pidToUid = HashMap<Int, Int>()
        val pids = raw.filter { it.uid == null }.mapNotNull { it.pid }.distinct()
        if (pids.isNotEmpty()) {
            val cmd = "for p in ${pids.joinToString(" ")}; do echo \"\$p \$(stat -c %u /proc/\$p 2>/dev/null)\"; done"
            RootShell.run(cmd).out.forEach { line ->
                val parts = line.trim().split(' ')
                if (parts.size == 2) {
                    val pid = parts[0].toIntOrNull()
                    val uid = parts[1].toIntOrNull()
                    if (pid != null && uid != null) pidToUid[pid] = uid
                }
            }
        }

        return raw.map { r ->
            val uid = r.uid ?: r.pid?.let { pidToUid[it] }
            val procName = r.process
            val app = when {
                uid != null -> resolver.forUid(uid)
                procName != null -> resolver.forProcessName(procName)
                else -> resolver.unnamed("Unknown process")
            }
            Connection(r.proto.uppercase(), r.state, r.local, r.remote, app, procName, r.pid)
        }.sortedWith(compareBy({ it.app.label.lowercase(Locale.ROOT) }, { it.remote }))
    }

    // ───────── audit ─────────

    suspend fun loadAudit(resolver: AppResolver): AuditReport {
        val acc = RootShell.run("settings get secure enabled_accessibility_services")
        val nl = RootShell.run("settings get secure enabled_notification_listeners")
        val dp = RootShell.run("dumpsys device_policy")
        if (!acc.ok && acc.out.isEmpty()) throw IllegalStateException("accessibility query failed: ${acc.errorText()}")
        if (!nl.ok && nl.out.isEmpty()) throw IllegalStateException("notification listener query failed: ${nl.errorText()}")
        if (!dp.ok && dp.out.isEmpty()) throw IllegalStateException("device_policy query failed: ${dp.errorText()}")

        fun entries(hits: List<AuditHit>): List<AuditEntry> =
            hits.distinctBy { it.pkg to it.component }
                .map { AuditEntry(resolver.forPackage(it.pkg), it.pkg, it.component, it.role) }
                .sortedBy { it.app.label.lowercase(Locale.ROOT) }

        // one card row per admin package, with all of its roles joined
        val admins = AuditParser.parseDevicePolicy(dp.out)
            .groupBy { it.pkg }
            .map { (pkg, list) ->
                AuditHit(pkg, list.first().component, list.mapNotNull { it.role }.distinct().joinToString(", "))
            }

        return AuditReport(
            accessibility = entries(AuditParser.parseSettingsList(acc.out)),
            listeners = entries(AuditParser.parseSettingsList(nl.out)),
            admins = entries(admins),
        )
    }
}
