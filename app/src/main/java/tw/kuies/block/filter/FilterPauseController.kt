package tw.kuies.block.filter

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import tw.kuies.block.data.DnsStatsRepository

/** What the UI may show about the optional temporary pause of local filtering. */
sealed interface FilterPauseState {
    data object Off : FilterPauseState
    data class Paused(val remainingMillis: Long) : FilterPauseState
}

/**
 * Persists and evaluates [FilterPauseRecord].
 *
 * Takes [SharedPreferences] and both clocks through constructor functions so the expiry, restart
 * and clock-anomaly rules can be unit tested on the JVM with a fake preference file.
 */
class FilterPauseController(
    private val prefs: SharedPreferences,
    private val elapsedProvider: () -> Long,
    private val wallProvider: () -> Long,
    private val bootCountProvider: () -> Int = { -1 }
) {

    fun currentRecord(): FilterPauseRecord? = try {
        loadRecord()
    } catch (_: Exception) {
        null
    }

    private fun loadRecord(): FilterPauseRecord? =
        if (!prefs.contains(KEY_UNTIL)) {
            null
        } else {
            FilterPauseRecord(
                startedElapsedMillis = prefs.getLong(KEY_STARTED, -1L),
                untilElapsedMillis = prefs.getLong(KEY_UNTIL, -1L),
                bootAnchorEpochMillis = prefs.getLong(KEY_ANCHOR, Long.MIN_VALUE),
                bootCount = prefs.getInt(KEY_BOOT_COUNT, -1)
            )
        }

    fun evaluateNow(): FilterPauseEvaluation {
        val record = try {
            loadRecord()
        } catch (_: Exception) {
            // A wrong-typed or corrupt stored record is rejected (fail closed), not read as "off".
            return FilterPauseEvaluation.Invalid
        }
        return FilterPausePolicy.evaluate(
            record,
            elapsedProvider(),
            wallProvider(),
            bootCountProvider()
        )
    }

    fun pause(): FilterPauseState {
        val nowElapsed = elapsedProvider()
        val record = FilterPausePolicy.newRecord(nowElapsed, wallProvider(), bootCountProvider())
        prefs.edit()
            .putLong(KEY_STARTED, record.startedElapsedMillis)
            .putLong(KEY_UNTIL, record.untilElapsedMillis)
            .putLong(KEY_ANCHOR, record.bootAnchorEpochMillis)
            .putInt(KEY_BOOT_COUNT, record.bootCount)
            .apply()
        return FilterPauseState.Paused(record.untilElapsedMillis - nowElapsed)
    }

    fun resume(): FilterPauseState {
        clear()
        return FilterPauseState.Off
    }

    /** Normalises the stored record; expired, rebooted, corrupted or back-dated records are cleared. */
    fun refresh(): FilterPauseState = when (val evaluation = evaluateNow()) {
        is FilterPauseEvaluation.Active -> FilterPauseState.Paused(evaluation.remainingMillis)
        FilterPauseEvaluation.Off -> FilterPauseState.Off
        FilterPauseEvaluation.Ended, FilterPauseEvaluation.Invalid -> {
            clear()
            FilterPauseState.Off
        }
    }

    fun isPausedNow(): Boolean = evaluateNow() is FilterPauseEvaluation.Active

    private fun clear() {
        prefs.edit()
            .remove(KEY_STARTED)
            .remove(KEY_UNTIL)
            .remove(KEY_ANCHOR)
            .remove(KEY_BOOT_COUNT)
            .apply()
    }

    companion object {
        private const val KEY_STARTED = "filter_pause_started_elapsed"
        private const val KEY_UNTIL = "filter_pause_until_elapsed"
        private const val KEY_ANCHOR = "filter_pause_boot_anchor"
        private const val KEY_BOOT_COUNT = "filter_pause_boot_count"
    }
}

/**
 * Process-wide pause state shared by the VPN service (packet path) and the UI.
 *
 * The service checks [isPausedNow] per query using the in-memory record only — a couple of integer
 * comparisons, no disk IO and no lock — while the deadline itself is absolute on the monotonic
 * clock. When the process restarts, [attach] reloads the record and re-validates it against the
 * boot anchor, so a service restart keeps only the genuinely remaining seconds and a reboot or
 * clock anomaly fails closed to the original rules.
 */
object FilterPauseHolder {

    private const val PREFS_NAME = DnsStatsRepository.PREFS_NAME
    private val lock = Any()
    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

    private var controller: FilterPauseController? = null
    @Volatile
    private var bootCount: Int = -1
    @Volatile
    private var cachedRecord: FilterPauseRecord? = null

    var state: FilterPauseState by mutableStateOf(FilterPauseState.Off)
        private set

    fun attach(context: Context) {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        // BOOT_COUNT never changes within one boot; read it once in this process and use the cached
        // value on the query path so no binder call happens per query.
        bootCount = runCatching {
            Settings.Global.getInt(appContext.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)
        val instance = synchronized(lock) {
            controller ?: FilterPauseController(
                prefs = prefs,
                elapsedProvider = { SystemClock.elapsedRealtime() },
                wallProvider = { System.currentTimeMillis() },
                bootCountProvider = { bootCount }
            ).also { controller = it }
        }
        cachedRecord = instance.currentRecord()
        publish(instance.refresh())
        if (state == FilterPauseState.Off) cachedRecord = null
    }

    /** Starts the fixed 5-minute local-filter pause. Never touches the VPN or DNS path. */
    fun pause(): FilterPauseState {
        val instance = controller ?: return FilterPauseState.Off
        val published = instance.pause()
        cachedRecord = instance.currentRecord()
        publish(published)
        return published
    }

    /** Ends the pause immediately and returns to the original rules. */
    fun resume(): FilterPauseState {
        val instance = controller ?: return FilterPauseState.Off
        val published = instance.resume()
        cachedRecord = null
        publish(published)
        return published
    }

    /** Re-evaluates the deadline; expired/invalid records are cleared and filtering fails closed. */
    fun refresh(): FilterPauseState {
        val instance = controller ?: return FilterPauseState.Off
        val published = instance.refresh()
        if (published is FilterPauseState.Off) cachedRecord = null
        publish(published)
        return published
    }

    /** Fast query-path check. Fail closed: anything other than a valid active record is not paused. */
    fun isPausedNow(): Boolean {
        val record = cachedRecord ?: return false
        return FilterPausePolicy.isActive(
            record,
            SystemClock.elapsedRealtime(),
            System.currentTimeMillis(),
            bootCount
        )
    }

    private fun publish(next: FilterPauseState) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            state = next
        } else {
            mainHandler.post { state = next }
        }
    }
}
