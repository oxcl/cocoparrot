package app.coco.mail

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.automirrored.outlined.Forward
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FormatBold
import androidx.compose.material.icons.outlined.FormatItalic
import androidx.compose.material.icons.outlined.FormatListNumbered
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.FormatStrikethrough
import androidx.compose.material.icons.outlined.FormatUnderlined
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.KeyboardHide
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.TextFormat
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.coco.core.ui.ChipRow
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.ConfirmDelete
import app.coco.core.ui.FormDialog
import app.coco.core.ui.MicrophoneButton
import app.coco.core.ui.RemovableChip
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.VoiceWave
import app.coco.core.ui.highlightedMatches
import app.coco.core.ui.rememberDictation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** Adds the picked or shared files to [draft]: what it is with them, and what to say when one couldn't be added. */
suspend fun withFiles(ctx: Context, draft: Draft, uris: List<Uri>): Pair<Draft, String?> = withContext(Dispatchers.IO) {
    var d = draft
    var problem: String? = null
    for (uri in uris) {
        // Another app may only hand over its own files, never the ones this app keeps for itself.
        if (uri.scheme != "content" || uri.authority.orEmpty().startsWith(ctx.packageName)) { problem = "That file can't be attached."; continue }
        try {
            val name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "file"
            val content = ctx.contentResolver.openInputStream(uri) ?: throw java.io.IOException()
            val file = content.use { Mail.drafts.addFile(d, name, ctx.contentResolver.getType(uri) ?: "application/octet-stream", it) }
            if (file == null) problem = "$name is too big: a mail can carry 25 MB in total." else d = d.copy(files = d.files + file)
        } catch (e: Exception) {
            problem = "Couldn't read a file: ${e.message ?: "the app it is in doesn't let it go"}"
        }
    }
    d to problem
}

/** An image in the text is made no larger than this; attached as a file, it goes as it is. */
private const val WIDEST = 1600

private fun decoded(source: ImageDecoder.Source): Bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    val larger = maxOf(info.size.width, info.size.height).toFloat() / WIDEST
    if (larger > 1) decoder.setTargetSize((info.size.width / larger).toInt().coerceAtLeast(1), (info.size.height / larger).toInt().coerceAtLeast(1))
}

