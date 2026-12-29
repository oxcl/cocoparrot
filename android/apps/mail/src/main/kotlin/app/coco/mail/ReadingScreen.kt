package app.coco.mail

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ForwardToInbox
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.automirrored.outlined.ReplyAll
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Report
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ai.TranslateBar
import app.coco.core.ai.TranslatingPill
import app.coco.core.common.CocoTime
import app.coco.core.ui.CenteredProgress
import app.coco.core.ui.ChipRow
import app.coco.core.ui.CocoCard
import app.coco.core.ui.CocoListRow
import app.coco.core.ui.CocoSnackbarHost
import app.coco.core.ui.FormDialog
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.Tones
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.ItemActionBar
import app.coco.core.ui.SelectionAction
import app.coco.core.ui.aboveBar
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.LabelPill
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.ErrorBanner
import app.coco.core.ui.ListSheet
import app.coco.core.ui.copyOnHold
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The mail that was opened, in its conversation: the others are a line each above and below it, and open where they stand.
 * The bars act on the mail that was opened; every other one has its own answer buttons.
 */
@Composable
fun DetailScreen(vm: AppViewModel, item: MailItem) {
    LaunchedEffect(item.key()) { vm.ensureLoaded(item) }
    val c = vm.conversation?.takeIf { it.opened.key == item.key() }
    val m = c?.opened?.message
    // A mail that looks wrong in dark mode can be read in its own colours, until it is closed.
    var ownColors by rememberSaveable(item.key()) { mutableStateOf(false) }
    val nightMode = CocoTheme.colors.dark
    val dark = nightMode && !ownColors
    val scroll = rememberScrollState()
    var height by remember { mutableIntStateOf(0) } // of what comes before the opened mail
    if (c != null) KeepInPlace(scroll, c.before.size) { height }
    CocoScaffold(
        floats = true,
        topBar = { CocoTopBar(title = "", onBack = { vm.back() }, actions = {
            if (m != null) ReadingActions(vm, item, m, dark, onDark = if (nightMode && !m.html.isNullOrBlank()) ({ ownColors = !it }) else null)
        }) },
        bottomBar = { ReadingBar(vm, item, m) },
        snackbarHost = { CocoSnackbarHost(vm.messages) },
    ) { pad ->
        ListSheet(Modifier.padding(pad)) { Column {
            vm.error?.let { e -> ErrorBanner(e) { vm.error = null } }
            // A Column, not a lazy list: a mail's page would load again each time it is scrolled to.
            if (c != null) Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(aboveBar(PaddingValues(0.dp)))) {
                Column(Modifier.onSizeChanged { height = it.height }) { c.before.forEach { key(it.key) { OtherMail(vm, it, dark) } } }
                MailContent(vm, c.opened, dark)
                if (c.after.isNotEmpty()) HorizontalDivider()
                c.after.forEach { key(it.key) { OtherMail(vm, it, dark) } }
            }
        } }
    }
}

/**
 * The opened mail is what the screen shows, whenever the rest of its conversation (taking [before], its height) arrives above
 * it. Once the reader has scrolled, only [count] more mails above move the page, so that it stays where they are.
 */
@Composable
private fun KeepInPlace(scroll: ScrollState, count: Int, before: () -> Int) {
    var moved by rememberSaveable { mutableStateOf(false) }
    val mails by rememberUpdatedState(count)
    LaunchedEffect(scroll) { scroll.interactionSource.interactions.first { it is DragInteraction.Start }; moved = true }
    LaunchedEffect(scroll) {
        var was = before()
        var had = mails
        snapshotFlow { Triple(before(), scroll.maxValue, moved) }.collect { (height, _, moved) ->
            if (!moved) scroll.scrollTo(height)
            else if (mails != had) scroll.scrollBy((height - was).toFloat())
            was = height; had = mails
        }
    }
}

