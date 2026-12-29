package app.coco.messenger.cloud

import android.content.Context
import android.util.Log
import app.coco.core.ai.Languages
import app.coco.core.ai.Rule
import app.coco.core.ai.SendChoice
import app.coco.core.ai.TranslationPrefs
import app.coco.core.common.KeyValueStore
import app.coco.core.network.ApiException
import app.coco.core.network.CocoJson
import app.coco.core.ui.Accents
import app.coco.core.ui.Look
import app.coco.core.ui.Looks
import app.coco.core.ui.ThemeChoice
import app.coco.messenger.data.Blocked
import app.coco.messenger.data.BubbleShape
import app.coco.messenger.data.PhoneState
import app.coco.messenger.data.Prefs
import app.coco.messenger.data.PrefsStore
import app.coco.messenger.data.SwipeTo
import app.coco.messenger.ui.screens.Backgrounds
import kotlinx.serialization.Serializable

/** A setting as the server keeps it: [value] null for one that is as usual again, [at] when it was changed. */
@Serializable
data class SavedSetting(val name: String, val value: String? = null, val at: Long)

@Serializable
data class SettingsBody(val settings: List<SavedSetting>)

/** The settings of this app as names and texts; what is as usual isn't among them. */
interface SettingsHere {
  fun read(): Map<String, String>

  /** [value] null: as usual. One this version can't use changes nothing. */
  fun write(name: String, value: String?)
}

/**
 * Keeps the person's settings the same on all their phones, through their server. What was changed is found by comparing with what was known
 * ([changed]), so nothing that changes a setting has to know of this. The latest change of a setting counts, wherever it was made.
 */
class SavedSettings(private val kv: KeyValueStore, private val here: SettingsHere, private val now: () -> Long = System::currentTimeMillis) {
  /** [shown]: what [here] said after [value] was written to it, which differs for one that this version can't use. */
  @Serializable
  private data class Known(val value: String? = null, val at: Long, val shown: String? = null, val sent: Boolean = false)

  private var known: Map<String, Known>? = kv.getString(KEY)?.let { runCatching { CocoJson.decodeFromString<Map<String, Known>>(it) }.getOrNull() }

  /** Takes in what was changed on this phone. Answers what the server hasn't heard. */
  @Synchronized
  fun changed(): List<SavedSetting> {
    val before = known
    val all = before.orEmpty().toMutableMap()
    val shown = here.read()
    for (name in all.keys + shown.keys) {
      val old = all[name]
      val value = shown[name]
      if (value == old?.shown) continue
      // Of what was set before anyone kept count nobody knows when: it gives way to anything newer.
      all[name] = Known(value, if (before == null) LONG_AGO else maxOf(now(), (old?.at ?: 0) + 1), value)
    }
    if (all != before) keep(all)
    return all.filterValues { !it.sent }.map { (name, k) -> SavedSetting(name, k.value, k.at) }
  }

  /** Those of the server's settings that are newer than this phone's. */
  @Synchronized
  fun newer(server: List<SavedSetting>): List<SavedSetting> = server.filter { it.at > (known?.get(it.name)?.at ?: -1) }

  /** Applies what the [server] has now that it heard [sent]. What was changed here meanwhile stays, and is still to be sent. */
  @Synchronized
  fun merge(sent: List<SavedSetting>, server: List<SavedSetting>) {
    changed()
    val all = known.orEmpty().toMutableMap()
    val told = sent.associateBy { it.name }
    val taken = server.filter { s ->
      val mine = all[s.name]
      mine == null || s.at > mine.at || told[s.name]?.let { it.at == mine.at && it.value == mine.value } == true
    }
    for (s in taken) if (all[s.name]?.shown != s.value) here.write(s.name, s.value)
    val shown = here.read()
    for (s in taken) all[s.name] = Known(s.value, s.at, shown[s.name], sent = true)
    keep(all)
  }

  /** For a server that has none of them, as far as this phone knows. */
  @Synchronized
  fun tellAgain() {
    changed()
    keep(known.orEmpty().mapValues { it.value.copy(sent = false) })
  }

  /** What is set here is nobody's now: any account's own counts more. */
  @Synchronized
  fun forgetWhen() {
    known = null
    changed()
  }

  private fun keep(all: Map<String, Known>) {
    known = all
    kv.putString(KEY, CocoJson.encodeToString(all))
  }

  private companion object {
    const val KEY = "settings"
    const val LONG_AGO = 1L
  }
}

/** Tells the server what was changed here and takes over what was changed elsewhere, with the pictures behind chats. */
suspend fun SavedSettings.sync(context: Context, api: CloudApi) {
  val mine = changed()
  for (id in mine.pictures()) {
    val file = Backgrounds.toSave(context, id) ?: continue
    try {
      api.saveBackground(id, file)
    } catch (e: ApiException) {
      if (e.isTemporary || e.isUnauthorized) throw e
      Log.w("SavedSettings", "The server doesn't take a background", e) // the other settings go all the same
    }
  }
  var all = emptyList<SavedSetting>()
  for (some in mine.chunked(500).ifEmpty { listOf(emptyList()) }) all = api.saveSettings(some)
  // First the pictures, so that they are there when a chat wants to show them.
  for (id in newer(all).pictures()) if (!Backgrounds.has(context, id)) {
    try {
      Backgrounds.keepSaved(context, id, api.background(id))
    } catch (e: ApiException) {
      if (e.status != 404) throw e
    }
  }
  merge(mine, all)
}

private val PICTURE = Regex("picture:([0-9a-f-]{36})")
private fun List<SavedSetting>.pictures() = mapNotNull { s -> s.value?.let { PICTURE.find(it) }?.groupValues?.get(1) }.distinct()

