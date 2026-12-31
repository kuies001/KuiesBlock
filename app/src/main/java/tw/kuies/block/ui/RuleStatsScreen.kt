package tw.kuies.block.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import tw.kuies.block.R
import tw.kuies.block.filter.LocalFilterState
import tw.kuies.block.filter.RuleHitStatsData
import tw.kuies.block.ui.theme.kuies

/**
 * List-level rule-hit statistics: totals de-duplicated, attribution, overlap and honest limits.
 * The first screen stays a status sentence, three numbers and one compact list; the longer
 * explanation lives behind a collapsed disclosure.
 */
@Composable
fun RuleStatsScreen(
    data: RuleHitStatsData,
    protectionActive: Boolean,
    localFilterState: LocalFilterState,
    pauseRemainingMillis: Long?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    var infoExpanded by rememberSaveable { mutableStateOf(false) }
    val statusText = RuleStatsPresentation.statusLine(
        protectionActive = protectionActive,
        state = localFilterState,
        pauseRemainingMillis = pauseRemainingMillis
    )
    val statusColor = if (
        protectionActive && localFilterState == LocalFilterState.ACTIVE
    ) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.kuies.warning
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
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
                text = stringResource(R.string.rule_stats_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
        }

        KuiesCard(highlighted = true) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    painter = painterResource(
                        if (protectionActive && localFilterState == LocalFilterState.ACTIVE) {
                            R.drawable.ic_check_circle
                        } else {
                            R.drawable.ic_warning
                        }
                    ),
                    contentDescription = null,
                    tint = statusColor,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = statusColor,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        KuiesCard {
            Text(
                text = stringResource(R.string.rule_stats_overview),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (!data.hasData) {
                Text(
                    text = stringResource(R.string.rule_stats_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    NumberMetric(
                        label = stringResource(R.string.rule_stats_total_short),
                        value = RuleStatsPresentation.totalBlocksText(data),
                        modifier = Modifier.weight(1f)
                    )
                    NumberMetric(
                        label = stringResource(R.string.rule_stats_overlap_short),
                        value = RuleStatsPresentation.overlapBlocksText(data),
                        modifier = Modifier.weight(1f)
                    )
                    NumberMetric(
                        label = stringResource(R.string.rule_stats_allow_short),
                        value = RuleStatsPresentation.localAllowText(data),
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            if (data.periodStartMillis > 0L) {
                Text(
                    text = RuleStatsPresentation.periodLine(
                        data.resetReason,
                        formatStart(data.periodStartMillis)
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        KuiesCard {
            Text(
                text = stringResource(R.string.rule_stats_sources_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (data.sources.isEmpty()) {
                Text(
                    text = RuleStatsPresentation.noSourcesText(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                data.sources.forEachIndexed { index, source ->
                    if (index > 0) KuiesDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = source.displayName,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = RuleStatsPresentation.sourceHitLine(source),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            val manualLine = RuleStatsPresentation.manualRulesLine(data)
            if (manualLine.isNotEmpty()) {
                KuiesDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.rule_stats_manual_title),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = manualLine,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        TextButton(onClick = { infoExpanded = !infoExpanded }) {
            Text(
                text = stringResource(
                    if (infoExpanded) R.string.rule_stats_info_hide else R.string.rule_stats_info_toggle
                )
            )
        }
        if (infoExpanded) {
            Text(
                text = RuleStatsPresentation.attributionNote(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = RuleStatsPresentation.scopeNote(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun NumberMetric(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

private fun formatStart(millis: Long): String =
    SimpleDateFormat("M/d HH:mm", Locale.TAIWAN).format(Date(millis))