/** Another mail of the conversation: who, when and how it starts; a tap opens it here, and closes it again. */
@Composable
private fun OtherMail(vm: AppViewModel, mail: OpenMail, dark: Boolean) {
    val item = mail.item
    Column(Modifier.fillMaxWidth()) {
        CocoListRow(
            title = senderName(item.from_addr),
            time = CocoTime.short(LocalContext.current, item.internal_date),
            onClick = { vm.fold(mail) },
            modifier = Modifier.semantics { stateDescription = if (mail.unfolded) "Open" else "Closed" },
            unread = item.unread,
            snippet = readableSnippet(item.snippet).takeIf { !mail.unfolded && it.isNotBlank() },
        )
        if (mail.unfolded) {
            MailContent(vm, mail, dark)
            mail.message?.let { m -> ChipRow(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                SecondaryButton({ vm.reply(item, m, all = false) }, icon = Icons.AutoMirrored.Outlined.Reply, compact = true) { Text("Reply") }
                if (m.reply.all != null) SecondaryButton({ vm.reply(item, m, all = true) }, icon = Icons.AutoMirrored.Outlined.ReplyAll, compact = true) { Text("Reply all") }
                SecondaryButton({ vm.forward(item, m) }, icon = Icons.AutoMirrored.Outlined.ForwardToInbox, compact = true) { Text("Forward") }
            } }
            HorizontalDivider()
        }
    }
}

/** A mail in full: who it is from, its files and what it asks, and its body. */
@Composable
private fun MailContent(vm: AppViewModel, mail: OpenMail, dark: Boolean) {
    val item = mail.item
    val m = mail.message
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // Chrome-style translation (core:ai): the bar asks, the translated subject and page take the originals' place.
    val translation = mail.translation
    val document = remember(m) { m?.document() }
    LaunchedEffect(translation, document) { if (document != null) translation?.update(document) }
    val translated = translation?.shown
    val sender = senderName(m?.from ?: item.from_addr)
    val subject = translated?.subject ?: m?.subject?.ifBlank { null } ?: item.subject?.ifBlank { null } ?: "(no subject)"
    val calendar by Mail.settings.calendar.collectAsStateWithLifecycle()
    var pending by remember { mutableStateOf<ByteArray?>(null) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val bytes = pending; pending = null
        if (uri != null && bytes != null) ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
    }
    Column(Modifier.fillMaxWidth()) {
        if (mail.offline) OfflineHint("Offline: showing the copy saved on this phone")
        if (translation != null) TranslateBar(
            translation, what = "mail", contact = sender,
            onSettings = { vm.push(Route.TranslationSettings) }, onRetranslate = translation::retranslate,
        )
        SelectionContainer { Column(Modifier.padding(16.dp)) {
            FlowRow(Modifier.padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Text(subject, style = MaterialTheme.typography.titleLarge.copy(textDirection = TextDirection.Content))
                item.tier?.let { LabelPill(it.replaceFirstChar { c -> c.uppercase() }) }
            }
            val from = emailOf(m?.from ?: item.from_addr)
            AddressLine(sender, from, MaterialTheme.typography.titleMedium, Color.Unspecified)
            if (from.isNotEmpty() && from != sender) AddressLine(from, from)
            (m?.to ?: item.to_addr).orEmpty().let { AddressLine("To: $it", emailsOf(it)) }
            if (item.account_email !in (m?.to ?: item.to_addr).orEmpty()) AddressLine("Mailbox: ${item.account_email}", item.account_email)
            if (!m?.cc.isNullOrBlank()) AddressLine("Cc: ${m?.cc}", emailsOf(m?.cc))
            Text(CocoTime.full(ctx, item.internal_date, calendar), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } }
        HorizontalDivider()
        val failed = mail.failed
        if (failed != null) NoticeCard("Couldn't load this mail", Modifier.padding(12.dp), failed, Tones.Red, action = "Try again") { vm.load(mail) }
        else if (m == null) CenteredProgress(Modifier.fillMaxWidth().padding(32.dp))
        else {
            m.attachments.forEach { a ->
                AttachmentRow(a) {
                    scope.launch {
                        try { pending = vm.api.attachment(item.account_id, item.id, a.attachmentId); saver.launch(a.filename) }
                        catch (e: Exception) { vm.error = e.message }
                    }
                }
            }
            m.invite?.let { invite ->
                InviteCard(
                    invite, vm.me?.scopes.orEmpty(), calendar, vm.inviteBusy,
                    onRespond = { vm.respondInvite(item, invite, it) }, onImport = { vm.importInvite(item) }, onOpen = { openInCalendar(ctx, it) },
                )
            }
            if (m.unsubscribe != null) MailingList(vm, item, m, sender)
            Box {
                Body(html = translated?.html ?: document?.html, text = translated?.text ?: document?.text, signed = isPgpSigned(m.text), baseUrl = vm.api.serverUrl(), dark = dark)
                TranslatingPill(translation?.busy == true, Modifier.fillMaxWidth())
            }
        }
    }
}

/** The way out of a mailing list. At an own domain's address, that address is closed too, and the question says so. */
@Composable
private fun MailingList(vm: AppViewModel, item: MailItem, m: FullMessage, sender: String) {
    val ctx = LocalContext.current
    var asking by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf<String?>(null) }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("This is a mailing list.", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton({ asking = true }) { Text("Unsubscribe") }
    }
    HorizontalDivider()
    if (asking) FormDialog("Unsubscribe?", "Unsubscribe", { asking = false; vm.unsubscribe(item) { page = it } }, { asking = false }) {
        Text("$sender is asked to stop sending you these mails." + (m.alias?.let { " Your address ${it.address} is disabled as well: nothing more arrives at it." } ?: ""))
    }
    page?.let { url ->
        FormDialog("One more step", "Open the page", { page = null; runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }, { page = null }) {
            Text("This sender wants you to unsubscribe on its own page.")
        }
    }
}

