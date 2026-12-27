package app.coco.dictation.engine

import java.util.Locale

/** One of TinyASR's files, compressed: [bytes] is the size of the download, [sha256] its checksum. */
data class RemoteFile(val name: String, val bytes: Long, val sha256: String) {
  val url get() = "$HOME/$name"

  private companion object {
    /** Telegram's files at Hugging Face as they were on 27 December 2026: a later version there doesn't change what this app gets. */
    const val HOME = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/7a22af6ecb5b28aab96afb92be6b528b079a4d7d/models"
  }
}

/** What understands [codes]: languages, some in several ways of speaking or writing them ("zh-Hans"). */
data class Pack(val id: String, val codes: List<String>, val file: RemoteFile) {
  /** "en" of en, "zh" of zh-Hans and zh-Hant. */
  val languages: List<String> = codes.map(::languageOf).distinct()
  val name: String get() = languages.joinToString(", ", transform = ::languageName)

  /** What to listen for unless the person says otherwise: every language, each the way their phone has it. */
  fun usual(phone: List<Locale>): List<String> = languages.map { language ->
    val all = codes.filter { languageOf(it) == language }
    val own = phone.firstOrNull { it.language == language }
    val traditional = own != null && (own.script == "Hant" || own.country in listOf("TW", "HK", "MO"))
    all.firstOrNull { traditional && it.endsWith("-Hant") } ?: all.firstOrNull { own != null && it == "$language-${own.country}" } ?: all.first()
  }
}

/** Finds where the talking is; every language needs it. */
val VOICE_FINDER = RemoteFile("silero_vad.onnx.gz", 1_936_861, "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13")

private fun languageOf(code: String) = code.substringBefore('-').substringBefore('_')

fun languageName(language: String): String = Locale.forLanguageTag(language).getDisplayLanguage(Locale.ENGLISH).ifEmpty { language }

/** "Chinese (Traditional Han)", "Kurdish (Sorani)". */
fun codeName(code: String): String {
  val variant = code.replace('_', '-').substringAfter('-', "").ifEmpty { return languageName(code) }
  val known = when {
    variant.length == 2 -> Locale.Builder().setRegion(variant).build().getDisplayCountry(Locale.ENGLISH)
    variant.length == 4 -> runCatching { Locale.Builder().setLanguage("en").setScript(variant).build().getDisplayScript(Locale.ENGLISH) }.getOrNull()
    else -> null
  }
  return "${languageName(languageOf(code))} (${known?.ifEmpty { null } ?: variant.replaceFirstChar(Char::uppercase)})"
}

