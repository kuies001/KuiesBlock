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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import tw.kuies.block.R
import tw.kuies.block.core.ProtectionState
import tw.kuies.block.dns.PrivateDnsMode
import tw.kuies.block.filter.FilterMode
import tw.kuies.block.filter.FilterSource
import tw.kuies.block.filter.FilterStatus
import tw.kuies.block.filter.FilterSyncPhase
import tw.kuies.block.ui.theme.kuies

/**
 * 攔截強度: the dedicated page opened from settings. It keeps the project's real modes and their
 * wording (寬鬆 / 標準（推薦）/ 嚴格 / 自訂), and shows the effective state straight from
 * [FilterPresentation] so it never claims to be active while protection is off, starting, failed,
 * or bypassed by the system's own DNS setting.
 */
@Composable
fun InterceptionStrengthScreen(
    status: FilterStatus?,
    phase: FilterSyncPhase,
    privateDnsMode: PrivateDnsMode,
    protectionState: ProtectionState,
    isServiceRunning: Boolean,
    onSelectMode: (FilterMode) -> Unit,
    onSetSourceSelected: (FilterSource, Boolean) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    pausedByUser: Boolean = false
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        StrengthHeader(onBack = onBack)

        KuiesCard(highlighted = true) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                KuiesIconTile(
                    iconRes = R.drawable.ic_shield,
                    tint = MaterialTheme.kuies.cardHighlightBorder,
                    background = MaterialTheme.kuies.cardHighlight
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (status == null) {
                            stringResource(R.string.filter_state_label_loading)
                        } else {
                            FilterPresentation.effectiveModeTitle(
                                status = status,
                                privateDnsMode = privateDnsMode,
                                protectionState = protectionState,
                                isServiceRunning = isServiceRunning
                            )
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (status == null) {
                            stringResource(R.string.filter_state_label_loading)
                        } else {
                            FilterPresentation.stateLabel(
                                status = status,
                                privateDnsMode = privateDnsMode,
                                protectionState = protectionState,
                                isServiceRunning = isServiceRunning,
                                pausedByUser = pausedByUser
                            )
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            FilterSyncNotice(status = status, phase = phase)
        }

        FilterMode.entries.forEach { mode ->
            ModeOption(
                mode = mode,
                selected = status != null && status.mode == mode,
                enabled = true,
                onSelectMode = onSelectMode
            )
        }

        if (status != null && status.mode == FilterMode.CUSTOM) {
            KuiesCard {
                CustomSourcePicker(status = status, onSetSourceSelected = onSetSourceSelected)
            }
        }

        ModeInfoCard()
    }
}

@Composable
private fun StrengthHeader(onBack: () -> Unit) {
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
            text = stringResource(R.string.settings_filter_section),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
    }
}

/** One selectable mode card; selected cards use the dark-teal fill and mint outline. */
@Composable
private fun ModeOption(
    mode: FilterMode,
    selected: Boolean,
    enabled: Boolean,
    onSelectMode: (FilterMode) -> Unit
) {
    KuiesCard(
        highlighted = selected,
        onClick = { if (enabled) onSelectMode(mode) }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            KuiesRadioButton(
                selected = selected,
                onClick = { if (enabled) onSelectMode(mode) },
                enabled = enabled
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = FilterPresentation.modeLabel(mode),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = FilterPresentation.modeDetail(mode),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (mode == FilterMode.CUSTOM) {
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

/**
 * Source checklist shown only in custom mode. HaGeZi Multi tiers act as radios because exactly one
 * may be active; every other source is a checkbox and may be combined. The last selected source
 * cannot be unchecked.
 */
@Composable
private fun CustomSourcePicker(
    status: FilterStatus,
    onSetSourceSelected: (FilterSource, Boolean) -> Unit
) {
    Text(
        text = stringResource(R.string.filter_custom_sources_title),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface
    )
    Text(
        text = stringResource(R.string.filter_custom_sources_body),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    val selectedCount = status.selectedSources.size
    FilterSource.entries.forEach { source ->
        val selected = source.id in status.selectedSources
        val enabled = !selected || source.isMultiTier || selectedCount > 1
        SourceOption(
            source = source,
            selected = selected,
            enabled = enabled,
            onSetSelected = { checked -> onSetSourceSelected(source, checked) }
        )
    }
}

@Composable
private fun SourceOption(
    source: FilterSource,
    selected: Boolean,
    enabled: Boolean,
    onSetSelected: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.Top
    ) {
        if (source.isMultiTier) {
            KuiesRadioButton(
                selected = selected,
                onClick = { if (enabled && !selected) onSetSelected(true) },
                enabled = enabled
            )
        } else {
            KuiesCheckbox(
                checked = selected,
                onCheckedChange = { checked -> if (enabled) onSetSelected(checked) },
                enabled = enabled
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 6.dp, top = 8.dp)
        ) {
            Text(
                text = source.displayName,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = source.purpose,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Low-saturation amber note explaining that the tiers trade reach for compatibility. */
@Composable
private fun ModeInfoCard() {
    KuiesCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_info),
                contentDescription = null,
                tint = MaterialTheme.kuies.warning,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(20.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.strength_mode_info_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.kuies.warning
                )
                Text(
                    text = stringResource(R.string.strength_mode_info_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.settings_filter_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
