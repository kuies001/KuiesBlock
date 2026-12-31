package tw.kuies.block.ui

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver

/** Every full-screen destination the app can show. Home is the single root of the stack. */
internal enum class BlockDestination {
    HOME,
    SETTINGS,
    INTERCEPTION_STRENGTH,
    APP_PROTECTION,
    DNS_HEALTH,
    RULE_STATS
}

/**
 * Pushes [destination] onto the back stack.
 *
 * The stack is the single source of truth for "where does back go": repeating the current
 * destination adds nothing, so tapping the same entry twice can never build a duplicate route or a
 * back loop.
 */
internal fun List<BlockDestination>.navigateTo(destination: BlockDestination): List<BlockDestination> =
    if (lastOrNull() == destination) this else this + destination

/** Pops one page; the root stays put so the system decides how to leave the app. */
internal fun List<BlockDestination>.navigateBack(): List<BlockDestination> =
    if (size > 1) dropLast(1) else this

/** Saves the stack across rotation/process recreation without losing the current page. */
internal val BlockStackSaver: Saver<List<BlockDestination>, Any> = listSaver(
    save = { stack -> stack.map { it.name } },
    restore = { names ->
        names.mapNotNull { name -> BlockDestination.entries.firstOrNull { it.name == name } }
            .ifEmpty { listOf(BlockDestination.HOME) }
    }
)
