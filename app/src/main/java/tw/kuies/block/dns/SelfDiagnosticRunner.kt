package tw.kuies.block.dns

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import java.net.UnknownHostException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random
import tw.kuies.block.data.DnsHealthRepository
import tw.kuies.block.dns.message.DnsMessageReader
import tw.kuies.block.dns.message.DnsMessageWriter
import tw.kuies.block.doh.DohEndpointOutcome
import tw.kuies.block.doh.DohEndpointPolicy
import tw.kuies.block.doh.DohFailure
import tw.kuies.block.doh.DohTransport
import tw.kuies.block.doh.HostnameResolver
import tw.kuies.block.doh.OkHttpDohTransport
import tw.kuies.block.doh.PlainDnsBootstrap
import tw.kuies.block.doh.VpnSocketProtector
import tw.kuies.block.filter.LocalFilterPolicy
import tw.kuies.block.vpn.KuiesVpnService
import tw.kuies.block.vpn.UnderlyingNetworkFinder
import tw.kuies.block.vpn.UnderlyingTransport

/**
 * One-shot, non-destructive self-diagnostic.
 *
 * Reuses the app's existing path pieces — [UnderlyingNetworkFinder], [PlainDnsBootstrap],
 * [DohEndpointPolicy] and [OkHttpDohTransport] with default TLS verification — against the
 * configured primary endpoint and the fixed encrypted backup endpoint. It only sends a query for
 * the public test domain [SelfDiagnosticPolicy.PROBE_DOMAIN], never a user query, never changes
 * DNS settings, Private DNS, VPN configuration or the backup state, and its probes do not pass
 * through the service's query path so they are not counted as user queries.
 *
 * All work is bounded: each exchange has a short call timeout, bootstrap lookups have a 1 s
 * timeout, the two endpoints run concurrently and the whole pass has a hard 12 s ceiling. Must be
 * called from a background thread. [cancel] flips a flag and closes the diagnostic transports.
 */
