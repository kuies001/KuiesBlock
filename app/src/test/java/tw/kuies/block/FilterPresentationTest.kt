package tw.kuies.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.kuies.block.core.ProtectionError
import tw.kuies.block.core.ProtectionState
import tw.kuies.block.dns.PrivateDnsMode
import tw.kuies.block.filter.DomainSet
import tw.kuies.block.filter.FilterProfile
import tw.kuies.block.filter.FilterSettings
import tw.kuies.block.filter.FilterSnapshot
import tw.kuies.block.filter.FilterStatus
import tw.kuies.block.filter.FilterSubscription
import tw.kuies.block.filter.FilterSyncPhase
import tw.kuies.block.filter.SubscriptionState
import tw.kuies.block.ui.FilterPresentation
import tw.kuies.block.ui.ProtectionPresentation

/**
 * What the settings screen may tell the user about the interception strength.
 *
 * The important property is the negative one: nothing may read as "in effect" while protection is not
 * running or while the platform's Private DNS owns name resolution, and an untouched install must read
 * as "protection not started" rather than as protection.
 */
class FilterPresentationTest {

    @Test
    fun aFreshInstallWithProtectionOffNeverReadsAsProtection() {
        val status = FilterStatus.of(FilterSettings.DEFAULTS, FilterSnapshot.EMPTY)

        val label = FilterPresentation.stateLabel(
            status,
            PrivateDnsMode.OFF,
            ProtectionState.NOT_AUTHORIZED
        )

        assertTrue(label, label.contains("防護未啟動"))
        assertFalse(label, label.contains("生效中"))
    }

    @Test
    fun strictPrivateDnsIsNeverReportedAsInEffect() {
        val label = FilterPresentation.stateLabel(
            readyStatus(rules = 5),
            PrivateDnsMode.HOSTNAME,
            ProtectionState.ACTIVE
        )

        assertTrue(label, label.contains("已暫停"))
    }

    @Test
    fun loadedRulesReadAsInEffectWhenTheSystemHandsItsQueriesOver() {
        val label = FilterPresentation.stateLabel(
            readyStatus(rules = 5),
            PrivateDnsMode.OFF,
            ProtectionState.ACTIVE
        )

        assertTrue(label, label.contains("生效中"))
    }

    /**
     * The whole point of reading the real state: a fresh install, a start in progress, a working
     * tunnel and a failure must all read differently, and only a verified `ACTIVE` tunnel may read as
     * rules in effect.
     */
    @Test
    fun theProtectionStatesReadDifferentlyWithOnlyActiveInEffect() {
        val status = readyStatus(rules = 5)
        require(status.effectiveRuleCount > 0) { "the fixture must have rules published" }
        val labels = ProtectionState.entries.associateWith { state ->
            FilterPresentation.stateLabel(status, PrivateDnsMode.OFF, state)
        }

        // The two idle states are the same thing to this line: with protection off, no query reaches
        // the rules, and whether the permission is held makes no difference to that.
        assertEquals("防護未啟動", labels[ProtectionState.NOT_AUTHORIZED])
        assertEquals("防護未啟動", labels[ProtectionState.AUTHORIZED_IDLE])
        assertEquals("正在啟動防護…", labels[ProtectionState.STARTING])
        assertEquals("正在重新連線…", labels[ProtectionState.RECONNECTING])
        assertEquals(
            "本機規則生效中（${status.effectiveRuleCount} 條）。",
            labels[ProtectionState.ACTIVE]
        )
        assertEquals(
            ProtectionPresentation.title(ProtectionState.ERROR, isServiceRunning = false),
            labels[ProtectionState.ERROR]
        )

        // The five cases are all distinguishable: idle, starting, reconnecting, in effect, failed.
        assertEquals("the five cases must be distinguishable", 5, labels.values.toSet().size)
        assertTrue(labels[ProtectionState.ACTIVE]!!.contains("生效中"))
        assertFalse(labels[ProtectionState.STARTING]!!.contains("生效中"))
        assertFalse(labels[ProtectionState.RECONNECTING]!!.contains("生效中"))
        assertFalse(labels[ProtectionState.ERROR]!!.contains("生效中"))
    }

