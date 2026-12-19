package me.nanova.quotaman.ui

import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.nanova.quotaman.domain.Provider

@get:DrawableRes
val Provider.iconRes: Int
    get() = when (this) {
        Provider.CODEX -> R.drawable.ic_provider_codex
        Provider.CLAUDE -> R.drawable.ic_provider_claude_code
        Provider.GEMINI -> R.drawable.ic_provider_gemini
        Provider.ANTIGRAVITY -> R.drawable.ic_provider_antigravity
        Provider.COPILOT -> R.drawable.ic_provider_github_copilot
        Provider.GROK -> R.drawable.ic_provider_grok_build
    }

@get:ColorRes
val Provider.accentRes: Int
    get() = when (this) {
        Provider.CODEX -> R.color.provider_codex_accent
        Provider.CLAUDE -> R.color.provider_claude_accent
        Provider.GEMINI -> R.color.provider_gemini_accent
        Provider.ANTIGRAVITY -> R.color.provider_antigravity_accent
        Provider.COPILOT -> R.color.provider_copilot_accent
        Provider.GROK -> R.color.provider_grok_build_accent
    }

@Composable
internal fun ProviderName(
    provider: Provider,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.titleMedium,
) {
    Text(provider.label, modifier, color = colorResource(provider.accentRes), style = style)
}

@Composable
internal fun SubscriptionPlanBadge(plan: String) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Text(plan, Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun ProviderMark(provider: Provider) {
    val accent = colorResource(provider.accentRes)
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = accent.copy(alpha = 0.14f),
        contentColor = accent,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.24f)),
    ) {
        Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
            Icon(painterResource(provider.iconRes), contentDescription = null, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
internal fun ProviderGlyph(provider: Provider, size: Dp = 20.dp) {
    Icon(
        painterResource(provider.iconRes),
        contentDescription = provider.label,
        modifier = Modifier.size(size),
        tint = colorResource(provider.accentRes),
    )
}