/** Every one there is. */
val PACKS = listOf(
  Pack("am", listOf("am"), RemoteFile("am.tzf.gz", 36_730_123, "51a75b6df8bdc1b1d220015c5a9849499dfe63b8e1c59b7e9d4fa5777f6bb827")),
  Pack("ar", listOf("ar", "ar-EG", "ar-Levantine", "ar-Gulf", "ar-IQ", "ar-MA", "ar-DZ", "ar-TN", "ar-LY", "ar-SD", "ar-YE", "ar-MR"), RemoteFile("ar.tzf.gz", 31_288_207, "5fe1ead077de58c3ad899b9ca8f25bf64797872ca8f8a380d41a8ed927e8cbb4")),
  Pack("be", listOf("be"), RemoteFile("be.tzf.gz", 36_771_925, "550c75a2e67f7d9a8f9a294a30d174ea3d4e6823035ce7905581f034c406f744")),
  Pack("bg-sr-hr-bs-sl-mk", listOf("bg", "sr", "sr_latn", "hr", "bs", "sl", "mk"), RemoteFile("bg-sr-hr-bs-sl-mk.tzf.gz", 36_792_926, "633afa5ce0d5f8395bf340c40d74135e8c688e9039d7a29b2f3793ceb1fe55a9")),
  Pack("bn", listOf("bn"), RemoteFile("bn.tzf.gz", 35_834_382, "acf676cdf33b97072f83224a5af7af105f1a4d86d7e448b6a4afc5d387cba791")),
  Pack("el", listOf("el"), RemoteFile("el.tzf.gz", 35_845_004, "d3f8672c1908d2bcc34c92ee33b32ea89deea0c0e94559b923d5b4a7f3cc2361")),
  Pack("en-es-it-pt", listOf("en", "es", "it", "pt"), RemoteFile("en-es-it-pt.tzf.gz", 32_201_841, "7f2dcfcf16abd076769291aff538afa48ae08697c1ec69b90c7b9896f28b2e20")),
  Pack("en-fa", listOf("en", "fa"), RemoteFile("en-fa.tzf.gz", 30_111_631, "026ec5da9f9eede7619f2c18e1fe2766a389dd6368f998572d2edc7cb9e36411")),
  Pack("en-km", listOf("en", "km"), RemoteFile("en-km.tzf.gz", 30_127_841, "3c967ecf85208ef859f8610084df306b844f01a82f072aeda1413f960774d590")),
  Pack("en-ru-uk", listOf("en", "ru", "uk"), RemoteFile("en-ru-uk.tzf.gz", 33_400_935, "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53")),
  Pack("fa", listOf("fa"), RemoteFile("fa.tzf.gz", 35_815_700, "aaec798b1752cac92070a21f76ade1eb5773d118990345006f92891978a81514")),
  Pack("fr-de", listOf("fr", "de"), RemoteFile("fr-de.tzf.gz", 32_274_593, "bad824503ae2250abab9004e36e863746e540209e01200a2294314e185a6b226")),
  Pack("gu-bn-pa-si-or-as", listOf("gu", "bn", "pa", "si", "or", "as"), RemoteFile("gu-bn-pa-si-or-as.tzf.gz", 38_290_793, "5199fb8981ed019731d7baa1b078043607814b9c10ee76f0ef741a4583d9c83d")),
  Pack("he", listOf("he"), RemoteFile("he.tzf.gz", 37_799_563, "dcda824d137c690816796803af6dfccaab82beb3a1d9387e446803b12aa2d365")),
  Pack("hi-mr-ur", listOf("hi", "hi-Deva", "mr", "mr-Deva", "ur"), RemoteFile("hi-mr-ur.tzf.gz", 31_845_599, "5f537351717b1770462a9d5b5c073e02a8f861b7610afcf517f7b7127cff3840")),
  Pack("hu-fi-et", listOf("hu", "fi", "et"), RemoteFile("hu-fi-et.tzf.gz", 37_774_766, "1a9748a89206e1dd0d34111d36e9c26e6ce81118da9258287601adcaaebca353")),
  Pack("id-ms", listOf("id", "ms"), RemoteFile("id-ms.tzf.gz", 31_307_751, "6182c427226c7ac59e92690fb86cde8414eba8ecb41af1d048bfb19d0e552756")),
  Pack("ja", listOf("ja", "ja-Hira", "ja-Kana"), RemoteFile("ja.tzf.gz", 38_764_152, "a45ae9ceefd835f445129186d305162ee40a2c7603b2c8bd762e4a51cbb303d7")),
  Pack("ka-hy", listOf("ka", "hy"), RemoteFile("ka-hy.tzf.gz", 36_813_389, "28977ea8f4dae34968e1bc8f717dc8c34773fdbad97e5991c4fa369e22e5d73b")),
  Pack("kk-ky", listOf("kk", "ky"), RemoteFile("kk-ky.tzf.gz", 37_766_871, "8cebf29c2f128fbbeed46a93681f47303dc80d0418a723671ba56fe2c2da1f06")),
  Pack("ko", listOf("ko"), RemoteFile("ko.tzf.gz", 37_771_646, "90628502ceb88b0d06f7d47a0d01f2a2c5be7ff5df940050c8a58837396a24f0")),
  Pack("ku", listOf("ku-Kurmanji", "ku-Sorani"), RemoteFile("ku.tzf.gz", 36_787_172, "9036cad19914bbdef6e57e75632c397bfea8a38fa2c247ac07098deb73e4b04a")),
  Pack("lt-lv", listOf("lt", "lv"), RemoteFile("lt-lv.tzf.gz", 36_807_639, "908d833e27a77289c20ff114b9567e45836d33eb7b79af037df649906b7d6991")),
  Pack("mn", listOf("mn"), RemoteFile("mn.tzf.gz", 36_715_471, "4ad0c074a4996f2e7de27a96504b5967fb53dc218b1c701c7c7b34d87f50f295")),
  Pack("my", listOf("my"), RemoteFile("my.tzf.gz", 35_838_550, "d0deec7b8c745e5f66424c3b98e745d300b0c5f881372a040216dfcbdffda7ce")),
  Pack("nl-sv-no-da-is-af", listOf("nl", "sv", "no-Bokmål", "no-Nynorsk", "da", "is", "af"), RemoteFile("nl-sv-no-da-is-af.tzf.gz", 38_278_216, "f3953e13b986071c11fc333ae6d9ca973fc0a67e9364fb5203e4ac7082e8d234")),
  Pack("pl-cs-sk", listOf("pl", "cs", "sk"), RemoteFile("pl-cs-sk.tzf.gz", 31_813_790, "571550b959e5214de3d8426db75cf108eda63bb532795200c32f0838fbb91849")),
  Pack("ro-sq", listOf("ro", "sq"), RemoteFile("ro-sq.tzf.gz", 36_809_390, "3ded1e7a2330cf38ebabbf1521d90f91ab6f3c32fbf01be009910fc190546d91")),
  Pack("ta-te-kn-ml", listOf("ta", "te", "kn", "ml"), RemoteFile("ta-te-kn-ml.tzf.gz", 38_749_394, "650a602c38c3472f0edc7aed79419fa059dc1b8887dc2e49e2333503add04853")),
  Pack("tg", listOf("tg"), RemoteFile("tg.tzf.gz", 36_742_404, "33eaf337b15c98673606e8865be06aa5847c329aed16fd623ac80cdf46592785")),
  Pack("th-lo", listOf("th", "lo"), RemoteFile("th-lo.tzf.gz", 36_804_890, "eb8454822468b5d6b84846cd51ad92b1714278d435cefb818f8b43de68916e5c")),
  Pack("tk", listOf("tk"), RemoteFile("tk.tzf.gz", 36_778_359, "17c8a03f92f6a80f3d20536fea81b685b8fe801f7b2226c767cf0f27fb27c967")),
  Pack("tr-az", listOf("tr", "az"), RemoteFile("tr-az.tzf.gz", 31_313_514, "84120b4649fa4d0d44888ef149d03cac9e4cdfd895d3dd17739f07cc63c85f67")),
  Pack("tt-ba", listOf("tt", "ba"), RemoteFile("tt-ba.tzf.gz", 37_754_690, "ef115fb5378a2dfed47504c39383fb64a57561fdc417044e1732a2959b7feb7c")),
  Pack("uz", listOf("en", "uz-Latn", "uz-Latin-Russian", "uz-Cyrl"), RemoteFile("uz.tzf.gz", 34_192_850, "525696fb30a35ca5adb5615faec55553f451b9c2aa5401b33fa15bec2ae833b6")),
  Pack("vi", listOf("vi"), RemoteFile("vi.tzf.gz", 36_794_081, "3181dd5e2382c447fb09e204b90dd43f5cf93d44dab32ee20bb2b162cee139bb")),
  Pack("yue", listOf("yue"), RemoteFile("yue.tzf.gz", 39_728_127, "8e7cce5aed5c546930259bb7f0eb5073b72194c2a403775b5b30e00c32fec29e")),
  Pack("zh", listOf("zh-Hans", "zh-Hant"), RemoteFile("zh.tzf.gz", 37_248_441, "5c381dab6ed388ac485c957835e3fe0d67edaebf00c98163b0666dabab478eea")),
)