/** A line about who a mail is from or to. Touching and holding it copies the [address] in it (instead of selecting words). */
@Composable
private fun AddressLine(text: String, address: String, style: TextStyle = MaterialTheme.typography.bodySmall, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    if (address.isEmpty()) Text(text, style = style, color = color)
    else DisableSelection { Text(text, Modifier.copyOnHold(address), style = style, color = color) }
}

/** What is done less often with the open mail; the rest is at the bottom ([ReadingBar]). [onDark] turns the mail's dark mode on or off. */
@Composable
private fun ReadingActions(vm: AppViewModel, item: MailItem, m: FullMessage, dark: Boolean, onDark: ((Boolean) -> Unit)?) {
    IconButton({ vm.toggleStar(item) }) {
        Icon(if (m.starred) Icons.Filled.Star else Icons.Outlined.StarBorder, if (m.starred) "Unstar" else "Star", tint = if (m.starred) CocoTheme.colors.star else LocalContentColor.current)
    }
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton({ open = true }) { Icon(Icons.Outlined.MoreHoriz, "More") }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem(
                { Text(if (m.unread) "Mark as read" else "Mark as unread") },
                leadingIcon = { Icon(if (m.unread) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread, null) },
                onClick = { open = false; vm.markSeen(item, m.unread) },
            )
            DropdownMenuItem({ Text("Forward") }, leadingIcon = { Icon(Icons.AutoMirrored.Outlined.ForwardToInbox, null) }, onClick = { open = false; vm.forward(item, m) })
            if (onDark != null) DropdownMenuItem(
                { Text(if (dark) "Turn off dark mode" else "Turn on dark mode") },
                leadingIcon = { Icon(if (dark) Icons.Outlined.LightMode else Icons.Outlined.DarkMode, null) },
                onClick = { open = false; onDark(!dark) },
            )
            DropdownMenuItem({ Text("Spam") }, leadingIcon = { Icon(Icons.Outlined.Report, null) }, onClick = { open = false; vm.move(item, Move.Spam) })
        }
    }
}

/** The floating bar over an open mail: Reply, then what else is done with a mail. Its buttons wait for the mail ([m]). */
@Composable
private fun ReadingBar(vm: AppViewModel, item: MailItem, m: FullMessage?) {
    ItemActionBar(
        primary = SelectionAction("Reply", Icons.AutoMirrored.Outlined.Reply, enabled = m != null) { if (m != null) vm.reply(item, m, all = false) },
        others = buildList {
            if (m?.reply?.all != null) add(SelectionAction("Reply all", Icons.AutoMirrored.Outlined.ReplyAll) { vm.reply(item, m, all = true) })
            add(SelectionAction("Archive", Icons.Outlined.Archive, enabled = m != null) { vm.move(item, Move.Archive) })
            add(SelectionAction("Delete", Icons.Outlined.Delete, enabled = m != null, danger = true) { vm.move(item, Move.Delete) })
        },
    )
}

