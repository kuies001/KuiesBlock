package tw.kuies.block.filter

/** Why the rule-hit period restarted, so the UI can say what changed instead of hiding it. */
enum class RuleHitResetReason {
    NONE,
    FIRST_SNAPSHOT,
    RULES_UPDATED,
    RULES_REMOVED,
    RULES_ADDED,
    MODE_SWITCHED,
    SOURCE_CHANGED,
    RETENTION_EXPIRED
}

/** Per-list aggregate only: a safe display name and two counters, never a rule or a domain. */
data class RuleHitSourceCount(
    val id: String,
    val displayName: String,
    val attributed: Int = 0,
    val coMatched: Int = 0
)

/**
 * Local rule-hit statistics for the current list set.
 *
 * Counting rules:
 *  * [totalBlocks] counts each local block decision exactly once, even when several lists matched.
 *  * [overlapBlocks] counts how many of those events matched two or more block sources (or a manual
 *    rule plus a list).
 *  * Each list gets an *attributed* hit when it is the first matching source in the published
 *    order, and a *co-matched* hit when it matched but another earlier source was attributed.
 *  * [manualAttributedBlocks] is separate: the published snapshot no longer includes the legacy
 *    manual rules, so this stays 0 unless a future version explicitly publishes them again.
 *  * Upstream AdGuard Home blocks and ordinary NXDOMAIN answers are indistinguishable here and are
 *    never counted as local hits.
 *
 * Only these aggregates are persisted; no query name ever reaches this type's storage format.
 */
data class RuleHitStatsData(
    val periodStartMillis: Long = 0L,
    val resetReason: RuleHitResetReason = RuleHitResetReason.NONE,
    val modeSignature: String = "",
    val sourceSignature: String = "",
    val snapshotVersion: Long = 0L,
    val sources: List<RuleHitSourceCount> = emptyList(),
    val totalBlocks: Int = 0,
    val overlapBlocks: Int = 0,
    val manualAttributedBlocks: Int = 0,
    val localAllowHits: Int = 0,
    val updatedAtMillis: Long = 0L
) {
    val hasData: Boolean get() = totalBlocks > 0 || localAllowHits > 0

    val manualRuleCountNote: Boolean get() = manualAttributedBlocks > 0
}

object RuleHitStatsPolicy {

    private const val MANUAL_BLOCK_ID = "manual_block"
    private const val MAX_SOURCES = 16
    private const val MAX_ENCODED_LENGTH = 16_384

    /** Rule-hit aggregates are bounded to this period and then restart from zero. */
    const val RETENTION_MILLIS = 30L * 24 * 60 * 60 * 1000L

    /** Computed once per published snapshot; [FilterSnapshot.ruleHitSignature] caches the result. */
    fun sourceSignatureFor(sources: List<FilterSourceRules>): String =
        sources.take(MAX_SOURCES).joinToString(";") { source ->
            "${clean(source.id)}|${source.blocked.size}|${fingerprint(source.blocked)}|" +
                "${source.allowed.size}|${fingerprint(source.allowed)}|${clean(source.displayName)}"
        }

    fun sourceSignature(snapshot: FilterSnapshot): String = snapshot.ruleHitSignature

    /**
     * Order-independent content fingerprint of a sorted set, computed once at publish time (never on
     * the query path). It lets a same-sized list content change be recognised as an update.
     */
    private fun fingerprint(set: DomainSet): Long {
        var hash = 1_125_899_906_842_597L
        for (domain in set) {
            hash = 31L * hash + domain.hashCode()
        }
        return hash
    }

    /**
     * Keeps the counters when the published list set is the same, and restarts them with an
     * explicit reason when a list was updated, removed, added, renamed or the mode switched.
     * An initial empty snapshot (version 0, before the coordinator has published anything) is
     * ignored so a cold process start cannot wipe the stored period.
     */
    fun onSnapshotPublished(
        data: RuleHitStatsData,
        snapshot: FilterSnapshot,
        nowMillis: Long
    ): RuleHitStatsData {
        if (snapshot.version == 0L) return data
        // A delayed callback/result about an older snapshot must never roll the period back.
        if (data.snapshotVersion > 0L && snapshot.version < data.snapshotVersion) return data
        if (data.periodStartMillis > 0L &&
            nowMillis - data.periodStartMillis > RETENTION_MILLIS
        ) {
            return reset(data, snapshot, nowMillis, RuleHitResetReason.RETENTION_EXPIRED)
        }
        val newSignature = snapshot.ruleHitSignature
        val newMode = snapshot.modeSignature
        if (newSignature.isEmpty()) {
            // Published snapshot really has no contributing list now.
            if (data.sourceSignature.isNotEmpty()) {
                return reset(data, snapshot, nowMillis, RuleHitResetReason.RULES_REMOVED)
            }
            return data.copy(snapshotVersion = snapshot.version, updatedAtMillis = nowMillis)
        }
        if (data.sourceSignature.isEmpty()) {
            return reset(data, snapshot, nowMillis, RuleHitResetReason.FIRST_SNAPSHOT)
        }
        if (data.sourceSignature == newSignature && data.modeSignature == newMode) {
            return data.copy(
                sources = syncSources(data.sources, snapshot),
                snapshotVersion = snapshot.version,
                updatedAtMillis = nowMillis
            )
        }
        return reset(data, snapshot, nowMillis, classify(data, newSignature, newMode))
    }

