package dev.rootwatch.app.data

private fun String.num(): Double? = replace(",", "").trimEnd('.').toDoubleOrNull()

private fun indentOf(line: String): Int = line.length - line.trimStart().length

// ───────────────────────── battery ─────────────────────────

/**
 * fgMs is foreground time and bgMs is background plus foreground-service time (both from the UID line,
 * display only for bg). cpuMs is real kernel CPU time (user + system) from the per-UID detail section.
 */
data class UidPower(
    val token: String,
    val uid: Int?,
    val mah: Double,
    val fgMs: Long = 0L,
    val bgMs: Long = 0L,
    val cpuMs: Long = 0L,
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
    val diagnostics: String,
)

object BatteryParser {
    private val I = RegexOption.IGNORE_CASE
    private const val NUM = """[\d.,]+(?:[eE][+-]?\d+)?"""

    private val capacityRe = Regex("""(?<!battery\s)Capacity:\s*($NUM)""", I)
    private val computedRe = Regex("""Computed drain:\s*($NUM)""", I)
    private val actualRe = Regex("""actual drain:\s*($NUM)(?:\s*-\s*($NUM))?""", I)
    private val estCapRe = Regex("""Estimated battery capacity:\s*($NUM)""", I)
    private val dischargeRe = Regex("""^\s*Discharge:\s*($NUM)""", I)
    private val screenOnRe = Regex("""Screen on discharge:\s*($NUM)""", I)
    private val screenOffRe = Regex("""Screen off discharge:\s*($NUM)""", I)
    private val screenPowerRe = Regex("""^\s*screen:\s*($NUM)""", I)
    private val uidRe = Regex("""^\s*uid\s+(\S+?):\s*($NUM)""", I)
    private val bareUidRe = Regex("""^\s*(u\d+[ais]\d+):\s*($NUM)""", I)
    private val tokenRe = Regex("""u(\d+)([ais])(\d+)""")

    // per-UID detail section: "  u0a222:" / "  1000:" header, then "Total cpu time: u=12m 34s 567ms s=1m 23s 456ms"
    private val uidHeaderRe = Regex("""^\s*(?:uid\s+)?(u\d+[ais]\d+|\d+):\s*$""", I)
    private val totalCpuRe = Regex("""Total cpu time:\s*u=(.*?)\s+s=(.*)$""", I)
    private val procCpuRe = Regex("""\bCPU:\s*(.+?)\s+usr\s*\+\s*(.+?)\s+krn""", I)

    // markers on a UID line, e.g. "fg: 1.2 ( 1h 2m 3s )  bg: 0.3 ( 40s )  fgs: 0 ( 5s )"
    private val stateRe = Regex("""\b(fgs|fg|bg|cached)\s*:""", I)
    private val parenRe = Regex("""\(([^)]*)\)""")
    private val durationRe = Regex("""(\d+(?:\.\d+)?)\s*(ms|d|h|m|s)(?![A-Za-z])""")

    private class Block(val headerIndent: Int, val headerIdx: Int) {
        var capacity: Double? = null
        var computed: Double? = null
        var actualLow: Double? = null
        var actualHigh: Double? = null
        var screenPower: Double? = null
        val uids = ArrayList<UidPower>()
    }

    private fun matchUid(line: String): UidPower? {
        val m = uidRe.find(line) ?: bareUidRe.find(line) ?: return null
        val mah = m.groupValues[2].num() ?: return null
        val token = m.groupValues[1]
        val (fg, bg) = parseActiveTimes(line)
        return UidPower(token, parseUidToken(token), mah, fg, bg)
    }