/**
 * Messenger's settings. Not among them, because they are of one phone: its SIM cards, the app lock and the sounds Android keeps.
 * A chat's are `chat/<key>`, blocked ones `number/<key>` and `word/<key>`.
 */
class MessengerSettings(
  private val phone: PhoneState,
  private val config: CloudConfig,
  private val translation: TranslationPrefs,
  private val changeLook: ((Look) -> Look) -> Unit,
) : SettingsHere {
  @Serializable
  private data class Chat(val color: String? = null, val background: String? = null, val mutedUntil: Long? = null)

  override fun read(): Map<String, String> {
    val all = HashMap<String, String>()
    fun put(name: String, value: Any?, usual: Any?) { if (value != null && value != usual) all[name] = value.toString() }
    val look = Looks.current.value
    val usualLook = Look()
    put("theme", look.theme, usualLook.theme)
    put("black", look.black, usualLook.black)
    put("accent", look.accent, usualLook.accent)
    val p = PrefsStore.current.value
    val usual = Prefs()
    put("textSize", Math.round(p.textSize * 100), Math.round(usual.textSize * 100))
    put("background", p.background, usual.background)
    put("bubbles", p.bubbles, usual.bubbles)
    put("tightList", p.tightList, usual.tightList)
    put("swipe", p.swipe, usual.swipe)
    put("enterSends", p.enterSends, usual.enterSends)
    put("undoSeconds", p.undoSeconds, usual.undoSeconds)
    put("copyButton", p.copyButton, usual.copyButton)
    put("copyCodes", p.copyCodes, usual.copyCodes)
    put("shamsi", p.shamsi, usual.shamsi)
    put("spamFilter", config.spamFilter, true)
    val t = translation.settings.value
    put("translation/offer", t.offer, true)
    put("translation/target", t.target, Languages.device())
    t.languages.forEach { (lang, rule) -> put("translation/language/$lang", rule, null) }
    t.contacts.forEach { (key, rule) -> put("translation/contact/$key", rule, null) }
    t.sending.forEach { (key, choice) -> put("translation/sending/$key", choice.into.orEmpty(), null) }
    phone.looks.value.forEach { (key, l) ->
      val chat = Chat(l.color, l.background, l.mutedUntil)
      if (chat != Chat()) all["chat/$key"] = CocoJson.encodeToString(chat)
    }
    phone.blocked.value.forEach { all[(if (it.word) "word/" else "number/") + it.key] = it.name }
    // The server takes no longer ones.
    return all.filter { (name, value) -> name.length <= 1000 && value.length <= 1000 }
  }

  override fun write(name: String, value: String?) {
    val key = name.removePrefix("translation/").substringAfter('/', "")
    val on = value?.toBooleanStrictOrNull()
    when (name.removeSuffix(key)) {
      "theme" -> (if (value == null) Look().theme else ThemeChoice.entries.named(value))?.let { v -> changeLook { it.copy(theme = v) } }
      "black" -> changeLook { it.copy(black = on == true) }
      "accent" -> if (value == null || value in Accents.choices) changeLook { it.copy(accent = value) }
      "textSize" -> PrefsStore.change { it.copy(textSize = ((value?.toIntOrNull() ?: 100) / 100f).coerceIn(PrefsStore.TEXT_SIZES)) }
      "background" -> PrefsStore.change { it.copy(background = value.orEmpty()) }
      "bubbles" -> (if (value == null) Prefs().bubbles else BubbleShape.entries.named(value))?.let { v -> PrefsStore.change { it.copy(bubbles = v) } }
      "tightList" -> PrefsStore.change { it.copy(tightList = on == true) }
      "swipe" -> (if (value == null) Prefs().swipe else SwipeTo.entries.named(value))?.let { v -> PrefsStore.change { it.copy(swipe = v) } }
      "enterSends" -> PrefsStore.change { it.copy(enterSends = on == true) }
      "undoSeconds" -> (value ?: "0").toIntOrNull()?.takeIf { it in PrefsStore.UNDO_SECONDS }?.let { v -> PrefsStore.change { it.copy(undoSeconds = v) } }
      "copyButton" -> PrefsStore.change { it.copy(copyButton = on != false) }
      "copyCodes" -> PrefsStore.change { it.copy(copyCodes = on == true) }
      "shamsi" -> PrefsStore.change { it.copy(shamsi = on == true) }
      "spamFilter" -> config.spamFilter = on != false
      "chat/" -> {
        val chat = if (value == null) Chat() else runCatching { CocoJson.decodeFromString<Chat>(value) }.getOrNull() ?: return
        phone.setLook(key) { it.copy(color = chat.color, background = chat.background, mutedUntil = chat.mutedUntil) }
      }
      "number/" -> if (value == null) phone.unblock(key) else phone.block(Blocked(key, value, word = false))
      "word/" -> if (value == null) phone.unblock(key, word = true) else phone.block(Blocked(key, value, word = true))
      "translation/offer" -> translation.setOffer(on != false)
      "translation/target" -> translation.setTarget(value ?: Languages.device())
      "translation/language/" -> translation.setLanguage(key, value?.let { Rule.entries.named(it) ?: return })
      "translation/contact/" -> translation.setContact(key, value?.let { Rule.entries.named(it) ?: return })
      "translation/sending/" -> translation.setSending(key, value?.let { SendChoice(it.ifEmpty { null }) })
    }
  }

  private fun <E : Enum<E>> List<E>.named(name: String) = firstOrNull { it.name == name }
}