/** A picked picture as a file for the text of [draft], with its width; null when it is none, or too much for one mail. */
private suspend fun pictureFrom(ctx: Context, draft: Draft, uri: Uri): Pair<DraftFile, Int>? = withContext(Dispatchers.IO) {
    if (uri.scheme != "content" || uri.authority.orEmpty().startsWith(ctx.packageName)) return@withContext null
    try {
        val bitmap = decoded(ImageDecoder.createSource(ctx.contentResolver, uri))
        val bytes = ByteArrayOutputStream()
        val (type, ending) = if (bitmap.hasAlpha()) "image/png" to "png" else "image/jpeg" to "jpg"
        bitmap.compress(if (bitmap.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 85, bytes)
        Mail.drafts.addFile(draft, "image.$ending", type, bytes.toByteArray().inputStream())?.let { it to bitmap.width }
    } catch (e: java.io.IOException) { null } catch (e: SecurityException) { null }
}

@Composable
fun ComposeScreen(vm: AppViewModel, start: Draft) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // What was written survives the screen, the app and the phone: it is in the box from the first change on.
    var draft by remember { mutableStateOf(vm.box.find(start.id) ?: start) }
    var copies by remember { mutableStateOf(draft.cc.isNotBlank() || draft.bcc.isNotBlank()) }
    var problem by remember { mutableStateOf(draft.error?.let { "This wasn't sent: $it" }) }
    var discarding by remember { mutableStateOf(false) }
    var linking by remember { mutableStateOf(false) }
    fun edit(next: Draft) {
        if (next.content == draft.content) return
        draft = next
        vm.box.changed(next)
    }
    // An image taken out of the text is no file of the mail any more, but undoing brings it back.
    val pictures = remember { draft.files.associateBy { it.id }.toMutableMap() }
    val text = remember {
        RichState(Rich(draft.text, draft.marks)) { r ->
            edit(draft.copy(text = r.text, marks = r.marks, files = draft.attached + r.marks.mapNotNull { pictures[it.file] }.distinct()))
        }
    }
    fun attach(uris: List<Uri>) = scope.launch {
        val (added, wrong) = withFiles(ctx, draft, uris)
        problem = wrong
        edit(draft.copy(files = draft.files + (added.files - draft.files.toSet())))
    }
    fun picture(uris: List<Uri>) = scope.launch {
        problem = null
        for (uri in uris) {
            val (file, width) = pictureFrom(ctx, draft, uri) ?: run { problem = "That picture can't be added."; null } ?: continue
            pictures[file.id] = file
            text.image(file.id, width)
        }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) attach(it) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { if (it.isNotEmpty()) picture(it) }
    val leave = { vm.leaveCompose(draft) }
    BackHandler { leave() }
    // An answer starts in its text, a new mail with who it is for.
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        vm.loadPeople()
        if (draft.inReplyTo != null || draft.rev == 0 && draft.text.isBlank() && draft.to.isNotBlank()) text.focus()
        else if (draft.rev == 0 && draft.text.isBlank()) first.requestFocus()
    }

    val account = vm.accounts.firstOrNull { it.id == draft.account }
    val domain = account?.takeIf { it.provider == "domain" }?.email
    val people = listOf(draft.to, draft.cc, draft.bcc).flatMap(::splitAddresses)

    if (discarding) ConfirmDelete("Discard this mail?", "What you have written is deleted.", onDismiss = { discarding = false }, action = "Discard") { vm.discardDraft(draft) }
    if (linking) LinkDialog(text) { linking = false }
    Scaffold(
        topBar = {
            CocoTopBar(if (draft.inReplyTo != null) "Reply" else "New message", leave, actions = {
                if (!draft.isBlank) IconButton({ discarding = true }) { Icon(Icons.Outlined.Delete, "Discard") }
                FilledIconButton(
                    {
                        problem = missing(draft, domain)
                        if (problem == null) vm.send(draft)
                    },
                    Modifier.padding(start = 4.dp, end = 8.dp),
                    enabled = draft.account != null && people.isNotEmpty(),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = CocoTheme.colors.fill, contentColor = CocoTheme.colors.onFill),
                ) { Icon(Icons.AutoMirrored.Outlined.Send, "Send", Modifier.size(20.dp)) }
            })
        },
    ) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize().imePadding()) {
            BoxWithConstraints(Modifier.weight(1f)) {
                val page = maxHeight
                // All of the empty page is for writing: a tap anywhere on it is a tap into the text.
                Column(
                    Modifier.verticalScroll(rememberScrollState()).heightIn(min = page).clickable(remember { MutableInteractionSource() }, indication = null, onClick = text::focus),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        problem?.let { Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { SettingsNote(it, error = true) } }
                        if (vm.accountsLoaded && vm.accounts.isEmpty()) Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { SettingsNote("Connect a mail account first.", error = true) }
                        FromLine(vm, start, draft, account, ::edit)
                        AddressLine("To", draft.to, vm.people, first, trailing = {
                            if (!copies) IconButton({ copies = true }) { Icon(Icons.Outlined.KeyboardArrowDown, "Add Cc or Bcc", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }) { edit(draft.copy(to = it)) }
                        if (copies) {
                            AddressLine("Cc", draft.cc, vm.people) { edit(draft.copy(cc = it)) }
                            AddressLine("Bcc", draft.bcc, vm.people) { edit(draft.copy(bcc = it)) }
                        }
                        val subject = remember { FocusRequester() }
                        FormLine(null, { subject.requestFocus() }) {
                            LineField(draft.subject, { edit(draft.copy(subject = it.replace('\n', ' '))) }, "Subject", Modifier.fillMaxWidth().focusRequester(subject), hint = "Subject", keyboard = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Next))
                        }
                        if (draft.attached.isNotEmpty()) ChipRow(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            draft.attached.forEach { f -> RemovableChip(f.name, "Remove ${f.name}") { edit(draft.copy(files = draft.files - f)) } }
                        }
                        RichEditor(
                            text, "Write your mail",
                            load = { id ->
                                try { vm.box.content(draft.id, id).let { withContext(Dispatchers.IO) { decoded(ImageDecoder.createSource(ByteBuffer.wrap(it))) } } }
                                catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                            },
                            onImages = { picture(it) },
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                        )
                    }
                    draft.quote?.let { QuotePill(it) { edit(draft.copy(quote = null)) } }
                }
            }
            WritingBar(text, onAttach = { files.launch(arrayOf("*/*")) }, onImage = { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, onLink = { linking = true })
        }
    }
}

