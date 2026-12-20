package com.gamemodstudio.core.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.gamemodstudio.core.model.GameEngine
import com.gamemodstudio.core.ui.theme.StudioPalette
import com.gamemodstudio.core.ui.theme.StudioTheme

@Composable
fun StudioCard(
    modifier: Modifier = Modifier,
    borderColor: Color = StudioTheme.colors.cardBorder,
    backgroundColor: Color = StudioTheme.colors.cardBackground,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(16.dp)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = shape,
        color = backgroundColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content
        )
    }
}

@Composable
fun StatusPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(containerColor)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(
            text = text,
            color = contentColor,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun EngineBadge(engine: GameEngine, modifier: Modifier = Modifier) {
    val (label, bg, fg) = when (engine) {
        GameEngine.RPG_MAKER_MV -> Triple("RPG Maker MV", StudioPalette.AccentIndigoSoft, Color(0xFFA5B4FC))
        GameEngine.RPG_MAKER_MZ -> Triple("RPG Maker MZ", StudioPalette.AccentCyanSoft, StudioPalette.AccentCyan)
        GameEngine.WOLF_RPG -> Triple("WOLF RPG", StudioPalette.StatusWarningSoft, StudioPalette.StatusWarning)
        GameEngine.RENPY -> Triple("Ren'Py", StudioPalette.AccentVioletSoft, StudioPalette.AccentViolet)
        GameEngine.GODOT -> Triple("Godot Engine", Color(0x2838BDF8), Color(0xFF38BDF8))
        GameEngine.UNITY -> Triple("Unity Engine", Color(0x28F472B6), Color(0xFFF472B6))
        GameEngine.ANDROID_APK -> Triple("Android APK", StudioPalette.StatusSuccessSoft, StudioPalette.StatusSuccess)
        GameEngine.GENERIC_SCRIPT -> Triple("Script / JSON", StudioPalette.SurfaceCardHover, StudioPalette.TextSecondary)
        GameEngine.UNKNOWN -> Triple("Chưa rõ", StudioPalette.SurfaceCardHover, StudioPalette.TextMuted)
    }
    StatusPill(text = label, containerColor = bg, contentColor = fg, modifier = modifier)
}

@Composable
fun StudioSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = StudioPalette.SurfaceCard,
        border = BorderStroke(1.dp, StudioPalette.BorderSubtle)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = StudioPalette.TextMuted,
                modifier = Modifier.size(18.dp)
            )
            Box(modifier = Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = MaterialTheme.typography.bodyMedium,
                        color = StudioPalette.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = StudioPalette.TextPrimary
                    ),
                    cursorBrush = SolidColor(StudioPalette.AccentCyan),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (query.isNotEmpty()) {
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier.size(20.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Xóa tìm kiếm",
                        tint = StudioPalette.TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun StudioProgressBar(
    progress: Float,
    accentColor: Color = StudioPalette.AccentIndigo,
    modifier: Modifier = Modifier
) {
    LinearProgressIndicator(
        progress = { progress.coerceIn(0f, 1f) },
        modifier = modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(CircleShape),
        color = accentColor,
        trackColor = StudioPalette.SurfaceCardHover,
        strokeCap = StrokeCap.Round
    )
}

@Composable
fun MetricChip(
    label: String,
    value: String,
    accent: Color = StudioPalette.TextPrimary,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(StudioPalette.SurfaceElevated)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = StudioPalette.TextMuted
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            color = accent,
            fontWeight = FontWeight.Bold
        )
    }
}

private val ControlCodeHighlightRegex = Regex(
    """(\\[A-Za-z]+\[\d+\]|\\cself\[\d+\]|\\cdb\[[^\]]+\]|\\s\[\d+\]|\\v\[\d+\]|\\n|%\d*\$?[sdif]|\{\d+\})""",
    RegexOption.IGNORE_CASE
)

/**
 * Displays game dialogue with highlighted control codes (\C[1], \N[1], \cself[5], %s)
 * so translators immediately see protected tokens and never corrupt scripts.
 */
@Composable
fun ControlCodeAnnotatedText(
    text: String,
    modifier: Modifier = Modifier,
    baseColor: Color = StudioPalette.TextPrimary
) {
    val colors = StudioTheme.colors
    val annotated = remember(text, baseColor, colors) {
        buildAnnotatedString {
            var cursor = 0
            for (match in ControlCodeHighlightRegex.findAll(text)) {
                if (match.range.first > cursor) {
                    append(text.substring(cursor, match.range.first))
                }
                withStyle(
                    SpanStyle(
                        color = colors.controlCodeFg,
                        background = colors.controlCodeBg,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold
                    )
                ) {
                    append(" ${match.value} ")
                }
                cursor = match.range.last + 1
            }
            if (cursor < text.length) {
                append(text.substring(cursor))
            }
        }
    }

    Text(
        text = annotated,
        style = MaterialTheme.typography.bodyMedium,
        color = baseColor,
        modifier = modifier
    )
}
