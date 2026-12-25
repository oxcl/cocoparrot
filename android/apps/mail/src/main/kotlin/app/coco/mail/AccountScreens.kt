package app.coco.mail

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.coco.core.ui.CocoCard
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SwitchRow
import kotlinx.coroutines.launch

@Composable
fun AccountScaffold(vm: AppViewModel, title: String, content: @Composable ColumnScope.() -> Unit) = FormScaffold(title, { vm.back() }, content = content)

@Composable
fun AddAccountScreen(vm: AppViewModel) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    fun oauth(provider: String, lite: Boolean = false) { scope.launch { launchOAuth(ctx, vm, provider, lite) } }
    AccountScaffold(vm, "Add account") {
        vm.notice?.let { Text(it) }
        vm.error?.let { SettingsNote(it, error = true) }
        ProviderCard("Gmail", "Signs in through your browser, then returns here.") { oauth("google") }
        ProviderCard("Outlook / Microsoft", "Signs in through your browser, then returns here.") { oauth("microsoft") }
        ProviderCard("Microsoft, mail only", "For school and work tenants.") { oauth("microsoft", lite = true) }
        ProviderCard("Proton Mail", "With your Proton password.") { vm.push(Route.Proton()) }
        ProviderCard("Other email", "Any provider with IMAP and SMTP.") { vm.push(Route.Imap()) }
        if (vm.isOwner) ProviderCard("Own domain", "Any number of addresses on a domain of yours.") { vm.push(Route.AddDomain) }
    }
}

@Composable
private fun ProviderCard(title: String, note: String, onClick: () -> Unit) {
    CocoCard(onClick = onClick) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            SettingsNote(note)
        }
    }
}

/** Gets a one-time link from the server and opens it in a Custom Tab; the result returns via the cocomail:// deep link. */
suspend fun launchOAuth(ctx: Context, vm: AppViewModel, provider: String, lite: Boolean = false, hint: String? = null) {
    vm.notice = null; vm.error = null
    try {
        val url = vm.api.connectStart(provider, lite, hint)
        CustomTabsIntent.Builder().build().launchUrl(ctx, Uri.parse(url))
    } catch (e: Exception) { vm.error = e.message }
}

