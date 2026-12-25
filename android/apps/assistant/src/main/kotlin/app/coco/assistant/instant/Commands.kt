package app.coco.assistant.instant

import app.coco.assistant.OTHER_NAMES
import app.coco.assistant.data.Action
import app.coco.assistant.data.Action.Camera.Mode

/** The languages in which the phone recognises commands by itself, each with a model of its own. */
enum class Language(val file: String, val sha256: String, val bytes: Long) {
  English("en-1", "23f62e2903c19098ddedbd1a700e2f29379124fb1eb401d7da8355c165a12230", 28_299_448),
  Persian("fa-1", "9b3898eeb59977004a6b70db6b421d7290e770083fa9d8b0c5c96ec0ddfa2e81", 31_903_685),
}

/**
 * What the phone does by itself as soon as it hears it. A phrase has to be the whole sentence. The server recognises the same and
 * more ways of saying it (workers/assistant/src/phone.ts); what matters here is what a small model hears well.
 */
object Commands {
  private val on = Action.Flashlight(true)
  private val off = Action.Flashlight(false)
  private val photo = Action.Camera(Mode.Photo)
  private val selfie = Action.Camera(Mode.Selfie)
  private val video = Action.Camera(Mode.Video)

  private val english = buildMap {
    "flashlight".let { light ->
      for ((word, action) in listOf("on" to on, "off" to off)) {
        for (verb in listOf("turn", "switch")) for (the in listOf("", "the ", "my ")) {
          put("$verb $word $the$light", action)
          put("$verb $the$light $word", action)
        }
        put("$light $word", action)
      }
      for (toggle in listOf("", "toggle ", "toggle the ")) put(toggle + light, Action.ToggleFlashlight)
    }
    for (open in listOf("", "open ", "open the ", "open my ")) put(open + "camera", photo)
    for (picture in listOf("photo", "picture")) put("take a $picture", photo)
    // The model doesn't know the word selfie. These are what it hears instead.
    for (heard in listOf("selfish", "sophie")) put("take a $heard", selfie)
    for (verb in listOf("record", "take")) put("$verb a video", video)
    for (okay in listOf("", "okay ", "alright ")) for (bye in listOf("bye", "bye bye", "goodbye", "close", "close it", "that's it", "that's it for now", "that's all", "that's all for now", "i'm done", "see you")) {
      put(okay + bye, Action.Close)
    }
  }

  private val persian = buildMap {
    for (light in listOf("چراغ‌قوه", "فلش")) {
      for (ro in listOf(" ", " رو ", " را ")) {
        put("$light${ro}روشن کن", on)
        put("$light${ro}خاموش کن", off)
      }
      put(light, Action.ToggleFlashlight)
    }
    for (open in listOf("", " باز کن", " رو باز کن", " را باز کن")) put("دوربین$open", photo)
    for (a in listOf("", "یه ")) {
      put("${a}عکس بگیر", photo)
      put("${a}سلفی بگیر", selfie)
      put("${a}فیلم بگیر", video)
    }
    for (okay in listOf("", "باشه ", "خب ", "مرسی ")) for (bye in listOf("خداحافظ", "خدافظ", "بای بای", "ببند", "بسه", "کافیه", "همین بود", "فعلا خداحافظ")) put(okay + bye, Action.Close)
  }

  /** Every phrase in [language]: the built-in ones, "open" with each of [apps], and those that were [learned]. */
  fun of(language: Language, apps: List<String>, learned: Map<String, Action>): Map<String, Action> = when (language) {
    Language.English -> english + openers(apps) + learned.filterKeys { !isPersian(it) }
    Language.Persian -> persian + learned.filterKeys(::isPersian)
  }