    fun parse(lines: List<String>): RawBattery {
        var estCap: Double? = null
        var discharge: Double? = null
        var screenOn: Double? = null
        var screenOff: Double? = null

        val blocks = ArrayList<Block>()
        var cur: Block? = null

        for ((idx, line) in lines.withIndex()) {
            if (line.isBlank()) continue
            val indent = indentOf(line)
            val isHeader = line.contains("Estimated power use (mAh)", ignoreCase = true)

            // a block ends at a shallower line, or at a same-level "Section:" header.
            // UID lines at the same indent as the header still belong to it.
            val open = cur
            if (open != null) {
                val sectionEnd = indent < open.headerIndent ||
                    (indent <= open.headerIndent && line.trim().endsWith(":"))
                if (sectionEnd || isHeader) cur = null
            }
            if (isHeader) {
                val b = Block(indent, idx)
                blocks += b
                cur = b
                continue
            }

            if (estCap == null) estCapRe.find(line)?.let { estCap = it.groupValues[1].num() }
            if (discharge == null) dischargeRe.find(line)?.let { discharge = it.groupValues[1].num() }
            if (screenOn == null) screenOnRe.find(line)?.let { screenOn = it.groupValues[1].num() }
            if (screenOff == null) screenOffRe.find(line)?.let { screenOff = it.groupValues[1].num() }

            val b = cur ?: continue
            if (b.capacity == null) capacityRe.find(line)?.let { b.capacity = it.groupValues[1].num() }
            if (b.computed == null) computedRe.find(line)?.let { b.computed = it.groupValues[1].num() }
            if (b.actualLow == null) actualRe.find(line)?.let { m ->
                b.actualLow = m.groupValues[1].num()
                b.actualHigh = m.groupValues[2].takeIf { it.isNotEmpty() }?.num()
            }
            if (b.screenPower == null) screenPowerRe.find(line)?.let { b.screenPower = it.groupValues[1].num() }
            matchUid(line)?.let { b.uids += it }
        }

        // prefer a block that has both the Capacity line and UID lines, else whichever has the most UIDs
        val chosen = blocks.filter { it.capacity != null && it.uids.isNotEmpty() }.maxByOrNull { it.uids.size }
            ?: blocks.maxByOrNull { it.uids.size }
        val capBlock = chosen?.takeIf { it.capacity != null } ?: blocks.firstOrNull { it.capacity != null }

        var source = "block"
        var uids: List<UidPower> = chosen?.uids.orEmpty()
        if (uids.isEmpty()) {
            // last resort: any "UID x: <number>" line anywhere, keeping the largest value per token
            val best = LinkedHashMap<String, UidPower>()
            for (line in lines) {
                val u = matchUid(line) ?: continue
                val prev = best[u.token]
                if (prev == null || u.mah > prev.mah) best[u.token] = u
            }
            uids = best.values.toList()
            source = if (uids.isEmpty()) "none" else "global-fallback"
        }

        // real kernel cpu time per uid, taken from the detail section outside the power block
        val cpuByKey = parseCpuTimes(lines)
        uids = uids.map { u -> u.copy(cpuMs = cpuByKey[u.uid?.toString() ?: u.token] ?: 0L) }

        val screenPower = chosen?.screenPower ?: blocks.firstNotNullOfOrNull { it.screenPower }
        val diag = buildDiagnostics(
            lines, blocks.map { it.headerIdx }, chosen?.headerIdx, source, uids.size, capBlock,
            cpuByKey.size, uids.count { it.cpuMs > 0 },
        )

        return RawBattery(
            capacityMah = capBlock?.capacity ?: estCap,
            computedMah = capBlock?.computed,
            actualLowMah = capBlock?.actualLow,
            actualHighMah = capBlock?.actualHigh,
            dischargeMah = discharge,
            screenOnMah = screenOn ?: screenPower,
            screenOffMah = screenOff,
            uidPower = uids,
            diagnostics = diag,
        )
    }

    private fun buildDiagnostics(
        lines: List<String>,
        headers: List<Int>,
        chosenHeader: Int?,
        source: String,
        uidCount: Int,
        capBlock: Block?,
        cpuUids: Int,
        cpuMatched: Int,
    ): String {
        fun clip(l: String) = if (l.length > 150) l.take(150) + "…" else l
        val sb = StringBuilder()
        sb.append("lines=").append(lines.size)
            .append(" powerBlocks=").append(headers.size)
            .append(" uidLines=").append(uidCount)
            .append(" source=").append(source)
            .append(" capacity=").append(capBlock?.capacity)
            .append(" computed=").append(capBlock?.computed)
            .append(" actual=").append(capBlock?.actualLow)
            .append(" cpuUids=").append(cpuUids)
            .append(" cpuMatched=").append(cpuMatched).append('\n')
        val start = chosenHeader ?: headers.firstOrNull()
        if (start != null) {
            sb.append("--- first lines of the power block ---\n")
            for (i in start until minOf(lines.size, start + 25)) sb.append(clip(lines[i])).append('\n')
        } else {
            sb.append("--- no 'Estimated power use (mAh)' header found ---\n")
        }
        if (uidCount == 0) {
            sb.append("--- lines starting with uid ---\n")
            lines.filter { it.trimStart().startsWith("uid", ignoreCase = true) }
                .take(10).forEach { sb.append(clip(it)).append('\n') }
        }
        return sb.toString().trimEnd()
    }

    /**
     * Walks the per-UID detail section and returns total cpu ms (user + system) keyed like the
     * repository merges uids (numeric uid string, or the raw token when it cannot be converted).
     * "Total cpu time: u=.. s=.." wins. If a uid has none, its "Proc ...: CPU: .. usr + .. krn" lines are summed.
     */
    fun parseCpuTimes(lines: List<String>): Map<String, Long> {
        val total = HashMap<String, Long>()
        val procSum = HashMap<String, Long>()
        var key: String? = null
        var headerIndent = 0

        for (line in lines) {
            if (line.isBlank()) continue
            val indent = indentOf(line)
            val h = uidHeaderRe.find(line)
            if (h != null) {
                val token = h.groupValues[1]
                key = parseUidToken(token)?.toString() ?: token
                headerIndent = indent
                continue
            }
            val k = key ?: continue
            if (indent <= headerIndent) { key = null; continue }

            totalCpuRe.find(line)?.let { m ->
                val ms = parseDurationMs(m.groupValues[1]) + parseDurationMs(m.groupValues[2])
                // keep the largest if a uid shows up in more than one section
                if (ms > (total[k] ?: 0L)) total[k] = ms
                return@let
            }
            procCpuRe.find(line)?.let { m ->
                val ms = parseDurationMs(m.groupValues[1]) + parseDurationMs(m.groupValues[2])
                procSum[k] = (procSum[k] ?: 0L) + ms
            }
        }

        val out = HashMap<String, Long>()
        for (k in total.keys + procSum.keys) {
            val t = total[k] ?: 0L
            out[k] = if (t > 0L) t else (procSum[k] ?: 0L)
        }
        return out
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
