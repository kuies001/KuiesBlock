package tw.kuies.block.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import tw.kuies.block.R
import tw.kuies.block.data.DnsHealthSummary
import tw.kuies.block.data.DnsHourHealth
import tw.kuies.block.dns.DiagnosticState
import tw.kuies.block.dns.PrivateDnsMode
import tw.kuies.block.ui.theme.kuies

/**
 * DNS health (last 24 h) + the one-tap self-diagnostic + an entry to the rule-hit statistics.
 * Results come first; values are never invented when there is no sample, and relevant limits
 * (Private DNS, paused rules) are stated in one short line.
 */
@Composable
fun DnsHealthScreen(
    summary: DnsHealthSummary,
    privateDnsMode: PrivateDnsMode,
    diagnosticState: SelfDiagnosticUiState,
    protectionActive: Boolean = true,
    onRunDiagnostic: () -> Unit,
    onCancelDiagnostic: () -> Unit,
    onOpenRuleStats: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    var infoExpanded by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SubScreenHeader(title = stringResource(R.string.dns_health_title), onBack = onBack)

        if (privateDnsMode == PrivateDnsMode.HOSTNAME) {
            WarningLine(text = stringResource(R.string.dns_health_strict_warning))
        }

        HealthSummaryCard(summary = summary)

        SelfDiagnosticCard(
            state = diagnosticState,
            protectionActive = protectionActive,
            onRun = onRunDiagnostic,
            onCancel = onCancelDiagnostic
        )

        KuiesCard(onClick = onOpenRuleStats) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                KuiesIconTile(iconRes = R.drawable.ic_layers)
                Text(
                    text = stringResource(R.string.rule_stats_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    painter = painterResource(R.drawable.ic_chevron_right),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        TextButton(onClick = { infoExpanded = !infoExpanded }) {
            Text(
                text = stringResource(
                    if (infoExpanded) R.string.dns_health_info_hide else R.string.dns_health_info_toggle
                )
            )
        }
        if (infoExpanded) {
            Text(
                text = DnsHealthPresentation.denominatorNote(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = DnsHealthPresentation.scopeNote(privateDnsMode),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun WarningLine(text: String) {
    val warning = MaterialTheme.kuies.warning
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_warning),
            contentDescription = null,
            tint = warning,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = warning,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun SubScreenHeader(title: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack) {
            Icon(
                painter = painterResource(R.drawable.ic_arrow_back),
                contentDescription = stringResource(R.string.action_back),
                tint = MaterialTheme.colorScheme.onSurface
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun HealthSummaryCard(summary: DnsHealthSummary) {
    KuiesCard {
        Text(
            text = stringResource(R.string.dns_health_metrics_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (!summary.hasData) {
            Text(
                text = stringResource(R.string.dns_health_empty_title),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.dns_health_empty_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.dns_health_success_rate_short),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = DnsHealthPresentation.successRateText(summary),
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CompactMetric(
                        label = stringResource(R.string.dns_health_latency_short),
                        value = DnsHealthPresentation.latencyText(summary)
                    )
                    CompactMetric(
                        label = stringResource(R.string.dns_health_fallback_short),
                        value = DnsHealthPresentation.fallbackSwitchText(summary)
                    )
                }
            }
            Text(
                text = DnsHealthPresentation.successRateDetail(summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            HealthHistoryGrid(hours = summary.hours)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.dns_health_history_range),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stringResource(R.string.dns_health_history_now),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            HistoryLegend(hours = summary.hours)
            Text(
                text = DnsHealthPresentation.detailLine(summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun CompactMetric(label: String, value: String) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun HealthHistoryGrid(hours: List<DnsHourHealth>) {
    val colors = MaterialTheme.colorScheme
    val aria = DnsHealthPresentation.historyAriaLabel(hours)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(26.dp)
            .semantics { contentDescription = aria },
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        hours.forEach { hour ->
            val color = when (hour) {
                DnsHourHealth.OK -> colors.primary
                DnsHourHealth.PARTIAL -> colors.secondary
                DnsHourHealth.FAILED -> colors.error
                DnsHourHealth.NOT_MEASURED -> colors.outline
                DnsHourHealth.NO_DATA -> colors.outlineVariant.copy(alpha = 0.55f)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(3.dp))
                    .background(color)
            )
        }
    }
}

/** One compact, wrapping legend line instead of five stacked rows. */
@Composable
private fun HistoryLegend(hours: List<DnsHourHealth>) {
    val colors = MaterialTheme.colorScheme
    val entries = listOf(
        DnsHourHealth.OK to stringResource(R.string.dns_health_history_legend_ok),
        DnsHourHealth.PARTIAL to stringResource(R.string.dns_health_history_legend_partial),
        DnsHourHealth.FAILED to stringResource(R.string.dns_health_history_legend_failed),
        DnsHourHealth.NOT_MEASURED to stringResource(R.string.dns_health_history_legend_not_measured),
        DnsHourHealth.NO_DATA to stringResource(R.string.dns_health_history_legend_nodata)
    )
    val legend = buildAnnotatedString {
        entries.forEachIndexed { index, (hour, label) ->
            if (index > 0) append("  ")
            val color: Color = when (hour) {
                DnsHourHealth.OK -> colors.primary
                DnsHourHealth.PARTIAL -> colors.secondary
                DnsHourHealth.FAILED -> colors.error
                DnsHourHealth.NOT_MEASURED -> colors.outline
                DnsHourHealth.NO_DATA -> colors.outlineVariant.copy(alpha = 0.55f)
            }
            withStyle(SpanStyle(color = color)) { append("■") }
            append(" $label")
        }
    }
    Text(
        text = legend,
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
        modifier = Modifier.semantics {
            contentDescription = DnsHealthPresentation.historyAriaLabel(hours)
        }
    )
}

@Composable
private fun SelfDiagnosticCard(
    state: SelfDiagnosticUiState,
    protectionActive: Boolean,
    onRun: () -> Unit,
    onCancel: () -> Unit
) {
    KuiesCard {
        Text(
            text = stringResource(R.string.self_diagnostic_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )

        when (state) {
            SelfDiagnosticUiState.Idle -> {
                Button(
                    onClick = onRun,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(stringResource(R.string.self_diagnostic_run))
                }
                DiagnosticLine(stringResource(R.string.self_diagnostic_network), DiagnosticState.NOT_TESTED, stringResource(R.string.self_diagnostic_untested))
                DiagnosticLine(stringResource(R.string.self_diagnostic_primary), DiagnosticState.NOT_TESTED, stringResource(R.string.self_diagnostic_untested))
                DiagnosticLine(stringResource(R.string.self_diagnostic_backup), DiagnosticState.NOT_TESTED, stringResource(R.string.self_diagnostic_untested))
                DiagnosticLine(stringResource(R.string.self_diagnostic_tls), DiagnosticState.NOT_TESTED, stringResource(R.string.self_diagnostic_untested))
                DiagnosticLine(stringResource(R.string.self_diagnostic_system), DiagnosticState.NOT_TESTED, stringResource(R.string.self_diagnostic_untested))
                DiagnosticLine(stringResource(R.string.self_diagnostic_rules), DiagnosticState.NOT_TESTED, stringResource(R.string.self_diagnostic_untested))
            }

            SelfDiagnosticUiState.Running -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        text = stringResource(R.string.self_diagnostic_running_line),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                val checking = stringResource(R.string.self_diagnostic_checking)
                DiagnosticLine(stringResource(R.string.self_diagnostic_network), DiagnosticState.NOT_TESTED, checking, running = true)
                DiagnosticLine(stringResource(R.string.self_diagnostic_primary), DiagnosticState.NOT_TESTED, checking, running = true)
                DiagnosticLine(stringResource(R.string.self_diagnostic_backup), DiagnosticState.NOT_TESTED, checking, running = true)
                DiagnosticLine(stringResource(R.string.self_diagnostic_tls), DiagnosticState.NOT_TESTED, checking, running = true)
                DiagnosticLine(stringResource(R.string.self_diagnostic_system), DiagnosticState.NOT_TESTED, checking, running = true)
                DiagnosticLine(stringResource(R.string.self_diagnostic_rules), DiagnosticState.NOT_TESTED, checking, running = true)
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(stringResource(R.string.self_diagnostic_cancel))
                }
            }

            is SelfDiagnosticUiState.Done -> {
                val report = state.report
                DiagnosticLine(
                    label = stringResource(R.string.self_diagnostic_network),
                    state = report.network.state,
                    status = SelfDiagnosticPresentation.shortNetworkStatus(report.network)
                )
                DiagnosticLine(
                    label = stringResource(R.string.self_diagnostic_primary),
                    state = report.primary.state,
                    status = SelfDiagnosticPresentation.shortEndpointStatus(report.primary)
                )
                DiagnosticLine(
                    label = stringResource(R.string.self_diagnostic_backup),
                    state = report.backup.state,
                    status = SelfDiagnosticPresentation.shortEndpointStatus(report.backup)
                )
                DiagnosticLine(
                    label = stringResource(R.string.self_diagnostic_tls),
                    state = report.tls.state,
                    status = SelfDiagnosticPresentation.shortTlsStatus(report.tls)
                )
                DiagnosticLine(
                    label = stringResource(R.string.self_diagnostic_system),
                    state = report.systemResolver.state,
                    status = SelfDiagnosticPresentation.shortSystemResolverStatus(report.systemResolver)
                )
                Text(
                    text = SelfDiagnosticPresentation.systemResolverDetail(report.systemResolver),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val rulesState = if (
                    report.rules.state == tw.kuies.block.filter.LocalFilterState.ACTIVE &&
                    !protectionActive
                ) {
                    DiagnosticState.DEGRADED
                } else {
                    diagnosticStateForRules(report)
                }
                DiagnosticLine(
                    label = stringResource(R.string.self_diagnostic_rules),
                    state = rulesState,
                    status = SelfDiagnosticPresentation.shortRulesStatus(report.rules, protectionActive)
                )
                SelfDiagnosticPresentation.warningLine(report, protectionActive)?.let { warning ->
                    WarningLine(text = warning)
                }
                Text(
                    text = stringResource(
                        R.string.self_diagnostic_checked_at,
                        formatClock(report.checkedAtMillis)
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = onRun,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(stringResource(R.string.self_diagnostic_rerun))
                }
            }
        }
    }
}

private fun diagnosticStateForRules(report: tw.kuies.block.dns.SelfDiagnosticReport): DiagnosticState =
    when (report.rules.state) {
        tw.kuies.block.filter.LocalFilterState.ACTIVE -> DiagnosticState.OK
        tw.kuies.block.filter.LocalFilterState.PAUSED_PRIVATE_DNS,
        tw.kuies.block.filter.LocalFilterState.PAUSED_BY_USER -> DiagnosticState.DEGRADED
        tw.kuies.block.filter.LocalFilterState.NO_RULES -> DiagnosticState.FAILED
    }

/** One compact row: status icon + label + short status (with latency when available). */
@Composable
private fun DiagnosticLine(
    label: String,
    state: DiagnosticState,
    status: String,
    running: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    val color = when (state) {
        DiagnosticState.OK -> colors.primary
        DiagnosticState.DEGRADED -> colors.secondary
        DiagnosticState.FAILED -> colors.error
        DiagnosticState.NOT_TESTED, DiagnosticState.DISABLED, DiagnosticState.UNKNOWN ->
            colors.onSurfaceVariant
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (running) {
            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
        } else {
            val icon = when (state) {
                DiagnosticState.OK -> R.drawable.ic_check_circle
                DiagnosticState.DEGRADED, DiagnosticState.FAILED -> R.drawable.ic_warning
                else -> R.drawable.ic_info
            }
            Icon(
                painter = painterResource(icon),
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(16.dp)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurface,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = status,
            style = MaterialTheme.typography.bodyMedium,
            color = color
        )
    }
}

private fun formatClock(millis: Long): String =
    SimpleDateFormat("M/d HH:mm:ss", Locale.TAIWAN).format(Date(millis))
