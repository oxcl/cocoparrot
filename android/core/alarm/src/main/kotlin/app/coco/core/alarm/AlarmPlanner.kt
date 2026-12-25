package app.coco.core.alarm

/** One thing the phone must do about reminders right now. */
sealed interface AlarmStep {
  /** Make [due] heard; [rings] counts this time (it starts over after a snooze). */
  data class Ring(val due: DueAlarm, val rings: Int) : AlarmStep

  /** The thing is no longer due (answered, over or gone): its notification and state go. */
  data class Clear(val key: String) : AlarmStep
}

/** [steps] to do now, and when to look again ([wakeAt], null when nothing is going to happen). */
data class AlarmPlan(val steps: List<AlarmStep>, val wakeAt: Long?)

/**
 * Decides what the phone does about reminders. Pure: [CocoAlarms] runs the steps and sets the next alarm. The rules:
 * - a thing rings when it comes due; `alarm` and `nag` ring again every `nagEveryMin`, up to `nagMax` more times;
 *   `notification` never repeats;
 * - snoozed: no ring until the snooze ends, then it rings again (whatever its style) and the nagging starts over, even
 *   past its `until` ([AlarmState.holdUntil]);
 * - dismissed: it never rings again;
 * - at `until` (or the end of a snooze's hold), or when it is no longer in [due], it is over: its notification and state are cleared.
 */
object AlarmPlanner {
  private const val MINUTE = 60_000L

  fun plan(due: List<DueAlarm>, nextDueAt: Long?, states: List<AlarmState>, now: Long): AlarmPlan {
    val steps = ArrayList<AlarmStep>()
    var wake = nextDueAt ?: Long.MAX_VALUE
    val byKey = states.associateBy { it.key }
    val dueNow = HashSet<String>()

    for (listed in due) {
      val state = byKey[listed.key]
      val d = if (state != null && state.holdUntil > listed.until) listed.copy(until = state.holdUntil) else listed
      if (now >= d.until) continue
      if (now < d.dueAt) {
        wake = minOf(wake, d.dueAt)
        continue
      }
      if (!dueNow.add(d.key)) continue
      wake = minOf(wake, d.until)
      val repeats = d.rule.style != AlarmStyle.NOTIFICATION
      val every = maxOf(1, d.rule.nagEveryMin) * MINUTE
      val ring = when {
        state == null -> 1
        state.dismissed -> null
        state.snoozing -> if (now >= state.snoozedUntil!!) 1 else { wake = minOf(wake, state.snoozedUntil); null }
        !repeats || state.rings > d.rule.nagMax -> null
        else -> {
          val next = state.lastRingAt + every
          if (now >= next) state.rings + 1 else { wake = minOf(wake, next); null }
        }
      }
      if (ring != null) {
        steps.add(AlarmStep.Ring(d, ring))
        // The next repeat, counted from now.
        if (repeats && ring <= d.rule.nagMax) wake = minOf(wake, now + every)
      }
    }
    for (s in states) if (s.key !in dueNow) steps.add(AlarmStep.Clear(s.key))
    return AlarmPlan(steps, wake.takeIf { it != Long.MAX_VALUE })
  }
}