    /** Records one local block exactly once, with explainable attribution and overlap counters. */
    fun recordBlock(
        data: RuleHitStatsData,
        snapshot: FilterSnapshot,
        domain: String,
        nowMillis: Long
    ): RuleHitStatsData {
        // Ignore a query that was decided against an already-replaced snapshot.
        if (data.snapshotVersion > 0L && snapshot.version < data.snapshotVersion) return data
        val synced = onSnapshotPublished(data, snapshot, nowMillis)
        val attribution = snapshot.attribute(domain)
        if (attribution.decision != FilterDecision.BLOCK) return synced

        val matched = attribution.matchedBlockSourceIds
        val attributedId = attribution.attributedSourceId
        val manualAttributed = attribution.manualMatched && attributedId == MANUAL_BLOCK_ID
        val sourceAttributed = attributedId != null && attributedId != MANUAL_BLOCK_ID
        val matchedAll = (if (manualAttributed) 1 else 0) + matched.size
        val updatedSources = synced.sources.map { row ->
            when {
                sourceAttributed && row.id == attributedId ->
                    row.copy(attributed = increment(row.attributed))
                row.id in matched ->
                    row.copy(coMatched = increment(row.coMatched))
                else -> row
            }
        }
        return synced.copy(
            sources = updatedSources,
            totalBlocks = increment(synced.totalBlocks),
            overlapBlocks = if (matchedAll >= 2) increment(synced.overlapBlocks) else synced.overlapBlocks,
            manualAttributedBlocks = if (manualAttributed) {
                increment(synced.manualAttributedBlocks)
            } else {
                synced.manualAttributedBlocks
            },
            updatedAtMillis = nowMillis
        )
    }

    /** A local allow rule matched and the query still went upstream; never a block. */
    fun recordAllow(
        data: RuleHitStatsData,
        snapshot: FilterSnapshot,
        domain: String,
        nowMillis: Long
    ): RuleHitStatsData {
        if (data.snapshotVersion > 0L && snapshot.version < data.snapshotVersion) return data
        val synced = onSnapshotPublished(data, snapshot, nowMillis)
        val attribution = snapshot.attribute(domain)
        if (attribution.decision != FilterDecision.ALLOW) return synced
        return synced.copy(
            localAllowHits = increment(synced.localAllowHits),
            updatedAtMillis = nowMillis
        )
    }

    private fun classify(
        data: RuleHitStatsData,
        newSignature: String,
        newMode: String
    ): RuleHitResetReason {
        if (data.modeSignature != newMode) return RuleHitResetReason.MODE_SWITCHED
        val previous = parseSignature(data.sourceSignature)
        val next = parseSignature(newSignature)
        if (previous.keys.any { it !in next.keys }) return RuleHitResetReason.RULES_REMOVED
        if (next.keys.any { it !in previous.keys }) return RuleHitResetReason.RULES_ADDED
        val sizesChanged = previous.any { (id, old) ->
            val current = next[id]
            current != null && (
                current.blocks != old.blocks ||
                    current.blockHash != old.blockHash ||
                    current.allows != old.allows ||
                    current.allowHash != old.allowHash
                )
        }
        if (sizesChanged) return RuleHitResetReason.RULES_UPDATED
        return RuleHitResetReason.SOURCE_CHANGED
    }

    private fun reset(
        data: RuleHitStatsData,
        snapshot: FilterSnapshot,
        nowMillis: Long,
        reason: RuleHitResetReason
    ): RuleHitStatsData = RuleHitStatsData(
        periodStartMillis = nowMillis,
        resetReason = reason,
        modeSignature = snapshot.modeSignature,
        sourceSignature = snapshot.ruleHitSignature,
        snapshotVersion = snapshot.version,
        sources = snapshot.sources.take(MAX_SOURCES).map {
            RuleHitSourceCount(id = it.id, displayName = it.displayName)
        },
        updatedAtMillis = nowMillis
    )