  private fun openers(apps: List<String>) = buildMap<String, Action> {
    val names = apps.map(::plain)
    // By its other name, too: the server knows it only as it was said.
    for (app in apps + OTHER_NAMES.filterValues { it in names }.keys) {
      val name = plain(app)
      if (!Regex("[a-z ]{2,30}").matches(name)) continue
      // The model knows it only as two words.
      for (open in listOf("open ", "launch ")) put(open + name.replace("whatsapp", "what's app"), Action.OpenApp(app, exact = true))
    }
  }

  /**
   * What else may be said. A model that knew only the commands would hear one in everything: so it also gets common words, and
   * whole sentences that sound like a command but mean something else.
   */
  fun others(language: Language): List<String> = when (language) {
    Language.English -> ENGLISH_WORDS.split(" ") + "don't turn on the flashlight" + "don't turn off the flashlight" + "don't open the camera" +
      listOf("television", "tv", "lights", "light", "music", "radio", "computer", "heating").flatMap { listOf("turn on the $it", "turn off the $it") } +
      listOf("door", "window", "garage", "box").map { "open the $it" } + listOf("break", "walk", "seat", "note", "look", "nap").map { "take a $it" }
    Language.Persian -> PERSIAN_WORDS.split(" ") + listOf("چراغ‌قوه", "فلش").flatMap { listOf("$it رو روشن نکن", "$it رو خاموش نکن", "$it را روشن نکن", "$it را خاموش نکن") } +
      listOf("تلویزیون", "کولر", "چراغ", "ماشین", "کامپیوتر").flatMap { listOf("$it رو روشن کن", "$it رو خاموش کن") } + listOf("در", "پنجره").map { "$it رو باز کن" } + "دوربین رو باز نکن"
  }

  private const val ENGLISH_WORDS = "the a an i you he she it we they is are was were be been am do does did have has had will would can could should what when where who why how which this that these those my your his her our their me him us them and or but if then so because of to in on at for with from by about into over after before up down out off not no yes please hey hello thanks okay now today tomorrow yesterday morning night time day week year weather story tell say said know think want need like love go come get give make take see look find work call ask play music song movie news game home house kitchen door window light lights room car phone screen number name word mean big small good bad new old long little right left first last next one two three four five six seven ten minutes hours people man woman child friend mother father water food money city country world history birthday beach fix broken open close turn set start stop show read write message television dragon football lightning dangerous camping hot cold really very just some any all more much many again maybe never always"
  private const val PERSIAN_WORDS = "من تو او ما شما اونا این اون که و در به از با برای تا رو را هم یه یک دو سه چهار پنج ده چی چه کی کجا چرا چطور چطوره چند چنده امروز فردا دیروز دیشب الان بعد بعدی قبل ساعت دقیقه روز شب صبح هفته ماه سال هوا خوب بد بزرگ کوچک جدید قدیمی خیلی قشنگ گرم سرد خونه اتاق در پنجره تلویزیون ماشین گوشی پول دلار قیمت آب غذا شهر ایران تاریخ دنیا کشور آدم دوست مادر پدر بچه مرد زن کار داستان بگو بده بیا برو کن نکن بکن شد شده است هست نیست بود دارم داری داره میخوام میخوای بخون تعریف درباره تولد خراب لطفا سلام ممنون مرسی آره نه باشه دیگه همه هیچ چیز اسم آهنگ فیلم خبر بازی پیام زنگ بزن بزار بیدارم"
}

fun isPersian(text: String) = text.any { it in '\u0600'..'\u06ff' }

/** A sentence without what doesn't matter to its meaning, as the server does it (`plain` in workers/assistant/src/phone.ts). */
fun plain(text: String): String = text.lowercase().replace('ي', 'ی').replace('ك', 'ک')
  .replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), " ").trim()
  .replace(Regex("^(?:(?:hey|hi|ok|okay) )?(?:coco|koko|کوکو) "), "")
  .replace(Regex("^(?:please|لطفا) "), "")
  .replace(Regex("^(?:can|could|would|will) you (?:please )?"), "")
  .replace(Regex("(?: (?:please|for me|(?<!for )now|thanks|thank you|coco|لطفا|برام))+$"), "")
