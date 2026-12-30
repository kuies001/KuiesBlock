package tw.kuies.block.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Process-wide holder for the bounded DNS health ledger, shared by the VPN service and the UI.
 *
 * Same cost model as [DnsStatsRepository]: counters are updated in memory on the query path and
 * flushed to one preference file on a throttle, so a burst of queries never causes one disk write
 * per query. The key is new and additive, so an install upgrading from v0.7.1 keeps its existing
 * daily counters untouched. Only aggregate numbers are stored (see [DnsHealthBucket]).
 */
object DnsHealthRepository {

    private const val PREFS_NAME = DnsStatsRepository.PREFS_NAME
    private const val KEY_LEDGER = "dns_health_ledger_v1"
    private const val PERSIST_INTERVAL_MILLIS = 5_000L

    var summary: DnsHealthSummary by mutableStateOf(
        DnsHealthSummary.empty(System.currentTimeMillis())
    )
        private set

    private val lock = Any()
    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private var ledger = DnsHealthLedger.EMPTY
    private var prefs: SharedPreferences? = null
    private var lastPersistElapsedMillis = 0L
    private var publishScheduled = false

    /** Idempotent; both the Activity and the service call it so they share one ledger. */
    fun attach(context: Context) {
        val resolved = context.applicationContext
        synchronized(lock) {
            if (prefs == null) {
                val loaded = resolved.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                prefs = loaded
                ledger = DnsHealthLedger.decode(loaded.getString(KEY_LEDGER, null))
            }
        }
        schedulePublish()
    }

    fun recordQuery(nowMillis: Long = System.currentTimeMillis()) =
        mutate(nowMillis) { it.recordQuery(nowMillis) }

    fun recordUpstreamSuccess(
        latencyMillis: Long,
        nxdomain: Boolean,
        nowMillis: Long = System.currentTimeMillis()
    ) = mutate(nowMillis) { it.recordUpstreamSuccess(nowMillis, latencyMillis, nxdomain) }

    fun recordUpstreamFailure(
        latencyMillis: Long?,
        nowMillis: Long = System.currentTimeMillis()
    ) = mutate(nowMillis) { it.recordUpstreamFailure(nowMillis, latencyMillis) }

    fun recordLocalBlock(nowMillis: Long = System.currentTimeMillis()) =
        mutate(nowMillis) { it.recordLocalBlock(nowMillis) }

    fun recordLocalAllow(nowMillis: Long = System.currentTimeMillis()) =
        mutate(nowMillis) { it.recordLocalAllow(nowMillis) }

    fun recordTransientSwitchFailure(nowMillis: Long = System.currentTimeMillis()) =
        mutate(nowMillis) { it.recordTransientSwitchFailure(nowMillis) }

    fun recordProbe(nowMillis: Long = System.currentTimeMillis()) =
        mutate(nowMillis) { it.recordProbe(nowMillis) }

    fun recordFallbackSwitch(nowMillis: Long = System.currentTimeMillis()) =
        mutate(nowMillis) { it.recordFallbackSwitch(nowMillis) }

    /** Recomputes the visible window, e.g. after the hour rolls over or on resume. */
    fun refresh(nowMillis: Long = System.currentTimeMillis()) {
        schedulePublish()
        persist(nowMillis, force = false)
    }

    fun persistNow(nowMillis: Long = System.currentTimeMillis()) {
        schedulePublish()
        persist(nowMillis, force = true)
    }

    private fun mutate(nowMillis: Long, transform: (DnsHealthLedger) -> DnsHealthLedger) {
        synchronized(lock) { ledger = transform(ledger) }
        schedulePublish()
        persist(nowMillis, force = false)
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
                ledger.summary(System.currentTimeMillis())
            }
            summary = latest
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
        val encoded = synchronized(lock) { ledger.encode() }
        store.edit()
            .putString(KEY_LEDGER, encoded)
            .putLong("dns_health_updated_at", nowMillis)
            .apply()
    }
}