/** What is answered or forwarded, at the bottom of the page: a pill, and the mail itself once it is tapped. */
@Composable
private fun QuotePill(quote: Quote, onRemove: () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val reply = quote.kind == "reply"
    val line = CocoTheme.colors.divider
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface({ open = !open }, shape = MaterialTheme.shapes.extraLarge, color = CocoTheme.colors.quiet) {
            Row(Modifier.heightIn(min = 44.dp).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Icon(if (reply) Icons.AutoMirrored.Outlined.Reply else Icons.AutoMirrored.Outlined.Forward, null, Modifier.size(18.dp), tint = muted)
                Text("${if (reply) "Reply to" else "Forwarded from"} ${quote.name}", Modifier.weight(1f, fill = false), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelLarge)
                Icon(if (open) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown, if (open) "Hide it" else "Show it", Modifier.size(18.dp), tint = muted)
            }
        }
        if (open) {
            Text(quote.head, style = MaterialTheme.typography.bodySmall, color = muted)
            val parts = remember(quote.text) { quoteLevels(quote.text) }
            Column {
                parts.forEach { part ->
                    // A line at the side for the mail itself, and one more for each time it quotes.
                    val bars = part.depth + 1
                    Text(
                        part.text,
                        Modifier.fillMaxWidth().drawBehind {
                            repeat(bars) { i ->
                                val x = (i * 12 + 1.5f).dp.toPx()
                                drawLine(line, Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - x else x, 0f), Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - x else x, size.height), 3.dp.toPx())
                            }
                        }.padding(start = (bars * 12 + 2).dp, top = 2.dp, bottom = 2.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (part.depth == 0) MaterialTheme.colorScheme.onSurface else muted,
                    )
                }
            }
            TextButton(onRemove) { Text("Remove from this mail") }
        }
    }
}

/** What can be done while writing, right above the keyboard. "Aa" opens the styles in its place. */
@Composable
private fun WritingBar(text: RichState, onAttach: () -> Unit, onImage: () -> Unit, onLink: () -> Unit) {
    var styles by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    @Composable fun tool(icon: ImageVector, name: String, enabled: Boolean = true, run: () -> Unit) = IconButton(run, enabled = enabled) { Icon(icon, name) }
    @Composable fun style(icon: ImageVector, name: String, type: String) = IconToggleButton(
        type in text.active, { text.toggle(type); text.focus() },
        colors = IconButtonDefaults.iconToggleButtonColors(checkedContainerColor = CocoTheme.colors.quiet, checkedContentColor = MaterialTheme.colorScheme.primary),
    ) { Icon(icon, name) }
    val dictation = rememberDictation("") { text.say(it) }
    text.onTyped = { dictation?.cancel() }
    LaunchedEffect(dictation?.hearing) { if (dictation?.hearing == null) text.saidAll() }
    Column {
        HorizontalDivider(color = CocoTheme.colors.divider)
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            if (dictation?.waves == true) {
                VoiceWave(dictation)
                return@Row
            }
            if (dictation != null) MicrophoneButton(dictation)
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                if (styles) {
                    tool(Icons.Outlined.Close, "Close the styles") { styles = false }
                    style(Icons.Outlined.FormatBold, "Bold", "bold")
                    style(Icons.Outlined.FormatItalic, "Italic", "italic")
                    style(Icons.Outlined.FormatUnderlined, "Underline", "underline")
                    style(Icons.Outlined.FormatStrikethrough, "Strikethrough", "strike")
                    style(Icons.Outlined.FormatSize, "Large text", "large")
                } else {
                    tool(Icons.Outlined.AttachFile, "Attach files", run = onAttach)
                    tool(Icons.Outlined.Image, "Add an image", run = onImage)
                    tool(Icons.Outlined.TextFormat, "Text styles") { styles = true }
                    tool(Icons.Outlined.Link, "Link", run = onLink)
                    tool(Icons.AutoMirrored.Outlined.FormatListBulleted, "Bulleted list") { text.list(numbered = false); text.focus() }
                    tool(Icons.Outlined.FormatListNumbered, "Numbered list") { text.list(numbered = true); text.focus() }
                    tool(Icons.AutoMirrored.Outlined.Undo, "Undo", text.canUndo, text::undo)
                    tool(Icons.AutoMirrored.Outlined.Redo, "Redo", text.canRedo, text::redo)
                }
            }
            if (WindowInsets.ime.getBottom(LocalDensity.current) > 0) {
                VerticalDivider(Modifier.heightIn(max = 28.dp), color = CocoTheme.colors.divider)
                tool(Icons.Outlined.KeyboardHide, "Hide the keyboard") { keyboard?.hide() }
            }
        }
    }
}

