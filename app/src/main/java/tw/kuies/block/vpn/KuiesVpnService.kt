package tw.kuies.block.vpn

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.OsConstants
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import tw.kuies.block.R
import tw.kuies.block.core.DnsPath
import tw.kuies.block.core.ProtectionError
import tw.kuies.block.core.ProtectionState
import tw.kuies.block.core.ProtectionStateRules
import tw.kuies.block.core.ProtectionStatusHolder
import tw.kuies.block.data.AppExclusionApplyStatus
import tw.kuies.block.data.AppExclusionStore
import tw.kuies.block.data.AppSettingsStore
import tw.kuies.block.data.DnsHealthRepository
import tw.kuies.block.data.DnsStatsRepository
import tw.kuies.block.data.RuleHitStatsRepository
import tw.kuies.block.dns.DnsConfig
import tw.kuies.block.dns.DnsConfigStore
import tw.kuies.block.dns.DnsFallbackDecision
import tw.kuies.block.dns.DnsFallbackMachine
import tw.kuies.block.dns.DnsFallbackPolicy
import tw.kuies.block.dns.DnsFallbackStatus
import tw.kuies.block.dns.DnsProtocol
import tw.kuies.block.dns.DnsResponseHealth
import tw.kuies.block.dns.DnsResponseHealthPolicy
import tw.kuies.block.dns.DnsUpstreamRole
import tw.kuies.block.dns.DnsUpstreamServingPolicy
import tw.kuies.block.dns.PrivateDnsSettings
import tw.kuies.block.dns.message.DnsMessageReader
import tw.kuies.block.dns.message.DnsMessageWriter
import tw.kuies.block.dns.message.DnsRcode
import tw.kuies.block.dns.message.DnsResponseOutcome
import tw.kuies.block.dns.packet.DnsReplyPolicy
import tw.kuies.block.dns.packet.DnsTunnelOutcome
import tw.kuies.block.dns.packet.DnsTunnelPacketParser
import tw.kuies.block.dns.packet.PacketDropReason
import tw.kuies.block.dns.packet.TunnelDnsQuery
import tw.kuies.block.dns.packet.UdpDnsReplyWriter
import tw.kuies.block.doh.DohEndpointOutcome
import tw.kuies.block.doh.DohEndpointPolicy
import tw.kuies.block.doh.DohFailure
import tw.kuies.block.doh.DohResult
import tw.kuies.block.doh.DohTransport
import tw.kuies.block.doh.HostnameResolver
import tw.kuies.block.doh.OkHttpDohTransport
import tw.kuies.block.doh.PlainDnsBootstrap
import tw.kuies.block.doh.VpnSocketProtector
import tw.kuies.block.doh.toProtectionError
import tw.kuies.block.filter.FilterCoordinatorHolder
import tw.kuies.block.filter.FilterPauseHolder
import tw.kuies.block.filter.FilterSnapshotHolder
import tw.kuies.block.filter.LocalFilterStats

/**
 * The DNS-only local VPN.
 *
 * How it protects the user's normal connectivity:
 *  * Only the virtual DNS address is added as a /32 route, so only DNS traffic enters the tunnel;
 *    HTTPS, video and everything else keeps using the underlying network untouched.
 *  * No default route is ever added, and IPv6 is never configured.
 *  * Upstream sockets are protected, so the DoH connection cannot re-enter the tunnel.
 *  * Protection is only reported as active after a real DoH round trip succeeds.
 *  * When the DNS path keeps failing the service fails open: it tears the tunnel down so the
 *    system resolver takes over again, and says so plainly.
 *
 * Scope: IPv4 UDP DNS only. DNS-over-TCP and IPv6 DNS are not intercepted in this version, which
 * is documented in the UI and the release notes.
 */
