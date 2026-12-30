package tw.kuies.block.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import tw.kuies.block.filter.FilterSnapshot
import tw.kuies.block.filter.RuleHitStatsData
import tw.kuies.block.filter.RuleHitStatsPolicy

/**
 * Process-wide, persisted list-level rule-hit statistics.
 *
 * Privacy: the service passes a query name only to compute an attribution in memory; no domain,
 * rule text, URL or browsing history is ever stored. Persistence holds only the aggregate numbers
 * and safe list display names produced by [RuleHitStatsPolicy.encode]. Writes are throttled like
 * [DnsStatsRepository] (plus an immediate write when a list change restarts the period), so normal
 * queries never cause per-query IO.
 */
object RuleHitStatsRepository {

    private const val PREFS_NAME = DnsStatsRepository.PREFS_NAME
    private const val KEY_DATA = "rule_hit_stats_v1"
    private const val PERSIST_INTERVAL_MILLIS = 5_000L

    /** Observable copy for Compose; written on the main thread only. */
    var data: RuleHitStatsData by mutableStateOf(RuleHitStatsData())
        private set

    private val lock = Any()
    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private var current: RuleHitStatsData = RuleHitStatsData()
    private var prefs: SharedPreferences? = null
    private var lastPersistElapsedMillis = 0L
    private var publishScheduled = false

    fun attach(context: Context) {
        val resolved = context.applicationContext
        synchronized(lock) {
            if (prefs == null) {
                val loaded = resolved.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                prefs = loaded
                current = RuleHitStatsPolicy.decode(loaded.getString(KEY_DATA, null))
            }
        }
        schedulePublish()
    }

    /** Called by the filter assembler whenever a snapshot is published. */
    fun onSnapshotPublished(snapshot: FilterSnapshot, nowMillis: Long = System.currentTimeMillis()) {
        if (snapshot.version == 0L) return
        update(nowMillis) { existing ->
            RuleHitStatsPolicy.onSnapshotPublished(existing, snapshot, nowMillis)
        }
    }

    /** Records one locally blocked query (the domain is used only for attribution, never stored). */
    fun recordBlock(
        domain: String,
        snapshot: FilterSnapshot,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        if (snapshot.isEmpty) return
        update(nowMillis) { existing ->
            RuleHitStatsPolicy.recordBlock(existing, snapshot, domain, nowMillis)
        }
    }

    /** Records one locally allowed query that still went upstream. */
    fun recordAllow(
        domain: String,
        snapshot: FilterSnapshot,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        if (snapshot.isEmpty) return
        update(nowMillis) { existing ->
            RuleHitStatsPolicy.recordAllow(existing, snapshot, domain, nowMillis)
        }
    }

    fun persistNow(nowMillis: Long = System.currentTimeMillis()) {
        schedulePublish()
        persist(nowMillis, force = true)
    }

    private fun update(nowMillis: Long, transform: (RuleHitStatsData) -> RuleHitStatsData) {
        var periodChanged = false
        synchronized(lock) {
            val previous = current
            val next = transform(previous)
            current = next
            periodChanged = previous.periodStartMillis != next.periodStartMillis ||
                previous.sourceSignature != next.sourceSignature
        }
        schedulePublish()
        persist(nowMillis, force = periodChanged)
    }

    private fun schedulePublish() {
        val shouldPost = synchronized(lock) {
            if (publishScheduled) {
                false
            } else {
                publishScheduled = true
                true
            }
        }
        if (!shouldPost) return
        mainHandler.post {
            val latest = synchronized(lock) {
                publishScheduled = false
                current
            }
            data = latest
        }
    }

    private fun persist(nowMillis: Long, force: Boolean) {
        val store = prefs ?: return
        val nowElapsed = SystemClock.elapsedRealtime()
        val due = synchronized(lock) {
            if (!force && nowElapsed - lastPersistElapsedMillis < PERSIST_INTERVAL_MILLIS) {
                false
            } else {
                lastPersistElapsedMillis = nowElapsed
                true
            }
        }
        if (!due) return
        val encoded = synchronized(lock) { RuleHitStatsPolicy.encode(current) }
        store.edit()
            .putString(KEY_DATA, encoded)
            .putLong("rule_hit_stats_updated_at", nowMillis)
            .apply()
    }
}
