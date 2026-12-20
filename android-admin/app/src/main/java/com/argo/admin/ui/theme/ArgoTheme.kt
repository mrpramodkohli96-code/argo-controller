package com.argo.admin.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ArgoPaletteColors(
    val key: String,
    val label: String,
    val accent: Color,
    val accentContainer: Color,
    val onAccent: Color = Color.White
)

val ArgoPalettes = listOf(
    ArgoPaletteColors("terracotta", "Clay Terracotta", Color(0xFFD46B43), Color(0xFFF6DFD5)),
    ArgoPaletteColors("blue", "Argo Blue", Color(0xFF2563EB), Color(0xFFDCEAFE)),
    ArgoPaletteColors("emerald", "Emerald Mint", Color(0xFF059669), Color(0xFFD1FAE5)),
    ArgoPaletteColors("violet", "Violet Iris", Color(0xFF7C3AED), Color(0xFFEDE9FE)),
    ArgoPaletteColors("coral", "Sunset Coral", Color(0xFFE11D48), Color(0xFFFFE4E6)),
    ArgoPaletteColors("teal", "Ocean Teal", Color(0xFF0D9488), Color(0xFFCCFBF1)),
    ArgoPaletteColors("amber", "Golden Amber", Color(0xFFD97706), Color(0xFFFEF3C7)),
    ArgoPaletteColors("indigo", "Midnight Indigo", Color(0xFF4F46E5), Color(0xFFE0E7FF))
)

data class ArgoTokens(
    val bg: Color,
    val card: Color,
    val cardRaised: Color,
    val tile: Color,
    val ink: Color,
    val muted: Color,
    val border: Color,
    val accent: Color,
    val accentSoft: Color,
    val online: Color,
    val offline: Color,
    val danger: Color,
    val warning: Color
)

val LocalArgoTokens = staticCompositionLocalOf {
    ArgoTokens(
        bg = Color(0xFFF4F2EC),
        card = Color(0xFFEFECE5),
        cardRaised = Color(0xFFFAF8F4),
        tile = Color(0xFFE7E3DA),
        ink = Color(0xFF252420),
        muted = Color(0xFF757168),
        border = Color(0xFFDDD8CC),
        accent = Color(0xFFD46B43),
        accentSoft = Color(0xFFF6DFD5),
        online = Color(0xFF2E7D52),
        offline = Color(0xFF8C877E),
        danger = Color(0xFFC43E32),
        warning = Color(0xFFC47A1E)
    )
}

@Composable
fun ArgoTheme(
    darkMode: Boolean,
    paletteKey: String,
    content: @Composable () -> Unit
) {
    val pal = ArgoPalettes.firstOrNull { it.key == paletteKey } ?: ArgoPalettes.first()
    val accent by animateColorAsState(pal.accent, label = "accent")

    val tokens = if (darkMode) {
        ArgoTokens(
            bg = Color(0xFF181715),
            card = Color(0xFF22201D),
            cardRaised = Color(0xFF2B2925),
            tile = Color(0xFF2D2A26),
            ink = Color(0xFFF4F1EA),
            muted = Color(0xFFA7A297),
            border = Color(0xFF393630),
            accent = accent,
            accentSoft = accent.copy(alpha = 0.22f),
            online = Color(0xFF4ADE80),
            offline = Color(0xFF8E897F),
            danger = Color(0xFFEF5350),
            warning = Color(0xFFFBBF24)
        )
    } else {
        ArgoTokens(
            bg = Color(0xFFF4F2EC),
            card = Color(0xFFEFECE5),
            cardRaised = Color(0xFFFAF8F4),
            tile = Color(0xFFE6E2D8),
            ink = Color(0xFF252420),
            muted = Color(0xFF6E6A61),
            border = Color(0xFFDCD6C9),
            accent = accent,
            accentSoft = pal.accentContainer,
            online = Color(0xFF1F7A4D),
            offline = Color(0xFF8B867D),
            danger = Color(0xFFC43E32),
            warning = Color(0xFFB45309)
        )
    }

    val colorScheme = if (darkMode) {
        darkColorScheme(
            primary = tokens.accent,
            onPrimary = Color.White,
            secondary = tokens.cardRaised,
            onSecondary = tokens.ink,
            background = tokens.bg,
            onBackground = tokens.ink,
            surface = tokens.card,
            onSurface = tokens.ink,
            surfaceVariant = tokens.tile,
            onSurfaceVariant = tokens.muted,
            outline = tokens.border,
            error = tokens.danger
        )
    } else {
        lightColorScheme(
            primary = tokens.accent,
            onPrimary = Color.White,
            secondary = tokens.cardRaised,
            onSecondary = tokens.ink,
            background = tokens.bg,
            onBackground = tokens.ink,
            surface = tokens.card,
            onSurface = tokens.ink,
            surfaceVariant = tokens.tile,
            onSurfaceVariant = tokens.muted,
            outline = tokens.border,
            error = tokens.danger
        )
    }

    CompositionLocalProvider(LocalArgoTokens provides tokens) {
        MaterialTheme(colorScheme = colorScheme, content = content)
    }
}

@Composable
fun ClayCard(
    modifier: Modifier = Modifier,
    raised: Boolean = false,
    padding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val t = LocalArgoTokens.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = if (raised) t.cardRaised else t.card,
        border = BorderStroke(1.dp, t.border.copy(alpha = 0.7f)),
        shadowElevation = if (raised) 2.dp else 0.dp
    ) {
        Column(modifier = Modifier.padding(padding), content = content)
    }
}

@Composable
fun StatusPill(
    text: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.25f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(color)
            )
            Spacer(Modifier.width(6.dp))
            Text(text = text, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
fun SegmentedChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val t = LocalArgoTokens.current
    Surface(
        modifier = modifier.clip(RoundedCornerShape(999.dp)).clickable(onClick = onClick),
        shape = RoundedCornerShape(999.dp),
        color = if (selected) t.ink else t.cardRaised,
        border = BorderStroke(1.dp, if (selected) t.ink else t.border)
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
            color = if (selected) t.bg else t.ink,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
fun ArgoConfirmDialog(
    title: String,
    message: String,
    confirmText: String = "Confirm",
    danger: Boolean = true,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val t = LocalArgoTokens.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = t.cardRaised,
        title = { Text(title, fontWeight = FontWeight.Bold, color = t.ink) },
        text = { Text(message, color = t.muted, fontSize = 14.sp) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = if (danger) t.danger else t.accent)
            ) {
                Text(confirmText, color = Color.White)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = t.ink)
            }
        }
    )
}

@Composable
fun SectionHeader(title: String, subtitle: String? = null, trailing: @Composable (() -> Unit)? = null) {
    val t = LocalArgoTokens.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = t.ink)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, fontSize = 12.sp, color = t.muted)
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}

fun formatSize(bytes: Long): String {
    return when {
        bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> "${bytes / 1024L} KB"
        else -> "$bytes B"
    }
}

fun formatTime(epochSec: Long): String {
    if (epochSec <= 0L) return "--"
    val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    return fmt.format(Date(epochSec * 1000L))
}

fun formatDateTime(epochSec: Long): String {
    if (epochSec <= 0L) return "--"
    val fmt = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())
    return fmt.format(Date(epochSec * 1000L))
}

fun formatUptime(sec: Long): String {
    if (sec <= 0L) return "--"
    val h = sec / 3600
    val m = (sec % 3600) / 60
    return if (h >= 24) "${h / 24}d ${h % 24}h" else "${h}h ${m}m"
}