class KuiesVpnService : VpnService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val notifications by lazy { VpnNotifications(this) }
    private val random = Random(System.nanoTime())
    private val writeLock = Any()
    private val loggedDrops = ConcurrentHashMap.newKeySet<PacketDropReason>()
    private val loggedDropDetails = ConcurrentHashMap.newKeySet<String>()
    private val verificationInFlight = AtomicBoolean(false)

    /** Guards the one backup round trip and the one primary probe that may run at a time. */
    private val backupProbeInFlight = AtomicBoolean(false)
    private val recoveryProbeInFlight = AtomicBoolean(false)
    private val disableVerifyInFlight = AtomicBoolean(false)

    /**
     * The primary/backup decision for this tunnel generation. Replaced only by a restart, never by a
     * network change, so switching the upstream never rebuilds the tunnel.
     */
    @Volatile
    private var fallback: DnsFallbackMachine? = null

    @Volatile
    private var backupTransport: DohTransport? = null

    /** Set when a start already spent its primary attempts and moved on to the backup. */
    private var startupTriedBackup = false

    /**
     * Set by [requestFailOpen]. A late probe result must not be able to turn a failed start back
     * into 「防護已啟用」 after the decision to fail open was already made.
     */
    @Volatile
    private var failingOpen = false

    /** Which DNS path this run actually installed; reported to the UI so it never overclaims. */
    private var activeDnsPath: DnsPath = DnsPath.INTERCEPTED

    private var startupBudget: StartupBudget? = null
    private var startupTimeline: StartupTimeline? = null

    /** Debug builds only; a release build never writes these timings. */
    private val debugLoggingEnabled: Boolean by lazy {
        (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    /** Fires once if the startup sequence has not reached a decision within the budget. */
    private val startupWatchdog = Runnable {
        if (running && ProtectionStatusHolder.state == ProtectionState.STARTING) {
            Log.w(TAG, "Startup budget exhausted without a verified DNS round trip.")
            if (fallback?.enabled == true) {
                announceFallback(DnsFallbackStatus.UNAVAILABLE)
            }
            requestFailOpen(ProtectionError.DNS_TIMEOUT)
        }
    }

    private var tunnel: ParcelFileDescriptor? = null
    private var tunnelInput: FileInputStream? = null

    /**
     * The exclusion set that produced the currently established tunnel.
     *
     * Kept for one purpose: if a new set cannot be established, the service can retry the set that
     * was known to work instead of failing open on the user's first change. Never used as the desired
     * setting.
     */
    @Volatile
    private var appliedExcludedPackages: Set<String> = emptySet()

    /** A coalesced request to re-establish the tunnel after the user changed app exclusions. */
    private val exclusionRebuildRunner = Runnable {
        if (running) restartTunnel()
    }

    /** The user moved the backup switch while protection was running. */
    private val dnsFallbackSettingRunner = Runnable { applyDnsFallbackSetting() }

    /** The low-frequency probe that checks whether the primary can be trusted again. */
    private val recoveryProbeRunner = Runnable { probePrimaryForRecovery() }

    // Written on the main thread, read from the reader and worker threads.
    @Volatile
    private var tunnelOutput: FileOutputStream? = null

    @Volatile
    private var transport: DohTransport? = null

    @Volatile
    private var routePlan: VpnRoutePlan? = null

    @Volatile
    private var running = false

    private var readerThread: Thread? = null
    private var workers: ThreadPoolExecutor? = null
    private var authorizationRevoked = false
    private var probeAttempts = 0
    private var probeHost: String = DnsConfig.DEFAULT_HOST
    private var queueFullLogged = false

    private var stopState: ProtectionState? = null
    private var stopError: ProtectionError? = null

    private var connectivity: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    /**
     * Every non-VPN network the callback has reported, and the network the tunnel is currently
     * declared to ride on. Main thread only: everything that touches them already runs on
     * [mainHandler], and teardown clears both so a stopped tunnel keeps nothing.
     */
    private val detectedUnderlying = HashMap<Long, UnderlyingNetworkInfo>()
    private var appliedUnderlying: UnderlyingNetworkInfo? = null

    /** Picks the network to ride on, with validation and stability gates. Main thread only. */
    private val underlyingSwitcher = UnderlyingNetworkSwitcher()

    /**
     * A staged transport swap waiting for a real DoH round trip through the new network. While it
     * is pending the previous transports stay open, so a failed verification can be rolled back
     * without ever closing the path that was still working.
     */
    private data class PendingTransportSwitch(
        val generation: Long,
        val activeRole: DnsUpstreamRole,
        val previousUnderlying: UnderlyingNetworkInfo,
        val previousCandidate: UnderlyingCandidate,
        val previousTransport: DohTransport?,
        val previousBackup: DohTransport?,
        val target: UnderlyingNetworkInfo,
        val targetTransport: DohTransport?,
        val targetBackup: DohTransport?
    )

    private var pendingSwitch: PendingTransportSwitch? = null

    /**
     * Incremented whenever the live DoH transport changes, so async results captured from an old
     * transport cannot fail or reconfigure the replacement.
     */
    @Volatile
    private var transportGeneration = 0L

    /** Bounded switch window in which query failures are handover transients, not upstream faults. */
    private val switchFailureGrace = SwitchFailureGrace()

    /** Bounded reconnect budget after the network path disappears; never extended by new events. */
    private val reconnectWindow = ReconnectWindow()

    /** True while the tunnel is waiting for a verified DoH path after a network change. Main thread. */
    @Volatile
    private var reconnectActive = false

    /** Serial for reconnect probes, so a result from a replaced transport is ignored. */
    private var reconnectProbeEpoch = 0

    private var reconnectProbeInFlight = false

    private val reconnectProbeRunner = Runnable { probeReconnect() }

    private val reconnectTimeoutRunner = Runnable { onReconnectTimeout() }

    private var lastUnderlyingTrigger = "event"

    /** True while one coalesced evaluation or stability timer is already queued on the main thread. */
    private var alignScheduled = false

    private val underlyingAlignRunner = Runnable {
        alignScheduled = false
        alignUnderlyingNetwork(lastUnderlyingTrigger)
    }

    private val switchVerifyTimeoutRunner = Runnable { onSwitchVerificationTimeout() }

    /**
     * The network this start was planned with. It is declared to the system in [establishAndServe],
     * because `setUnderlyingNetworks` only succeeds once the tunnel exists.
     */
    private var startupUnderlying: UnderlyingNetworkInfo? = null

    /**
     * The declaration actually installed, or null when no tunnel is running. The Private DNS change
     * handler compares against it, so an identical, coalesced or stale notification cannot rebuild.
     */
    private var appliedDeclaration: TunnelDeclaration? = null

    /**
     * Bumped for every start attempt. Async results (DNS verification, the E1 bootstrap) carry the
     * generation they were started under, so a result that arrives after the tunnel was replaced is
     * discarded instead of corrupting the new one.
     */
    @Volatile
    private var tunnelGeneration = 0

    private var privateDnsObserver: ContentObserver? = null

    /**
     * Debounced reaction to Android's Private DNS setting changing while protection runs. Both keys
     * can change together and some ROMs notify more than once, so repeats are collapsed into one
     * evaluation; the evaluation itself is a pure comparison, so it still cannot rebuild by itself.
     */
    private val privateDnsChangeRunner = Runnable { handlePrivateDnsChange() }

    private val privateDnsObserverCallback = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            if (!running) return
            mainHandler.removeCallbacks(privateDnsChangeRunner)
            mainHandler.postDelayed(privateDnsChangeRunner, PRIVATE_DNS_CHANGE_DEBOUNCE_MILLIS)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // Stop must always win, even mid-start: it clears the pending retries and tears down.
            Log.i(TAG, "Explicit stop requested via ACTION_STOP.")
            stopProtectionByUser()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_REBUILD) {
            // The user changed the per-app exclusions while protection was running. Coalesce bursts,
            // then rebuild the tunnel; the desired set is read when establish() is about to run.
            if (running) {
                mainHandler.removeCallbacks(exclusionRebuildRunner)
                mainHandler.postDelayed(exclusionRebuildRunner, EXCLUSION_REBUILD_DEBOUNCE_MILLIS)
            }
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_DNS_FALLBACK_CHANGED) {
            // The switch may be moved more than once quickly; only the last value matters and the
            // service reads it from the store, so bursts collapse into one evaluation.
            if (running) {
                mainHandler.removeCallbacks(dnsFallbackSettingRunner)
                mainHandler.postDelayed(dnsFallbackSettingRunner, DNS_FALLBACK_CHANGE_DEBOUNCE_MILLIS)
            }
            return START_NOT_STICKY
        }
        if (!VpnAuthorization.isGranted(this)) {
            Log.w(TAG, "Start requested without VPN authorization; not starting protection.")
            authorizationRevoked = true
            stopState = ProtectionStateRules.afterAuthorizationRevoked()
            stopError = null
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            startProtection()
        }
        // Never sticky: a killed or stopped service must not be restarted with a null intent.
        return START_NOT_STICKY
    }

    // --- start -------------------------------------------------------------------------------

    private fun startProtection() {
        running = true
        isRunning = true
        // The authoritative answer to "did the system's Always-on VPN start this tunnel?", which the boot
        // receiver cannot obtain: `isAlwaysOn()` is an instance method, so it only exists once a
        // VpnService does. Unconditional on purpose — one of the few intentional informational lines,
        // like the activation one, and it carries a boolean rather than anything about the user.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Log.i(TAG, "Protection starting; alwaysOn=${isAlwaysOn()}")
        }
        // One generation per start attempt: async results tagged with an older one are discarded.
        tunnelGeneration++
        transportGeneration++
        pendingSwitch = null
        mainHandler.removeCallbacks(switchVerifyTimeoutRunner)
        mainHandler.removeCallbacks(reconnectTimeoutRunner)
        mainHandler.removeCallbacks(reconnectProbeRunner)
        alignScheduled = false
        underlyingSwitcher.reset()
        switchFailureGrace.close()
        reconnectWindow.clear()
        reconnectActive = false
        reconnectProbeInFlight = false
        reconnectProbeEpoch++
        failingOpen = false
        startupTriedBackup = false
        val fallbackMachine = DnsFallbackMachine(
            AppSettingsStore(this).load().dnsAutoFallbackEnabled
        )
        fallback = fallbackMachine
        ProtectionStatusHolder.updateDnsFallback(fallbackMachine.status)
        val timeline = StartupTimeline { SystemClock.elapsedRealtime() }
        startupTimeline = timeline
        startupBudget = StartupBudget(STARTUP_TOTAL_TIMEOUT_MILLIS) { SystemClock.elapsedRealtime() }
        // A hard ceiling: the UI can never sit on 「準備中」 longer than this, whatever happens.
        mainHandler.postDelayed(startupWatchdog, STARTUP_TOTAL_TIMEOUT_MILLIS)
        activeService = this
        DnsStatsRepository.attach(this)
        DnsHealthRepository.attach(this)
        RuleHitStatsRepository.attach(this)
        FilterPauseHolder.attach(this)
        notifications.ensureChannel()
        notifications.cancelStopped()
        startForegroundCompat(
            notifications.buildOngoing(
                getString(R.string.notification_starting_title),
                getString(R.string.notification_starting_text)
            )
        )
        ProtectionStatusHolder.update(ProtectionStateRules.afterServiceStarting())

        connectivity = getSystemService(ConnectivityManager::class.java)
        val findStartedAt = SystemClock.elapsedRealtime()
        val underlying = UnderlyingNetworkFinder.find(connectivity)
        logStartupDebug("underlyingNetworkFindMs=${SystemClock.elapsedRealtime() - findStartedAt}")
        if (underlying == null) {
            Log.w(TAG, "No usable non-VPN network for the DoH bootstrap.")
            requestFailOpen(ProtectionError.NO_UNDERLYING_NETWORK)
            return
        }
        // Recorded, not yet declared: VpnService.setUnderlyingNetworks only succeeds once the VPN is
        // established, so the tunnel declares this in establishAndServe(), right after establish().
        startupUnderlying = underlying
        detectedUnderlying[underlying.candidate.handle] = underlying
        timeline.mark("underlyingReady")

        // Validate the transport before creating a tunnel we could not serve.
        val created = createTransport(underlying.dnsServers)
        if (created == null) {
            requestFailOpen(ProtectionError.ENDPOINT_NOT_DOH)
            return
        }
        transport = created
        // The backup is created but never contacted until the primary actually fails; building an
        // OkHttp client opens no socket, so keeping it ready costs no network traffic.
        if (fallbackMachine.enabled) {
            backupTransport = createBackupTransport(underlying.dnsServers)
            if (backupTransport == null) {
                Log.w(TAG, "The backup DoH transport could not be created; only fail-open remains.")
            }
        }
        timeline.mark("transportReady")

        val plan = VpnRoutePlan.DEFAULT
        val problems = VpnRoutePlanPolicy.problemsWith(plan)
        if (problems.isNotEmpty()) {
            Log.e(TAG, "Refusing an unsafe route plan: ${problems.joinToString()}")
            requestFailOpen(ProtectionError.TUN_ESTABLISH_FAILED)
            return
        }
        routePlan = plan

        // Publish the local filter's rules before the tunnel can serve a query. The snapshot comes
        // from stored settings and stored list text only, so it needs no network — and it is posted
        // to the coordinator's own thread, so this (main) thread never waits for a parse.
        FilterCoordinatorHolder.get(this).publishCurrentAsync()

        // One place only decides the tunnel configuration; nothing else branches on the mode.
        val privateDns = PrivateDnsSettings.read(this)
        val strictPrivateDns = privateDns.isStrictHostname
        val experimentMode = DnsExperiment.mode(this, strictPrivateDns)
        logStartupDebug(
            "dnsDiag stage=start privateDnsMode=${privateDns.mode.name} strict=$strictPrivateDns " +
                "configured=${experimentMode.name} override=${DnsExperiment.armedMode()?.name ?: "none"} " +
                "generation=$tunnelGeneration"
        )
        if (experimentMode == DnsExperimentMode.E1_REAL_DOT_ADDRESS) {
            // E1 needs the real DoT address, and the bootstrap blocks: resolve off the main thread.
            resolveRealDotAddress(underlying.dnsServers, plan, timeline)
            return
        }
        val declaration = DnsExperimentPlanner.declarationFor(experimentMode, plan, realDotAddress = null)
        if (declaration == null) {
            Log.e(TAG, "No safe tunnel declaration for $experimentMode.")
            requestFailOpen(ProtectionError.TUN_ESTABLISH_FAILED)
            return
        }
        establishAndServe(declaration, plan, timeline)
    }

    /**
     * Resolves the real DoT server address for the E1 experiment on a background thread, then
     * continues the start on the main thread. It never falls back to a hard-coded or unverified
     * address: without a resolved address the experiment is abandoned and protection fails open,
     * so a test tunnel that could break the network is never created.
     */
    private fun resolveRealDotAddress(
        underlyingDnsServers: List<InetSocketAddress>,
        plan: VpnRoutePlan,
        timeline: StartupTimeline
    ) {
        val host = DnsConfigStore(this).load().host
        val bootstrap = PlainDnsBootstrap(socketProtector(), underlyingDnsServers)
        val generation = tunnelGeneration
        val thread = Thread({
            val startedAt = SystemClock.elapsedRealtime()
            val addresses = runCatching { bootstrap.resolve(host) }.getOrDefault(emptyList())
            val ipv4 = addresses.firstOrNull { it is Inet4Address }?.hostAddress
            logStartupDebug(
                "e1DotResolveMs=${SystemClock.elapsedRealtime() - startedAt} resolvedCount=${addresses.size}"
            )
            if (LOG_DROP_ENDPOINTS) {
                // Temporary address form, debug only, gated on the same switch as the drop detail.
                Log.d(TAG, "e1DotAddress=${ipv4 ?: "none"}")
            }
            mainHandler.post {
                // A resolution started for an earlier start attempt must not build a tunnel now.
                if (generation != tunnelGeneration) return@post
                if (!running) return@post
                val declaration = DnsExperimentPlanner.declarationFor(
                    DnsExperimentMode.E1_REAL_DOT_ADDRESS,
                    plan,
                    ipv4
                )
                if (declaration == null) {
                    Log.w(TAG, "E1 has no usable real DoT address; not establishing a tunnel.")
                    requestFailOpen(ProtectionError.DNS_UNREACHABLE)
                    return@post
                }
                establishAndServe(declaration, plan, timeline)
            }
        }, "kuies-e1-dot-resolve")
        thread.isDaemon = true
        thread.start()
    }

    private fun establishAndServe(
        declaration: TunnelDeclaration,
        plan: VpnRoutePlan,
        timeline: StartupTimeline
    ) {
        val tunnelStartedAt = SystemClock.elapsedRealtime()
        val descriptor = establishTunnelWithFallback(declaration)
        logStartupDebug("tunnelEstablishMs=${SystemClock.elapsedRealtime() - tunnelStartedAt}")
        if (descriptor == null) {
            requestFailOpen(ProtectionError.TUN_ESTABLISH_FAILED)
            return
        }
        tunnel = descriptor
        tunnelInput = FileInputStream(descriptor.fileDescriptor)
        tunnelOutput = FileOutputStream(descriptor.fileDescriptor)
        // Only declaring our own virtual DNS means queries will actually reach the tunnel; anything
        // else is the strict Private DNS case where the system keeps the resolution path.
        activeDnsPath = if (declaration.dnsServer == plan.dnsServerAddress) {
            DnsPath.INTERCEPTED
        } else {
            DnsPath.SYSTEM_PRIVATE_DNS
        }
        appliedDeclaration = declaration
        logStartupDebug(
            "dnsDiag stage=established declaration=${declaration.kind(plan.dnsServerAddress)} " +
                "generation=$tunnelGeneration"
        )
        workers = newWorkerPool()
        // The tunnel exists now, so the upstream network can be declared for real, and from here on
        // it is kept aligned with the network the system is actually using.
        declareUnderlyingNetwork(startupUnderlying)
        registerUnderlyingNetworkCallback()
        registerPrivateDnsObserver()
        startReaderThread(plan)
        timeline.mark("tunnelReady")
        verifyDnsRoundTrip()
    }

    private data class TunnelEstablishResult(
        val descriptor: ParcelFileDescriptor?,
        val appliedExclusions: Set<String>
    )

    /**
     * Establishes the tunnel with the stored exclusions, and falls back once to the set that was
     * already working if the new set cannot be established.
     *
     * The desired set is read at establish time, not when the user tapped the switch, so a burst of
     * changes always converges on the latest stored choice. [AppExclusionApplyStatus] reports the
     * outcome the service actually achieved; a fallback is never reported as a successful apply.
     */
    private fun establishTunnelWithFallback(declaration: TunnelDeclaration): ParcelFileDescriptor? {
        val desired = AppExclusionStore(this).load()
        val first = establishTunnel(declaration, desired)
        if (first.descriptor != null) {
            appliedExcludedPackages = first.appliedExclusions
            // Report the user's desired set as applied even when an uninstalled entry had to be
            // skipped; the stored choice will apply again if that package is reinstalled.
            AppExclusionApplyStatus.applied(desired)
            return first.descriptor
        }

        val previous = appliedExcludedPackages
        if (desired != previous) {
            Log.w(TAG, "New per-app exclusions could not be established; retrying the previous set.")
            val fallback = establishTunnel(declaration, previous)
            if (fallback.descriptor != null) {
                appliedExcludedPackages = fallback.appliedExclusions
                AppExclusionApplyStatus.failed(desired, fallback.appliedExclusions)
                return fallback.descriptor
            }
        }

        AppExclusionApplyStatus.failed(desired, previous)
        return null
    }

    private fun establishTunnel(
        declaration: TunnelDeclaration,
        exclusions: Set<String>
    ): TunnelEstablishResult {
        return try {
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(declaration.mtu)
            .addAddress(declaration.interfaceAddress, declaration.interfacePrefixLength)
        // A null DNS server or route is how the E1/E2 experiments leave them undeclared; BASELINE
        // always supplies both, so the shipped configuration is byte-for-byte unchanged.
        declaration.dnsServer?.let { builder.addDnsServer(it) }
        declaration.dnsRoute?.let { builder.addRoute(it.address, it.prefixLength) }
        builder.setBlocking(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Restrict the tunnel to IPv4 so IPv6 can never be captured without a path to forward it.
            builder.allowFamily(OsConstants.AF_INET)
        }
        val applied = LinkedHashSet<String>(exclusions.size)
        for (packageName in SystemUidExclusion.forTunnel(exclusions, this.packageName)) {
            try {
                builder.addDisallowedApplication(packageName)
                if (!SystemUidExclusion.isSystem(packageName)) applied.add(packageName)
            } catch (_: PackageManager.NameNotFoundException) {
                // The app was uninstalled between selection and a later tunnel start. Its stored
                // choice is kept so reinstalling the same package can restore it.
                Log.w(TAG, "Skipping an excluded app that is not installed.")
            } catch (exception: Exception) {
                if (SystemUidExclusion.isSystem(packageName)) {
                    // Losing the system-UID exclusion makes the settings pages describe the tunnel
                    // again, but it must not cost the user their protection.
                    Log.w(TAG, "The platform refused the system UID exclusion: ${exception.javaClass.simpleName}")
                    continue
                }
                // A package the platform refuses must not be silently presented as excluded. Abort
                // this attempt so the caller can restore the previous working set instead.
                Log.w(TAG, "The platform rejected an excluded app: ${exception.javaClass.simpleName}")
                return TunnelEstablishResult(null, applied)
            }
        }
        TunnelEstablishResult(builder.establish(), applied)
        } catch (exception: Exception) {
            Log.e(TAG, "establish() failed: ${exception.javaClass.simpleName}")
            TunnelEstablishResult(null, emptySet())
        }
    }

    private fun createTransport(dnsServers: List<InetSocketAddress>): DohTransport? {
        val config = DnsConfigStore(this).load()
        if (config.protocol != DnsProtocol.DOH) {
            Log.e(TAG, "Configured transport is ${config.protocol}; only DoH is implemented.")
            return null
        }
        val endpoint = when (val outcome = DohEndpointPolicy.build(config)) {
            is DohEndpointOutcome.Invalid -> {
                Log.e(TAG, "Invalid DoH endpoint: ${outcome.failure}")
                return null
            }
            is DohEndpointOutcome.Ok -> outcome.endpoint
        }
        probeHost = config.host
        val protector = socketProtector()
        val bootstrap = PlainDnsBootstrap(protector, dnsServers)
        // Debug-only: separate the plain-DNS bootstrap time from the TLS/HTTP time. Logs a duration
        // and how many addresses came back — a count only, never an address.
        val timedResolver = HostnameResolver { host ->
            val startedAt = SystemClock.elapsedRealtime()
            val resolved = bootstrap.resolve(host)
            logStartupDebug(
                "dohBootstrapMs=${SystemClock.elapsedRealtime() - startedAt} resolvedCount=${resolved.size}"
            )
            resolved
        }
        return OkHttpDohTransport(
            endpoint = endpoint,
            protector = protector,
            resolver = timedResolver
        )
    }

    private fun socketProtector(): VpnSocketProtector = object : VpnSocketProtector {
        override fun protect(socket: Socket): Boolean = this@KuiesVpnService.protect(socket)

        override fun protect(socket: DatagramSocket): Boolean = this@KuiesVpnService.protect(socket)
    }

    /**
     * The fixed Cloudflare DoH transport.
     *
     * It resolves through the same protected plain-DNS bootstrap as the primary, so the lookup of the
     * backup host cannot re-enter our own tunnel, and it keeps TLS/certificate validation at OkHttp's
     * defaults. Its timeouts are shorter than the primary's: the backup is only contacted when the
     * user is already offline from the primary's point of view.
     */
    private fun createBackupTransport(dnsServers: List<InetSocketAddress>): DohTransport? {
        val protector = socketProtector()
        val bootstrap = PlainDnsBootstrap(protector, dnsServers)
        return try {
            OkHttpDohTransport(
                endpoint = DohEndpointPolicy.CLOUDFLARE_FALLBACK,
                protector = protector,
                resolver = HostnameResolver { host -> bootstrap.resolve(host) },
                callTimeoutMillis = BACKUP_CALL_TIMEOUT_MILLIS,
                connectTimeoutMillis = BACKUP_CONNECT_TIMEOUT_MILLIS,
                readTimeoutMillis = BACKUP_READ_TIMEOUT_MILLIS
            )
        } catch (exception: Exception) {
            Log.w(TAG, "Could not create the backup DoH transport: ${exception.javaClass.simpleName}")
            null
        }
    }

    /** The DNS servers of the network the tunnel is currently using, for a new bootstrap. */
    private fun currentBootstrapDnsServers(): List<InetSocketAddress> =
        appliedUnderlying?.dnsServers
            ?: startupUnderlying?.dnsServers
            ?: detectedUnderlying.values.firstOrNull()?.dnsServers
            ?: emptyList()

    /** Releases the backup client once the user has switched the feature off. */
    private fun closeBackupTransport() {
        val old = backupTransport ?: return
        backupTransport = null
        Thread({ runCatching { old.close() } }, "kuies-backup-disable").start()
    }

    private fun newWorkerPool(): ThreadPoolExecutor = ThreadPoolExecutor(
        WORKER_THREADS,
        WORKER_THREADS,
        IDLE_THREAD_SECONDS,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(QUEUE_CAPACITY),
        { runnable -> Thread(runnable, "kuies-dns-worker").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy()
    )

    // --- underlying network changes -----------------------------------------------------------

    /**
     * Declares [info] as the network the tunnel uses upstream. The result is checked: the system
     * refuses the call unless the VPN is established, and a refusal has to stay visible — an
     * unaccepted declaration is not recorded as applied, so the next event retries it.
     */
    private fun declareUnderlyingNetwork(info: UnderlyingNetworkInfo?) {
        val network = info?.network ?: return
        if (setUnderlyingNetworks(arrayOf(network))) {
            appliedUnderlying = info
            underlyingSwitcher.onApplied(info.candidate)
        } else {
            appliedUnderlying = null
            underlyingSwitcher.onAppliedCleared()
            Log.w(TAG, "The system did not accept the underlying network for the tunnel.")
        }
    }

    /**
     * Watches every non-VPN network with internet access. Which of them the tunnel uses is decided
     * afterwards by [UnderlyingNetworkPolicy], not by the order the events arrive in.
     *
     * Only one callback is ever registered: a previous registration is removed first so a failed or
     * repeated start cannot leave two callbacks racing to declare the same tunnel.
     */
    private fun registerUnderlyingNetworkCallback() {
        val manager = connectivity ?: return
        unregisterNetworkCallback()
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val generation = tunnelGeneration
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                onUnderlyingNetworkEvent(generation, network)
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                // Validation and metering are part of the ranking, so this event can move the tunnel.
                onUnderlyingNetworkEvent(generation, network)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                onUnderlyingNetworkEvent(generation, network)
            }

            override fun onLost(network: Network) {
                onUnderlyingNetworkLost(generation, network)
            }
        }
        try {
            manager.registerNetworkCallback(request, callback)
            networkCallback = callback
        } catch (exception: Exception) {
            Log.w(TAG, "Could not watch the underlying network: ${exception.javaClass.simpleName}")
        }
    }

    /**
     * One non-VPN network was reported or changed. The event only refreshes what we know about that
     * network; the network the tunnel rides on is chosen from the whole set afterwards, so a
     * cellular link-property update can no longer displace the Wi-Fi network the system is using.
     *
     * A callback can also report that a previously usable network lost a required capability
     * (INTERNET / NOT_VPN) without an `onLost`. Returning early in that case used to leave a stale
     * validated entry in [detectedUnderlying], which could later be declared after its network was
     * already gone. Such a network is removed here and the choice is re-evaluated.
     */
    private fun onUnderlyingNetworkEvent(generation: Int, network: Network) {
        val manager = connectivity ?: return
        val handle = network.networkHandle
        val detected = UnderlyingNetworkFinder.detect(manager, network)
        mainHandler.post {
            if (!UnderlyingNetworkPolicy.isCurrentEvent(running, generation, tunnelGeneration)) return@post
            if (detected == null) {
                val wasApplied = appliedUnderlying?.network?.networkHandle == handle
                val wasPending = pendingSwitch?.target?.network?.networkHandle == handle
                if (detectedUnderlying.remove(handle) != null) {
                    if (wasApplied) {
                        appliedUnderlying = null
                        underlyingSwitcher.onAppliedCleared()
                        beginReconnect("unusable")
                    }
                    scheduleUnderlyingAlignment("unusable", immediate = wasApplied || wasPending)
                }
                return@post
            }
            detectedUnderlying[handle] = detected
            scheduleUnderlyingAlignment("event")
        }
    }

    private fun onUnderlyingNetworkLost(generation: Int, network: Network) {
        val handle = network.networkHandle
        mainHandler.post {
            if (!UnderlyingNetworkPolicy.isCurrentEvent(running, generation, tunnelGeneration)) return@post
            if (detectedUnderlying.remove(handle) == null) return@post
            val wasApplied = appliedUnderlying?.network?.networkHandle == handle
            val wasPending = pendingSwitch?.target?.network?.networkHandle == handle
            if (wasApplied) {
                // The declared network is gone. Clearing local state makes the same network
                // re-declared if its handle comes back, instead of being mistaken for "no change".
                appliedUnderlying = null
                underlyingSwitcher.onAppliedCleared()
                beginReconnect("lost")
            }
            scheduleUnderlyingAlignment("lost", immediate = wasApplied || wasPending)
        }
    }

    private fun isAppliedOrPending(handle: Long): Boolean =
        appliedUnderlying?.network?.networkHandle == handle ||
            pendingSwitch?.target?.network?.networkHandle == handle

    /**
     * Callbacks arrive in bursts during a handover (available + capabilities + link properties,
     * often more than once). Coalescing them into one evaluation avoids doing the same policy work
     * several times; losing the network in use is evaluated immediately so failover is not delayed.
     */
    private fun scheduleUnderlyingAlignment(trigger: String, immediate: Boolean = false) {
        if (!running) return
        lastUnderlyingTrigger = trigger
        if (immediate) {
            mainHandler.removeCallbacks(underlyingAlignRunner)
            alignScheduled = true
            mainHandler.post(underlyingAlignRunner)
            return
        }
        // A burst of callbacks collapses onto the evaluation already queued. Crucially this must
        // not move a later stability timer forward or an event storm could starve it forever.
        if (alignScheduled) return
        alignScheduled = true
        mainHandler.postDelayed(underlyingAlignRunner, UNDERLYING_ALIGN_COALESCE_MILLIS)
    }

    /**
     * Applies the switcher's answer, and only when it actually changed. Duplicate callbacks are
     * coalesced before this runs; here a stability-gated switch waits, a lost current network
     * fails over immediately, and a change in the network's DNS servers refreshes the transport.
     */
    private fun alignUnderlyingNetwork(trigger: String) {
        if (!running || failingOpen) return
        val manager = connectivity ?: return

        val pending = pendingSwitch
        if (pending != null) {
            val targetNow = detectedUnderlying[pending.target.network.networkHandle]
            if (targetNow != null && targetNow.candidate.validated) {
                logStartupDebug(
                    "underlyingDiag action=waitVerify chosen=${UnderlyingNetworkPolicy.describe(pending.target.candidate)} trigger=$trigger"
                )
                return
            }
            completePendingSwitch(
                pending,
                success = false,
                detail = if (targetNow == null) "target_lost" else "target_unvalidated"
            )
            // The rollback/keep-new decision may have restored a usable network; evaluate the
            // current map again below.
        }

        val now = SystemClock.elapsedRealtime()
        val decision = underlyingSwitcher.evaluate(
            candidates = detectedUnderlying.values.map { it.candidate },
            nowMillis = now,
            preferred = UnderlyingNetworkFinder.activeDetected(manager)?.candidate
        )
        val chosenCandidate = decision.candidate
        val chosen = chosenCandidate?.let { detectedUnderlying[it.handle] }
        if (chosen == null) {
            val applied = appliedUnderlying
            if (applied != null && detectedUnderlying[applied.network.networkHandle] == null) {
                appliedUnderlying = null
                underlyingSwitcher.onAppliedCleared()
                logStartupDebug("underlyingDiag action=clear reason=applied_network_gone trigger=$trigger")
            }
            if (chosenCandidate == null || decision.action == UnderlyingSwitchAction.NO_CANDIDATE) {
                Log.w(TAG, "No non-VPN network is available for the tunnel ($trigger).")
                if (ProtectionStatusHolder.state == ProtectionState.ACTIVE) {
                    beginReconnect("no_candidate")
                }
            }
            return
        }

        val applied = appliedUnderlying
        val sameNetwork = applied != null &&
            applied.network.networkHandle == chosen.network.networkHandle
        val dnsChanged = sameNetwork && applied?.dnsServers != chosen.dnsServers
        val shouldApply = decision.action == UnderlyingSwitchAction.APPLY || dnsChanged
        if (!shouldApply) {
            logStartupDebug(
                "underlyingDiag action=${decision.action} reason=${decision.reason} " +
                    "chosen=${UnderlyingNetworkPolicy.describe(chosenCandidate)} trigger=$trigger"
            )
            if (decision.action == UnderlyingSwitchAction.HOLD_FOR_STABILITY) {
                // No further callback is guaranteed when a validated Wi-Fi simply stays up. The
                // stability timer must therefore re-evaluate at the exact deadline.
                val since = decision.pendingSinceMillis ?: now
                val remaining = (since + underlyingSwitcher.stabilityMillis - now).coerceAtLeast(1L)
                lastUnderlyingTrigger = "stable"
                mainHandler.removeCallbacks(underlyingAlignRunner)
                alignScheduled = true
                mainHandler.postDelayed(underlyingAlignRunner, remaining)
            }
            return
        }
        Log.i(
            TAG,
            "Underlying network changed; applying ${UnderlyingNetworkPolicy.describe(chosenCandidate)} " +
                "(reason=${decision.reason}, on=$trigger)."
        )
        applyUnderlyingNetwork(chosen, chosenCandidate)
    }

    /**
     * Switches the declared network and the DoH transports.
     *
     * Order matters: the new transports are created before anything is changed; a still-working
     * previous network keeps its transports open until the new path proves itself with a real DoH
     * round trip; a previous network that is already gone is closed at once and never kept in
     * service. Every transport change bumps [transportGeneration], so late results from a
     * superseded transport are ignored instead of failing or tearing down the new path.
     */
    private fun applyUnderlyingNetwork(
        chosen: UnderlyingNetworkInfo,
        chosenCandidate: UnderlyingCandidate
    ) {
        val now = SystemClock.elapsedRealtime()
        val previous = appliedUnderlying
        val previousCandidate = underlyingSwitcher.applied ?: previous?.candidate
        val previousPresent = previous != null &&
            detectedUnderlying.containsKey(previous.network.networkHandle)

        if (chosen.dnsServers.isEmpty()) {
            // The platform can report an internet network with no DNS servers yet. Declaring it is
            // still correct (it is the network in use), but there is nothing to re-bootstrap the
            // DoH hostname with, so the existing transport stays until an event brings DNS servers.
            if (setUnderlyingNetworks(arrayOf(chosen.network))) {
                appliedUnderlying = chosen
                underlyingSwitcher.onApplied(chosenCandidate)
                switchFailureGrace.open(now)
                if (reconnectActive) {
                    scheduleReconnectProbe(0L)
                } else if (previous == null || !previousPresent) {
                    beginReconnect("no_dns_servers")
                }
            } else {
                Log.w(TAG, "The system did not accept the underlying network for the tunnel.")
                if (previousPresent) {
                    underlyingSwitcher.block(chosenCandidate.handle, now + TransportSwitchPolicy.RETRY_BACKOFF_MILLIS)
                } else if (reconnectActive) {
                    scheduleReconnectProbe(ReconnectWindow.PROBE_RETRY_MILLIS)
                } else {
                    appliedUnderlying = null
                    underlyingSwitcher.onAppliedCleared()
                    requestFailOpen(ProtectionError.DNS_UNREACHABLE)
                }
            }
            Log.w(TAG, "The underlying network declares no DNS servers; keeping the current DoH bootstrap.")
            return
        }

        val newTransports = createTransportsFor(chosen.dnsServers)
        val newTransport = newTransports.primary
        if (newTransport == null) {
            Log.e(TAG, "Could not build the DoH transport for the new network.")
            if (previousPresent) {
                // Do not discard working protection because a candidate could not be prepared.
                underlyingSwitcher.block(chosenCandidate.handle, now + TransportSwitchPolicy.RETRY_BACKOFF_MILLIS)
                logStartupDebug("underlyingDiag action=keepTransportCreateFailed")
            } else {
                requestFailOpen(ProtectionError.ENDPOINT_NOT_DOH)
            }
            return
        }
        val activeRoleAtSwitch = fallback?.activeRole ?: DnsUpstreamRole.PRIMARY
        if (activeRoleAtSwitch == DnsUpstreamRole.BACKUP && newTransports.backup == null) {
            Log.w(TAG, "The backup transport could not follow the new network.")
            closeTransportsAsync(newTransport)
            if (previousPresent) {
                underlyingSwitcher.block(chosenCandidate.handle, now + TransportSwitchPolicy.RETRY_BACKOFF_MILLIS)
            } else {
                requestFailOpen(ProtectionError.DNS_UNREACHABLE)
            }
            return
        }

        if (!setUnderlyingNetworks(arrayOf(chosen.network))) {
            closeTransportsAsync(newTransport, newTransports.backup)
            if (previousPresent) {
                // The declaration was not accepted, so the previous network is still installed.
                underlyingSwitcher.block(chosenCandidate.handle, now + TransportSwitchPolicy.RETRY_BACKOFF_MILLIS)
                Log.w(TAG, "The system did not accept the underlying network for the tunnel.")
            } else if (reconnectActive) {
                Log.w(TAG, "The system did not accept the underlying network; still reconnecting.")
                scheduleReconnectProbe(ReconnectWindow.PROBE_RETRY_MILLIS)
            } else {
                appliedUnderlying = null
                underlyingSwitcher.onAppliedCleared()
                requestFailOpen(ProtectionError.DNS_UNREACHABLE)
            }
            return
        }

        appliedUnderlying = chosen
        underlyingSwitcher.onApplied(chosenCandidate)
        val oldTransport = transport
        val oldBackup = backupTransport
        transport = newTransport
        backupTransport = newTransports.backup
        transportGeneration++
        if (reconnectActive) {
            // Invalidate any probe still running on the replaced transport and probe the new one.
            reconnectProbeEpoch++
            reconnectProbeInFlight = false
        }
        switchFailureGrace.open(now)

        val canStage = !reconnectActive &&
            previous != null &&
            previousPresent &&
            previousCandidate != null &&
            ProtectionStatusHolder.state != ProtectionState.STARTING &&
            !failingOpen
        if (canStage) {
            val pending = PendingTransportSwitch(
                generation = transportGeneration,
                activeRole = activeRoleAtSwitch,
                previousUnderlying = requireNotNull(previous),
                previousCandidate = requireNotNull(previousCandidate),
                previousTransport = oldTransport,
                previousBackup = oldBackup,
                target = chosen,
                targetTransport = newTransport,
                targetBackup = newTransports.backup
            )
            pendingSwitch = pending
            mainHandler.removeCallbacks(switchVerifyTimeoutRunner)
            mainHandler.postDelayed(
                switchVerifyTimeoutRunner,
                TransportSwitchPolicy.VERIFY_TIMEOUT_MILLIS
            )
            startSwitchVerification(pending)
            return
        }

        // No usable previous path to keep, or still starting: the old transport cannot be kept
        // (a dead network must never stay in use), so close it now and use the new one.
        closeTransportsAsync(oldTransport, oldBackup)
        if (ProtectionStatusHolder.state == ProtectionState.STARTING) {
            // A network change may earn a fresh retry, but never a fresh deadline.
            if (startupBudget?.isExhausted() == true) {
                Log.w(TAG, "Underlying network changed after the startup budget expired.")
                requestFailOpen(ProtectionError.DNS_TIMEOUT)
                return
            }
            probeAttempts = 0
            startupTriedBackup = false
            verifyDnsRoundTrip()
            return
        }
        if (reconnectActive) {
            scheduleReconnectProbe(0L)
        } else if (!previousPresent) {
            beginReconnect("apply_network")
            scheduleReconnectProbe(0L)
        }
    }

    private data class CreatedTransports(val primary: DohTransport?, val backup: DohTransport?)

    private fun createTransportsFor(dnsServers: List<InetSocketAddress>): CreatedTransports {
        val primary = createTransport(dnsServers) ?: return CreatedTransports(null, null)
        val backup = if (fallback?.enabled == true) createBackupTransport(dnsServers) else null
        return CreatedTransports(primary, backup)
    }

    /** Proves the new transport with one real round trip through the newly declared network. */
    private fun startSwitchVerification(pending: PendingTransportSwitch) {
        val probe = when (pending.activeRole) {
            DnsUpstreamRole.BACKUP -> pending.targetBackup ?: pending.targetTransport
            DnsUpstreamRole.PRIMARY -> pending.targetTransport
        }
        if (probe == null) {
            mainHandler.post { completePendingSwitch(pending, success = false, detail = "no_transport") }
            return
        }
        val query = probeQuery()
        DnsHealthRepository.recordProbe()
        val thread = Thread({
            val success = runCatching { probe.exchange(query) }.getOrNull() is DohResult.Success
            mainHandler.post {
                completePendingSwitch(pending, success, if (success) "ok" else "exchange_failed")
            }
        }, "kuies-switch-verify")
        thread.isDaemon = true
        // The callback is validated against both the pending swap and the live transport
        // generation in completePendingSwitch().
        thread.start()
    }

    private fun onSwitchVerificationTimeout() {
        val pending = pendingSwitch ?: return
        completePendingSwitch(pending, success = false, detail = "timeout")
    }

    private fun isPreviousUsable(pending: PendingTransportSwitch): Boolean {
        if (!detectedUnderlying.containsKey(pending.previousUnderlying.network.networkHandle)) {
            return false
        }
        return when (pending.activeRole) {
            DnsUpstreamRole.PRIMARY -> pending.previousTransport != null
            DnsUpstreamRole.BACKUP -> pending.previousBackup != null
        }
    }

    private fun completePendingSwitch(
        pending: PendingTransportSwitch,
        success: Boolean,
        detail: String
    ) {
        val current = pendingSwitch
        if (current == null || current.generation != pending.generation) {
            logStartupDebug("underlyingDiag action=ignoreVerify detail=stale triggerCleanup")
            return
        }
        val outcome = TransportSwitchPolicy.verifyOutcome(
            resultGeneration = pending.generation,
            pendingGeneration = current.generation,
            expectedGeneration = transportGeneration,
            success = success,
            previousUsable = isPreviousUsable(pending)
        )
        when (outcome) {
            TransportSwitchPolicy.VerifyOutcome.IGNORE_STALE -> {
                logStartupDebug("underlyingDiag action=ignoreVerify detail=stale outcome")
                return
            }
            TransportSwitchPolicy.VerifyOutcome.ACCEPT_NEW -> {
                pendingSwitch = null
                mainHandler.removeCallbacks(switchVerifyTimeoutRunner)
                closeTransportsAsync(pending.previousTransport, pending.previousBackup)
                logStartupDebug("underlyingDiag action=acceptNew detail=$detail")
                Log.i(TAG, "New network's DoH transport verified; the previous transport was released.")
                scheduleUnderlyingAlignment("verified", immediate = true)
            }
            TransportSwitchPolicy.VerifyOutcome.ROLLBACK_TO_PREVIOUS -> {
                val restored = setUnderlyingNetworks(arrayOf(pending.previousUnderlying.network))
                if (!restored) {
                    logStartupDebug("underlyingDiag action=keepNew detail=rollback_declare_failed")
                    keepNewAfterFailedVerification(pending, detail)
                    return
                }
                pendingSwitch = null
                mainHandler.removeCallbacks(switchVerifyTimeoutRunner)
                appliedUnderlying = pending.previousUnderlying
                underlyingSwitcher.onApplied(pending.previousCandidate)
                transport = pending.previousTransport
                backupTransport = pending.previousBackup
                transportGeneration++
                closeTransportsAsync(pending.targetTransport, pending.targetBackup)
                underlyingSwitcher.block(
                    pending.target.network.networkHandle,
                    SystemClock.elapsedRealtime() + TransportSwitchPolicy.RETRY_BACKOFF_MILLIS
                )
                switchFailureGrace.close()
                logStartupDebug("underlyingDiag action=rollback detail=$detail")
                Log.w(TAG, "New network's DoH transport did not verify; restored the previous network.")
                scheduleUnderlyingAlignment("rollback", immediate = true)
            }
            TransportSwitchPolicy.VerifyOutcome.KEEP_NEW_CLOSE_PREVIOUS -> {
                keepNewAfterFailedVerification(pending, detail)
            }
        }
    }

    private fun keepNewAfterFailedVerification(pending: PendingTransportSwitch, detail: String) {
        if (pendingSwitch?.generation != pending.generation) return
        pendingSwitch = null
        mainHandler.removeCallbacks(switchVerifyTimeoutRunner)
        if (detectedUnderlying.containsKey(pending.target.network.networkHandle)) {
            appliedUnderlying = pending.target
            underlyingSwitcher.onApplied(pending.target.candidate)
        } else {
            appliedUnderlying = null
            underlyingSwitcher.onAppliedCleared()
        }
        closeTransportsAsync(pending.previousTransport, pending.previousBackup)
        // The new path failed its check and no previous path is usable: keep probing the new path
        // inside the bounded reconnect window instead of collapsing straight to an error.
        if (ProtectionStatusHolder.state == ProtectionState.ACTIVE) {
            beginReconnect("verify_failed")
        } else {
            switchFailureGrace.close()
        }
        logStartupDebug("underlyingDiag action=keepNew detail=$detail")
        scheduleUnderlyingAlignment("verifyFailed", immediate = true)
    }

    /** Closes transports off the main thread, deduplicated by identity so a transport is closed once. */
    private fun closeTransportsAsync(vararg transports: DohTransport?) {
        val seen = Collections.newSetFromMap(IdentityHashMap<DohTransport, Boolean>())
        val toClose = transports.filterNotNull().filter { seen.add(it) }
        if (toClose.isEmpty()) return
        Thread({
            toClose.forEach { runCatching { it.close() } }
        }, "kuies-transport-retire").start()
    }

    // --- packet path -------------------------------------------------------------------------

    private fun startReaderThread(plan: VpnRoutePlan) {
        val stream = tunnelInput ?: return
        val thread = Thread({
            val buffer = ByteArray(plan.mtu)
            while (running) {
                val length = try {
                    stream.read(buffer)
                } catch (io: IOException) {
                    break
                }
                if (length <= 0) {
                    if (length < 0) break else continue
                }
                when (val outcome = DnsTunnelPacketParser.parse(buffer, length, plan.interceptTarget)) {
                    is DnsTunnelOutcome.Drop -> {
                        logDropOnce(outcome.reason)
                        logDropDetail(outcome.reason, buffer, length)
                    }
                    is DnsTunnelOutcome.Query -> dispatch(outcome.query)
                }
            }
        }, "kuies-dns-reader")
        thread.isDaemon = true
        readerThread = thread
        thread.start()
    }

    /** Logs each drop reason once, so diagnostics stay useful without spamming or leaking content. */
    private fun logDropOnce(reason: PacketDropReason) {
        if (loggedDrops.add(reason)) {
            Log.i(TAG, "Discarding tunnel packets: $reason")
        }
    }

    /**
     * Debug-only drop detail. Each distinct combination is logged once, so Logcat stays small.
     * Reads the already-captured buffer; it changes no parsing behaviour.
     *
     * TEMPORARY (Private DNS investigation): while [LOG_DROP_ENDPOINTS] is true this also records
     * the source/destination addresses and TCP flags, which is the only way to tell whether port 853
     * traffic targets our virtual DNS or a public address. Set the flag to false (or delete this
     * branch) once the routing question is settled. Debug builds only — a release build never logs
     * an address.
     */
    private fun logDropDetail(reason: PacketDropReason, bytes: ByteArray, length: Int) {
        if (!debugLoggingEnabled) return
        if (loggedDropDetails.size >= MAX_LOGGED_DROP_DETAILS) return
        val detail = if (LOG_DROP_ENDPOINTS) {
            DropDiagnostics.describeWithEndpoints(reason, bytes, length)
        } else {
            DropDiagnostics.describe(reason, bytes, length)
        } ?: return
        if (loggedDropDetails.add(detail)) {
            Log.d(TAG, detail)
        }
    }

    /** Debug builds only. Durations and counts, never a name, an address, or query content. */
    private fun logStartupDebug(message: String) {
        if (debugLoggingEnabled) Log.d(TAG, message)
    }

    private fun logStartupSummary() {
        val timeline = startupTimeline ?: return
        logStartupDebug("startupTimeline totalMs=${timeline.elapsedMillis()} stages=[${timeline.summary()}]")
    }

    private fun dispatch(query: TunnelDnsQuery) {
        DnsStatsRepository.recordQuery()
        DnsHealthRepository.recordQuery()
        val executor = workers ?: return
        try {
            executor.execute { handleQuery(query) }
        } catch (rejected: RejectedExecutionException) {
            // The queue is full: never block the reader, and never grow without bound.
            if (!queueFullLogged) {
                queueFullLogged = true
                Log.w(TAG, "Query queue is full; dropping queries until it drains.")
            }
            DnsStatsRepository.recordFailure()
        }
    }

    private fun handleQuery(query: TunnelDnsQuery) {
        // Local rules answer first, without contacting anyone, unless the user's bounded temporary
        // pause is active. The pause only skips this local decision: the tunnel, the upstream DoH
        // path and AdGuard Home filtering all stay exactly as they were.
        if (!FilterPauseHolder.isPausedNow()) {
            val snapshot = FilterSnapshotHolder.snapshot()
            val mtu = routePlan?.mtu ?: DEFAULT_MTU
            val budget = DnsReplyPolicy.udpPayloadBudget(
                query.ednsUdpPayloadSize,
                DnsReplyPolicy.ipv4UdpBudget(mtu)
            )
            when (val outcome = LocalDnsFilterPolicy.evaluate(query, snapshot, budget)) {
                is LocalDnsDecision.Blocked -> {
                    LocalFilterStats.recordBlock()
                    // Attribution uses the domain in memory only; nothing about it is stored.
                    RuleHitStatsRepository.recordBlock(outcome.domain, snapshot)
                    DnsHealthRepository.recordLocalBlock()
                    writeBack(query, outcome.reply)
                    return
                }
                is LocalDnsDecision.Allowed -> {
                    RuleHitStatsRepository.recordAllow(outcome.domain, snapshot)
                    DnsHealthRepository.recordLocalAllow()
                }
                LocalDnsDecision.NotMatched,
                LocalDnsDecision.NoRules,
                LocalDnsDecision.CannotReply -> Unit
            }
        }
        val machine = fallback
        val role = DnsUpstreamServingPolicy.servingRole(
            failingOpen = failingOpen,
            enabled = machine?.enabled ?: true,
            activeRole = machine?.activeRole ?: DnsUpstreamRole.PRIMARY
        )
        if (role == null) {
            // Fail-open has begun, or the user just turned the backup off: never keep a disabled
            // upstream in service while the tunnel is being closed.
            writeBack(query, servfail(query))
            return
        }
        val probeTransport = transportFor(role)
        val transportGenerationAtStart = transportGeneration
        val tunnelGenerationAtStart = tunnelGeneration
        val reconnectEpochAtStart = reconnectProbeEpoch
        if (probeTransport == null) {
            writeBack(query, servfail(query))
            onTransportFailure(role, DohFailure.CONNECT_FAILED, latencyMillis = null)
            return
        }
        val exchangeStartedAt = SystemClock.elapsedRealtime()
        val result = probeTransport.exchange(query.queryBytes)
        val exchangeMillis = (SystemClock.elapsedRealtime() - exchangeStartedAt).coerceAtLeast(0L)
        when (result) {
            is DohResult.Failure -> {
                Log.w(TAG, "DoH exchange failed on $role: ${result.failure}")
                writeBack(query, servfail(query))
                if (transportGenerationAtStart == transportGeneration) {
                    onTransportFailure(role, result.failure, exchangeMillis)
                } else {
                    // A transport that was replaced mid-flight is a handover transient, not an
                    // upstream fault: keep it out of the success-rate denominator.
                    DnsHealthRepository.recordTransientSwitchFailure()
                    logStartupDebug("dnsFailureDuringSwitch detail=staleTransport")
                }
            }
            is DohResult.Success -> {
                when (DnsResponseHealthPolicy.classify(responseRcode(result.responseBytes))) {
                    DnsResponseHealth.OK -> DnsHealthRepository.recordUpstreamSuccess(
                        latencyMillis = exchangeMillis,
                        nxdomain = false
                    )
                    DnsResponseHealth.NXDOMAIN -> DnsHealthRepository.recordUpstreamSuccess(
                        latencyMillis = exchangeMillis,
                        nxdomain = true
                    )
                    // Protocol-valid response (the path works) but not a successful resolution:
                    // count it as an upstream failure in the health denominator only.
                    DnsResponseHealth.UPSTREAM_ERROR,
                    DnsResponseHealth.UNPARSEABLE ->
                        DnsHealthRepository.recordUpstreamFailure(exchangeMillis)
                }
                if (machine?.onQuerySuccess(role) ==
                    DnsFallbackDecision.CANCELLED_BACKUP_PROBE
                ) {
                    announceFallback(machine.status)
                }
                if (reconnectActive) {
                    mainHandler.post {
                        if (running && !failingOpen && reconnectActive &&
                            reconnectEpochAtStart == reconnectProbeEpoch &&
                            tunnelGenerationAtStart == tunnelGeneration &&
                            transportGenerationAtStart == transportGeneration
                        ) {
                            finishReconnectSuccess()
                        }
                    }
                }
                writeUpstreamResponse(query, result.responseBytes)
            }
        }
    }

    /** The rcode of a validated upstream response, or null if it cannot be read. */
    private fun responseRcode(responseBytes: ByteArray): DnsRcode? {
        val parsed = DnsMessageReader.readResponse(responseBytes, responseBytes.size)
        return (parsed as? DnsResponseOutcome.Ok)?.response?.rcode
    }

    private fun transportFor(role: DnsUpstreamRole): DohTransport? =
        if (role == DnsUpstreamRole.BACKUP) backupTransport else transport

    /** Writes an upstream answer, truncating it honestly when it cannot fit the tunnel's MTU. */
    private fun writeUpstreamResponse(query: TunnelDnsQuery, responseBytes: ByteArray) {
        val mtu = routePlan?.mtu ?: DEFAULT_MTU
        val budget = DnsReplyPolicy.udpPayloadBudget(
            query.ednsUdpPayloadSize,
            DnsReplyPolicy.ipv4UdpBudget(mtu)
        )
        val payload = if (DnsReplyPolicy.fitsInUdp(responseBytes.size, budget)) {
            responseBytes
        } else {
            // DNS-over-TCP is not proxied, so a truncated reply is the honest answer: it tells the
            // client the answer was too large instead of inventing one.
            DnsMessageWriter.truncated(query.queryBytes, query.queryLength)
        }
        writeBack(query, payload)
    }

    private fun servfail(query: TunnelDnsQuery): ByteArray =
        DnsMessageWriter.servfail(query.queryBytes, query.queryLength)

    private fun writeBack(query: TunnelDnsQuery, dnsPayload: ByteArray) {
        val output = tunnelOutput ?: return
        val plan = routePlan ?: return
        val packet = UdpDnsReplyWriter.buildReply(
            query = query,
            sourceAddress = plan.dnsServerAddressInt,
            sourcePort = plan.dnsPort,
            dnsPayload = dnsPayload,
            identification = random.nextInt(0x10000)
        )
        try {
            synchronized(writeLock) { output.write(packet) }
        } catch (io: IOException) {
            // Expected while the tunnel is closing.
            Log.d(TAG, "Could not write a reply; the tunnel is closing.")
        }
    }

    private fun onTransportFailure(
        role: DnsUpstreamRole,
        failure: DohFailure,
        latencyMillis: Long?
    ) {
        DnsStatsRepository.recordFailure()
        if (reconnectActive) {
            // The network changed and a verified DoH path is not back yet. Failures during this
            // bounded window are handover transients, not immediate fail-open evidence. A primary
            // failure may still move to the verified backup exactly as in steady state.
            DnsHealthRepository.recordTransientSwitchFailure()
            logStartupDebug("dnsFailureDuringReconnect role=$role failure=$failure")
            val machine = fallback
            if (role == DnsUpstreamRole.PRIMARY &&
                machine != null &&
                machine.enabled &&
                machine.activeRole == DnsUpstreamRole.PRIMARY &&
                machine.pendingAction == DnsFallbackMachine.PendingAction.NONE
            ) {
                when (machine.onQueryFailure(role, SystemClock.elapsedRealtime())) {
                    DnsFallbackDecision.TRY_BACKUP -> {
                        Log.w(TAG, "Primary DoH kept failing during reconnect; verifying the backup.")
                        announceFallback(machine.status)
                        probeBackupAndSwitch()
                    }
                    else -> Unit
                }
            }
            return
        }
        if (!switchFailureGrace.allowsFailureCounting(SystemClock.elapsedRealtime())) {
            // A handover briefly cancels in-flight connections. Counting those as upstream failures
            // would move to the backup (or fail open) while the network is still settling. The
            // grace window is bounded, so a real outage still reaches the normal thresholds.
            DnsHealthRepository.recordTransientSwitchFailure()
            logStartupDebug("dnsFailureDuringSwitch role=$role failure=$failure")
            return
        }
        DnsHealthRepository.recordUpstreamFailure(latencyMillis)
        val machine = fallback
        if (machine == null) {
            // Never silently keep sending to a path we cannot classify.
            requestFailOpen(failure.toProtectionError())
            return
        }
        when (machine.onQueryFailure(role, SystemClock.elapsedRealtime())) {
            DnsFallbackDecision.TRY_BACKUP -> {
                Log.w(TAG, "Primary DoH kept failing; verifying the encrypted backup.")
                announceFallback(machine.status)
                probeBackupAndSwitch()
            }
            DnsFallbackDecision.FAIL_OPEN -> {
                announceFallback(machine.status)
                requestFailOpen(failure.toProtectionError())
            }
            else -> Unit
        }
    }

    // --- reconnect after network change -------------------------------------------------------

    /**
     * Enters the bounded reconnect state after the network path the tunnel rode on disappeared.
     * The budget starts once and never extends, so a real outage still reaches the normal error.
     */
    private fun beginReconnect(trigger: String) {
        if (!running || failingOpen) return
        if (ProtectionStatusHolder.state == ProtectionState.STARTING) return
        val now = SystemClock.elapsedRealtime()
        if (reconnectWindow.start(now)) {
            mainHandler.removeCallbacks(reconnectTimeoutRunner)
            mainHandler.postDelayed(reconnectTimeoutRunner, reconnectWindow.budgetMillis)
            reconnectActive = true
            reconnectProbeEpoch++
            reconnectProbeInFlight = false
            switchFailureGrace.close()
            ProtectionStatusHolder.update(
                ProtectionStateRules.afterReconnect(),
                null,
                activeDnsPath
            )
            notifications.updateOngoing(
                getString(R.string.notification_reconnecting_title),
                getString(R.string.notification_reconnecting_text)
            )
            Log.i(TAG, "Protection is reconnecting after a network change ($trigger).")
        } else if (!reconnectActive) {
            reconnectActive = true
        }
        scheduleReconnectProbe(0L)
    }

    private fun scheduleReconnectProbe(delayMillis: Long) {
        if (!running || failingOpen || !reconnectActive) return
        mainHandler.removeCallbacks(reconnectProbeRunner)
        mainHandler.postDelayed(reconnectProbeRunner, delayMillis)
    }

    /** Runs one real DoH round trip on the current transport; retries until success or timeout. */
    private fun probeReconnect() {
        if (!running || failingOpen || !reconnectActive) return
        if (reconnectProbeInFlight) return
        val executor = workers
        val machine = fallback
        val activeRole = machine?.activeRole ?: DnsUpstreamRole.PRIMARY
        val servingRole = DnsUpstreamServingPolicy.servingRole(
            failingOpen = failingOpen,
            enabled = machine?.enabled ?: true,
            activeRole = activeRole
        )
        // When the backup is disabled while it was serving, the primary is the only path that may
        // return protection to ACTIVE; never treat a successful backup probe as a usable path there.
        val role = if (servingRole == null &&
            machine?.pendingAction == DnsFallbackMachine.PendingAction.VERIFY_PRIMARY_FOR_DISABLE
        ) {
            DnsUpstreamRole.PRIMARY
        } else {
            activeRole
        }
        val probe = transportFor(role)
        if (executor == null || probe == null) {
            scheduleReconnectProbe(ReconnectWindow.PROBE_RETRY_MILLIS)
            return
        }
        val epoch = reconnectProbeEpoch
        val tunnelGen = tunnelGeneration
        val transportGen = transportGeneration
        reconnectProbeInFlight = true
        try {
            executor.execute {
                DnsHealthRepository.recordProbe()
                val result = runCatching { probe.exchange(probeQuery()) }.getOrNull()
                mainHandler.post {
                    if (epoch == reconnectProbeEpoch) reconnectProbeInFlight = false
                    if (!running || failingOpen || !reconnectActive || epoch != reconnectProbeEpoch) {
                        return@post
                    }
                    if (tunnelGen != tunnelGeneration || transportGen != transportGeneration) {
                        scheduleReconnectProbe(TransportSwitchPolicy.STALE_PROBE_RETRY_MILLIS)
                        return@post
                    }
                    if (result is DohResult.Success) {
                        if (role == DnsUpstreamRole.PRIMARY &&
                            fallback?.pendingAction ==
                            DnsFallbackMachine.PendingAction.VERIFY_PRIMARY_FOR_DISABLE
                        ) {
                            val current = fallback ?: return@post
                            if (current.onDisableVerificationSuccess() == DnsFallbackDecision.DISABLED) {
                                DnsHealthRepository.recordFallbackSwitch()
                                closeBackupTransport()
                                announceFallback(DnsFallbackStatus.DISABLED)
                            }
                        }
                        finishReconnectSuccess()
                    } else {
                        scheduleReconnectProbe(ReconnectWindow.PROBE_RETRY_MILLIS)
                    }
                }
            }
        } catch (rejected: RejectedExecutionException) {
            if (epoch == reconnectProbeEpoch) reconnectProbeInFlight = false
            scheduleReconnectProbe(ReconnectWindow.PROBE_RETRY_MILLIS)
        }
    }

    private fun finishReconnectSuccess() {
        if (!running || failingOpen || !reconnectActive) return
        reconnectActive = false
        reconnectWindow.clear()
        mainHandler.removeCallbacks(reconnectTimeoutRunner)
        mainHandler.removeCallbacks(reconnectProbeRunner)
        switchFailureGrace.close()
        val machine = fallback
        if (machine != null) {
            if (machine.onQuerySuccess(machine.activeRole) ==
                DnsFallbackDecision.CANCELLED_BACKUP_PROBE
            ) {
                announceFallback(DnsFallbackStatus.PRIMARY)
            }
        }
        ProtectionStatusHolder.update(ProtectionState.ACTIVE, null, activeDnsPath)
        notifications.updateOngoing(
            getString(R.string.notification_active_title),
            getString(R.string.notification_active_text)
        )
        Log.i(TAG, "Network path verified again; protection is active (dnsPath=${activeDnsPath.name}).")
    }

    private fun onReconnectTimeout() {
        if (!running || failingOpen || !reconnectActive) return
        val now = SystemClock.elapsedRealtime()
        if (!reconnectWindow.isExpired(now)) {
            mainHandler.postDelayed(
                reconnectTimeoutRunner,
                reconnectWindow.remainingMillis(now).coerceAtLeast(1L)
            )
            return
        }
        reconnectActive = false
        reconnectWindow.clear()
        reconnectProbeEpoch++
        reconnectProbeInFlight = false
        mainHandler.removeCallbacks(reconnectProbeRunner)
        switchFailureGrace.close()
        val error = if (detectedUnderlying.isEmpty()) {
            ProtectionError.NO_UNDERLYING_NETWORK
        } else {
            ProtectionError.DNS_UNREACHABLE
        }
        Log.w(TAG, "Reconnect window expired without a verified DNS path.")
        requestFailOpen(error)
    }

    // --- verification and fail-open -----------------------------------------------------------

    private fun verifyDnsRoundTrip() {
        val executor = workers
        if (executor == null) {
            requestFailOpen(ProtectionError.TUN_ESTABLISH_FAILED)
            return
        }
        if (startupBudget?.isExhausted() == true) {
            Log.w(TAG, "Startup budget already exhausted before a verification attempt.")
            if (fallback?.enabled == true) {
                announceFallback(DnsFallbackStatus.UNAVAILABLE)
            }
            requestFailOpen(ProtectionError.DNS_TIMEOUT)
            return
        }
        // A network change can re-trigger verification; never let two probes overlap.
        if (!verificationInFlight.compareAndSet(false, true)) {
            logStartupDebug("dnsVerify skipped: a verification is already in flight")
            return
        }
        val attemptNumber = probeAttempts + 1
        val attemptStartedAt = SystemClock.elapsedRealtime()
        val generation = tunnelGeneration
        val transportGenerationAtStart = transportGeneration
        val probeTransport = transport
        try {
            executor.execute {
                DnsHealthRepository.recordProbe()
                val result = probeTransport?.exchange(probeQuery())
                val attemptMillis = SystemClock.elapsedRealtime() - attemptStartedAt
                mainHandler.post {
                    // A result from a tunnel or transport that has already been replaced must not
                    // touch this one.
                    if (generation != tunnelGeneration ||
                        transportGenerationAtStart != transportGeneration ||
                        !running ||
                        failingOpen
                    ) {
                        verificationInFlight.set(false)
                        if (running && !failingOpen && generation == tunnelGeneration &&
                            transportGenerationAtStart != transportGeneration &&
                            ProtectionStatusHolder.state == ProtectionState.STARTING
                        ) {
                            mainHandler.post { verifyDnsRoundTrip() }
                        }
                        return@post
                    }
                    logStartupDebug(
                        "dnsVerify attempt=$attemptNumber durationMs=$attemptMillis result=${describeOutcome(result)}"
                    )
                    when (result) {
                        is DohResult.Success -> {
                            verificationInFlight.set(false)
                            if (fallback?.onQuerySuccess(DnsUpstreamRole.PRIMARY) ==
                                DnsFallbackDecision.CANCELLED_BACKUP_PROBE
                            ) {
                                announceFallback(DnsFallbackStatus.PRIMARY)
                            }
                            markProtectionActive()
                        }
                        is DohResult.Failure, null -> {
                            probeAttempts++
                            val remaining = startupBudget?.remainingMillis() ?: 0L
                            val backupReady = fallback?.enabled == true && backupTransport != null
                            if (backupReady && !startupTriedBackup &&
                                DnsFallbackPolicy.shouldAttemptBackupAtStartup(
                                    probeAttempts,
                                    PROBE_ATTEMPTS,
                                    remaining
                                )
                            ) {
                                startupTriedBackup = true
                                logStartupDebug(
                                    "dnsVerify primaryExhausted attempts=$probeAttempts remainingMs=$remaining action=tryBackup"
                                )
                                // Keep [verificationInFlight] held so the startup backup attempt
                                // cannot overlap with another primary retry.
                                verifyBackupAtStartup()
                                return@post
                            }
                            verificationInFlight.set(false)
                            val budgetExhausted = startupBudget?.isExhausted() == true
                            val giveUp = StartupVerificationPolicy.mustStopRetrying(
                                probeAttempts,
                                PROBE_ATTEMPTS,
                                budgetExhausted
                            )
                            if (giveUp) {
                                val error = (result as? DohResult.Failure)?.failure?.toProtectionError()
                                    ?: ProtectionError.DNS_UNREACHABLE
                                logStartupDebug(
                                    "dnsVerify givingUp attempts=$probeAttempts budgetExhausted=$budgetExhausted"
                                )
                                if (fallback?.enabled == true) {
                                    announceFallback(DnsFallbackStatus.UNAVAILABLE)
                                }
                                requestFailOpen(error)
                            } else {
                                val delay = StartupVerificationPolicy.nextRetryDelayMillis(
                                    PROBE_RETRY_DELAY_MILLIS,
                                    startupBudget?.remainingMillis() ?: PROBE_RETRY_DELAY_MILLIS
                                )
                                if (delay <= 0L) {
                                    if (fallback?.enabled == true) {
                                        announceFallback(DnsFallbackStatus.UNAVAILABLE)
                                    }
                                    requestFailOpen(ProtectionError.DNS_TIMEOUT)
                                } else {
                                    mainHandler.postDelayed({ verifyDnsRoundTrip() }, delay)
                                }
                            }
                        }
                    }
                }
            }
        } catch (rejected: RejectedExecutionException) {
            verificationInFlight.set(false)
        }
    }

    /**
     * The primary could not be verified within its share of the startup budget. A real DoH round
     * trip against the backup is required before the tunnel is called active, so a failed backup
     * still ends in the existing fail-open path instead of a hopeful claim.
     */
    private fun verifyBackupAtStartup() {
        val executor = workers
        val generation = tunnelGeneration
        val transportGenerationAtStart = transportGeneration
        val probeTransport = backupTransport
        if (executor == null) {
            verificationInFlight.set(false)
            requestFailOpen(ProtectionError.TUN_ESTABLISH_FAILED)
            return
        }
        try {
            executor.execute {
                DnsHealthRepository.recordProbe()
                val result = probeTransport?.exchange(probeQuery())
                mainHandler.post {
                    verificationInFlight.set(false)
                    if (generation != tunnelGeneration ||
                        transportGenerationAtStart != transportGeneration ||
                        !running ||
                        failingOpen
                    ) {
                        if (running && !failingOpen && generation == tunnelGeneration &&
                            transportGenerationAtStart != transportGeneration &&
                            ProtectionStatusHolder.state == ProtectionState.STARTING
                        ) {
                            mainHandler.post { verifyDnsRoundTrip() }
                        }
                        return@post
                    }
                    logStartupDebug("dnsVerifyBackup result=${describeOutcome(result)}")
                    when (result) {
                        is DohResult.Success -> {
                            val decision = fallback?.activateBackupAfterStartup(
                                SystemClock.elapsedRealtime()
                            )
                            if (decision != DnsFallbackDecision.SWITCHED_TO_BACKUP) {
                                // The switch was turned off during the start; the primary was never
                                // verified, so only the existing fail-open path remains.
                                announceFallback(DnsFallbackStatus.DISABLED)
                                requestFailOpen(ProtectionError.DNS_UNREACHABLE)
                                return@post
                            }
                            DnsHealthRepository.recordFallbackSwitch()
                            announceFallback(DnsFallbackStatus.BACKUP)
                            markProtectionActive()
                            scheduleRecoveryProbe()
                        }
                        is DohResult.Failure, null -> {
                            val error = (result as? DohResult.Failure)?.failure?.toProtectionError()
                                ?: ProtectionError.DNS_UNREACHABLE
                            announceFallback(DnsFallbackStatus.UNAVAILABLE)
                            requestFailOpen(error)
                        }
                    }
                }
            }
        } catch (rejected: RejectedExecutionException) {
            verificationInFlight.set(false)
            requestFailOpen(ProtectionError.TUN_ESTABLISH_FAILED)
        }
    }

    /** The verified tunnel is now allowed to call itself 「防護已啟用」. */
    private fun markProtectionActive() {
        startupTimeline?.mark("dnsVerified")
        mainHandler.removeCallbacks(startupWatchdog)
        ProtectionStatusHolder.update(
            ProtectionStateRules.afterDnsVerified(),
            null,
            activeDnsPath
        )
        notifications.updateOngoing(
            getString(R.string.notification_active_title),
            getString(R.string.notification_active_text)
        )
        Log.i(TAG, "DNS round trip verified; protection is active (dnsPath=${activeDnsPath.name}).")
        logStartupSummary()
    }

    /** The failure kind only — never the endpoint, an address, or any query content. */
    private fun describeOutcome(result: DohResult?): String = when (result) {
        null -> "no_transport"
        is DohResult.Success -> "ok"
        is DohResult.Failure -> result.failure.name
    }

    private fun probeQuery(): ByteArray = DnsMessageWriter.buildQuery(
        transactionId = random.nextInt(0x10000),
        name = probeHost,
        type = DnsMessageReader.TYPE_A,
        ednsUdpPayloadSize = PROBE_EDNS_PAYLOAD
    )

    // --- backup switching and recovery -------------------------------------------------------

    /** Publishes a transition from whichever thread made it, always on the main thread. */
    private fun announceFallback(status: DnsFallbackStatus) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            ProtectionStatusHolder.updateDnsFallback(status)
        } else {
            mainHandler.post { ProtectionStatusHolder.updateDnsFallback(status) }
        }
    }

    /**
     * Proves the backup with one real DoH round trip before moving any query to it.
     *
     * The user's triggering query was already answered with SERVFAIL, so this probe serves the next
     * queries rather than holding one request open for two upstream timeouts.
     */
    private fun probeBackupAndSwitch() {
        val machineBeforeProbe = fallback ?: return
        if (machineBeforeProbe.pendingAction !=
            DnsFallbackMachine.PendingAction.PROBE_BACKUP
        ) {
            return
        }
        if (!backupProbeInFlight.compareAndSet(false, true)) return
        val generation = tunnelGeneration
        val transportGenerationAtStart = transportGeneration
        val executor = workers
        val probe = backupTransport
        if (executor == null || probe == null) {
            backupProbeInFlight.set(false)
            fallback?.onBackupProbeFailure()
            announceFallback(DnsFallbackStatus.UNAVAILABLE)
            requestFailOpen(ProtectionError.DNS_UNREACHABLE)
            return
        }
        try {
            executor.execute {
                DnsHealthRepository.recordProbe()
                val result = probe.exchange(probeQuery())
                mainHandler.post {
                    backupProbeInFlight.set(false)
                    if (generation != tunnelGeneration ||
                        transportGenerationAtStart != transportGeneration ||
                        !running ||
                        failingOpen
                    ) {
                        if (running && !failingOpen && generation == tunnelGeneration &&
                            transportGenerationAtStart != transportGeneration &&
                            fallback?.pendingAction == DnsFallbackMachine.PendingAction.PROBE_BACKUP
                        ) {
                            mainHandler.postDelayed(
                                { if (running) probeBackupAndSwitch() },
                                TransportSwitchPolicy.STALE_PROBE_RETRY_MILLIS
                            )
                        }
                        return@post
                    }
                    val machine = fallback ?: return@post
                    if (result is DohResult.Success) {
                        val decision = machine.onBackupProbeSuccess(SystemClock.elapsedRealtime())
                        if (decision == DnsFallbackDecision.SWITCHED_TO_BACKUP) {
                            DnsHealthRepository.recordFallbackSwitch()
                            Log.i(TAG, "Backup DoH verified; upstream switched without a tunnel rebuild.")
                            announceFallback(DnsFallbackStatus.BACKUP)
                            scheduleRecoveryProbe()
                        }
                    } else {
                        if (reconnectActive) {
                            mainHandler.postDelayed(
                                { if (running) probeBackupAndSwitch() },
                                ReconnectWindow.PROBE_RETRY_MILLIS
                            )
                            return@post
                        }
                        machine.onBackupProbeFailure()
                        announceFallback(DnsFallbackStatus.UNAVAILABLE)
                        val error = (result as? DohResult.Failure)?.failure?.toProtectionError()
                            ?: ProtectionError.DNS_UNREACHABLE
                        requestFailOpen(error)
                    }
                }
            }
        } catch (rejected: RejectedExecutionException) {
            backupProbeInFlight.set(false)
            announceFallback(DnsFallbackStatus.UNAVAILABLE)
            requestFailOpen(ProtectionError.DNS_UNREACHABLE)
        }
    }

    /** Schedules the next low-frequency primary probe; the machine decides the interval. */
    private fun scheduleRecoveryProbe() {
        val machine = fallback ?: return
        if (!running || !machine.enabled || machine.activeRole != DnsUpstreamRole.BACKUP) return
        val delay = machine.nextPrimaryProbeDelayMillis(SystemClock.elapsedRealtime()) ?: return
        mainHandler.removeCallbacks(recoveryProbeRunner)
        mainHandler.postDelayed(recoveryProbeRunner, delay)
    }

    /**
     * While the backup is serving queries, check the primary rarely and with backoff. Only a valid
     * DoH round trip switches back, and the switch touches no tunnel state, statistics or settings.
     */
    private fun probePrimaryForRecovery() {
        if (!running || failingOpen) return
        val machine = fallback ?: return
        if (!machine.enabled || machine.activeRole != DnsUpstreamRole.BACKUP) return
        if (!recoveryProbeInFlight.compareAndSet(false, true)) {
            scheduleRecoveryProbe()
            return
        }
        val generation = tunnelGeneration
        val transportGenerationAtStart = transportGeneration
        val executor = workers
        val probe = transport
        if (executor == null || probe == null) {
            recoveryProbeInFlight.set(false)
            return
        }
        try {
            executor.execute {
                DnsHealthRepository.recordProbe()
                val result = probe.exchange(probeQuery())
                mainHandler.post {
                    recoveryProbeInFlight.set(false)
                    if (generation != tunnelGeneration ||
                        transportGenerationAtStart != transportGeneration ||
                        !running ||
                        failingOpen
                    ) {
                        if (running && !failingOpen && generation == tunnelGeneration &&
                            transportGenerationAtStart != transportGeneration
                        ) {
                            scheduleRecoveryProbe()
                        }
                        return@post
                    }
                    val current = fallback ?: return@post
                    if (result is DohResult.Success) {
                        if (current.onPrimaryProbeSuccess() ==
                            DnsFallbackDecision.SWITCHED_TO_PRIMARY
                        ) {
                            DnsHealthRepository.recordFallbackSwitch()
                            Log.i(TAG, "Primary DoH recovered; upstream switched back without a tunnel rebuild.")
                            announceFallback(DnsFallbackStatus.PRIMARY)
                        }
                    } else {
                        current.onPrimaryProbeFailure(SystemClock.elapsedRealtime())
                        scheduleRecoveryProbe()
                    }
                }
            }
        } catch (rejected: RejectedExecutionException) {
            recoveryProbeInFlight.set(false)
            scheduleRecoveryProbe()
        }
    }

    /** The user moved the backup switch; read the stored value and move the upstream safely. */
    private fun applyDnsFallbackSetting() {
        if (!running || failingOpen) return
        val machine = fallback ?: return
        val enabled = AppSettingsStore(this).load().dnsAutoFallbackEnabled
        if (enabled && backupTransport == null) {
            // The tunnel may have started with the feature off, so no backup client exists yet.
            // Building one opens no socket; it is only used after the primary actually fails.
            backupTransport = createBackupTransport(currentBootstrapDnsServers())
        }
        when (machine.setEnabled(enabled, SystemClock.elapsedRealtime())) {
            DnsFallbackDecision.DISABLED -> {
                Log.i(TAG, "Automatic DNS backup disabled; the primary is the only upstream.")
                mainHandler.removeCallbacks(recoveryProbeRunner)
                closeBackupTransport()
                announceFallback(DnsFallbackStatus.DISABLED)
            }
            DnsFallbackDecision.VERIFY_PRIMARY_FOR_DISABLE -> {
                Log.i(TAG, "Backup disabled while in use; verifying the primary before returning.")
                mainHandler.removeCallbacks(recoveryProbeRunner)
                announceFallback(DnsFallbackStatus.SWITCHING)
                verifyPrimaryForDisable()
            }
            DnsFallbackDecision.ENABLED -> {
                Log.i(TAG, "Automatic DNS backup enabled.")
                announceFallback(machine.status)
                if (machine.activeRole == DnsUpstreamRole.BACKUP) scheduleRecoveryProbe()
            }
            else -> Unit
        }
    }

    /**
     * Turning the backup off while it is carrying traffic must not keep using it in secret. A real
     * primary round trip is required; if it fails, protection fails open rather than staying on the
     * backup the user just switched off.
     */
    private fun verifyPrimaryForDisable() {
        if (!disableVerifyInFlight.compareAndSet(false, true)) return
        val generation = tunnelGeneration
        val transportGenerationAtStart = transportGeneration
        val executor = workers
        val probe = transport
        if (executor == null || probe == null) {
            disableVerifyInFlight.set(false)
            fallback?.onDisableVerificationFailure()
            announceFallback(DnsFallbackStatus.UNAVAILABLE)
            requestFailOpen(ProtectionError.DNS_UNREACHABLE)
            return
        }
        try {
            executor.execute {
                DnsHealthRepository.recordProbe()
                val result = probe.exchange(probeQuery())
                mainHandler.post {
                    disableVerifyInFlight.set(false)
                    if (generation != tunnelGeneration ||
                        transportGenerationAtStart != transportGeneration ||
                        !running ||
                        failingOpen
                    ) {
                        if (running && !failingOpen && generation == tunnelGeneration &&
                            transportGenerationAtStart != transportGeneration &&
                            fallback?.pendingAction ==
                            DnsFallbackMachine.PendingAction.VERIFY_PRIMARY_FOR_DISABLE
                        ) {
                            mainHandler.postDelayed(
                                { if (running) verifyPrimaryForDisable() },
                                TransportSwitchPolicy.STALE_PROBE_RETRY_MILLIS
                            )
                        }
                        return@post
                    }
                    val current = fallback ?: return@post
                    if (result is DohResult.Success) {
                        if (current.onDisableVerificationSuccess() == DnsFallbackDecision.DISABLED) {
                            DnsHealthRepository.recordFallbackSwitch()
                            Log.i(TAG, "Primary verified; upstream returned to it and the backup is off.")
                            closeBackupTransport()
                            announceFallback(DnsFallbackStatus.DISABLED)
                        }
                    } else {
                        if (reconnectActive) {
                            mainHandler.postDelayed(
                                { if (running) verifyPrimaryForDisable() },
                                ReconnectWindow.PROBE_RETRY_MILLIS
                            )
                            return@post
                        }
                        if (current.onDisableVerificationFailure() == DnsFallbackDecision.FAIL_OPEN) {
                            Log.w(TAG, "Primary unavailable while disabling the backup; failing open.")
                            announceFallback(DnsFallbackStatus.UNAVAILABLE)
                            val error = (result as? DohResult.Failure)?.failure?.toProtectionError()
                                ?: ProtectionError.DNS_UNREACHABLE
                            requestFailOpen(error)
                        }
                    }
                }
            }
        } catch (rejected: RejectedExecutionException) {
            disableVerifyInFlight.set(false)
            announceFallback(DnsFallbackStatus.UNAVAILABLE)
            requestFailOpen(ProtectionError.DNS_UNREACHABLE)
        }
    }

    /**
     * Fail-open: stop intercepting so the system resolver takes over again, and tell the user the
     * protection stopped. Never leave the user with a broken DNS path.
     */
    private fun requestFailOpen(error: ProtectionError) {
        if (!running || failingOpen) return
        failingOpen = true
        Log.w(TAG, "Failing open: $error")
        stopState = ProtectionStateRules.afterFailure()
        stopError = error
        notifications.postStopped(
            getString(R.string.notification_stopped_title),
            getString(R.string.notification_stopped_text, errorText(error))
        )
        mainHandler.post { failOpenAndStop() }
    }

    /**
     * Closes the tunnel before stopping.
     *
     * `stopSelf()` alone is not enough: while the tunnel is established the system keeps the
     * VpnService bound, so `onDestroy()` — and therefore `teardown()` — may never run. Closing the
     * tun descriptor here is what removes the VPN network and stops us intercepting DNS.
     */
    private fun failOpenAndStop() {
        teardown()
        stopForeground(STOP_FOREGROUND_REMOVE)
        val finalState = stopState ?: ProtectionStateRules.afterFailure()
        ProtectionStatusHolder.update(finalState, stopError, activeDnsPath)
        stopSelf()
    }

    private fun errorText(error: ProtectionError): String = getString(
        when (error) {
            ProtectionError.TUN_ESTABLISH_FAILED -> R.string.protection_error_tun
            ProtectionError.NO_UNDERLYING_NETWORK -> R.string.protection_error_network
            ProtectionError.ENDPOINT_NOT_DOH -> R.string.protection_error_endpoint
            ProtectionError.DNS_UNREACHABLE -> R.string.protection_error_unreachable
            ProtectionError.DNS_TIMEOUT -> R.string.protection_error_timeout
            ProtectionError.TLS_FAILURE -> R.string.protection_error_tls
            ProtectionError.DNS_INVALID_RESPONSE -> R.string.protection_error_response
        }
    )

    // --- lifecycle ---------------------------------------------------------------------------

    override fun onRevoke() {
        Log.w(TAG, "VPN authorization revoked by the system.")
        authorizationRevoked = true
        stopState = ProtectionStateRules.afterAuthorizationRevoked()
        stopError = null
        teardown()
        stopForeground(STOP_FOREGROUND_REMOVE)
        ProtectionStatusHolder.update(ProtectionStateRules.afterAuthorizationRevoked(), null)
        super.onRevoke()
    }

    override fun onDestroy() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        teardown()
        val finalState = stopState ?: if (authorizationRevoked) {
            ProtectionStateRules.afterAuthorizationRevoked()
        } else {
            ProtectionStateRules.afterServiceStopped()
        }
        ProtectionStatusHolder.update(finalState, stopError, activeDnsPath)
        stopState = null
        stopError = null
        if (activeService === this) activeService = null
        isRunning = false
        super.onDestroy()
    }

    private fun stopProtectionByUser() {
        stopState = ProtectionStateRules.afterServiceStopped()
        stopError = null
        teardown()
        stopForeground(STOP_FOREGROUND_REMOVE)
        notifications.cancelStopped()
        ProtectionStatusHolder.update(ProtectionStateRules.afterServiceStopped(), null)
        stopSelf()
    }

    private fun teardown() {
        if (!running && tunnel == null && workers == null) return
        running = false
        isRunning = false

        // Cancel any pending callbacks, such as probe retries
        mainHandler.removeCallbacksAndMessages(null)
        alignScheduled = false

        val pendingToClose = pendingSwitch
        pendingSwitch = null
        transportGeneration++
        switchFailureGrace.close()
        reconnectActive = false
        reconnectWindow.clear()
        reconnectProbeEpoch++
        reconnectProbeInFlight = false

        runCatching { tunnelOutput?.flush() }
        // Closing the tunnel descriptor unblocks the reader thread.
        runCatching { tunnel?.close() }
        tunnel = null
        tunnelInput = null
        tunnelOutput = null

        val transportToClose = transport
        val backupToClose = backupTransport
        transport = null
        backupTransport = null
        closeTransportsAsync(
            transportToClose,
            backupToClose,
            pendingToClose?.previousTransport,
            pendingToClose?.previousBackup,
            pendingToClose?.targetTransport,
            pendingToClose?.targetBackup
        )
        fallback = null
        startupTriedBackup = false

        workers?.shutdownNow()
        workers = null

        val reader = readerThread
        readerThread = null
        if (reader != null && reader.isAlive) {
            Thread({ runCatching { reader.join(READER_JOIN_MILLIS) } }, "kuies-reader-join").start()
        }

        unregisterNetworkCallback()
        unregisterPrivateDnsObserver()
        appliedDeclaration = null
        // Nothing about the upstream survives a stop: a late event must not re-declare a network,
        // and the next start has to look again.
        startupUnderlying = null
        appliedUnderlying = null
        detectedUnderlying.clear()
        underlyingSwitcher.reset()
        probeAttempts = 0
        startupBudget = null
        startupTimeline = null
        verificationInFlight.set(false)
        backupProbeInFlight.set(false)
        recoveryProbeInFlight.set(false)
        disableVerifyInFlight.set(false)
        DnsStatsRepository.persistNow()
        DnsHealthRepository.persistNow()
        RuleHitStatsRepository.persistNow()
    }

    private fun unregisterNetworkCallback() {
        val manager = connectivity
        val callback = networkCallback
        networkCallback = null
        if (manager != null && callback != null) {
            runCatching { manager.unregisterNetworkCallback(callback) }
        }
    }

    private fun registerPrivateDnsObserver() {
        unregisterPrivateDnsObserver()
        val observer = privateDnsObserverCallback
        try {
            // One observer on both keys: the mode and the specifier can change together.
            PrivateDnsSettings.observedUris().forEach { uri ->
                contentResolver.registerContentObserver(uri, false, observer)
            }
            privateDnsObserver = observer
        } catch (exception: Exception) {
            // A device that refuses the registration simply falls back to re-reading the setting on
            // the next start; nothing about the running tunnel depends on this observer.
            Log.w(TAG, "Could not watch the Private DNS setting: ${exception.javaClass.simpleName}")
        }
    }

    private fun unregisterPrivateDnsObserver() {
        val observer = privateDnsObserver
        privateDnsObserver = null
        if (observer != null) {
            runCatching { contentResolver.unregisterContentObserver(observer) }
        }
    }

    /**
     * Re-reads Android's Private DNS setting and reacts only to a real change in the tunnel
     * declaration. A repeated notification, a late callback after a stop, or a mere rename of the
     * strict hostname all leave the running tunnel untouched.
     */
    private fun handlePrivateDnsChange() {
        if (!running) return
        val privateDns = PrivateDnsSettings.read(this)
        val mode = DnsExperiment.mode(this, privateDns.isStrictHostname)
        if (mode == DnsExperimentMode.E1_REAL_DOT_ADDRESS) {
            // E1 needs a blocking bootstrap to know its declaration; leave it alone rather than run
            // a network lookup from a settings callback.
            logStartupDebug(
                "dnsDiag stage=change action=SKIP reason=e1Experiment generation=$tunnelGeneration"
            )
            return
        }
        val plan = VpnRoutePlan.DEFAULT
        val candidate = DnsExperimentPlanner.declarationFor(mode, plan, realDotAddress = null)
        val decision = PrivateDnsCoexistencePolicy.decide(appliedDeclaration, candidate)
        logStartupDebug(
            PrivateDnsCoexistencePolicy.diagnostic(
                privateDnsMode = privateDns.mode.name,
                applied = appliedDeclaration?.kind(plan.dnsServerAddress),
                candidate = candidate?.kind(plan.dnsServerAddress),
                decision = decision,
                generation = tunnelGeneration
            )
        )
        if (decision.change == PrivateDnsChange.RESTART_TUNNEL) {
            Log.i(TAG, "Private DNS mode changed; re-establishing the tunnel with a new declaration.")
            restartTunnel()
        }
    }

    /**
     * Re-establishes the tunnel with the declaration the current setting needs. It reuses the tested
     * teardown/start paths, so pending probes and workers are cancelled first. It only runs while
     * protection is on, and ACTION_STOP still wins because a stop clears the running flag before
     * this can be reached.
     */
    private fun restartTunnel() {
        if (!running) return
        teardown()
        startProtection()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                VpnNotifications.ONGOING_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(VpnNotifications.ONGOING_NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val TAG = "KuiesVpnService"
        const val ACTION_START = "tw.kuies.block.action.VPN_START"
        const val ACTION_STOP = "tw.kuies.block.action.VPN_STOP"
        const val ACTION_REBUILD = "tw.kuies.block.action.VPN_REBUILD"
        const val ACTION_DNS_FALLBACK_CHANGED = "tw.kuies.block.action.DNS_FALLBACK_CHANGED"
        private const val EXCLUSION_REBUILD_DEBOUNCE_MILLIS = 250L
        private const val DNS_FALLBACK_CHANGE_DEBOUNCE_MILLIS = 250L
        private const val UNDERLYING_ALIGN_COALESCE_MILLIS = 80L
        private const val DEFAULT_MTU = 1500
        private const val PROBE_ATTEMPTS = 3
        private const val PROBE_EDNS_PAYLOAD = 4096
        private const val PROBE_RETRY_DELAY_MILLIS = 1_500L

        /** Shorter than the primary's: the backup is tried only after the primary already failed. */
        private const val BACKUP_CALL_TIMEOUT_MILLIS = 5_000L
        private const val BACKUP_CONNECT_TIMEOUT_MILLIS = 3_000L
        private const val BACKUP_READ_TIMEOUT_MILLIS = 4_000L

        /**
         * Hard ceiling for one start, from STARTING to a decision. Bounds the wait regardless of
         * attempts or network flaps; on expiry the service fails open with a timeout.
         */
        private const val STARTUP_TOTAL_TIMEOUT_MILLIS = 15_000L
        private const val READER_JOIN_MILLIS = 1_000L
        private const val WORKER_THREADS = 8
        private const val QUEUE_CAPACITY = 256
        private const val IDLE_THREAD_SECONDS = 30L

        /**
         * The Private-DNS investigation is finished, so the address-bearing drop detail and the
         * E1 address log are switched off. They were debug-only anyway; this keeps even a debug
         * build from writing addresses by default.
         */
        private const val LOG_DROP_ENDPOINTS = false

        /** Keeps the debug dedup set bounded even if many distinct flows are dropped. */
        private const val MAX_LOGGED_DROP_DETAILS = 128

        /**
         * Coalesces the burst of notifications a single Private DNS change can produce (the mode and
         * the specifier, sometimes more than once). Short enough to feel immediate, long enough that
         * one change is evaluated once.
         */
        private const val PRIVATE_DNS_CHANGE_DEBOUNCE_MILLIS = 400L

        @Volatile
        var isRunning: Boolean = false
            internal set

        /**
         * The running service instance, used only so the self-diagnostic can protect its own
         * outbound sockets from looping through our tunnel. Read-only exposure; nothing here can
         * modify the VPN, its DNS settings or the backup state.
         */
        @Volatile
        private var activeService: KuiesVpnService? = null

        fun protectActiveSocket(socket: Socket): Boolean = activeService?.protect(socket) ?: false

        fun protectActiveSocket(socket: DatagramSocket): Boolean = activeService?.protect(socket) ?: false

        /** Starts the tunnel. Only call after `VpnService.prepare()` has been granted. */
        fun start(context: Context) {
            val intent = Intent(context, KuiesVpnService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        /** Stops the tunnel and removes its ongoing notification. */
        fun stop(context: Context) {
            val intent = Intent(context, KuiesVpnService::class.java).setAction(ACTION_STOP)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (exception: Exception) {
                Log.w(TAG, "Could not send ACTION_STOP via startForegroundService: ${exception.message}")
            }
            context.stopService(Intent(context, KuiesVpnService::class.java))
        }

        /**
         * Re-establishes a running tunnel with the currently stored app exclusions.
         *
         * A no-op when protection is not running: a saved change must never start the VPN by itself.
         * The service coalesces bursts and always reads the latest stored set at establish time.
         */
        fun rebuildExclusions(context: Context) {
            val intent = Intent(context, KuiesVpnService::class.java).setAction(ACTION_REBUILD)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (exception: Exception) {
                Log.w(TAG, "Could not send ACTION_REBUILD via startForegroundService: ${exception.message}")
            }
        }

        /**
         * Tells a running tunnel that the stored backup switch changed.
         *
         * A no-op when protection is not running: moving the switch must never start the VPN. The
         * service re-reads the stored value, so this carries no state of its own.
         */
        fun notifyDnsFallbackSettingChanged(context: Context) {
            val intent = Intent(context, KuiesVpnService::class.java)
                .setAction(ACTION_DNS_FALLBACK_CHANGED)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (exception: Exception) {
                Log.w(
                    TAG,
                    "Could not send ACTION_DNS_FALLBACK_CHANGED via startForegroundService: " +
                        exception.message
                )
            }
        }
    }
}
