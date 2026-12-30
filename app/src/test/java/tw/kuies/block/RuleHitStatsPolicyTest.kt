package tw.kuies.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.kuies.block.filter.DomainSet
import tw.kuies.block.filter.FilterDecision
import tw.kuies.block.filter.FilterSnapshot
import tw.kuies.block.filter.FilterSourceRules
import tw.kuies.block.filter.ManualRule
import tw.kuies.block.filter.RuleHitResetReason
import tw.kuies.block.filter.RuleHitStatsData
import tw.kuies.block.filter.RuleHitStatsPolicy

class RuleHitStatsPolicyTest {

    private val now = 1_800_000_000_000L

    private fun source(
        id: String,
        name: String,
        blocked: List<String> = emptyList(),
        allowed: List<String> = emptyList()
    ) = FilterSourceRules(
        id = id,
        displayName = name,
        builtIn = true,
        blocked = DomainSet.ofNormalised(blocked),
        allowed = DomainSet.ofNormalised(allowed)
    )

    private fun snapshot(
        sources: List<FilterSourceRules>,
        version: Long = 1L,
        mode: String = "standard|standard|hagezi.normal",
        manualBlock: List<ManualRule> = emptyList()
    ): FilterSnapshot {
        val blocked = sources.flatMap { it.blocked.toList() } + manualBlock.map { it.domain }
        val allowed = sources.flatMap { it.allowed.toList() }
        return FilterSnapshot.build(
            manualBlock = manualBlock,
            subscriptionBlock = DomainSet.ofNormalised(blocked),
            subscriptionAllow = DomainSet.ofNormalised(allowed),
            version = version,
            sources = sources,
            modeSignature = mode
        )
    }

    private val listA = source("list.a", "清單 A", blocked = listOf("ads.example", "track.example"))
    private val listB = source("list.b", "清單 B", blocked = listOf("ads.example", "other.example"))

    @Test
    fun attributionUsesPublishedOrderAndListsEveryCoMatchingSource() {
        val snap = snapshot(listOf(listA, listB))
        val attribution = snap.attribute("ads.example")
        assertEquals(FilterDecision.BLOCK, attribution.decision)
        assertEquals("list.a", attribution.attributedSourceId)
        assertEquals("清單 A", attribution.attributedSourceName)
        assertEquals(listOf("list.a", "list.b"), attribution.matchedBlockSourceIds)

        // Only list B matches this one.
        val single = snap.attribute("other.example")
        assertEquals("list.b", single.attributedSourceId)
        assertEquals(listOf("list.b"), single.matchedBlockSourceIds)
    }

    @Test
    fun oneBlockEventIsCountedOnceWithAttributionAndCoMatchSplit() {
        val snap = snapshot(listOf(listA, listB))
        var data = RuleHitStatsPolicy.onSnapshotPublished(RuleHitStatsData(), snap, now)
        assertEquals(RuleHitResetReason.FIRST_SNAPSHOT, data.resetReason)
        assertEquals(now, data.periodStartMillis)

        data = RuleHitStatsPolicy.recordBlock(data, snap, "ads.example", now + 1)
        data = RuleHitStatsPolicy.recordBlock(data, snap, "ads.example", now + 2)
        data = RuleHitStatsPolicy.recordBlock(data, snap, "track.example", now + 3)

        assertEquals(3, data.totalBlocks)
        assertEquals(2, data.overlapBlocks)
        val a = data.sources.first { it.id == "list.a" }
        val b = data.sources.first { it.id == "list.b" }
        assertEquals(3, a.attributed)
        assertEquals(0, a.coMatched)
        assertEquals(0, b.attributed)
        assertEquals(2, b.coMatched)
        assertFalse(data.hasData.not())
    }

    @Test
    fun nonMatchingAndUnblockedQueriesChangeNothing() {
        val snap = snapshot(listOf(listA))
        val base = RuleHitStatsPolicy.onSnapshotPublished(RuleHitStatsData(), snap, now)
        val unchanged = RuleHitStatsPolicy.recordBlock(base, snap, "safe.example", now + 1)
        assertEquals(0, unchanged.totalBlocks)
        assertEquals(0, unchanged.sources.sumOf { it.attributed + it.coMatched })
    }

