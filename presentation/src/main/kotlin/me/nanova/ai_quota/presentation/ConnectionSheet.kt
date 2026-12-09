package me.nanova.ai_quota.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import me.nanova.ai_quota.domain.Account
import me.nanova.ai_quota.domain.ConnectionMethod
import me.nanova.ai_quota.domain.Provider
import me.nanova.ai_quota.domain.ProviderAccess
import me.nanova.ai_quota.domain.QuotaDateFormat

@OptIn(ExperimentalMaterial3Api::class)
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
    val options = access.methods.sortedBy { it.method.ordinal }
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
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    if (managing) "Manage ${provider.label}" else "Connect ${provider.label}",
                    style = MaterialTheme.typography.headlineSmall,
                )
                if (managing && account != null) {
                    account.reading?.subscriptionPlan?.let { SubscriptionPlanBadge(it) }
                    Text(account.status.statusText(), style = MaterialTheme.typography.labelLarge)
                    if (current != null) {
                        Text("Via ${current.title.lowercase()}", style = MaterialTheme.typography.titleSmall)
                        Text(current.description, style = MaterialTheme.typography.bodyMedium)
                        currentOption?.instructions?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                        if (currentOption?.experimental == true) {
                            Text("Experimental", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    account.reading?.let {
                        Text(
                            "Last successful refresh · ${localTime(it.fetchedAt, dateFormat)}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                } else {
                    Text("Choose how you want to sign in.", style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (managing) {
                if (currentOption != null) {
                    ConnectionRow("Reauthenticate", R.drawable.ic_connection_code, enabled = !connecting) {
                        onChoose(currentOption.method)
                    }
                }
                if (options.any { it.method != current }) {
                    ConnectionRow(
                        title = if (current == null) "Choose connection method" else "Switch connection method",
                        icon = R.drawable.ic_connection_switch,
                        enabled = !connecting,
                        onClick = onSwitch,
                    )
                }
            } else {
                options.forEach { option ->
                    val notes = listOfNotNull(
                        option.method.description,
                        option.instructions,
                        "Experimental".takeIf { option.experimental },
                        "Current method".takeIf { option.method == current },
                    )
                    ConnectionRow(
                        title = option.method.title,
                        icon = when (option.method) {
                            ConnectionMethod.BROWSER_OAUTH -> R.drawable.ic_connection_external
                            ConnectionMethod.WEB_SESSION -> R.drawable.ic_connection_phone
                            ConnectionMethod.DEVICE_CODE -> R.drawable.ic_connection_code
                            ConnectionMethod.PERSONAL_ACCESS_TOKEN -> R.drawable.ic_connection_key
                        },
                        supportingText = notes.joinToString("\n"),
                        enabled = !connecting,
                    ) { onChoose(option.method) }
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            ConnectionRow(access.linkLabel, R.drawable.ic_connection_external, onClick = onOpenUsage)
            if (managing) {
                ConnectionRow("Disconnect", R.drawable.ic_connection_disconnect, destructive = true, onClick = onDisconnect)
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
    enabled: Boolean = true,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    ListItem(
        onClick = onClick,
        enabled = enabled,
        leadingContent = { Icon(painterResource(icon), contentDescription = null) },
        supportingContent = supportingText?.let { { Text(it) } },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Text(title, color = if (destructive) MaterialTheme.colorScheme.error else LocalContentColor.current)
    }
}