/** An attached file: its whole name and its size; a tap saves it. */
@Composable
private fun AttachmentRow(a: Attachment, onSave: () -> Unit) {
    CocoCard(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), onClick = onSave, color = CocoTheme.colors.strip) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Default.AttachFile, null)
            Column(Modifier.weight(1f)) {
                Text(a.filename, style = MaterialTheme.typography.bodyMedium)
                Text("${a.size / 1024} KB", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * The mail as a page that fits the screen. Mails are laid out for 600px: tables with fixed widths are made to fill the
 * screen instead, so nothing scrolls sideways. In [dark] mode the mail is inverted (dark text light) and images are
 * turned back, which keeps the text readable whatever colours the mail sets; WebView's own darkening is off.
 */
fun wrapHtml(html: String, dark: Boolean = false): String {
    val colors = if (dark) DARK_PAGE else "html{color-scheme:only light!important;background:#fff;color:#26241f}"
    val fit = "html{width:100%}*{box-sizing:border-box}body *{max-width:100%}table{width:100%!important;min-width:0!important}td,th,div{min-width:0!important;max-width:100%!important}td,th{word-break:break-word}pre{white-space:pre-wrap}"
    // What is wider than the screen all the same can be scrolled to, whatever the mail says: hidden, nobody could read it.
    val reach = "html:root,html:root>body{overflow:visible!important}"
    // As tall as what is in it, also a mail that says how tall its page is: it lies in a conversation that scrolls as a whole.
    val end = "html:root,html:root>body{height:auto!important;min-height:0!important}"
    // A mail's own dark design would be inverted to a light one, and is not wanted on a light page.
    val mail = html.replace(OWN_DARK_DESIGN, "prefers-color-scheme:none").replace(OWN_LIMIT, "$1:min($2,100%)")
    return """<html><head><meta name="viewport" content="width=device-width, initial-scale=1"><style>$colors$fit body{word-wrap:break-word;margin:8px}img{height:auto;object-fit:contain}$reach$end</style></head><body>$mail</body></html>"""
}

/** How narrow or wide a mail says that something is (not in a media query, which ends with a bracket): never more than the screen. */
private val OWN_LIMIT = Regex("\\b(m(?:ax|in)-width)\\s*:\\s*([\\d.]+px)(?=\\s*(?:!\\s*important\\s*)?[;\"'}])", RegexOption.IGNORE_CASE)

private val OWN_DARK_DESIGN = Regex("prefers-color-scheme\\s*:\\s*dark", RegexOption.IGNORE_CASE)

/**
 * The page has the panel's colour as it is: a filter doesn't reach the background of the root element. So the body is
 * inverted, and what comes out darker than the panel (a mail's white background) takes the panel's colour. A little
 * brighter, so that grey text still stands out from it.
 */
private const val DARK_PAGE =
    "html{color-scheme:only light!important;background:#2a2926!important}" +
        "body{color:#5c4f2e;filter:invert(1) hue-rotate(180deg) brightness(1.25)!important;mix-blend-mode:lighten!important}" +
        "img,video,canvas{filter:brightness(.8) invert(1) hue-rotate(180deg)}"

/**
 * A mail's body, original or translated: [html] in a WebView without JavaScript or file access, else [text]. Another
 * [html] (Show original, Translate) replaces the page.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun Body(html: String?, text: String?, signed: Boolean, baseUrl: String, dark: Boolean) {
    if (html != null) {
        val page = remember(html, dark) { wrapHtml(html, dark) }
        AndroidView(factory = { ctx ->
            WebView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) // as tall as the mail
                isVerticalScrollBarEnabled = false
                settings.javaScriptEnabled = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                setBackgroundColor(android.graphics.Color.TRANSPARENT) // no white flash before the page draws in dark mode
                // The page darkens itself (see wrapHtml); WebView's own darkening would double it.
                if (Build.VERSION.SDK_INT >= 33) settings.isAlgorithmicDarkeningAllowed = false
                else if (Build.VERSION.SDK_INT >= 29) @Suppress("DEPRECATION") { settings.forceDark = WebSettings.FORCE_DARK_OFF }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, request.url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        return true
                    }
                }
            }
        }, update = { if (it.tag != page) { it.tag = page; it.loadDataWithBaseURL(baseUrl, page, "text/html", "utf-8", null) } }, onRelease = WebView::destroy, modifier = Modifier.fillMaxWidth())
    } else {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            if (signed) Text("PGP-signed message (signature hidden)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // Every paragraph runs in its own direction: Persian from the right, beside English from the left.
            SelectionContainer { Text(text.orEmpty(), Modifier.fillMaxWidth(), style = LocalTextStyle.current.copy(textDirection = TextDirection.Content)) }
        }
    }
}
