package app.coco.calendar.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// What the month shows. It is for the kind of day it is, not for everything on it: an event is there only when it has a mark.

/** The icons there are (the server's `MARK_ICONS`), in the order to choose from. */
@Serializable
enum class MarkIcon(val title: String) {
  /** Not in the month, though it would be by itself ([Mark.automatic]). */
  @SerialName("none") NONE("Not shown"),
  @SerialName("morning") MORNING("Morning"),
  @SerialName("middle") MIDDLE("Middle"),
  @SerialName("night") NIGHT("Night"),
  @SerialName("birthday") BIRTHDAY("Birthday"),
  @SerialName("holiday") HOLIDAY("Holiday"),
  @SerialName("meeting") MEETING("Meeting"),
  @SerialName("call") CALL("Call"),
  @SerialName("interview") INTERVIEW("Interview"),
  @SerialName("work") WORK("Work"),
  @SerialName("travel") TRAVEL("Travel"),
  @SerialName("health") HEALTH("Health"),
  @SerialName("study") STUDY("Study"),
  @SerialName("money") MONEY("Money"),
  @SerialName("food") FOOD("Food"),
  @SerialName("party") PARTY("Party"),
  @SerialName("sport") SPORT("Sport"),
  @SerialName("home") HOME("Home"),
  @SerialName("heart") HEART("Heart"),
  @SerialName("flower") FLOWER("Flower"),
  @SerialName("star") STAR("Star");

  /** A shift: the icon says it all. */
  val isShift get() = this == MORNING || this == MIDDLE || this == NIGHT
}

/** What the person chose for an event, for its whole series. A null [icon] leaves it to [Mark.automatic]. */
@Serializable
data class EventMark(val key: String, val icon: MarkIcon? = null, val label: String = "", val updatedAt: Long = 0) {
  companion object {
    const val MAX_LABEL = 40
  }
}

/** The [EventMark.key] of an event. */
val Event.markKey get() = seriesId ?: id

/** How an event looks in the month: its [icon] in a circle, or with a [label] the icon and that name. */
data class Mark(val icon: MarkIcon, val label: String) {
  /** "Meeting · Anna". */
  val spoken get() = if (label.isEmpty()) icon.title else "${icon.title} · $label"

  companion object {
    private const val GOOGLE_HOLIDAYS = "#holiday@group.v.calendar.google.com"
    private val BIRTHDAY = Regex("""(.+)['’]s birthday\W*""", RegexOption.IGNORE_CASE)
    private val WORDS = mapOf(MarkIcon.INTERVIEW to "interview", MarkIcon.MEETING to "meet(?:ing)?", MarkIcon.CALL to "call")

    /** The mark an event has by itself: people's dates, holidays, and what its title calls a meeting, call or interview. */
    fun automatic(e: Event, calendar: EventCalendar): Mark? {
      val icon = when {
        calendar.kind == CalendarKind.PILLS -> null
        e.person != null -> when (e.person.kind) {
          "birthday" -> MarkIcon.BIRTHDAY
          "anniversary" -> MarkIcon.HEART
          "death" -> MarkIcon.FLOWER
          else -> MarkIcon.STAR
        }
        e.organizer?.email.orEmpty().endsWith(GOOGLE_HOLIDAYS) -> MarkIcon.HOLIDAY
        // Outlook's have no such address.
        calendar.kind == CalendarKind.EXTERNAL && calendar.name.contains("holidays", ignoreCase = true) -> MarkIcon.HOLIDAY
        e.isReminder -> null
        BIRTHDAY.matches(e.title) -> MarkIcon.BIRTHDAY
        else -> WORDS.entries.firstOrNull { Regex("""\b${it.value}\b""", RegexOption.IGNORE_CASE).containsMatchIn(e.title) }?.key
      } ?: return null
      return Mark(icon, name(icon, e.title))
    }

    /** The short name to begin with: "Anna" of "Meeting with Anna", nothing for a shift. */
    fun name(icon: MarkIcon, title: String): String {
      val short = when {
        icon.isShift || icon == MarkIcon.NONE -> ""
        icon == MarkIcon.BIRTHDAY -> BIRTHDAY.matchEntire(title)?.groupValues?.get(1) ?: title
        else -> title.replace(Regex("""^${WORDS[icon] ?: icon.title} (with|at) +""", RegexOption.IGNORE_CASE), "")
      }
      return short.trim().take(EventMark.MAX_LABEL)
    }
  }
}

/** A mark with a name on one day; [at] is when it starts, null for all day. */
data class NamedMark(val mark: Mark, val at: Long?)

/** What fits into a day's box: [icons] in circles, below them [named], with their times when [times]; [more] found no room. */
data class DayMarks(val icons: List<MarkIcon>, val named: List<NamedMark>, val times: Boolean = true, val more: Int = 0) {
  /** As much as [height] has room for, when the circles take [circle], a name [line], and a time or "+1" [small]. */
  fun fit(height: Float, circle: Float, line: Float, small: Float): DayMarks {
    val room = height - if (icons.isEmpty()) 0f else circle
    if (icons.size <= MAX_ICONS) {
      if (named.sumOf { (line + if (it.at != null) small else 0f).toDouble() } <= room) return this
      if (named.size * line <= room) return copy(times = false)
    }
    var lines = (room / line).toInt().coerceIn(0, named.size)
    // "+1" stands beside a circle; without one it needs a line of its own.
    if (icons.isEmpty() && lines > 0 && room - lines * line < small) lines--
    val circles = icons.take(1)
    return DayMarks(circles, named.take(lines), false, named.size - lines + icons.size - circles.size)
  }

  companion object {
    private const val MAX_ICONS = 2

    /** The marks of [day]. What goes past midnight belongs to the day it starts; what several copies say is there once. */
    fun of(day: Long, events: List<Occurrence>): DayMarks {
      val on = events.filter { it.mark != null && (it.allDay || it.firstDay == day) }
      val (bare, named) = on.partition { it.mark!!.label.isEmpty() }
      return DayMarks(bare.map { it.mark!!.icon }.distinct(), named.map { NamedMark(it.mark!!, it.startAt.takeUnless { _ -> it.allDay }) }.distinctBy { it.mark })
    }
  }
}