    @Test
    fun aStartInProgressIsToldApartFromAnIdleInstall() {
        val status = readyStatus(rules = 5)

        val starting = FilterPresentation.stateLabel(status, PrivateDnsMode.OFF, ProtectionState.STARTING)
        val idle = FilterPresentation.stateLabel(status, PrivateDnsMode.OFF, ProtectionState.AUTHORIZED_IDLE)

        assertNotEquals(idle, starting)
        assertTrue(starting, starting.contains("正在啟動防護"))
        assertFalse(starting, starting.contains("生效中"))
        assertFalse(starting, starting.contains("防護未啟動"))
    }

    @Test
    fun aFailureKeepsTheAppsOwnErrorWordingAndNeverReadsAsInEffect() {
        for (running in listOf(false, true)) {
            for (error in ProtectionError.entries + null) {
                val label = FilterPresentation.stateLabel(
                    readyStatus(rules = 5),
                    PrivateDnsMode.OFF,
                    ProtectionState.ERROR,
                    isServiceRunning = running
                )

                assertEquals(
                    "running=$running error=$error",
                    ProtectionPresentation.title(ProtectionState.ERROR, running),
                    label
                )
                assertFalse("running=$running error=$error", label.contains("生效中"))
                assertFalse("running=$running error=$error", label.contains("已暫停"))
            }
        }
    }

    /**
     * The whole point of the protection flag: the local filter is always configured now, so stored
     * rules alone must not be presented as rules that are doing something.
     */
    @Test
    fun storedRulesWithProtectionOffSayProtectionIsNotRunningRatherThanInEffect() {
        val status = readyStatus(rules = 5)

        val running = FilterPresentation.stateLabel(status, PrivateDnsMode.OFF, ProtectionState.ACTIVE)
        val stopped = FilterPresentation.stateLabel(status, PrivateDnsMode.OFF, ProtectionState.AUTHORIZED_IDLE)

        assertTrue(running, running.contains("生效中"))
        assertTrue(stopped, stopped.contains("防護未啟動"))
        assertFalse("protection off must never read as being in effect", stopped.contains("生效中"))
        assertNotEquals(running, stopped)
    }

    @Test
    fun aFailedListWithNothingStoredIsReportedAsAFailedUpdate() {
        val settings = FilterSettings.forProfile(FilterProfile.STANDARD).withSubscription(
            FilterSubscription.forProfile(FilterProfile.STANDARD).copy(
                state = SubscriptionState.FAILED,
                ruleCount = 0,
                lastError = "network error"
            )
        )
        val label = FilterPresentation.stateLabel(
            FilterStatus.of(settings, FilterSnapshot.EMPTY),
            PrivateDnsMode.OFF,
            ProtectionState.ACTIVE
        )

        assertTrue(label, label.contains("更新失敗"))
    }

    @Test
    fun aFailedBackgroundUpdateSaysTheExistingRulesAreStillInUse() {
        val settings = FilterSettings.forProfile(FilterProfile.STANDARD).withSubscription(
            FilterSubscription.forProfile(FilterProfile.STANDARD).copy(
                state = SubscriptionState.FAILED,
                ruleCount = 5,
                lastSuccessAtMillis = 1_000L,
                lastError = "network error"
            )
        )
        val status = FilterStatus.of(
            settings,
            FilterSnapshot.build(subscriptionBlock = DomainSet.ofNormalised(listOf("ads.example")))
        )

        assertEquals(
            "更新失敗，使用現有規則",
            FilterPresentation.syncHint(status, FilterSyncPhase.IDLE)
        )
        assertTrue(FilterPresentation.syncHintIsError(status, FilterSyncPhase.IDLE))
        assertEquals(
            "the state line keeps describing the rules that are really published",
            "本機規則生效中（1 條）。",
            FilterPresentation.stateLabel(status, PrivateDnsMode.OFF, ProtectionState.ACTIVE)
        )
    }

    @Test
    fun aFailedUpdateWithNoRulesSaysTheRulesAreNotReady() {
        val settings = FilterSettings.forProfile(FilterProfile.STANDARD).withSubscription(
            FilterSubscription.forProfile(FilterProfile.STANDARD).copy(
                state = SubscriptionState.FAILED,
                ruleCount = 0,
                lastError = "network error"
            )
        )
        val status = FilterStatus.of(settings, FilterSnapshot.EMPTY)

        assertEquals(
            "規則尚未就緒",
            FilterPresentation.syncHint(status, FilterSyncPhase.IDLE)
        )
        assertTrue(FilterPresentation.syncHintIsError(status, FilterSyncPhase.IDLE))
    }