    private fun syncSources(
        existing: List<RuleHitSourceCount>,
        snapshot: FilterSnapshot
    ): List<RuleHitSourceCount> {
        val byId = existing.associateBy { it.id }
        return snapshot.sources.take(MAX_SOURCES).map { source ->
            val old = byId[source.id]
            RuleHitSourceCount(
                id = source.id,
                displayName = source.displayName,
                attributed = old?.attributed ?: 0,
                coMatched = old?.coMatched ?: 0
            )
        }
    }

    private data class SignatureEntry(
        val blocks: Int,
        val blockHash: Long,
        val allows: Int,
        val allowHash: Long,
        val name: String
    )

    private fun parseSignature(signature: String): Map<String, SignatureEntry> {
        val result = LinkedHashMap<String, SignatureEntry>()
        for (token in signature.split(";")) {
            val fields = token.split("|")
            if (fields.size < 6) continue
            val blocks = fields[1].toIntOrNull() ?: continue
            val blockHash = fields[2].toLongOrNull() ?: continue
            val allows = fields[3].toIntOrNull() ?: continue
            val allowHash = fields[4].toLongOrNull() ?: continue
            result[fields[0]] = SignatureEntry(
                blocks = blocks,
                blockHash = blockHash,
                allows = allows,
                allowHash = allowHash,
                name = fields.subList(5, fields.size).joinToString("|")
            )
        }
        return result
    }

    /** Line-oriented, XML-safe, bounded encoding. Never contains a query domain. */
    fun encode(data: RuleHitStatsData): String = buildString {
        appendLine("v1")
        appendLine(data.periodStartMillis.toString())
        appendLine(data.resetReason.name)
        appendLine(data.snapshotVersion.toString())
        appendLine(data.updatedAtMillis.toString())
        appendLine(data.totalBlocks.toString())
        appendLine(data.overlapBlocks.toString())
        appendLine(data.manualAttributedBlocks.toString())
        appendLine(data.localAllowHits.toString())
        appendLine(singleLine(data.modeSignature))
        appendLine(singleLine(data.sourceSignature))
        for (source in data.sources.take(MAX_SOURCES)) {
            appendLine(
                listOf(
                    clean(source.id),
                    clean(source.displayName),
                    source.attributed.toString(),
                    source.coMatched.toString()
                ).joinToString("\t")
            )
        }
    }

    fun decode(encoded: String?): RuleHitStatsData {
        if (encoded.isNullOrBlank() || encoded.length > MAX_ENCODED_LENGTH) return RuleHitStatsData()
        val lines = encoded.split("\n")
        if (lines.size < 11 || lines[0] != "v1") return RuleHitStatsData()
        val periodStart = lines[1].toLongOrNull() ?: return RuleHitStatsData()
        val reason = RuleHitResetReason.entries.firstOrNull { it.name == lines[2] }
            ?: RuleHitResetReason.NONE
        val snapshotVersion = lines[3].toLongOrNull() ?: return RuleHitStatsData()
        val updatedAt = lines[4].toLongOrNull() ?: return RuleHitStatsData()
        val total = lines[5].toIntOrNull()?.takeIf { it >= 0 } ?: return RuleHitStatsData()
        val overlap = lines[6].toIntOrNull()?.takeIf { it >= 0 } ?: return RuleHitStatsData()
        val manual = lines[7].toIntOrNull()?.takeIf { it >= 0 } ?: return RuleHitStatsData()
        val allowHits = lines[8].toIntOrNull()?.takeIf { it >= 0 } ?: return RuleHitStatsData()
        val modeSignature = lines[9]
        val sourceSignature = lines[10]
        val sources = ArrayList<RuleHitSourceCount>()
        for (line in lines.drop(11)) {
            if (line.isBlank()) continue
            val fields = line.split("\t")
            if (fields.size != 4) continue
            val attributed = fields[2].toIntOrNull()?.takeIf { it >= 0 } ?: continue
            val coMatched = fields[3].toIntOrNull()?.takeIf { it >= 0 } ?: continue
            sources += RuleHitSourceCount(
                id = fields[0],
                displayName = fields[1],
                attributed = attributed,
                coMatched = coMatched
            )
            if (sources.size >= MAX_SOURCES) break
        }
        return RuleHitStatsData(
            periodStartMillis = periodStart,
            resetReason = reason,
            modeSignature = modeSignature,
            sourceSignature = sourceSignature,
            snapshotVersion = snapshotVersion,
            sources = sources,
            totalBlocks = total,
            overlapBlocks = overlap,
            manualAttributedBlocks = manual,
            localAllowHits = allowHits,
            updatedAtMillis = updatedAt
        )
    }

    private fun singleLine(value: String): String =
        value.replace('\n', ' ').replace('\r', ' ')

    private fun clean(value: String): String =
        value.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').replace(';', ' ').replace('|', ' ')

    private fun increment(value: Int): Int = if (value == Int.MAX_VALUE) value else value + 1
}
