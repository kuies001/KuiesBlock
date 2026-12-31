package tw.kuies.block.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tw.kuies.block.R
import tw.kuies.block.ui.theme.kuies

/** Rounded card with a fine border, used by every screen so the surface language stays uniform. */
@Composable
fun KuiesCard(
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    onClick: (() -> Unit)? = null,
    containerColor: Color? = null,
    borderColor: Color? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val ext = MaterialTheme.kuies
    val shape = RoundedCornerShape(18.dp)
    val colors = CardDefaults.cardColors(
        containerColor = containerColor ?: if (highlighted) ext.cardHighlight else ext.card
    )
    val border = BorderStroke(
        width = if (highlighted || containerColor != null) 1.5.dp else 1.dp,
        color = borderColor ?: if (highlighted) ext.cardHighlightBorder else ext.cardBorder
    )
    val body: @Composable ColumnScope.() -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content
        )
    }
    if (onClick != null) {
        Card(
            onClick = onClick,
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            colors = colors,
            border = border,
            content = body
        )
    } else {
        Card(
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            colors = colors,
            border = border,
            content = body
        )
    }
}

/** Small rounded icon tile that anchors a row without adding extra copy. */
@Composable
fun KuiesIconTile(
    iconRes: Int,
    modifier: Modifier = Modifier,
    size: Int = 40,
    tint: Color = MaterialTheme.kuies.onIconTile,
    background: Color = MaterialTheme.kuies.iconTile
) {
    Box(
        modifier = modifier
            .size(size.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(background),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size((size * 0.55f).dp)
        )
    }
}

/** Mint-accented switch; thumb stays white for clarity in both themes. */
@Composable
fun KuiesSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val colors = MaterialTheme.colorScheme
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        modifier = modifier,
        colors = SwitchDefaults.colors(
            checkedThumbColor = colors.onPrimary,
            checkedTrackColor = colors.primary,
            checkedBorderColor = colors.primary,
            uncheckedThumbColor = colors.outline,
            uncheckedTrackColor = colors.surfaceVariant,
            uncheckedBorderColor = colors.outlineVariant,
            disabledCheckedTrackColor = colors.primary.copy(alpha = 0.4f),
            disabledUncheckedTrackColor = colors.surfaceVariant
        )
    )
}

@Composable
fun KuiesRadioButton(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val colors = MaterialTheme.colorScheme
    RadioButton(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        colors = RadioButtonDefaults.colors(
            selectedColor = colors.primary,
            unselectedColor = colors.outline,
            disabledSelectedColor = colors.primary.copy(alpha = 0.4f),
            disabledUnselectedColor = colors.outlineVariant
        )
    )
}

@Composable
fun KuiesCheckbox(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val colors = MaterialTheme.colorScheme
    Checkbox(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        modifier = modifier,
        colors = CheckboxDefaults.colors(
            checkedColor = colors.primary,
            checkmarkColor = colors.onPrimary,
            uncheckedColor = colors.outline,
            disabledCheckedColor = colors.primary.copy(alpha = 0.4f),
            disabledUncheckedColor = colors.outlineVariant
        )
    )
}

/**
 * A settings-style row: leading icon, two lines of text and a trailing value or chevron. The whole
 * row is the tap target and carries the title as its accessible label.
 */
@Composable
fun KuiesSettingsRow(
    iconRes: Int,
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    value: String? = null,
    highlighted: Boolean = false,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val ext = MaterialTheme.kuies
    val colors = MaterialTheme.colorScheme
    val base = modifier
        .fillMaxWidth()
        .then(
            if (highlighted) {
                Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(ext.cardHighlight)
                    .border(1.5.dp, ext.cardHighlightBorder, RoundedCornerShape(14.dp))
            } else {
                Modifier
            }
        )
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .padding(horizontal = if (highlighted) 12.dp else 0.dp, vertical = 10.dp)
    Row(
        modifier = base,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        KuiesIconTile(
            iconRes = iconRes,
            tint = if (highlighted) ext.cardHighlightBorder else ext.onIconTile,
            background = if (highlighted) Color.Transparent else ext.iconTile
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant
                )
            }
        }
        trailing?.invoke()
        if (trailing == null && (value != null || onClick != null)) {
            if (value != null) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
            if (onClick != null) {
                Icon(
                    painter = painterResource(R.drawable.ic_chevron_right),
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

/** Fine divider between rows inside a card. */
@Composable
fun KuiesDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .height(1.dp)
            .background(MaterialTheme.kuies.divider)
    )
}

/** Section heading with an icon, used at the top of a card. */
@Composable
fun KuiesSectionTitle(iconRes: Int?, title: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (iconRes != null) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary
        )
    }
}
