package app.coco.assistant.screen

/** Words on buttons that do something for good, or that others see. The model says so too; this is for when it doesn't. */
private val RISKY = setOf(
  "send", "post", "publish", "share", "tweet", "reply", "forward", "submit", "call", "dial",
  "pay", "buy", "order", "purchase", "checkout", "subscribe", "transfer", "donate", "book", "reserve", "bid",
  "delete", "remove", "discard", "erase", "clear", "reset", "uninstall", "install", "update", "block", "report", "leave", "unfriend",
  "confirm", "accept", "agree", "allow", "approve", "authorize", "logout", "signout",
  "ارسال", "بفرست", "فرستادن", "انتشار", "اشتراک", "تماس", "پرداخت", "خرید", "سفارش", "انتقال", "رزرو",
  "حذف", "پاک", "لغو", "تایید", "تأیید", "پذیرش", "قبول", "موافقم", "اجازه", "نصب", "مسدود", "گزارش", "خروج",
  "ուղարկել", "զանգել", "վճարել", "գնել", "պատվիրել", "ջնջել", "հեռացնել", "հաստատել", "թույլատրել",
)
private val RISKY_PAIRS = listOf("log out", "sign out", "sign up", "check out", "place order")
private val SEARCH = listOf("search", "find", "جستجو", "جست و جو", "که دنبال", "որոնել", "փնտրել")

/** A button's few words, not a message or a row that has such a word in it. */
private const val MAX_BUTTON_WORDS = 4

private fun words(label: String) = label.lowercase().split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.isNotEmpty() }

/** Whether pressing something called [label] may send, buy, delete or allow something. */
internal fun isRisky(label: String): Boolean {
  val said = words(label)
  if (said.size > MAX_BUTTON_WORDS) return false
  return said.any { it in RISKY } || said.joinToString(" ").let { text -> RISKY_PAIRS.any { it in text } }
}

internal fun isSearch(label: String) = label.lowercase().let { text -> SEARCH.any { it in text } }

/** Where an app is given rights or installed. Only the user does anything there. */
internal fun isGuarded(app: String) = app.endsWith(".permissioncontroller") || app.endsWith(".packageinstaller") || app == "com.miui.securitycenter"