    @Test
    fun aSuccessfulUpdateShowsAConfirmationThatCanFade() {
        val status = readyStatus(rules = 5)

        assertEquals(
            "過濾規則已更新",
            FilterPresentation.syncHint(status, FilterSyncPhase.SUCCEEDED)
        )
        assertNull(
            "the confirmation must disappear once the screen clears it",
            FilterPresentation.syncHint(status, FilterSyncPhase.IDLE)
        )
        assertFalse(FilterPresentation.syncHintIsProgress(FilterSyncPhase.SUCCEEDED))
        assertFalse(FilterPresentation.syncHintIsError(status, FilterSyncPhase.SUCCEEDED))
    }

    @Test
    fun aDownloadInProgressIsSaidBeforeAnythingElse() {
        assertEquals(
            "正在更新過濾規則…",
            FilterPresentation.syncHint(
                FilterStatus.of(FilterSettings.DEFAULTS, FilterSnapshot.EMPTY),
                FilterSyncPhase.PREPARING
            )
        )
        assertEquals(
            "正在更新過濾規則…",
            FilterPresentation.syncHint(readyStatus(rules = 5), FilterSyncPhase.UPDATING)
        )
        assertTrue(FilterPresentation.syncHintIsProgress(FilterSyncPhase.PREPARING))
        assertTrue(FilterPresentation.syncHintIsProgress(FilterSyncPhase.UPDATING))
    }

    @Test
    fun theStrengthListIsExactlyTheThreeTiersAndTheOffChoiceIsGone() {
        assertEquals("寬鬆", FilterPresentation.strengthLabel(FilterProfile.RELAXED))
        assertEquals("標準（推薦）", FilterPresentation.strengthLabel(FilterProfile.STANDARD))
        assertEquals("嚴格", FilterPresentation.strengthLabel(FilterProfile.STRICT))

        assertEquals(3, FilterProfile.entries.size)
        assertEquals(FilterProfile.STANDARD, FilterProfile.DEFAULT)
        for (profile in FilterProfile.entries) {
            val label = FilterPresentation.strengthLabel(profile)
            val detail = FilterPresentation.strengthDetail(profile)
            assertFalse("the 關閉 wording is gone", label.contains("關閉"))
            assertFalse("the 關閉 wording is gone", detail.contains("關閉"))
            assertFalse("nothing claims rules are not applied", detail.contains("不會套用"))
            assertTrue(label, label.isNotBlank())
            assertTrue(detail, detail.isNotBlank())
        }
    }

    @Test
    fun theEnabledFlagReadsAsEnabledOrDisabled() {
        assertEquals("已啟用", FilterPresentation.sourceEnabledLabel(true))
        assertEquals("已停用", FilterPresentation.sourceEnabledLabel(false))
    }

    @Test
    fun theRuleCountComesFromThePublishedSnapshotNotFromWhatTheListClaims() {
        // The subscription claims 161,902 rules, but only one rule is actually published.
        val label = FilterPresentation.effectiveRuleCountLabel(readyStatus(rules = 161_902))

        assertEquals("1 條", label)
        assertEquals(
            "尚未生效",
            FilterPresentation.effectiveRuleCountLabel(
                FilterStatus.of(FilterSettings.DEFAULTS, FilterSnapshot.EMPTY)
            )
        )
    }

    /** The count is grouped for readability, as the compact card shows it. */
    @Test
    fun theRuleCountIsGroupedWithThousandsSeparators() {
        val status = FilterStatus.of(FilterSettings.DEFAULTS, FilterSnapshot.EMPTY)
            .copy(effectiveRuleCount = 164_947)

        assertEquals("164,947 條", FilterPresentation.effectiveRuleCountLabel(status))
    }

    @Test
    fun theLastSuccessStartsAtNeverAndStaysRelative() {
        val now = 1_000_000_000L

        assertEquals("從未成功更新", FilterPresentation.lastSuccessLabel(null, now))
        assertEquals("剛剛", FilterPresentation.lastSuccessLabel(now - 30_000, now))
        assertEquals("5 分鐘前", FilterPresentation.lastSuccessLabel(now - 5 * 60_000, now))
        assertEquals("3 小時前", FilterPresentation.lastSuccessLabel(now - 3 * 3_600_000, now))
        assertEquals("2 天前", FilterPresentation.lastSuccessLabel(now - 2 * 86_400_000, now))
    }

