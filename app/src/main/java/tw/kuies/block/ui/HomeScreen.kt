package tw.kuies.block.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.LifecycleOwner
import tw.kuies.block.R
import tw.kuies.block.core.ProtectionError
import tw.kuies.block.core.ProtectionState
import tw.kuies.block.dns.DnsFallbackStatus
import tw.kuies.block.filter.FilterPauseState
import tw.kuies.block.ui.theme.kuies

/**
 * The home dashboard: brand header, the large glowing shield with the real protection state, the
 * primary start/stop button and grouped cards for per-app protection, background execution and the
 * DNS backup switch.
 *
 * The screen stays free of network internals: no host name, no endpoint and no counters. A failure
 * still adds its plain-language reason and next step, so an error never leaves the user guessing.
 * Nothing here changes the VPN by itself: every tap is handed to the caller.
 */
@Composable
fun HomeScreen(
    protectionState: ProtectionState,
    protectionError: ProtectionError?,
    isServiceRunning: Boolean = false,
    dnsFallbackEnabled: Boolean,
    dnsFallbackStatus: DnsFallbackStatus,
    batteryExemptionGranted: Boolean,
    onSetDnsFallbackEnabled: (Boolean) -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onToggleProtection: () -> Unit,
    onOpenAppProtection: () -> Unit,
    onOpenSettings: () -> Unit,
    lifecycleOwner: LifecycleOwner,
    filterPauseState: FilterPauseState = FilterPauseState.Off,
    pauseUnavailableReason: FilterPauseUnavailableReason = FilterPauseUnavailableReason.NONE,
    onPauseLocalFilter: () -> Unit = {},
    onResumeLocalFilter: () -> Unit = {},
    modifier: Modifier = Modifier,
    dnsResolvedOutsideTunnel: Boolean = false
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        HomeHeader(onOpenSettings = onOpenSettings)

        ProtectionCard(
            state = protectionState,
            error = protectionError,
            isServiceRunning = isServiceRunning,
            dnsResolvedOutsideTunnel = dnsResolvedOutsideTunnel,
            lifecycleOwner = lifecycleOwner,
            onToggleProtection = onToggleProtection
        )

        AppProtectionEntry(onOpen = onOpenAppProtection)

        FilterPauseRow(
            state = filterPauseState,
            unavailableReason = pauseUnavailableReason,
            onPause = onPauseLocalFilter,
            onResume = onResumeLocalFilter
        )

        BatteryExemptionCard(
            granted = batteryExemptionGranted,
            onRequest = onRequestBatteryExemption
        )

        DnsFallbackCard(
            enabled = dnsFallbackEnabled,
            status = dnsFallbackStatus,
            protectionState = protectionState,
            isServiceRunning = isServiceRunning,
            onSetEnabled = onSetDnsFallbackEnabled
        )

        BenefitsCard()
    }
}

