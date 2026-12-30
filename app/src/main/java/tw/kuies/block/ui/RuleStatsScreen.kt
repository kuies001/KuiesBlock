package tw.kuies.block.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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

/** List-level rule-hit statistics: totals de-duplicated, attribution, overlap and honest limits. */
@Composable
fun RuleStatsScreen(
    data: RuleHitStatsData,
    protectionActive: Boolean,
    localFilterState: LocalFilterState,
    pauseRemainingMillis: Long?,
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
            Text(
                text = stringResource(R.string.rule_stats_current_state),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = if (protectionActive) {
                    RuleStatsPresentation.activationNote(localFilterState, pauseRemainingMillis)
                } else {
                    RuleStatsPresentation.disabledWhenNotRunning()
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        KuiesCard {
            Text(
                text = stringResource(R.string.rule_stats_overview),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (!data.hasData) {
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
                Text(
                    text = stringResource(R.string.rule_stats_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Text(
                    text = RuleStatsPresentation.periodLine(
                        data.resetReason,
                        formatStart(data.periodStartMillis)
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                StatRow(
                    label = stringResource(R.string.rule_stats_total_blocks),
                    value = RuleStatsPresentation.totalBlocksText(data)
                )
                StatRow(
                    label = stringResource(R.string.rule_stats_overlap_blocks),
                    value = RuleStatsPresentation.overlapBlocksText(data)
                )
                StatRow(
                    label = stringResource(R.string.rule_stats_local_allow),
                    value = RuleStatsPresentation.localAllowText(data)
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
                data.sources.forEach { source ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = source.displayName,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = RuleStatsPresentation.sourceHitLine(source),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            KuiesDivider()
            Text(
                text = stringResource(R.string.rule_stats_manual_title),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = RuleStatsPresentation.manualRulesLine(data),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        KuiesCard {
            Text(
                text = stringResource(R.string.rule_stats_attribution_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = RuleStatsPresentation.attributionNote(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        KuiesCard {
            Text(
                text = stringResource(R.string.rule_stats_scope_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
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
private fun StatRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

private fun formatStart(millis: Long): String =
    SimpleDateFormat("M/d HH:mm", Locale.TAIWAN).format(Date(millis))
