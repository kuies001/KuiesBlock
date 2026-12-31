package tw.kuies.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.kuies.block.ui.BlockDestination
import tw.kuies.block.ui.navigateBack
import tw.kuies.block.ui.navigateTo
import java.io.File

class BlockNavigationTest {

    @Test
    fun stackPopsBackToTheRealPreviousPageInOrder() {
        val stack = listOf(BlockDestination.HOME)
            .navigateTo(BlockDestination.SETTINGS)
            .navigateTo(BlockDestination.DNS_HEALTH)
            .navigateTo(BlockDestination.RULE_STATS)
        assertEquals(BlockDestination.RULE_STATS, stack.last())
        val backToHealth = stack.navigateBack()
        assertEquals(BlockDestination.DNS_HEALTH, backToHealth.last())
        val backToSettings = backToHealth.navigateBack()
        assertEquals(BlockDestination.SETTINGS, backToSettings.last())
        val backToHome = backToSettings.navigateBack()
        assertEquals(BlockDestination.HOME, backToHome.last())
    }

    @Test
    fun pushingTheSameDestinationNeverDuplicatesOrLoops() {
        val once = listOf(BlockDestination.HOME).navigateTo(BlockDestination.SETTINGS)
        val twice = once.navigateTo(BlockDestination.SETTINGS)
        assertEquals(once, twice)
        assertEquals(BlockDestination.HOME, twice.navigateBack().last())
    }

    @Test
    fun everyEntryPointReturnsToItsOwnSource() {
        val fromHomeToAppProtection = listOf(BlockDestination.HOME)
            .navigateTo(BlockDestination.APP_PROTECTION)
        assertEquals(BlockDestination.HOME, fromHomeToAppProtection.navigateBack().last())

        val fromSettingsToStats = listOf(BlockDestination.HOME)
            .navigateTo(BlockDestination.SETTINGS)
            .navigateTo(BlockDestination.RULE_STATS)
        assertEquals(BlockDestination.SETTINGS, fromSettingsToStats.navigateBack().last())

        val strength = listOf(BlockDestination.HOME)
            .navigateTo(BlockDestination.SETTINGS)
            .navigateTo(BlockDestination.INTERCEPTION_STRENGTH)
        assertEquals(BlockDestination.SETTINGS, strength.navigateBack().last())
    }

    @Test
    fun theRootNeverPopsItself() {
        val root = listOf(BlockDestination.HOME)
        assertEquals(root, root.navigateBack())
        assertEquals(1, root.navigateBack().size)
    }

    @Test
    fun appUsesOneBackStackAndSystemBackHandler() {
        val source = locate("src/main/java/tw/kuies/block/ui/KuiesBlockApp.kt").readText(Charsets.UTF_8)
        assertTrue(source.contains("BackHandler("))
        assertTrue(source.contains("backStack"))
        assertFalse(source.contains("healthReturnTo"))
        assertFalse(source.contains("ruleStatsReturnTo"))
        assertFalse(source.contains("appProtectionReturnTo"))
        val manifest = locate("src/main/AndroidManifest.xml").readText(Charsets.UTF_8)
        assertTrue(manifest.contains("android:enableOnBackInvokedCallback=\"true\""))
    }

    private fun locate(relative: String): File {
        var directory: File? = File("").absoluteFile
        while (directory != null) {
            for (candidate in listOf(File(directory, relative), File(directory, "app/$relative"))) {
                if (candidate.isFile) return candidate
            }
            directory = directory.parentFile
        }
        throw AssertionError("could not locate $relative")
    }
}
