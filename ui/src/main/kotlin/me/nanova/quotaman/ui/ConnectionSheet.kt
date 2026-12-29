package me.nanova.quotaman.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import me.nanova.quotaman.domain.Account
import me.nanova.quotaman.domain.ConnectionMethod
import me.nanova.quotaman.domain.Provider
import me.nanova.quotaman.domain.ProviderAccess
import me.nanova.quotaman.domain.QuotaDateFormat
import me.nanova.quotaman.ui.theme.MdSpacing

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ConnectionSheet(
    provider: Provider,
    access: ProviderAccess,
    account: Account?,
    managing: Boolean,
    connecting: Boolean,
    dateFormat: QuotaDateFormat,
    onClose: () -> Unit,
    onChoose: (ConnectionMethod) -> Unit,
    onSwitch: () -> Unit,
    onOpenUsage: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val options = access.methods.sortedBy { it.method.preference }
    val recommended = options.firstOrNull()?.method?.takeIf { options.size > 1 }
    val current = account?.connectionMethod
    val currentOption = options.firstOrNull { it.method == current }
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = MdSpacing.sm)) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = MdSpacing.md, vertical = MdSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(MdSpacing.xs),
            ) {
                Text(
                    if (managing) "Manage ${provider.label}" else "Connect ${provider.label}",
                    style = MaterialTheme.typography.headlineSmall,
                )
                if (managing && account != null) {
                    account.reading?.subscriptionPlan?.let { SubscriptionPlanBadge(it) }
                    Text(account.status.statusText(), style = MaterialTheme.typography.labelLarge)
                    if (account.burn.isNotEmpty()) {
                        Text("Signing in again can reset local burn history if the account can’t be matched.", style = MaterialTheme.typography.bodyMedium)
                    }
                    if (current != null) {
                        MethodTitle("Via ${current.title.lowercase()}", recommended = current == recommended)
                        Text(current.description, style = MaterialTheme.typography.bodyMedium)
                        currentOption?.instructions?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    }
                    account.reading?.let {
                        Text(
                            "Last successful refresh · ${localTime(it.fetchedAt, dateFormat)}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                } else {
                    Text("Choose how you want to sign in.", style = MaterialTheme.typography.bodyMedium)
                    if (provider == Provider.GROK && current != null) {
                        val next = if (current == ConnectionMethod.GROK_DASHBOARD)
                            "Link Billing V2 again for daily tokens. Revoke the old key in the Grok dashboard."
                        else "The dashboard will try to sync daily tokens automatically."
                        Text("Switching methods clears Grok history and any separate billing link. $next",
                            style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            val primaryRows = buildList<@Composable (Shape) -> Unit> {
                if (managing) {
                    if (currentOption != null) {
                        add { shape ->
                            ConnectionRow("Reauthenticate", R.drawable.ic_connection_code, enabled = !connecting, shape = shape) {
                                onChoose(currentOption.method)
                            }
                        }
                    }
                    if (options.any { it.method != current }) {
                        add { shape ->
                            ConnectionRow(
                                title = if (current == null) "Choose connection method" else "Switch connection method",
                                icon = R.drawable.ic_connection_switch,
                                enabled = !connecting,
                                shape = shape,
                                onClick = onSwitch,
                            )
                        }
                    }
                } else {
                    options.forEach { option ->
                        val notes = listOfNotNull(
                            option.method.description,
                            option.instructions,
                            "Current method".takeIf { option.method == current },
                        )
                        add { shape ->
                            ConnectionRow(
                                title = option.method.title,
                                recommended = option.method == recommended,
                                icon = when (option.method) {
                                    ConnectionMethod.BROWSER_OAUTH, ConnectionMethod.GROK_DASHBOARD -> R.drawable.ic_connection_external
                                    ConnectionMethod.WEB_SESSION -> R.drawable.ic_connection_phone
                                    ConnectionMethod.DEVICE_CODE -> R.drawable.ic_connection_code
                                    ConnectionMethod.PERSONAL_ACCESS_TOKEN -> R.drawable.ic_connection_key
                                },
                                supportingText = notes.joinToString("\n"),
                                enabled = !connecting,
                                shape = shape,
                            ) { onChoose(option.method) }
                        }
                    }
                }
            }
            if (primaryRows.isNotEmpty()) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = MdSpacing.sm, vertical = MdSpacing.xxs),
                    verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                ) {
                    primaryRows.forEachIndexed { index, row ->
                        row(ListItemDefaults.segmentedShapes(index, primaryRows.size).shape)
                    }
                }
            }
            val secondaryRows = buildList<@Composable (Shape) -> Unit> {
                add { shape ->
                    ConnectionRow(access.linkLabel, R.drawable.ic_connection_external, shape = shape, onClick = onOpenUsage)
                }
                if (managing) {
                    add { shape ->
                        ConnectionRow("Disconnect", R.drawable.ic_connection_disconnect, destructive = true, shape = shape, onClick = onDisconnect)
                    }
                }
            }
            Column(
                Modifier.fillMaxWidth().padding(horizontal = MdSpacing.sm, vertical = MdSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                secondaryRows.forEachIndexed { index, row ->
                    row(ListItemDefaults.segmentedShapes(index, secondaryRows.size).shape)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ConnectionRow(
    title: String,
    icon: Int,
    supportingText: String? = null,
    recommended: Boolean = false,
    enabled: Boolean = true,
    destructive: Boolean = false,
    shape: Shape = MaterialTheme.shapes.large,
    onClick: () -> Unit,
) {
    ListItem(
        onClick = onClick,
        enabled = enabled,
        shapes = ListItemDefaults.shapes(shape = shape),
        leadingContent = { Icon(painterResource(icon), contentDescription = null) },
        supportingContent = supportingText?.let { { Text(it) } },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        MethodTitle(
            title,
            recommended = recommended,
            color = if (destructive) MaterialTheme.colorScheme.error else LocalContentColor.current,
        )
    }
}

@Composable
private fun MethodTitle(
    title: String,
    recommended: Boolean,
    color: Color = LocalContentColor.current,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MdSpacing.xs),
    ) {
        Text(title, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (recommended) RecommendedLabel()
    }
}

@Composable
private fun RecommendedLabel() {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Text(
            "Recommended",
            Modifier.padding(horizontal = MdSpacing.xs, vertical = MdSpacing.xxs),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}
