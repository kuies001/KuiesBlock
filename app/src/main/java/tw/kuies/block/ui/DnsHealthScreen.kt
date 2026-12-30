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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import tw.kuies.block.R
import tw.kuies.block.data.DnsHealthSummary
import tw.kuies.block.data.DnsHourHealth
import tw.kuies.block.dns.DiagnosticState
import tw.kuies.block.dns.PrivateDnsMode

/**
 * DNS health (last 24 h) + the one-tap self-diagnostic + an entry to the rule-hit statistics.
 * Everything shown comes from the honest read models and presentation objects; no value is invented
 * when there is no sample, and the Private DNS / observability limits are stated on the page.
 */
@Composable
fun DnsHealthScreen(
    summary: DnsHealthSummary,
    privateDnsMode: PrivateDnsMode,
    diagnosticState: SelfDiagnosticUiState,
    onRunDiagnostic: () -> Unit,
    onCancelDiagnostic: () -> Unit,
    onOpenRuleStats: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SubScreenHeader(title = stringResource(R.string.dns_health_title), onBack = onBack)

        if (!summary.hasData) {
            KuiesCard {
                Text(
                    text = stringResource(R.string.dns_health_empty_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.dns_health_empty_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            KuiesCard {
                Text(
                    text = stringResource(R.string.dns_health_summary_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                HealthMetric(
                    label = stringResource(R.string.dns_health_success_rate),
                    value = DnsHealthPresentation.successRateText(summary),
                    detail = DnsHealthPresentation.successRateDetail(summary),
                    emphasize = true
                )
                HealthMetric(
                    label = stringResource(R.string.dns_health_latency),
                    value = DnsHealthPresentation.latencyText(summary),
                    detail = DnsHealthPresentation.latencyDetail(summary),
                    emphasize = true
                )
                HealthMetric(
                    label = stringResource(R.string.dns_health_fallback_switches),
                    value = DnsHealthPresentation.fallbackSwitchText(summary)
                )
                HealthMetric(
                    label = stringResource(R.string.dns_health_queries),
                    value = DnsHealthPresentation.queryText(summary)
                )
                HealthMetric(
                    label = stringResource(R.string.dns_health_local_block),
                    value = DnsHealthPresentation.localBlockText(summary)
                )
                HealthMetric(
                    label = stringResource(R.string.dns_health_local_allow),
                    value = DnsHealthPresentation.localAllowText(summary)
                )
                HealthMetric(
                    label = stringResource(R.string.dns_health_nxdomain),
                    value = DnsHealthPresentation.nxdomainText(summary)
                )
                HealthMetric(
                    label = stringResource(R.string.dns_health_transient),
                    value = DnsHealthPresentation.transientText(summary)
                )
                HealthMetric(
                    label = stringResource(R.string.dns_health_probes),
                    value = DnsHealthPresentation.probeText(summary)
                )
            }
        }

        KuiesCard {
            Text(
                text = stringResource(R.string.dns_health_history_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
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
            HealthLegend()
        }

        KuiesCard {
            Text(
                text = stringResource(R.string.dns_health_statistics_scope),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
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

        SelfDiagnosticCard(
            state = diagnosticState,
            privateDnsMode = privateDnsMode,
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.rule_stats_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.rule_stats_entry_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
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
private fun HealthMetric(
    label: String,
    value: String,
    detail: String? = null,
    emphasize: Boolean = false
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = if (emphasize) {
                MaterialTheme.typography.titleLarge
            } else {
                MaterialTheme.typography.bodyLarge
            },
            color = MaterialTheme.colorScheme.onSurface
        )
        if (!detail.isNullOrBlank()) {
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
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

@Composable
private fun HealthLegend() {
    val rows = listOf(
        DnsHourHealth.OK to R.string.dns_health_history_legend_ok,
        DnsHourHealth.PARTIAL to R.string.dns_health_history_legend_partial,
        DnsHourHealth.FAILED to R.string.dns_health_history_legend_failed,
        DnsHourHealth.NOT_MEASURED to R.string.dns_health_history_legend_not_measured,
        DnsHourHealth.NO_DATA to R.string.dns_health_history_legend_nodata
    )
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        rows.forEach { (hour, labelRes) ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val colors = MaterialTheme.colorScheme
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(
                            when (hour) {
                                DnsHourHealth.OK -> colors.primary
                                DnsHourHealth.PARTIAL -> colors.secondary
                                DnsHourHealth.FAILED -> colors.error
                                DnsHourHealth.NOT_MEASURED -> colors.outline
                                DnsHourHealth.NO_DATA -> colors.outlineVariant.copy(alpha = 0.55f)
                            }
                        )
                )
                Text(
                    text = stringResource(labelRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SelfDiagnosticCard(
    state: SelfDiagnosticUiState,
    privateDnsMode: PrivateDnsMode,
    onRun: () -> Unit,
    onCancel: () -> Unit
) {
    KuiesCard {
        Text(
            text = stringResource(R.string.self_diagnostic_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = stringResource(R.string.self_diagnostic_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        when (state) {
            SelfDiagnosticUiState.Idle -> {
                Text(
                    text = SelfDiagnosticPresentation.notRunText(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = onRun,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(stringResource(R.string.self_diagnostic_run))
                }
            }

            SelfDiagnosticUiState.Running -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(
                        text = SelfDiagnosticPresentation.runningText(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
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
                DiagnosticRow(
                    label = stringResource(R.string.self_diagnostic_network),
                    state = report.network.state,
                    stateLabel = SelfDiagnosticPresentation.networkStateLabel(report.network.state) + " · " +
                        SelfDiagnosticPresentation.networkLabel(report.network.kind),
                    detail = SelfDiagnosticPresentation.networkDetail(report.network)
                )
                DiagnosticRow(
                    label = stringResource(R.string.self_diagnostic_primary),
                    state = report.primary.state,
                    stateLabel = SelfDiagnosticPresentation.endpointLabel(report.primary.state),
                    detail = SelfDiagnosticPresentation.endpointDetail(report.primary)
                )
                DiagnosticRow(
                    label = stringResource(R.string.self_diagnostic_backup),
                    state = report.backup.state,
                    stateLabel = SelfDiagnosticPresentation.endpointLabel(report.backup.state),
                    detail = SelfDiagnosticPresentation.endpointDetail(report.backup)
                )
                DiagnosticRow(
                    label = stringResource(R.string.self_diagnostic_tls),
                    state = report.tls.state,
                    stateLabel = SelfDiagnosticPresentation.tlsLabel(report.tls.state),
                    detail = SelfDiagnosticPresentation.tlsDetail(report.tls)
                )
                DiagnosticRow(
                    label = stringResource(R.string.self_diagnostic_rules),
                    state = diagnosticStateForRules(report),
                    stateLabel = SelfDiagnosticPresentation.rulesLabel(
                        report.rules.state,
                        report.rules.usableRuleCount
                    ),
                    detail = SelfDiagnosticPresentation.rulesDetail(report.rules)
                )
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
                    Text(stringResource(R.string.self_diagnostic_run))
                }
            }
        }
        Text(
            text = stringResource(R.string.self_diagnostic_limitations),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = SelfDiagnosticPresentation.limitationsNote(privateDnsMode),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun diagnosticStateForRules(report: tw.kuies.block.dns.SelfDiagnosticReport): DiagnosticState =
    when (report.rules.state) {
        tw.kuies.block.filter.LocalFilterState.ACTIVE -> DiagnosticState.OK
        tw.kuies.block.filter.LocalFilterState.PAUSED_PRIVATE_DNS,
        tw.kuies.block.filter.LocalFilterState.PAUSED_BY_USER -> DiagnosticState.DEGRADED
        tw.kuies.block.filter.LocalFilterState.NO_RULES -> DiagnosticState.FAILED
    }

@Composable
private fun DiagnosticRow(
    label: String,
    state: DiagnosticState,
    stateLabel: String,
    detail: String
) {
    val colors = MaterialTheme.colorScheme
    val color = when (state) {
        DiagnosticState.OK -> colors.primary
        DiagnosticState.DEGRADED -> colors.secondary
        DiagnosticState.FAILED -> colors.error
        DiagnosticState.NOT_TESTED, DiagnosticState.DISABLED, DiagnosticState.UNKNOWN ->
            colors.onSurfaceVariant
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant
        )
        Text(
            text = stateLabel,
            style = MaterialTheme.typography.bodyLarge,
            color = color
        )
        Text(
            text = detail,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant
        )
    }
}

private fun formatClock(millis: Long): String =
    SimpleDateFormat("M/d HH:mm:ss", Locale.TAIWAN).format(Date(millis))
