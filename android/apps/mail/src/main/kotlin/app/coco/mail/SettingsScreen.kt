package app.coco.mail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ai.TranslationSettingsSection
import app.coco.core.auth.CocoAccountRow
import app.coco.core.calendar.Calendar
import app.coco.core.onboarding.rememberAccess
import app.coco.core.update.AboutSection
import app.coco.core.ui.ConfirmDelete
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsScaffold
import app.coco.core.ui.SettingsSection
import app.coco.core.ui.copyOnHold
import kotlinx.coroutines.launch

/** "gmail · work", or what is wrong with the account. */
fun accountLine(a: Account): String = listOfNotNull(a.provider, a.tier, if (a.status == "ok") "connected" else "needs reconnect").joinToString(" · ")

/** The shared settings scaffold (core:ui) with mail's own sections and the row that opens the Coco account's page (core:auth). */
@Composable
fun SettingsScreen(vm: AppViewModel) {
    LaunchedEffect(Unit) { vm.loadAccounts() }
    var confirmRemove by remember { mutableStateOf<Account?>(null) }
    val ctx = LocalContext.current
    confirmRemove?.let { a ->
        ConfirmDelete(
            "Remove ${a.email}?", "Coco Mail forgets this account and its stored mail. Mail at the provider is not deleted.",
            onDismiss = { confirmRemove = null }, action = "Remove",
        ) { vm.removeAccount(a.id) }
    }
    SettingsScaffold(onBack = null) {
        SettingsSection("Mail accounts") {
            if (vm.accountsLoaded && vm.accounts.isEmpty()) SettingsNote("No mail accounts yet.")
            vm.accounts.forEach { a ->
                AccountBlock(vm, a, onRemove = { confirmRemove = a })
                HorizontalDivider()
            }
            vm.notice?.let { Text(it) }
            vm.error?.let { SettingsNote(it, error = true) }
            if (vm.canConnect) SecondaryButton({ vm.push(Route.AddAccount) }, icon = Icons.Default.Add) { Text("Add account") }
            else SettingsNote("This login can't add accounts.")
        }
        SettingsSection("Mail notifications") {
            val pushError by Mail.settings.pushError.collectAsStateWithLifecycle()
            pushError?.let { SettingsNote("Couldn't set up notifications: $it", error = true) }
            var allowed by remember { mutableStateOf(ForNewMail.granted(ctx)) }
            LifecycleResumeEffect(Unit) { // back from Android's question or its settings
                allowed = ForNewMail.granted(ctx)
                onPauseOrDispose {}
            }
            if (!allowed) {
                SettingsNote("Android blocks notifications of this app, so you aren't told about new mail.", error = true)
                SecondaryButton(rememberAccess(ForNewMail) { allowed = true }) { Text("Allow notifications") }
            }
            SettingsNote("Each one can be answered with Reply, Mark read or Peek; a mail with a one-time code offers Copy code instead of Reply.")
            SettingsNote("Last push received: ${vm.settings.lastPush}")
        }
        TranslationSettingsSection(Mail.translation)
        SettingsSection("Dates") {
            val calendar by Mail.settings.calendar.collectAsStateWithLifecycle()
            var menu by remember { mutableStateOf(false) }
            Box {
                SecondaryButton({ menu = true }) { Text("Calendar: ${calendar.displayName}") }
                DropdownMenu(menu, { menu = false }) {
                    Calendar.entries.forEach { c -> DropdownMenuItem({ Text(c.displayName) }, { Mail.settings.setCalendar(c); menu = false }) }
                }
            }
            SettingsNote("An open mail shows its date in this calendar first, with the other beside it (Gregorian and Shamsi). Lists are Gregorian.")
        }
        CocoAccountRow(vm.account, onClick = { vm.push(Route.CocoAccount) })
        AboutSection(MailBrand.appName, BuildConfig.VERSION_NAME) {
            SettingsNote(if (vm.live) "Live updates: connected" else "Live updates: offline")
        }
    }
}

/** One connected account: its address, its state, and what can be done with it (the buttons wrap, never squeeze). */
@Composable
private fun AccountBlock(vm: AppViewModel, a: Account, onRemove: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(a.email, Modifier.copyOnHold(a.email), style = MaterialTheme.typography.titleSmall)
        SettingsNote(accountLine(a), error = a.status != "ok")
        FlowRow {
            if (a.status != "ok" && vm.canConnect && a.provider != "domain") TextButton({
                when (a.provider) {
                    "proton" -> vm.push(Route.Proton(a.email))
                    "imap" -> vm.push(Route.Imap(a.email))
                    else -> scope.launch { launchOAuth(ctx, vm, a.provider, hint = a.email) }
                }
            }) { Text("Reconnect") }
            if (a.provider == "domain") TextButton({ vm.push(Route.Aliases(a)) }) { Text("Aliases") }
            TextButton({ vm.syncAccount(a.id) }) { Text("Sync") }
            if (vm.isOwner) TextButton(onRemove) { Text("Remove", color = MaterialTheme.colorScheme.error) }
        }
    }
}
