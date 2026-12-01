package dev.rootwatch.app.data

private fun String.num(): Double? = replace(",", "").trimEnd('.').toDoubleOrNull()

private fun indentOf(line: String): Int = line.length - line.trimStart().length

// ───────────────────────── battery ─────────────────────────

/** fgMs is foreground time, bgMs is background plus foreground-service time, all from the UID line. */
data class UidPower(
    val token: String,
    val uid: Int?,
    val mah: Double,
    val fgMs: Long = 0L,
    val bgMs: Long = 0L,
)

data class RawBattery(
    val capacityMah: Double?,
    val computedMah: Double?,
    val actualLowMah: Double?,
    val actualHighMah: Double?,
    val dischargeMah: Double?,
    val screenOnMah: Double?,
    val screenOffMah: Double?,
    val uidPower: List<UidPower>,
)

object BatteryParser {
    private val I = RegexOption.IGNORE_CASE
    private val capRe = Regex(
        """Capacity:\s*([\d.,]+)\s*,\s*Computed drain:\s*([\d.,]+)\s*,\s*actual drain:\s*([\d.,]+)(?:\s*-\s*([\d.,]+))?""", I,
    )
    private val estCapRe = Regex("""Estimated battery capacity:\s*([\d.,]+)""", I)
    private val dischargeRe = Regex("""^\s*Discharge:\s*([\d.,]+)""", I)
    private val screenOnRe = Regex("""Screen on discharge:\s*([\d.,]+)""", I)
    private val screenOffRe = Regex("""Screen off discharge:\s*([\d.,]+)""", I)
    private val screenPowerRe = Regex("""^\s*screen:\s*([\d.,]+)""", I)
    private val uidRe = Regex("""^\s*uid\s+(\S+?):\s*([\d.,]+)""", I)
    private val tokenRe = Regex("""u(\d+)([ais])(\d+)""")

    // markers on a UID line, e.g. "fg: 1.2 ( 1h 2m 3s )  bg: 0.3 ( 40s )  fgs: 0 ( 5s )"
    private val stateRe = Regex("""\b(fgs|fg|bg|cached)\s*:""", I)
    private val parenRe = Regex("""\(([^)]*)\)""")
    private val durationRe = Regex("""(\d+(?:\.\d+)?)\s*(ms|d|h|m|s)(?![A-Za-z])""")

    fun parse(lines: List<String>): RawBattery {
        var blockCap: Double? = null
        var estCap: Double? = null
        var computed: Double? = null
        var actualLow: Double? = null
        var actualHigh: Double? = null
        var discharge: Double? = null
        var screenOn: Double? = null
        var screenOff: Double? = null
        var screenPower: Double? = null
        val uids = ArrayList<UidPower>()

        var inPower = false
        var headerIndent = 0
        var blocks = 0

        for (line in lines) {
            if (line.isBlank()) continue
            val indent = indentOf(line)
            if (inPower && indent <= headerIndent) inPower = false
            if (!inPower && line.contains("Estimated power use (mAh)", ignoreCase = true)) {
                inPower = true
                headerIndent = indent
                blocks++
                continue
            }

            // Capacity / Computed drain / actual drain only count inside the first power block
            if (inPower && blocks == 1 && blockCap == null) {
                capRe.find(line)?.let { m ->
                    blockCap = m.groupValues[1].num()
                    computed = m.groupValues[2].num()
                    actualLow = m.groupValues[3].num()
                    actualHigh = m.groupValues[4].takeIf { it.isNotEmpty() }?.num()
                }
            }

            // separate fallback so an early "Estimated battery capacity" line cannot block the block match
            if (estCap == null) estCapRe.find(line)?.let { estCap = it.groupValues[1].num() }
            if (discharge == null) dischargeRe.find(line)?.let { discharge = it.groupValues[1].num() }
            if (screenOn == null) screenOnRe.find(line)?.let { screenOn = it.groupValues[1].num() }
            if (screenOff == null) screenOffRe.find(line)?.let { screenOff = it.groupValues[1].num() }

            if (inPower && blocks == 1) {
                if (screenPower == null) screenPowerRe.find(line)?.let { screenPower = it.groupValues[1].num() }
                uidRe.find(line)?.let { m ->
                    val mah = m.groupValues[2].num()
                    if (mah != null) {
                        val token = m.groupValues[1]
                        val (fg, bg) = parseActiveTimes(line)
                        uids += UidPower(token, parseUidToken(token), mah, fg, bg)
                    }
                }
            }
        }

        // some builds only report the screen figure inside the power block
        if (screenOn == null) screenOn = screenPower

        return RawBattery(blockCap ?: estCap, computed, actualLow, actualHigh, discharge, screenOn, screenOff, uids)
    }

    /**
     * Returns (fgMs, bgMs) for a UID line. fg: uses the duration inside its parentheses,
     * bg: and fgs: durations are summed into the background figure.
     */
    fun parseActiveTimes(line: String): Pair<Long, Long> {
        val markers = stateRe.findAll(line).toList()
        var fg = 0L
        var bg = 0L
        for ((i, m) in markers.withIndex()) {
            val end = if (i + 1 < markers.size) markers[i + 1].range.first else line.length
            val segment = line.substring(m.range.last + 1, end)
            val inside = parenRe.find(segment)?.groupValues?.get(1) ?: continue
            val ms = parseDurationMs(inside)
            when (m.groupValues[1].lowercase()) {
                "fg" -> fg += ms
                "bg", "fgs" -> bg += ms
            }
        }
        return fg to bg
    }