    @Test
    fun localAllowHitsAreCountedSeparatelyAndRequireAnAllowMatch() {
        val allowList = source("list.allow", "允許清單", allowed = listOf("ok.example"))
        val snap = snapshot(listOf(allowList))
        var data = RuleHitStatsPolicy.onSnapshotPublished(RuleHitStatsData(), snap, now)
        data = RuleHitStatsPolicy.recordAllow(data, snap, "ok.example", now + 1)
        data = RuleHitStatsPolicy.recordAllow(data, snap, "not-allowed.example", now + 2)
        assertEquals(1, data.localAllowHits)
        assertEquals(0, data.totalBlocks)
        assertEquals("list.allow", snap.attribute("ok.example").attributedSourceId)
    }

    @Test
    fun manualRulesAreAttributedAndCoMatchListsAreStillCountedAsOverlap() {
        val snap = snapshot(
            sources = listOf(source("list.a", "清單 A", blocked = listOf("manual.example"))),
            manualBlock = listOf(ManualRule("manual.example"))
        )
        var data = RuleHitStatsPolicy.onSnapshotPublished(RuleHitStatsData(), snap, now)
        data = RuleHitStatsPolicy.recordBlock(data, snap, "manual.example", now + 1)
        assertEquals(1, data.totalBlocks)
        assertEquals(1, data.overlapBlocks)
        assertEquals(1, data.manualAttributedBlocks)
        assertEquals(0, data.sources.single().attributed)
        assertEquals(1, data.sources.single().coMatched)
        assertTrue(data.manualRuleCountNote)
    }

    @Test
    fun republishingTheSameListSetKeepsThePeriod() {
        val snap = snapshot(listOf(listA, listB))
        var data = RuleHitStatsPolicy.onSnapshotPublished(RuleHitStatsData(), snap, now)
        data = RuleHitStatsPolicy.recordBlock(data, snap, "ads.example", now + 1)
        val again = RuleHitStatsPolicy.onSnapshotPublished(
            data,
            snapshot(listOf(listA, listB), version = 2L),
            now + 10_000L
        )
        assertEquals(data.periodStartMillis, again.periodStartMillis)
        assertEquals(1, again.totalBlocks)
        assertEquals(1, again.sources.first { it.id == "list.a" }.attributed)
    }

    @Test
    fun anInitialEmptySnapshotDoesNotWipeStoredStatistics() {
        val snap = snapshot(listOf(listA))
        var data = RuleHitStatsPolicy.onSnapshotPublished(RuleHitStatsData(), snap, now)
        data = RuleHitStatsPolicy.recordBlock(data, snap, "ads.example", now + 1)
        val afterEmptyDefault = RuleHitStatsPolicy.onSnapshotPublished(
            data,
            FilterSnapshot.EMPTY,
            now + 5_000L
        )
        assertEquals(1, afterEmptyDefault.totalBlocks)
        assertEquals(data.periodStartMillis, afterEmptyDefault.periodStartMillis)
    }

    @Test
    fun listUpdatesRemoveAddModeChangesAndRenamesRestartWithDistinctReasons() {
        val baseSnap = snapshot(listOf(listA, listB), mode = "standard|standard|hagezi.normal")
        val base = RuleHitStatsPolicy.recordBlock(
            RuleHitStatsPolicy.onSnapshotPublished(RuleHitStatsData(), baseSnap, now),
            baseSnap,
            "ads.example",
            now + 1
        )

        val updatedList = source("list.a", "清單 A", blocked = listOf("ads.example", "new.example"))
        val updated = RuleHitStatsPolicy.onSnapshotPublished(
            base,
            snapshot(listOf(updatedList, listB), version = 2L, mode = "standard|standard|hagezi.normal"),
            now + 10
        )
        assertEquals(RuleHitResetReason.RULES_UPDATED, updated.resetReason)
        assertEquals(0, updated.totalBlocks)
        assertEquals(now + 10, updated.periodStartMillis)

        val removed = RuleHitStatsPolicy.onSnapshotPublished(
            base,
            snapshot(listOf(listA), version = 3L, mode = "standard|standard|hagezi.normal"),
            now + 20
        )
        assertEquals(RuleHitResetReason.RULES_REMOVED, removed.resetReason)

        val added = RuleHitStatsPolicy.onSnapshotPublished(
            base,
            snapshot(listOf(listA, listB, source("list.c", "清單 C", blocked = listOf("c.example"))), version = 4L, mode = "standard|standard|hagezi.normal"),
            now + 30
        )
        assertEquals(RuleHitResetReason.RULES_ADDED, added.resetReason)

        val modeSwitched = RuleHitStatsPolicy.onSnapshotPublished(
            base,
            snapshot(listOf(listA, listB), version = 5L, mode = "strict|strict|hagezi.pro.plus"),
            now + 40
        )
        assertEquals(RuleHitResetReason.MODE_SWITCHED, modeSwitched.resetReason)

        val renamed = RuleHitStatsPolicy.onSnapshotPublished(
            base,
            snapshot(listOf(source("list.a", "清單 A 改名", blocked = listOf("ads.example", "track.example")), listB), version = 6L, mode = "standard|standard|hagezi.normal"),
            now + 50
        )
        assertEquals(RuleHitResetReason.SOURCE_CHANGED, renamed.resetReason)
    }

