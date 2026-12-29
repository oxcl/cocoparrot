package app.coco.messenger.cloud

import android.content.Context
import android.util.Log
import app.coco.core.ai.TranslationPrefs
import app.coco.core.network.ApiException
import app.coco.core.network.CocoJson
import app.coco.core.settings.SavedSetting
import app.coco.core.settings.SavedSettings
import app.coco.core.settings.SettingsHere
import app.coco.core.settings.TranslationSettingsHere
import app.coco.core.settings.sendWith
import app.coco.core.settings.thatFit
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

/** [SavedSettings.sync] with the pictures behind chats. */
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
  val all = mine.sendWith(api::saveSettings)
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
  translation: TranslationPrefs,
  private val changeLook: ((Look) -> Look) -> Unit,
) : SettingsHere {
  private val translation = TranslationSettingsHere(translation)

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
    all += translation.read()
    phone.looks.value.forEach { (key, l) ->
      val chat = Chat(l.color, l.background, l.mutedUntil)
      if (chat != Chat()) all["chat/$key"] = CocoJson.encodeToString(chat)
    }
    phone.blocked.value.forEach { all[(if (it.word) "word/" else "number/") + it.key] = it.name }
    return all.thatFit()
  }

  override fun write(name: String, value: String?) {
    if (name.startsWith("translation/")) return translation.write(name, value)
    val key = name.substringAfter('/', "")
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
    }
  }

  private fun <E : Enum<E>> List<E>.named(name: String) = firstOrNull { it.name == name }
}