class SelfDiagnosticRunner(
    private val context: Context,
    private val config: DnsConfig,
    private val backupEnabled: Boolean,
    private val privateDnsMode: PrivateDnsMode,
    private val usableRuleCount: Int,
    private val pausedByUser: Boolean
) {

    private val cancelled = AtomicBoolean(false)

    @Volatile
    private var primaryTransport: DohTransport? = null

    @Volatile
    private var backupTransport: DohTransport? = null

    fun cancel() {
        cancelled.set(true)
        runCatching { primaryTransport?.close() }
        runCatching { backupTransport?.close() }
    }

    /** Runs the diagnostic; returns null when the caller cancelled it (never a partial fake result). */
    fun run(): SelfDiagnosticReport? {
        val runStartedAt = SystemClock.elapsedRealtime()
        val systemExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "kuies-diagnostic-system").apply { isDaemon = true }
        }
        val systemFuture = systemExecutor.submit<SystemResolverDiagnostic> { probeSystemResolver() }
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val underlying = UnderlyingNetworkFinder.find(manager)
        val network = when {
            underlying == null -> NetworkDiagnostic(
                kind = NetworkKind.NONE,
                validated = null,
                state = DiagnosticState.FAILED
            )
            else -> NetworkDiagnostic(
                kind = when (underlying.candidate.transport) {
                    UnderlyingTransport.CELLULAR -> NetworkKind.CELLULAR
                    UnderlyingTransport.LOCAL -> NetworkKind.LOCAL_LAN
                    UnderlyingTransport.OTHER -> NetworkKind.OTHER
                },
                validated = underlying.candidate.validated,
                state = if (underlying.candidate.validated) {
                    DiagnosticState.OK
                } else {
                    DiagnosticState.DEGRADED
                }
            )
        }
        val rules = RuleEffectDiagnostic(
            state = LocalFilterPolicy.state(privateDnsMode, usableRuleCount, pausedByUser),
            usableRuleCount = usableRuleCount
        )

        if (underlying == null || underlying.dnsServers.isEmpty()) {
            val systemResolver = awaitSystemResolver(systemExecutor, systemFuture, runStartedAt)
            return SelfDiagnosticReport(
                checkedAtMillis = System.currentTimeMillis(),
                network = network,
                primary = EndpointDiagnostic(DiagnosticState.UNKNOWN),
                backup = if (backupEnabled) {
                    EndpointDiagnostic(DiagnosticState.UNKNOWN)
                } else {
                    EndpointDiagnostic(DiagnosticState.DISABLED)
                },
                tls = TlsDiagnostic(DiagnosticState.UNKNOWN),
                rules = rules,
                privateDnsMode = privateDnsMode,
                systemResolver = systemResolver
            )
        }

        val protector = object : VpnSocketProtector {
            override fun protect(socket: Socket): Boolean = KuiesVpnService.protectActiveSocket(socket)

            override fun protect(socket: DatagramSocket): Boolean = KuiesVpnService.protectActiveSocket(socket)
        }
        val bootstrap = PlainDnsBootstrap(
            protector = protector,
            servers = underlying.dnsServers,
            timeoutMillis = BOOTSTRAP_TIMEOUT_MILLIS
        )
        val resolver = HostnameResolver { host -> bootstrap.resolve(host) }
        val primaryEndpoint = when (val outcome = DohEndpointPolicy.build(config)) {
            is DohEndpointOutcome.Ok -> outcome.endpoint
            is DohEndpointOutcome.Invalid -> null
        }
        val pool = Executors.newFixedThreadPool(2) { runnable ->
            Thread(runnable, "kuies-diagnostic").apply { isDaemon = true }
        }
        val primaryRef = AtomicReference(
            EndpointDiagnostic(
                state = if (primaryEndpoint == null) DiagnosticState.FAILED else DiagnosticState.UNKNOWN,
                failure = if (primaryEndpoint == null) DohFailure.INVALID_ENDPOINT else null
            )
        )
        val backupRef = AtomicReference(
            if (backupEnabled) {
                EndpointDiagnostic(DiagnosticState.UNKNOWN)
            } else {
                EndpointDiagnostic(DiagnosticState.DISABLED)
            }
        )

        if (primaryEndpoint != null) {
            pool.execute {
                val transport = OkHttpDohTransport(
                    endpoint = primaryEndpoint,
                    protector = protector,
                    resolver = resolver,
                    callTimeoutMillis = PRIMARY_CALL_TIMEOUT_MILLIS,
                    connectTimeoutMillis = CONNECT_TIMEOUT_MILLIS,
                    readTimeoutMillis = READ_TIMEOUT_MILLIS
                )
                primaryTransport = transport
                if (cancelled.get()) {
                    runCatching { transport.close() }
                    return@execute
                }
                primaryRef.set(probe(transport))
                runCatching { transport.close() }
            }
        }
        if (backupEnabled) {
            pool.execute {
                val transport = OkHttpDohTransport(
                    endpoint = DohEndpointPolicy.CLOUDFLARE_FALLBACK,
                    protector = protector,
                    resolver = resolver,
                    callTimeoutMillis = BACKUP_CALL_TIMEOUT_MILLIS,
                    connectTimeoutMillis = BACKUP_CONNECT_TIMEOUT_MILLIS,
                    readTimeoutMillis = BACKUP_READ_TIMEOUT_MILLIS
                )
                backupTransport = transport
                if (cancelled.get()) {
                    runCatching { transport.close() }
                    return@execute
                }
                backupRef.set(probe(transport))
                runCatching { transport.close() }
            }
        }
        pool.shutdown()
        val finished = try {
            pool.awaitTermination(TOTAL_BOUND_MILLIS, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!finished) {
            pool.shutdownNow()
            cancel()
            awaitSystemResolver(systemExecutor, systemFuture, runStartedAt)
            return null
        }
        if (cancelled.get()) {
            awaitSystemResolver(systemExecutor, systemFuture, runStartedAt)
            return null
        }
        val primary = primaryRef.get()
        val backup = backupRef.get()
        val systemResolver = awaitSystemResolver(systemExecutor, systemFuture, runStartedAt)
        return SelfDiagnosticReport(
            checkedAtMillis = System.currentTimeMillis(),
            network = network,
            primary = primary,
            backup = backup,
            tls = SelfDiagnosticPolicy.tls(primary, backup),
            rules = rules,
            privateDnsMode = privateDnsMode,
            systemResolver = systemResolver
        )
    }

    /**
     * Uses Android's system resolver for the fixed public test domain only. This path may be the
     * VPN's own DNS (off/automatic) or Android Private DNS (strict); it never measures the App's
     * DoH endpoint health and never reads or logs the resolved addresses.
     */
    private fun probeSystemResolver(): SystemResolverDiagnostic {
        val startedAt = SystemClock.elapsedRealtime()
        return try {
            val addresses = InetAddress.getAllByName(SelfDiagnosticPolicy.PROBE_DOMAIN)
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            SystemResolverDiagnostic(
                state = if (addresses.isNotEmpty()) DiagnosticState.OK else DiagnosticState.FAILED,
                addressCount = addresses.size,
                elapsedMillis = elapsed
            )
        } catch (unknown: UnknownHostException) {
            SystemResolverDiagnostic(
                state = DiagnosticState.FAILED,
                elapsedMillis = SystemClock.elapsedRealtime() - startedAt
            )
        } catch (error: Exception) {
            SystemResolverDiagnostic(
                state = DiagnosticState.UNKNOWN,
                elapsedMillis = SystemClock.elapsedRealtime() - startedAt
            )
        }
    }

    private fun awaitSystemResolver(
        executor: java.util.concurrent.ExecutorService,
        future: Future<SystemResolverDiagnostic>,
        runStartedAt: Long
    ): SystemResolverDiagnostic {
        val remaining = (TOTAL_BOUND_MILLIS - (SystemClock.elapsedRealtime() - runStartedAt))
            .coerceAtLeast(100L)
        return try {
            future.get(remaining, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            future.cancel(true)
            SystemResolverDiagnostic(DiagnosticState.UNKNOWN)
        } catch (_: Exception) {
            SystemResolverDiagnostic(DiagnosticState.UNKNOWN)
        } finally {
            executor.shutdownNow()
        }
    }

    private fun probe(transport: DohTransport): EndpointDiagnostic {
        // Counted as a diagnostic probe only; never as a user query or in the success-rate denominator.
        DnsHealthRepository.recordProbe()
        val query = DnsMessageWriter.buildQuery(
            transactionId = Random.nextInt(0x10000),
            name = SelfDiagnosticPolicy.PROBE_DOMAIN,
            type = DnsMessageReader.TYPE_A,
            ednsUdpPayloadSize = 4096
        )
        val startedAt = SystemClock.elapsedRealtime()
        val result = runCatching { transport.exchange(query) }.getOrNull()
        val latencyMillis = SystemClock.elapsedRealtime() - startedAt
        if (cancelled.get()) return EndpointDiagnostic(DiagnosticState.NOT_TESTED)
        return SelfDiagnosticPolicy.endpointFromResult(result, latencyMillis)
    }

    companion object {
        private const val BOOTSTRAP_TIMEOUT_MILLIS = 1_000
        private const val PRIMARY_CALL_TIMEOUT_MILLIS = 5_000L
        private const val BACKUP_CALL_TIMEOUT_MILLIS = 4_000L
        private const val CONNECT_TIMEOUT_MILLIS = 3_000L
        private const val READ_TIMEOUT_MILLIS = 3_000L
        private const val BACKUP_CONNECT_TIMEOUT_MILLIS = 2_500L
        private const val BACKUP_READ_TIMEOUT_MILLIS = 2_500L
        private const val TOTAL_BOUND_MILLIS = 12_000L
    }
}