/** Adds a link where the cursor is or to what is selected, or changes the one that is there. */
@Composable
private fun LinkDialog(text: RichState, onClose: () -> Unit) {
    val old = remember { text.rich.linkAt(text.selection.first, text.selection.second) }
    val (from, to) = remember { old?.let { it.start to it.end } ?: text.selection }
    var address by remember { mutableStateOf(old?.href.orEmpty()) }
    var words by remember { mutableStateOf(text.rich.text.substring(from, to)) }
    val addressField = remember { FocusRequester() }
    fun close() { onClose(); text.focus() }
    LaunchedEffect(Unit) { addressField.requestFocus() }
    FormDialog(if (old == null) "Add a link" else "Change the link", "Save", { text.link(from, to, words.ifBlank { address.trim() }, linkOf(address)); close() }, ::close, enabled = linkOf(address) != null) {
        CocoTextField(address, { address = it }, Modifier.fillMaxWidth().focusRequester(addressField), label = { Text("Address") }, placeholder = { Text("example.com") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next))
        // An image in what is selected stays an image.
        if (IMAGE !in words) CocoTextField(words, { words = it }, Modifier.fillMaxWidth(), label = { Text("Text") })
        if (old != null) TextButton({ text.link(from, to, text.rich.text.substring(from, to), null); close() }) { Text("Remove the link") }
    }
}

/** A line of the form: what it is, then what is entered, on the page itself with a thin line under it. */
@Composable
private fun FormLine(label: String?, onTap: () -> Unit, trailing: @Composable () -> Unit = {}, below: @Composable () -> Unit = {}, content: @Composable () -> Unit) = Column {
    Row(
        Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, indication = null, onClick = onTap).heightIn(min = 52.dp).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (label != null) Text(label, Modifier.widthIn(min = 40.dp).padding(end = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
        Box(Modifier.weight(1f).padding(vertical = 6.dp)) { content() }
        trailing()
    }
    below()
    HorizontalDivider(color = CocoTheme.colors.divider)
}

/** What is typed into a [FormLine]: no box, only the text. [name] is what it is for who can't see it. */
@Composable
private fun LineField(value: String, onChange: (String) -> Unit, name: String, modifier: Modifier = Modifier, hint: String? = null, keyboard: KeyboardOptions = EMAIL) = BasicTextField(
    value, onChange, modifier.semantics { contentDescription = name },
    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
    keyboardOptions = keyboard,
    decorationBox = { field ->
        // As wide as the line, not as the text: what is written right to left starts at the right.
        Box(propagateMinConstraints = true) {
            if (value.isEmpty() && hint != null) Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
            field()
        }
    },
)

private val EMAIL = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Email, imeAction = ImeAction.Next)

