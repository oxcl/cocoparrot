package app.coco.mail

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Build
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ForwardToInbox
import androidx.compose.material.icons.automirrored.outlined.Reply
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ai.TranslateBar
import app.coco.core.ai.TranslatingPill
import app.coco.core.common.CocoTime
import app.coco.core.ui.CocoCard
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.ItemActionBar
import app.coco.core.ui.LocalBarSpace
import app.coco.core.ui.SelectionAction
import app.coco.core.ui.aboveBar
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.LabelPill
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.ErrorBanner
import app.coco.core.ui.ListSheet
import app.coco.core.ui.copyOnHold
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(vm: AppViewModel, item: MailItem) {
    LaunchedEffect(item.key()) { vm.ensureLoaded(item) }
    val m = vm.message
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // Chrome-style translation (core:ai): the bar asks, the translated subject and page take the originals' place.
    val translation = vm.translation
    val document = remember(m) { m?.document() }
    LaunchedEffect(translation, document) { if (document != null) translation?.update(document) }
    val translated = translation?.shown
    val sender = senderName(m?.from ?: item.from_addr)
    val subject = translated?.subject ?: m?.subject?.ifBlank { null } ?: item.subject?.ifBlank { null } ?: "(no subject)"
    // A mail that looks wrong in dark mode can be read in its own colours, until it is closed.
    var ownColors by rememberSaveable(item.key()) { mutableStateOf(false) }
    val nightMode = isSystemInDarkTheme()
    val dark = nightMode && !ownColors
    var pending by remember { mutableStateOf<ByteArray?>(null) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val bytes = pending; pending = null
        if (uri != null && bytes != null) ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
    }
    CocoScaffold(
        floats = true,
        topBar = { CocoTopBar(title = "", onBack = { vm.back() }, actions = {
            if (m != null) ReadingActions(vm, item, m, dark, onDark = if (nightMode && document?.html != null) ({ ownColors = !it }) else null)
        }) },
        bottomBar = { ReadingBar(vm, item, m) },
    ) { pad ->
        ListSheet(Modifier.padding(pad)) { Column {
            vm.error?.let { e -> ErrorBanner(e) { vm.error = null } }
            if (vm.messageOffline) OfflineHint("Offline: showing the copy saved on this phone")
            if (translation != null) TranslateBar(
                translation, what = "mail", contact = sender,
                onSettings = { vm.push(Route.TranslationSettings) }, onRetranslate = translation::retranslate,
            )
            Box(Modifier.weight(1f).fillMaxWidth()) {
                Column(Modifier.fillMaxSize()) {
                    SelectionContainer { Column(Modifier.padding(16.dp)) {
                        FlowRow(Modifier.padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                            Text(subject, style = MaterialTheme.typography.titleLarge.copy(textDirection = TextDirection.Content))
                            item.tier?.let { LabelPill(it.replaceFirstChar { c -> c.uppercase() }) }
                        }
                        Row {
                            Column {
                                val quiet = MaterialTheme.colorScheme.onSurfaceVariant
                                val from = emailOf(m?.from ?: item.from_addr)
                                AddressLine(sender, from, MaterialTheme.typography.titleMedium, Color.Unspecified)
                                if (from.isNotEmpty() && from != sender) AddressLine(from, from)
                                (m?.to ?: item.to_addr).orEmpty().let { AddressLine("To: $it", emailsOf(it)) }
                                if (item.account_email !in (m?.to ?: item.to_addr).orEmpty()) AddressLine("Mailbox: ${item.account_email}", item.account_email)
                                if (!m?.cc.isNullOrBlank()) AddressLine("Cc: ${m?.cc}", emailsOf(m?.cc))
                                val calendar by Mail.settings.calendar.collectAsStateWithLifecycle()
                                Text(CocoTime.full(LocalContext.current, item.internal_date, calendar), style = MaterialTheme.typography.bodySmall, color = quiet)
                            }
                        }
                    } }
                    HorizontalDivider()
                    if (vm.messageLoading || m == null) {
                        app.coco.core.ui.CenteredProgress(Modifier.fillMaxWidth().padding(32.dp))
                    } else {
                        m.attachments.forEach { a ->
                            AttachmentRow(a) {
                                scope.launch {
                                    try { pending = vm.api.attachment(item.account_id, item.id, a.attachmentId); saver.launch(a.filename) }
                                    catch (e: Exception) { vm.error = e.message }
                                }
                            }
                        }
                        m.invite?.let { invite ->
                            val calendar by Mail.settings.calendar.collectAsStateWithLifecycle()
                            InviteCard(
                                invite, vm.me?.scopes.orEmpty(), calendar, vm.inviteBusy,
                                onRespond = { vm.respondInvite(item, invite, it) }, onImport = { vm.importInvite(item) }, onOpen = { openInCalendar(ctx, it) },
                                modifier = Modifier.atMostHalfHeight(), // the mail itself always has room below
                            )
                        }
                        Box(Modifier.weight(1f)) {
                            Body(html = translated?.html ?: document?.html, text = translated?.text ?: document?.text, signed = isPgpSigned(m.text), baseUrl = vm.api.serverUrl(), dark = dark)
                        }
                    }
                }
                TranslatingPill(translation?.busy == true, Modifier.fillMaxWidth())
            }
        } }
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
            if (onDark != null) DropdownMenuItem(
                { Text(if (dark) "Turn off dark mode" else "Turn on dark mode") },
                leadingIcon = { Icon(if (dark) Icons.Outlined.LightMode else Icons.Outlined.DarkMode, null) },
                onClick = { open = false; onDark(!dark) },
            )
            DropdownMenuItem({ Text("Spam") }, leadingIcon = { Icon(Icons.Outlined.Report, null) }, onClick = { open = false; vm.move(item, leaves = true) { spam(item.account_id, item.id) } })
        }
    }
}

