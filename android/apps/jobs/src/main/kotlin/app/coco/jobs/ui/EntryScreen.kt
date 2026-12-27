package app.coco.jobs.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import app.coco.core.ui.ActionBar
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.IconTile
import app.coco.core.ui.Inset
import app.coco.core.ui.ItemCard
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SectionHeading
import app.coco.core.ui.SelectionAction
import app.coco.core.ui.SelectionBar
import app.coco.core.ui.SelectionTopBar
import app.coco.core.ui.Tones
import app.coco.core.ui.rememberListSelection
import app.coco.jobs.EditBullet
import app.coco.jobs.EditEntry
import app.coco.jobs.EditMaterial
import app.coco.jobs.data.Change
import app.coco.jobs.data.newId
import app.coco.jobs.data.Document
import app.coco.jobs.data.Documents
import app.coco.jobs.data.Entry
import app.coco.jobs.data.EntryChange
import app.coco.jobs.data.reason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** One entry: its facts, who can see it, its material, bullets and documents. Writing material is at the bottom. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EntryScreen(entryId: String, go: (NavKey) -> Unit, onBack: () -> Unit) {
  val context = LocalContext.current
  val repo = LocalServer.current.profile
  val undo = LocalUndo.current
  val scope = rememberCoroutineScope()
  val entries by repo.entries.collectAsStateWithLifecycle()
  val entry = entries[entryId]
  val error = rememberLoading(entryId) { repo.refreshEntry(entryId) }
  /** The answer to "Can be on my CV" on its way to the server. */
  var choosing by remember { mutableStateOf<Boolean?>(null) }
  /** The document being fetched. */
  var opening by remember { mutableStateOf<String?>(null) }
  /** The file being uploaded, the id it gets (the same when tried again), and why it failed. */
  var uploading by rememberSaveable { mutableStateOf<Uri?>(null) }
  var uploadId by rememberSaveable { mutableStateOf("") }
  var uploadError by rememberSaveable { mutableStateOf<String?>(null) }

  fun upload(uri: Uri) {
    uploading = uri
    uploadError = null
    scope.launch {
      try {
        val file = Documents.read(context, uri)
        val change = repo.addDocument(uploadId, entryId, file.name, file.mime, file.bytes)
        uploading = null
        undo.offer("${file.name} added", change)
      } catch (e: CancellationException) {
        uploadError = "The upload was interrupted"
        throw e
      } catch (e: Exception) {
        uploadError = "Not added: ${reason(e)}"
      }
    }
  }
  val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
    if (uri != null) {
      uploadId = newId()
      upload(uri)
    }
  }

  fun open(document: Document) {
    opening = document.id
    scope.launch {
      try {
        Documents.open(context, document, repo::documentFile)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        undo.tell("${document.name} can't be opened: ${reason(e)}", problem = true)
      } finally {
        opening = null
      }
    }
  }

  fun choose(onCv: Boolean) {
    if (choosing != null) return
    choosing = onCv
    scope.launch {
      try {
        undo.offer(if (onCv) "It can be on your CV" else "Kept off your CVs", repo.saveEntry(entryId, EntryChange(onCv = onCv)))
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        undo.tell("Not changed: ${reason(e)}", problem = true)
      } finally {
        choosing = null
      }
    }
  }

  // Everything that can be deleted from this list, by id.
  val pieces: Map<String, suspend () -> Change> = remember(entry) {
    entry?.let { e ->
      e.material.associate { m -> m.id to suspend { repo.deleteMaterial(m) } } +
        e.bullets.associate { b -> b.id to suspend { repo.deleteBullet(b) } } +
        e.documents.associate { d -> d.id to suspend { repo.deleteDocument(d) } }
    }.orEmpty()
  }
  val selection = rememberListSelection(pieces.keys)

  Scaffold(
    topBar = {
      if (selection.active) SelectionTopBar(selection)
      else CocoTopBar(entry?.let { entryType(it.type).one }.orEmpty(), onBack)
    },
    snackbarHost = { undo.Host() },
    bottomBar = {
      if (selection.active) SelectionBar(
        listOf(
          selection.allAction(pieces.keys),
          SelectionAction("Delete", Icons.Outlined.Delete) {
            val chosen = pieces.filterKeys { it in selection }.values.toList()
            undo.each(chosen, if (chosen.size == 1) "Deleted" else "${chosen.size} deleted", "Not all deleted") { it() }
            selection.clear()
          },
        ),
      ) else if (entry != null) AddBar { go(EditMaterial(entryId)) }
    },
  ) { padding ->
    val e = entry ?: return@Scaffold Waiting(error, Modifier.padding(padding))
    val files = keepsFiles()
    LazyColumn(
      Modifier.padding(padding).fillMaxSize(),
      contentPadding = PaddingValues(12.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      error?.let { item { Offline(it) } }
      item { Facts(e, onEdit = { go(EditEntry(e.type, e.id)) }) }
      item { PaddedCard { OnCvSwitch(choosing ?: e.onCv, ::choose) } }

      item { SectionHeading("Material") }
      if (e.material.isEmpty()) item { Hint("Nothing yet. Write what you did there; your CV is written from it.", Modifier.padding(horizontal = 4.dp)) }
      items(e.material.sortedByDescending { it.createdAt }, key = { it.id }) { m -> MaterialCard(m, selection) { go(EditMaterial(entryId, m.id)) } }

      item { SectionHeading("Bullets", addLabel = "Add") { go(EditBullet(entryId)) } }
      if (e.bullets.isEmpty()) item { Hint("No sentences for a CV yet.", Modifier.padding(horizontal = 4.dp)) }
      items(e.bullets, key = { it.id }) { b ->
        ItemCard(
          // Its sentence is the content, so it reads as text, not as a heading.
          title = buildAnnotatedString { withStyle(SpanStyle(fontWeight = FontWeight.Normal)) { append(markedWords(b.text)) } },
          onClick = { if (selection.active) selection.toggle(b.id) else go(EditBullet(entryId, b.id)) },
          onLongClick = { selection.toggle(b.id) },
          selected = selection.tick(b.id),
          snippet = bulletLines(b).joinToString("\n"),
        )
      }

      item { SectionHeading("Documents", addLabel = "Add".takeIf { uploading == null && files }) { picker.launch("*/*") } }
      uploading?.let { uri ->
        item {
          Column {
            Hint(uploadError ?: "Adding the document…", Modifier.padding(horizontal = 4.dp), error = uploadError != null)
            if (uploadError != null) Row {
              TextButton(onClick = { upload(uri) }) { Text("Try again") }
              TextButton(onClick = { uploading = null; uploadError = null }) { Text("Leave it") }
            }
          }
        }
      }
      if (e.documents.isEmpty() && uploading == null) item { Hint(if (files) "Certificates, letters and the like, up to 20 MB each. An assistant never gets the files." else NO_FILES, Modifier.padding(horizontal = 4.dp)) }
      items(e.documents, key = { it.id }) { d ->
        ItemCard(
          title = d.name,
          start = { IconTile(Icons.Outlined.Description, tone = Tones.Neutral) },
          onClick = { if (selection.active) selection.toggle(d.id) else if (opening == null) open(d) },
          onLongClick = { selection.toggle(d.id) },
          selected = selection.tick(d.id),
          snippet = (documentLines(d, use24Hour()) + listOfNotNull("Opening…".takeIf { opening == d.id })).joinToString("\n"),
        )
      }

      item {
        SecondaryButton(modifier = Modifier.fillMaxWidth().padding(top = 16.dp), danger = true, icon = Icons.Outlined.Delete, onClick = {
          undo.each(listOf(e.id), "${entryTitle(e)} deleted", "Not deleted") { repo.deleteEntry(it) }
          onBack()
        }) { Text("Delete ${entryTitle(e)}") }
      }
    }
  }
}

/** The entry's title and facts, each on its own line. */
@Composable
private fun Facts(e: Entry, onEdit: () -> Unit) = PaddedCard {
  Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    IconTile(entryIcon(e.type))
    Text(entryTitle(e), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
  }
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { entryFacts(e).forEach { Text(it) } }
  e.data.links.orEmpty().forEach { link ->
    if (link.label.isNotBlank()) Hint(link.label)
    OpenLink(link.url)
  }
  e.data.link?.let { OpenLink(it) }
  e.data.reference?.let {
    Inset("Who can be asked") {
      Text("Who can be asked: $it")
      Hint("An assistant never sees this person.")
    }
  }
  SecondaryButton(onClick = onEdit, icon = Icons.Outlined.Edit) { Text("Change") }
}

/** Adding material, within the thumb's reach. */
@Composable
private fun AddBar(onWrite: () -> Unit) = ActionBar {
  PrimaryButton(onWrite, Modifier.weight(1f), icon = Icons.Outlined.Edit) { Text("Write material") }
}