/** What fits what is being typed, under its line. */
@Composable
private fun <T> Suggestions(items: List<T>, typed: String, title: (T) -> String, subtitle: (T) -> String? = { null }, onSelect: (T) -> Unit) = Column {
    items.forEach { s ->
        Column(Modifier.fillMaxWidth().clickable { onSelect(s) }.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text(highlightedMatches(title(s), typed), style = MaterialTheme.typography.bodyLarge)
            subtitle(s)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** How an account shows as the sender: an own domain is every address there. */
private fun Account.senderName() = if (provider == "domain") "an address @$email" else email

/** Who it comes from, and the choice of another. An own domain sends from any address there, so that part is typed. */
@Composable
private fun FromLine(vm: AppViewModel, start: Draft, draft: Draft, account: Account?, edit: (Draft) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    // An answer goes from the address the mail came to, so that isn't asked for.
    var asksAddress by remember { mutableStateOf(start.from == null || start.inReplyTo == null) }
    val domain = account?.takeIf { it.provider == "domain" && asksAddress }?.email
    val choose = @Composable {
        Box {
            IconButton({ menu = true }) { Icon(Icons.Outlined.KeyboardArrowDown, "Choose who it is from", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            DropdownMenu(menu, { menu = false }) {
                // What was answered or forwarded came to this address, or in this thread; another account sends without either.
                start.from?.let { DropdownMenuItem(text = { Text(it) }, onClick = { edit(draft.copy(account = start.account, from = it, threadId = start.threadId)); asksAddress = start.inReplyTo == null; menu = false }) }
                vm.accounts.forEach { a ->
                    DropdownMenuItem(text = { Text(a.senderName()) }, onClick = { asksAddress = true; edit(draft.copy(account = a.id, from = null, threadId = start.threadId.takeIf { a.id == start.account })); menu = false })
                }
            }
        }
    }
    if (domain == null) return FormLine("From", { menu = true }, choose) { Text(draft.from ?: account?.email ?: "Choose an account", style = MaterialTheme.typography.bodyLarge) }
    key(account.id, start.id) {
        var typed by remember { mutableStateOf(draft.from?.removeSuffix("@$domain").orEmpty()) }
        var choosing by remember { mutableStateOf(false) }
        val field = remember { FocusRequester() }
        val inUse by remember { vm.ownAddresses(account.id) }.collectAsState(emptyList())
        fun set(text: String) {
            typed = text
            edit(draft.copy(from = localPart(text, domain).ifEmpty { null }?.let { "$it@$domain" }))
        }
        FormLine("From", { field.requestFocus() }, choose, below = {
            if (choosing) Suggestions(inUse.filter { val typedPart = localPart(typed, domain); val part = localPart(it, domain); typedPart in part && typedPart != part }.take(5), typed, { it }) { choosing = false; set(localPart(it, domain)) }
        }) {
            FlowRow(verticalArrangement = Arrangement.Center) {
                LineField(typed, { choosing = true; set(it.replace("\n", "")) }, "Address before @$domain", Modifier.width(IntrinsicSize.Min).focusRequester(field).onFocusChanged { choosing = it.hasFocus && typed.isEmpty() }, hint = "address")
                Text("@$domain", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Recipients: each one entered is a chip, and what is typed after them suggests [people]. [value] is the whole line of the mail. */
@Composable
private fun AddressLine(label: String, value: String, people: List<Person>, focus: FocusRequester = remember { FocusRequester() }, trailing: @Composable () -> Unit = {}, onChange: (String) -> Unit) {
    // What isn't an address yet is still being typed.
    var entered by remember { mutableStateOf(splitAddresses(value).filter(::isRecipient)) }
    var typed by remember { mutableStateOf(splitAddresses(value).filterNot(::isRecipient).joinToString(" ")) }
    fun set(chips: List<String>, rest: String) {
        entered = chips
        typed = rest
        onChange((chips + rest.trim()).filter { it.isNotEmpty() }.joinToString(", "))
    }
    fun type(text: String) {
        val parts = splitAddresses(text)
        val ended = text.trimStart().let { it.endsWith(' ') || it.endsWith(',') || it.endsWith(';') || it.endsWith('\n') }
        val whole = if (ended) parts else parts.dropLast(1)
        if (whole.isNotEmpty() && whole.all(::isRecipient)) set((entered + whole).distinct(), if (ended) "" else parts.last())
        else set(entered, text.replace('\n', ' '))
    }
    val found = remember(typed, entered, people) { suggest(people, typed, entered.map(::emailOf)) }
    FormLine(label, { focus.requestFocus() }, trailing, below = {
        Suggestions(found, typed, { it.name.ifBlank { it.address } }, { p -> p.address.takeIf { p.name.isNotBlank() } }) { set(entered + it.written, "") }
    }) {
        FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            entered.forEach { a ->
                val (name, address) = senderName(a) to emailOf(a)
                RemovableChip(if (name == address) name else "$name <$address>", "Remove $name") { set(entered - a, typed) }
            }
            LineField(typed, ::type, label, Modifier.weight(1f).widthIn(min = 64.dp).focusRequester(focus).onFocusChanged { if (!it.hasFocus && isRecipient(typed)) set((entered + typed.trim()).distinct(), "") })
        }
    }
}