/** The floating bar over an open mail: Reply, then what else is done with a mail. Its buttons wait for the mail ([m]). */
@Composable
private fun ReadingBar(vm: AppViewModel, item: MailItem, m: FullMessage?) {
    val canSend = vm.sendable.isNotEmpty() || m?.alias != null
    ItemActionBar(
        primary = if (canSend) SelectionAction("Reply", Icons.AutoMirrored.Outlined.Reply, enabled = m != null) { if (m != null) vm.reply(item, m) } else null,
        others = buildList {
            add(SelectionAction("Archive", Icons.Outlined.Archive, enabled = m != null) { vm.move(item, leaves = false) { archive(item.account_id, item.id) } })
            add(SelectionAction("Delete", Icons.Outlined.Delete, enabled = m != null, danger = true) { vm.move(item, leaves = true) { trash(item.account_id, item.id) } })
            if (canSend) add(SelectionAction("Forward", Icons.AutoMirrored.Outlined.ForwardToInbox, enabled = m != null) { if (m != null) vm.forward(item, m) })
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
 * turned back, which keeps the text readable whatever colours the mail sets; WebView's own darkening is off. It ends with
 * [room] (px of the page, dp of the screen) for the bar that floats over it.
 */
fun wrapHtml(html: String, dark: Boolean = false, room: Int = 0): String {
    val colors = if (dark) DARK_PAGE else "html{color-scheme:only light!important;background:#fff;color:#3c3836}"
    val fit = "html{width:100%}html,body{overflow-x:hidden}*{box-sizing:border-box}table{width:100%!important;min-width:0!important}td,th,div{min-width:0!important;max-width:100%!important}td,th{word-break:break-word}pre{white-space:pre-wrap}"
    // Room after the last line, also in a mail that says how tall its page is.
    val end = "html:root,html:root>body{height:auto!important}html:root{padding-bottom:${room}px!important}"
    // A mail's own dark design would be inverted to a light one, and is not wanted on a light page.
    val mail = html.replace(OWN_DARK_DESIGN, "prefers-color-scheme:none")
    return """<html><head><meta name="viewport" content="width=device-width, initial-scale=1"><style>$colors$fit body{word-wrap:break-word;margin:8px}img{max-width:100%;height:auto}$end</style></head><body>$mail</body></html>"""
}

private val OWN_DARK_DESIGN = Regex("prefers-color-scheme\\s*:\\s*dark", RegexOption.IGNORE_CASE)

/**
 * The page has the panel's colour as it is: a filter doesn't reach the background of the root element. So the body is
 * inverted, and what comes out darker than the panel (a mail's white background) takes the panel's colour. A little
 * brighter, so that grey text still stands out from it.
 */
private const val DARK_PAGE =
    "html{color-scheme:only light!important;background:#3c3836!important}" +
        "body{color:#5c4f2e;filter:invert(1) hue-rotate(180deg) brightness(1.25)!important;mix-blend-mode:lighten!important}" +
        "img,video,canvas{filter:brightness(.8) invert(1) hue-rotate(180deg)}"

/**
 * A mail's body, original or translated: [html] in a WebView without JavaScript or file access, else [text]. Another
 * [html] (Show original, Translate) replaces the page where the reader is in it.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun Body(html: String?, text: String?, signed: Boolean, baseUrl: String, dark: Boolean) {
    if (html != null) {
        val room = LocalBarSpace.current.value.roundToInt()
        val page = remember(html, dark, room) { wrapHtml(html, dark, room) }
        AndroidView(factory = { ctx ->
            MailWebView(ctx).apply {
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
                    override fun onPageFinished(view: WebView, url: String?) = restorePlace()

                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, request.url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        return true
                    }
                }
            }
        }, update = { it.show(page, baseUrl) }, modifier = Modifier.fillMaxSize())
    } else {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(aboveBar(PaddingValues(12.dp)))) {
            if (signed) Text("PGP-signed message (signature hidden)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // Every paragraph runs in its own direction: Persian from the right, beside English from the left.
            SelectionContainer { Text(text.orEmpty(), Modifier.fillMaxWidth(), style = LocalTextStyle.current.copy(textDirection = TextDirection.Content)) }
        }
    }
}

/** Shows one page at a time and keeps the reader's place when it is replaced by its translation, or back. */
private class MailWebView(context: Context) : WebView(context) {
    private var page: String? = null

    /** How far down the page (0..1) the next one opens. */
    private var place = 0f

    @Suppress("DEPRECATION") // the page's height on screen needs the current zoom
    private val pageHeight get() = contentHeight * scale

    fun show(next: String, baseUrl: String) {
        if (next == page) return
        place = if (page != null && scrollY > 0 && pageHeight > 0) scrollY / pageHeight else 0f
        page = next
        loadDataWithBaseURL(baseUrl, next, "text/html", "utf-8", null)
    }

    /** The page is loaded: its height is known once it has been drawn. */
    fun restorePlace() {
        val at = place.takeIf { it > 0f } ?: return
        place = 0f
        postVisualStateCallback(0, object : VisualStateCallback() {
            override fun onComplete(requestId: Long) = scrollTo(scrollX, (at * pageHeight).toInt())
        })
    }
}