    @Test
    fun aFailedUpdateKeepsTheLastRealSuccessAndSaysTheOldListIsStillInUse() {
        val settings = FilterSettings.forProfile(FilterProfile.STANDARD).withSubscription(
            FilterSubscription.forProfile(FilterProfile.STANDARD).copy(
                state = SubscriptionState.FAILED,
                ruleCount = 5,
                lastSuccessAtMillis = 1_000L,
                lastError = "network error"
            )
        )
        val status = FilterStatus.of(settings, FilterSnapshot.EMPTY)
        val now = 1_000L + 5 * 60_000

        assertEquals("5 分鐘前", FilterPresentation.lastUpdateLabel(status, now))

        val issue = FilterPresentation.sourceIssueLabel(status.sourceStatuses.single())
        assertTrue(issue!!, issue.contains("network error"))
        assertTrue(
            "a failed update must not read as having no protection",
            issue.contains("仍使用上次成功的清單")
        )
    }

    @Test
    fun theLastUpdateNeverTreatsAFailedAttemptAsASuccess() {
        val failedWithoutSuccess = FilterSettings.forProfile(FilterProfile.STANDARD).withSubscription(
            FilterSubscription.forProfile(FilterProfile.STANDARD).copy(
                state = SubscriptionState.FAILED,
                ruleCount = 0,
                lastSuccessAtMillis = null,
                lastError = "timeout"
            )
        )
        assertEquals(
            "尚未下載",
            FilterPresentation.lastUpdateLabel(
                FilterStatus.of(failedWithoutSuccess, FilterSnapshot.EMPTY),
                now = 400_000L
            )
        )

        val readyWithoutTime = FilterSettings.forProfile(FilterProfile.STANDARD).withSubscription(
            FilterSubscription.forProfile(FilterProfile.STANDARD).copy(
                state = SubscriptionState.READY,
                ruleCount = 5,
                lastSuccessAtMillis = null
            )
        )
        assertEquals(
            "尚未記錄更新時間",
            FilterPresentation.lastUpdateLabel(
                FilterStatus.of(readyWithoutTime, FilterSnapshot.EMPTY),
                now = 400_000L
            )
        )

        assertEquals(
            "尚未下載",
            FilterPresentation.lastUpdateLabel(
                FilterStatus.of(FilterSettings.DEFAULTS, FilterSnapshot.EMPTY),
                now = 400_000L
            )
        )
    }

    @Test
    fun anActiveSourceWithRulesReportsNoProblemButAnEmptyOneDoes() {
        assertEquals(
            null,
            FilterPresentation.sourceIssueLabel(readyStatus(rules = 5).sourceStatuses.single())
        )

        val notDownloaded = FilterStatus.of(FilterSettings.DEFAULTS, FilterSnapshot.EMPTY)
        assertEquals(
            "尚未下載",
            FilterPresentation.sourceIssueLabel(notDownloaded.sourceStatuses.single())
        )
    }

    /** The 攔截強度 headline may only claim 生效中 when the state line itself says rules are in effect. */
    @Test
    fun effectiveModeTitleClaimsInEffectOnlyWhenRulesAndTunnelAreReal() {
        val status = readyStatus(rules = 5)

        assertEquals(
            "生效中：標準",
            FilterPresentation.effectiveModeTitle(status, PrivateDnsMode.OFF, ProtectionState.ACTIVE)
        )
        assertEquals(
            "目前模式：標準",
            FilterPresentation.effectiveModeTitle(status, PrivateDnsMode.OFF, ProtectionState.NOT_AUTHORIZED)
        )
        assertEquals(
            "目前模式：標準",
            FilterPresentation.effectiveModeTitle(status, PrivateDnsMode.HOSTNAME, ProtectionState.ACTIVE)
        )
    }

    /** An enabled install whose stored list contributes [rules] rules. */
    private fun readyStatus(rules: Int): FilterStatus {
        val settings = FilterSettings.forProfile(FilterProfile.STANDARD).withSubscription(
            FilterSubscription.forProfile(FilterProfile.STANDARD).copy(
                state = SubscriptionState.READY,
                ruleCount = rules
            )
        )
        val snapshot = FilterSnapshot.build(
            subscriptionBlock = DomainSet.ofNormalised(listOf("ads.example"))
        )
        return FilterStatus.of(settings, snapshot)
    }
}