    @Test
    fun aDelayedEventFromAnOldSnapshotIsIgnoredAfterTheListSetChanged() {
        val oldSnap = snapshot(listOf(listA, listB), version = 1L)
        var data = RuleHitStatsPolicy.recordBlock(
            RuleHitStatsPolicy.onSnapshotPublished(RuleHitStatsData(), oldSnap, now),
            oldSnap,
            "ads.example",
            now + 1
        )
        assertEquals(1, data.totalBlocks)
        val newSnap = snapshot(
            listOf(source("list.c", "清單 C", blocked = listOf("new.example"))),
            version = 2L,
            mode = "custom|standard|hagezi.normal"
        )
        data = RuleHitStatsPolicy.onSnapshotPublished(data, newSnap, now + 2)
        assertEquals(0, data.totalBlocks)
        assertEquals("list.c", data.sources.single().id)
        assertEquals(2L, data.snapshotVersion)

        // A worker that still held the previous snapshot finishes late: it must not roll back.
        val stale = RuleHitStatsPolicy.recordBlock(data, oldSnap, "ads.example", now + 3)
        assertEquals(0, stale.totalBlocks)
        assertEquals("list.c", stale.sources.single().id)
        assertEquals(data.sourceSignature, stale.sourceSignature)
        assertEquals(RuleHitResetReason.MODE_SWITCHED, stale.resetReason)
    }

    @Test
    fun statisticsAreBoundedToThirtyDaysAndThenRestart() {
        val snap = snapshot(listOf(listA, listB))
        var data = RuleHitStatsPolicy.recordBlock(
            RuleHitStatsPolicy.onSnapshotPublished(RuleHitStatsData(), snap, now),
            snap,
            "ads.example",
            now + 1
        )
        assertEquals(1, data.totalBlocks)
        val later = now + RuleHitStatsPolicy.RETENTION_MILLIS + 1L
        val expired = RuleHitStatsPolicy.onSnapshotPublished(data, snap, later)
        assertEquals(RuleHitResetReason.RETENTION_EXPIRED, expired.resetReason)
        assertEquals(0, expired.totalBlocks)
        assertEquals(later, expired.periodStartMillis)
    }

    @Test
    fun encodeAndDecodeRoundTripAndNeverContainAQueryDomain() {
        val snap = snapshot(listOf(listA, listB))
        var data = RuleHitStatsPolicy.onSnapshotPublished(RuleHitStatsData(), snap, now)
        data = RuleHitStatsPolicy.recordBlock(data, snap, "ads.example", now + 1)
        data = RuleHitStatsPolicy.recordAllow(data, snap, "never-allowed.example", now + 2)
        val encoded = RuleHitStatsPolicy.encode(data)
        assertFalse(encoded.contains("ads.example"))
        assertFalse(encoded.contains("never-allowed.example"))
        assertEquals(data, RuleHitStatsPolicy.decode(encoded))
    }

    @Test
    fun decodeRejectsCorruptData() {
        assertEquals(RuleHitStatsData(), RuleHitStatsPolicy.decode(null))
        assertEquals(RuleHitStatsData(), RuleHitStatsPolicy.decode("nonsense"))
        assertEquals(RuleHitStatsData(), RuleHitStatsPolicy.decode("v1\nnotanumber"))
        assertEquals(RuleHitStatsData(), RuleHitStatsPolicy.decode("x".repeat(20_000)))
    }
}