    /** "1h 2m 3s 400ms" -> milliseconds */
    fun parseDurationMs(text: String): Long {
        var total = 0.0
        for (m in durationRe.findAll(text)) {
            val v = m.groupValues[1].toDoubleOrNull() ?: continue
            total += v * when (m.groupValues[2]) {
                "d" -> 86_400_000.0
                "h" -> 3_600_000.0
                "m" -> 60_000.0
                "s" -> 1_000.0
                else -> 1.0
            }
        }
        return total.toLong()
    }

    /** "u0a123" -> 10123, "u10a5" -> 1010005, "1000" -> 1000 */
    fun parseUidToken(token: String): Int? {
        token.toIntOrNull()?.let { return it }
        val m = tokenRe.matchEntire(token) ?: return null
        val user = m.groupValues[1].toIntOrNull() ?: return null
        val n = m.groupValues[3].toIntOrNull() ?: return null
        val appId = when (m.groupValues[2]) {
            "a" -> 10000 + n
            "i" -> 99000 + n
            else -> n
        }
        return user * 100000 + appId
    }
}

// ───────────────────────── network ─────────────────────────

data class RawConn(
    val proto: String,
    val state: String,
    val local: String,
    val remote: String,
    val process: String?,
    val pid: Int?,
    val uid: Int?,
)

object NetworkParser {
    private val ws = Regex("\\s+")
    private val procRe = Regex("""\(\("([^"]*)",pid=(\d+)""")
    private val uidRe = Regex("""\buid:(\d+)""")

    fun parse(lines: List<String>): List<RawConn> = lines.mapNotNull { parseLine(it) }

    fun parseLine(line: String): RawConn? {
        val t = line.trim().split(ws)
        if (t.size < 6) return null
        val proto = t[0].lowercase()
        if (!proto.startsWith("tcp") && !proto.startsWith("udp")) return null
        val state = t[1].uppercase()
        if (state != "ESTAB" && !state.startsWith("SYN")) return null
        val p = procRe.find(line)
        return RawConn(
            proto = proto,
            state = state,
            local = t[4],
            remote = t[5],
            process = p?.groupValues?.get(1),
            pid = p?.groupValues?.get(2)?.toIntOrNull(),
            uid = uidRe.find(line)?.groupValues?.get(1)?.toIntOrNull(),
        )
    }
}

// ───────────────────────── audit ─────────────────────────

data class AuditHit(val pkg: String, val component: String?, val role: String?)

object AuditParser {
    private val adminEntryRe = Regex("""^([A-Za-z0-9_.]+)/([A-Za-z0-9_.$]+):$""")
    private val componentInfoRe = Regex("""ComponentInfo\{([^/}]+)/([^}]*)\}""")

    /** Parses "pkg/cls:pkg2/cls2" or "null" from `settings get secure ...` */
    fun parseSettingsList(lines: List<String>): List<AuditHit> {
        val raw = lines.filter { it.isNotBlank() }.joinToString(":").trim()
        if (raw.isEmpty() || raw.equals("null", ignoreCase = true)) return emptyList()
        return raw.split(':')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { c ->
                val pkg = c.substringBefore('/')
                val cls = c.substringAfter('/', "").ifEmpty { null }
                AuditHit(pkg, cls, null)
            }
    }

    /** Pulls device admins, device owner and profile owner out of `dumpsys device_policy`. */
    fun parseDevicePolicy(lines: List<String>): List<AuditHit> {
        val hits = ArrayList<AuditHit>()
        var mode = 0 // 0 none, 1 enabled admins, 2 device owner, 3 profile owner
        var sectionIndent = 0

        for (line in lines) {
            if (line.isBlank()) continue
            val indent = indentOf(line)
            val t = line.trim()
            if (mode != 0 && indent <= sectionIndent) mode = 0

            if (mode == 0) {
                if (t.endsWith(":")) {
                    val newMode = when {
                        t.startsWith("Enabled Device Admins", ignoreCase = true) -> 1
                        t.startsWith("Device Owner", ignoreCase = true) -> 2
                        t.startsWith("Profile Owner", ignoreCase = true) -> 3
                        else -> 0
                    }
                    if (newMode != 0) {
                        mode = newMode
                        sectionIndent = indent
                    }
                }
                continue
            }

            when (mode) {
                1 -> {
                    val m = adminEntryRe.matchEntire(t)
                    if (m != null) {
                        hits += AuditHit(m.groupValues[1], m.groupValues[2], "Device admin")
                    } else if (t.endsWith(":") || t.endsWith("}")) {
                        componentInfoRe.find(t)?.let {
                            hits += AuditHit(it.groupValues[1], it.groupValues[2], "Device admin")
                        }
                    }
                }
                2, 3 -> componentInfoRe.find(t)?.let {
                    val role = if (mode == 2) "Device owner" else "Profile owner"
                    hits += AuditHit(it.groupValues[1], it.groupValues[2], role)
                }
            }
        }
        return hits
    }
}