@Composable
private fun HomeHeader(onOpenSettings: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        KuiesIconTile(iconRes = R.drawable.ic_shield, size = 38)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp, lineHeight = 24.sp),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = stringResource(R.string.home_header_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        IconButton(onClick = onOpenSettings) {
            Icon(
                painter = painterResource(R.drawable.ic_settings),
                contentDescription = stringResource(R.string.action_open_settings),
                tint = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

/** Static glow and dark-green wave backdrop behind the shield. */
@Composable
private fun HeroBackdrop(modifier: Modifier = Modifier) {
    val ext = MaterialTheme.kuies
    Canvas(modifier = modifier.fillMaxSize()) {
        val center = Offset(size.width / 2f, size.height * 0.38f)
        val radius = size.width * 0.62f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(ext.shieldGlow, Color.Transparent),
                center = center,
                radius = radius
            ),
            radius = radius,
            center = center
        )
        val w = size.width
        val h = size.height
        val back = Path().apply {
            moveTo(0f, h * 0.70f)
            cubicTo(w * 0.24f, h * 0.58f, w * 0.52f, h * 0.82f, w, h * 0.64f)
            lineTo(w, h)
            lineTo(0f, h)
            close()
        }
        drawPath(back, color = ext.waveBack)
        val front = Path().apply {
            moveTo(0f, h * 0.82f)
            cubicTo(w * 0.30f, h * 0.72f, w * 0.62f, h * 0.94f, w, h * 0.78f)
            lineTo(w, h)
            lineTo(0f, h)
            close()
        }
        drawPath(front, color = ext.waveFront)
    }
}

/**
 * The hero card: the shield, the real status headline and the single start/stop button. In the
 * error state it also shows the reason and the suggested next step.
 */
@Composable
private fun ProtectionCard(
    state: ProtectionState,
    error: ProtectionError?,
    isServiceRunning: Boolean,
    dnsResolvedOutsideTunnel: Boolean,
    lifecycleOwner: LifecycleOwner,
    onToggleProtection: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val ext = MaterialTheme.kuies
    val accent = when (state) {
        ProtectionState.ACTIVE -> colors.primary
        ProtectionState.STARTING, ProtectionState.RECONNECTING -> colors.secondary
        ProtectionState.ERROR -> colors.error
        ProtectionState.NOT_AUTHORIZED, ProtectionState.AUTHORIZED_IDLE -> colors.onSurfaceVariant
    }
    val containerColor = when (state) {
        ProtectionState.ACTIVE -> colors.primaryContainer
        ProtectionState.STARTING, ProtectionState.RECONNECTING -> colors.secondaryContainer
        ProtectionState.ERROR -> colors.errorContainer
        ProtectionState.NOT_AUTHORIZED, ProtectionState.AUTHORIZED_IDLE -> colors.surfaceVariant
    }
    val iconRes = when (state) {
        ProtectionState.ACTIVE, ProtectionState.STARTING, ProtectionState.RECONNECTING -> R.drawable.ic_shield
        ProtectionState.ERROR -> R.drawable.ic_shield_alert
        ProtectionState.NOT_AUTHORIZED, ProtectionState.AUTHORIZED_IDLE -> R.drawable.ic_shield_off
    }
    val subtitle = when (state) {
        ProtectionState.ACTIVE -> stringResource(
            if (dnsResolvedOutsideTunnel) R.string.home_status_active_bypass
            else R.string.home_status_active
        )
        ProtectionState.STARTING -> stringResource(R.string.home_status_starting)
        ProtectionState.RECONNECTING -> stringResource(R.string.home_status_reconnecting)
        ProtectionState.NOT_AUTHORIZED, ProtectionState.AUTHORIZED_IDLE ->
            stringResource(R.string.home_status_inactive)
        ProtectionState.ERROR -> null
    }
    val actionColorRole = ProtectionPresentation.actionColorRole(
        ProtectionPresentation.actionTone(state, isServiceRunning)
    )
    val mintButton = actionColorRole == ProtectionActionColorRole.PRIMARY ||
        state == ProtectionState.ACTIVE
    val buttonContainer = if (mintButton) ext.heroButtonContainer else when (actionColorRole) {
        ProtectionActionColorRole.SECONDARY_CONTAINER -> colors.secondaryContainer
        else -> colors.errorContainer
    }
    val buttonContent = if (mintButton) ext.heroButtonContent else when (actionColorRole) {
        ProtectionActionColorRole.SECONDARY_CONTAINER -> colors.onSecondaryContainer
        else -> colors.onErrorContainer
    }
    val buttonBorder = if (mintButton) ext.heroButtonBorder else when (actionColorRole) {
        ProtectionActionColorRole.SECONDARY_CONTAINER -> colors.secondary
        else -> colors.error
    }
    val stopsProtection = state == ProtectionState.ACTIVE ||
        state == ProtectionState.STARTING ||
        state == ProtectionState.RECONNECTING ||
        (state == ProtectionState.ERROR && isServiceRunning)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(26.dp))
            .heightIn(min = 360.dp)
    ) {
        HeroBackdrop(modifier = Modifier.matchParentSize())
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            ShieldMedallion(
                state = state,
                isServiceRunning = isServiceRunning,
                iconRes = iconRes,
                accent = accent,
                containerColor = containerColor,
                lifecycleOwner = lifecycleOwner
            )
            Text(
                text = ProtectionPresentation.title(state, isServiceRunning),
                style = MaterialTheme.typography.headlineMedium,
                color = colors.onSurface,
                textAlign = TextAlign.Center
            )
            if (state == ProtectionState.ERROR) {
                ErrorExplanation(error = error)
            } else if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
            OutlinedButton(
                onClick = onToggleProtection,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                shape = RoundedCornerShape(28.dp),
                border = BorderStroke(1.5.dp, buttonBorder),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = buttonContainer,
                    contentColor = buttonContent
                )
            ) {
                Icon(
                    painter = painterResource(if (stopsProtection) R.drawable.ic_pause else R.drawable.ic_play),
                    contentDescription = null,
                    tint = buttonContent,
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .size(18.dp)
                )
                Text(
                    text = ProtectionPresentation.primaryActionLabel(state, isServiceRunning),
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
    }
}

