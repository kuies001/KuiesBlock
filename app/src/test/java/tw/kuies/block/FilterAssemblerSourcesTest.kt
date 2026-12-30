package tw.kuies.block

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.kuies.block.filter.FilterAssembler
import tw.kuies.block.filter.FilterDecision
import tw.kuies.block.filter.FilterMode
import tw.kuies.block.filter.FilterProfile
import tw.kuies.block.filter.FilterRepository
import tw.kuies.block.filter.FilterSettings
import tw.kuies.block.filter.FilterSnapshot
import tw.kuies.block.filter.FilterSource
import tw.kuies.block.filter.FilterSubscription
import tw.kuies.block.filter.SubscriptionContentStore
import tw.kuies.block.filter.SubscriptionOrigin
import tw.kuies.block.filter.SubscriptionState

class FilterAssemblerSourcesTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var contentStore: SubscriptionContentStore
    private lateinit var repository: FilterRepository
    private var publishedCount = 0

    @Before
    fun setUp() {
        contentStore = SubscriptionContentStore(
            File(temporaryFolder.root, SubscriptionContentStore.DIRECTORY_NAME)
        )
        repository = FilterRepository()
    }

    private fun assembler(): FilterAssembler = FilterAssembler(
        repository = repository,
        contentStore = contentStore,
        onPublished = { publishedCount++ }
    )

    private fun ready(source: FilterSource, text: String): FilterSubscription {
        val subscription = source.subscription().copy(
            state = SubscriptionState.READY,
            ruleCount = text.count { it == '\n' }
        )
        contentStore.write(subscription.id, text)
        return subscription
    }

    @Test
    fun eachContributingListIsKeptAsItsOwnImmutableSourceBesideTheUnion() {
        val main = FilterSubscription.forProfile(FilterProfile.STANDARD).copy(
            state = SubscriptionState.READY,
            ruleCount = 1
        )
        contentStore.write(main.id, "||track.example^\n")
        val adguard = ready(FilterSource.ADGUARD_DNS, "||ads.example^\n")
        val settings = FilterSettings.forProfile(FilterProfile.STANDARD)
            .withSubscription(main)
            .withMode(FilterMode.CUSTOM)
            .withSourceSelected(FilterSource.HAGEZI_NORMAL, true)
            .withSourceSelected(FilterSource.ADGUARD_DNS, true)
            .withSubscription(adguard)

        val snapshot = assembler().assemble(settings)

        assertEquals(2, snapshot.sources.size)
        assertEquals(listOf("hagezi.profile", "adguard.dns"), snapshot.sources.map { it.id })
        assertEquals("HaGeZi Multi NORMAL", snapshot.sources[0].displayName)
        assertEquals("AdGuard DNS Filter", snapshot.sources[1].displayName)
        assertTrue(snapshot.sources.all { it.builtIn })
        assertEquals(snapshot.subscriptionRuleCount, snapshot.sources.sumOf { it.blocked.size + it.allowed.size })
        // The union decision is unchanged and consistent with attribution.
        assertEquals(FilterDecision.BLOCK, snapshot.decide("ads.example"))
        assertEquals(FilterDecision.BLOCK, snapshot.decide("track.example"))
        assertEquals("adguard.dns", snapshot.attribute("ads.example").attributedSourceId)
        assertEquals("hagezi.profile", snapshot.attribute("track.example").attributedSourceId)
        assertTrue(snapshot.modeSignature.startsWith("custom|"))
        assertEquals(1, publishedCount)
    }

    @Test
    fun aLegacyUserListGetsASafeDisplayNameInsteadOfAUrl() {
        val legacy = FilterSubscription(
            id = "mine",
            displayName = "https://lists.example.com/ads.txt",
            url = "https://lists.example.com/ads.txt",
            origin = SubscriptionOrigin.USER,
            state = SubscriptionState.READY,
            ruleCount = 1,
            enabled = true
        )
        contentStore.write(legacy.id, "||legacy.example^\n")
        contentStore.write("hagezi.profile", "||main.example^\n")
        val main = FilterSubscription.forProfile(FilterProfile.STANDARD).copy(
            state = SubscriptionState.READY,
            ruleCount = 1
        )
        val settings = FilterSettings.forProfile(FilterProfile.STANDARD)
            .withSubscription(main)
            .withMode(FilterMode.CUSTOM)
            .withSubscription(legacy)

        val snapshot = assembler().assemble(settings)
        val source = snapshot.sources.first { it.id == "mine" }
        assertEquals("自訂清單", source.displayName)
        assertFalse(source.displayName.contains("http"))
        assertEquals("legacy.example", source.blocked.iterator().next())
    }

    @Test
    fun aDisabledFilterPublishesNothingAndStillNotifiesTheListener() {
        val snapshot = assembler().assemble(FilterSettings.DEFAULTS.withEnabled(false))
        assertTrue(snapshot.isEmpty)
        assertTrue(snapshot.sources.isEmpty())
        assertEquals(1, publishedCount)
    }
}