@Composable
fun ProtonScreen(vm: AppViewModel, email0: String) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var email by remember { mutableStateOf(email0) }
    var pass by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var step by remember { mutableStateOf<ConnectResult?>(null) } // captcha / 2fa continuation
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }

    fun run(req: ProtonLoginRequest) = scope.launch {
        busy = true; err = null
        try {
            val r = vm.api.protonLogin(req)
            when (r.status) {
                "ok" -> vm.accountConnected()
                "error" -> { err = r.message ?: "Proton refused the login"; step = null }
                else -> step = r
            }
        } catch (e: Exception) { err = e.message } finally { busy = false }
    }

    AccountScaffold(vm, "Connect Proton Mail") {
        val st = step
        when (st?.status) {
            "captcha" -> {
                Text("Proton wants a CAPTCHA for this new login (once per account).")
                PrimaryButton({ ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(st.url))) }, Modifier.fillMaxWidth()) { Text("1. Open the CAPTCHA") }
                Text("Solve it, come back here, then:")
                PrimaryButton({ run(ProtonLoginRequest(id = st.id)) }, Modifier.fillMaxWidth(), enabled = !busy) { Text("2. I solved it") }
            }
            "2fa" -> {
                Text("Two-factor code")
                CocoTextField(code, { code = it }, label = { Text("6-digit code") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                PrimaryButton({ run(ProtonLoginRequest(id = st.id, code = code.trim())) }, Modifier.fillMaxWidth(), enabled = !busy && code.isNotBlank()) { Text("Continue") }
            }
            else -> {
                CocoTextField(email, { email = it }, label = { Text("Proton email") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                CocoTextField(pass, { pass = it }, label = { Text("Proton password") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                Text("Used once to unlock your mailbox keys. The password is not stored; only the unlocked session is, encrypted.", style = MaterialTheme.typography.bodySmall)
                PrimaryButton({ run(ProtonLoginRequest(email = email.trim(), password = pass)) }, Modifier.fillMaxWidth(), enabled = !busy && email.isNotBlank() && pass.isNotEmpty()) { Text("Connect") }
            }
        }
        err?.let { SettingsNote(it, error = true) }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
fun ImapScreen(vm: AppViewModel, email0: String) {
    val scope = rememberCoroutineScope()
    var email by remember { mutableStateOf(email0) }
    var pass by remember { mutableStateOf("") }
    var advanced by remember { mutableStateOf(false) }
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var smtpHost by remember { mutableStateOf("") }
    var smtpPort by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }

    fun connect() = scope.launch {
        busy = true; err = null
        val p = port.trim().toIntOrNull(); val sp = smtpPort.trim().toIntOrNull()
        val req = ImapRequest(
            email = email.trim(), password = pass,
            host = host.trim().ifEmpty { null }, port = p, username = user.trim().ifEmpty { null },
            smtpHost = smtpHost.trim().ifEmpty { null }, smtpPort = sp,
            security = if (p == 143) "starttls" else null, smtpSecurity = if (sp == 587) "starttls" else null,
        )
        try {
            val r = vm.api.imapConnect(req)
            if (r.status == "ok") vm.accountConnected() else err = r.message ?: "Could not connect"
        } catch (e: Exception) { err = e.message } finally { busy = false }
    }

    AccountScaffold(vm, "Connect other email (IMAP)") {
        CocoTextField(email, { email = it }, label = { Text("Email address") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
        CocoTextField(pass, { pass = it }, label = { Text("Password (Gmail / Outlook / Yahoo / iCloud need an app password)") }, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        TextButton({ advanced = !advanced }) { Text(if (advanced) "Hide server settings" else "Server settings (usually auto-detected)") }
        if (advanced) {
            CocoTextField(host, { host = it }, label = { Text("IMAP server, e.g. imap.example.com") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            CocoTextField(port, { port = it }, label = { Text("IMAP port (993)") }, singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            CocoTextField(user, { user = it }, label = { Text("Login name, if not the email address") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            CocoTextField(smtpHost, { smtpHost = it }, label = { Text("SMTP server, e.g. smtp.example.com") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            CocoTextField(smtpPort, { smtpPort = it }, label = { Text("SMTP port (465 or 587)") }, singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        }
        Text("Checked for new mail every 2 minutes (no push). The password is stored encrypted.", style = MaterialTheme.typography.bodySmall)
        PrimaryButton({ connect() }, Modifier.fillMaxWidth(), enabled = !busy && email.isNotBlank() && pass.isNotEmpty()) { Text("Connect") }
        err?.let { SettingsNote(it, error = true) }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}


/** "Domain default" + the server's tiers, as a dropdown. [value] "" = the domain's own tier. */
@Composable
fun TierPicker(vm: AppViewModel, value: String, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val name = if (value.isEmpty()) "Domain default" else vm.sidebar.tiers.firstOrNull { it.id == value }?.name ?: value
    Box(modifier) {
        SecondaryButton({ open = true }, Modifier.fillMaxWidth()) { Text("Tier: $name"); Spacer(Modifier.weight(1f)); Icon(Icons.Default.ArrowDropDown, null) }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem(text = { Text("Domain default") }, onClick = { onPick(""); open = false })
            vm.sidebar.tiers.forEach { t -> DropdownMenuItem(text = { Text(t.name) }, onClick = { onPick(t.id); open = false }) }
        }
    }
}

@Composable
fun AddDomainScreen(vm: AppViewModel) {
    val scope = rememberCoroutineScope()
    var domain by remember { mutableStateOf("") }
    var catchAll by remember { mutableStateOf(true) }
    var tier by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    AccountScaffold(vm, "Add your own domain") {
        Text("Mail for the domain arrives through Cloudflare Email Routing. The domain becomes one account and every address on it is an alias. Replies go out from the alias the mail came to. A new mail can go out from any address there.", style = MaterialTheme.typography.bodySmall)
        CocoTextField(domain, { domain = it }, label = { Text("Domain, e.g. example.com") }, singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        SwitchRow("Catch-all (accept any address)", catchAll, { catchAll = it })
        TierPicker(vm, tier, { tier = it })
        PrimaryButton({
            scope.launch {
                busy = true; err = null
                try { vm.api.addDomain(domain.trim().lowercase(), catchAll, tier.ifEmpty { null }); vm.accountConnected() } catch (e: Exception) { err = e.message } finally { busy = false }
            }
        }, Modifier.fillMaxWidth(), enabled = !busy && domain.contains('.')) { Text("Add domain") }
        err?.let { SettingsNote(it, error = true) }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}