/** Why protection stopped, and the one thing the user can do about it. */
@Composable
private fun ErrorExplanation(error: ProtectionError?) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = ProtectionPresentation.errorReason(error),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center
        )
        Text(
            text = ProtectionPresentation.errorAdvice(error),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

/** Key entry highlighted with the theme's cool teal tint; the whole row is the tap target. */
@Composable
private fun AppProtectionEntry(onOpen: () -> Unit) {
    val ext = MaterialTheme.kuies
    KuiesCard(
        onClick = onOpen,
        containerColor = ext.appEntryContainer,
        borderColor = ext.appEntryBorder
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            KuiesIconTile(
                iconRes = R.drawable.ic_apps,
                tint = ext.appEntryIconTint,
                background = ext.appEntryIconTile
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stringResource(R.string.home_app_settings_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.home_app_settings_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                painter = painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                tint = ext.appEntryChevron,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/**
 * Entry into Android's battery-optimisation exemption, between the per-app entry and the DNS backup
 * card. The granted state stays a single row: one small check icon, no text status, no button. The
 * card never grants anything itself and never claims protection depends on it.
 */
@Composable
private fun BatteryExemptionCard(granted: Boolean, onRequest: () -> Unit) {
    KuiesCard {
        if (granted) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                KuiesIconTile(iconRes = R.drawable.ic_battery)
                Text(
                    text = stringResource(R.string.home_background_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    painter = painterResource(R.drawable.ic_check_circle),
                    contentDescription = stringResource(R.string.home_background_granted_description),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    KuiesIconTile(iconRes = R.drawable.ic_battery)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.home_background_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.home_background_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.home_background_pending),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.secondary
                )
                Button(
                    onClick = onRequest,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(stringResource(R.string.home_background_action))
                }
            }
        }
    }
}

/**
 * The DNS backup card: one real switch, one live status line and the fixed explanation. The status
 * comes from the service's verified upstream, never from the switch alone.
 */
@Composable
private fun DnsFallbackCard(
    enabled: Boolean,
    status: DnsFallbackStatus,
    protectionState: ProtectionState,
    isServiceRunning: Boolean,
    onSetEnabled: (Boolean) -> Unit
) {
    val tone = DnsFallbackPresentation.tone(
        protectionState = protectionState,
        isServiceRunning = isServiceRunning,
        enabled = enabled,
        status = status
    )
    val statusColor = when (tone) {
        DnsFallbackTone.SUCCESS -> MaterialTheme.colorScheme.primary
        DnsFallbackTone.WARNING -> MaterialTheme.colorScheme.secondary
        DnsFallbackTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
        DnsFallbackTone.ERROR -> MaterialTheme.colorScheme.error
        DnsFallbackTone.MUTED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    KuiesCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            KuiesIconTile(iconRes = R.drawable.ic_dns)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.dns_fallback_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = DnsFallbackPresentation.statusText(
                        protectionState = protectionState,
                        isServiceRunning = isServiceRunning,
                        enabled = enabled,
                        status = status
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = statusColor
                )
            }
            KuiesSwitch(checked = enabled, onCheckedChange = onSetEnabled)
        }
        Text(
            text = stringResource(R.string.dns_fallback_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Bounded quick-unblock as one compact row: icon, title and chevron, like any other entry.
 * Nothing else is drawn until the user taps. Tapping opens a small dialog with the single
 * "pause local filtering 5 minutes" action (or the resume action while paused); the row itself
 * never pauses immediately. When the pause cannot act (strict system resolver, no stored rules,
 * protection off) the dialog still opens, states the one-line reason and keeps the pause action
 * disabled. It only ever pauses KuiesBlock's local rules; the VPN, the encrypted upstream and
 * upstream filtering are untouched.
 */
@Composable
private fun FilterPauseRow(
    state: FilterPauseState,
    unavailableReason: FilterPauseUnavailableReason,
    onPause: () -> Unit,
    onResume: () -> Unit
) {
    val paused = state is FilterPauseState.Paused
    var showDialog by rememberSaveable { mutableStateOf(false) }
    KuiesCard(
        highlighted = paused,
        onClick = { showDialog = true }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            KuiesIconTile(iconRes = if (paused) R.drawable.ic_pause else R.drawable.ic_shield)
            Text(
                text = stringResource(R.string.filter_pause_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            if (paused) {
                Text(
                    text = stringResource(
                        R.string.filter_pause_paused_short,
                        FilterPausePresentation.remainingText(
                            (state as FilterPauseState.Paused).remainingMillis
                        )
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary,
                    maxLines = 1
                )
            }
            Icon(
                painter = painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
    if (showDialog) {
        FilterPauseDialog(
            state = state,
            unavailableReason = unavailableReason,
            onPause = {
                onPause()
                showDialog = false
            },
            onResume = {
                onResume()
                showDialog = false
            },
            onDismiss = { showDialog = false }
        )
    }
}

/** Small dialog for the compact quick-unblock row: one action, one short line at most. */
@Composable
private fun FilterPauseDialog(
    state: FilterPauseState,
    unavailableReason: FilterPauseUnavailableReason,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDismiss: () -> Unit
) {
    val paused = state is FilterPauseState.Paused
    val canPause = FilterPausePresentation.canPause(unavailableReason)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.filter_pause_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when {
                    paused -> Text(
                        stringResource(
                            R.string.filter_pause_paused_body,
                            FilterPausePresentation.remainingText(
                                (state as FilterPauseState.Paused).remainingMillis
                            )
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    !canPause -> Text(
                        stringResource(
                            when (unavailableReason) {
                                FilterPauseUnavailableReason.PROTECTION_INACTIVE ->
                                    R.string.filter_pause_unavailable_inactive
                                FilterPauseUnavailableReason.PRIVATE_DNS_STRICT ->
                                    R.string.filter_pause_unavailable_strict
                                FilterPauseUnavailableReason.NO_RULES ->
                                    R.string.filter_pause_unavailable_no_rules
                                FilterPauseUnavailableReason.NONE ->
                                    R.string.filter_pause_unavailable_no_rules
                            }
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (paused || canPause) {
                    Text(
                        text = stringResource(R.string.filter_pause_scope_short),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            if (paused) {
                Button(
                    onClick = onResume,
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(stringResource(R.string.filter_pause_resume))
                }
            } else {
                OutlinedButton(
                    onClick = onPause,
                    enabled = canPause,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                ) {
                    Text(stringResource(R.string.filter_pause_action))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    stringResource(
                        if (paused || !canPause) R.string.filter_pause_close
                        else R.string.filter_pause_cancel
                    )
                )
            }
        }
    )
}

/** Bottom brand card plus the two approved benefit rows; no heading of its own on the rows. */
@Composable
private fun BenefitsCard() {
    KuiesCard(highlighted = true) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            KuiesIconTile(
                iconRes = R.drawable.ic_shield,
                tint = MaterialTheme.kuies.cardHighlightBorder,
                background = Color.Transparent
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.home_promo_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.home_promo_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        KuiesDivider()
        BenefitRow(
            iconRes = R.drawable.ic_block,
            title = stringResource(R.string.home_benefit_blocking_title),
            body = stringResource(R.string.home_benefit_blocking_body)
        )
        BenefitRow(
            iconRes = R.drawable.ic_check_circle,
            title = stringResource(R.string.home_benefit_free_title),
            body = stringResource(R.string.home_benefit_free_body)
        )
    }
}

@Composable
private fun BenefitRow(iconRes: Int, title: String, body: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(20.dp)
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
