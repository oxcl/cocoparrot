package app.coco.calendar.core

import app.coco.core.calendar.Zones

// Where events go in the views. Pure, so it can be tested.

/** An event drawn across the columns [from]..[to] of a row of days, in line [lane]. */
data class Bar(val occurrence: Occurrence, val lane: Int, val from: Int, val to: Int)

/** [more] counts, per column, the events that found no line. */
data class BarRow(val bars: List<Bar>, val more: List<Int>)

/** The events of a row of [days] in at most [lanes] lines; a column that needs "+n" gives its last line to it. */
fun barRow(days: LongRange, occurrences: List<Occurrence>, lanes: Int): BarRow {
  val columns = (days.last - days.first + 1).toInt()
  // Longer ones first, so bars across days stay in one piece at the top.
  val sorted = occurrences.filter { it.lastDay >= days.first && it.firstDay <= days.last }
    .sortedWith(compareBy({ maxOf(it.firstDay, days.first) }, { -(minOf(it.lastDay, days.last) - maxOf(it.firstDay, days.first)) }, { !it.allDay }, { it.startAt }, { it.title }))
  val taken = ArrayList<BooleanArray>()
  val placed = sorted.map { o ->
    val from = (maxOf(o.firstDay, days.first) - days.first).toInt()
    val to = (minOf(o.lastDay, days.last) - days.first).toInt()
    var lane = taken.indexOfFirst { used -> (from..to).none { used[it] } }
    if (lane < 0) {
      lane = taken.size
      taken.add(BooleanArray(columns))
    }
    for (c in from..to) taken[lane][c] = true
    Bar(o, lane, from, to)
  }
  val limit = IntArray(columns) { lanes }
  while (true) {
    val (shown, hidden) = placed.partition { bar -> (bar.from..bar.to).all { bar.lane < limit[it] } }
    val more = List(columns) { c -> hidden.count { c in it.from..it.to } }
    var changed = false
    for (c in 0 until columns) {
      if (more[c] > 0 && limit[c] == lanes && lanes > 0) {
        limit[c] = lanes - 1
        changed = true
      }
    }
    if (!changed) return BarRow(shown, more)
  }
}

/** Where a block of an hour grid stands: column [column] of [columns], [span] columns wide. */
data class Slot(val column: Int, val columns: Int, val span: Int)

/** Side by side for blocks that overlap in time; [times] are (start, end) minutes, the answer in the same order. */
fun slots(times: List<Pair<Int, Int>>): List<Slot> {
  val out = arrayOfNulls<Slot>(times.size)
  val order = times.indices.sortedWith(compareBy({ times[it].first }, { -times[it].second }))
  fun overlaps(a: Int, b: Int) = times[a].first < times[b].second && times[b].first < times[a].second
  var i = 0
  while (i < order.size) {
    // A cluster: everything that overlaps, directly or through others.
    val cluster = ArrayList<Int>()
    var end = times[order[i]].second
    while (i < order.size && (cluster.isEmpty() || times[order[i]].first < end)) {
      end = maxOf(end, times[order[i]].second)
      cluster.add(order[i++])
    }
    val columns = ArrayList<ArrayList<Int>>()
    val column = HashMap<Int, Int>()
    for (e in cluster) {
      var c = columns.indexOfFirst { col -> col.none { overlaps(it, e) } }
      if (c < 0) {
        c = columns.size
        columns.add(ArrayList())
      }
      columns[c].add(e)
      column[e] = c
    }
    for (e in cluster) {
      val c = column.getValue(e)
      var span = 1
      while (c + span < columns.size && columns[c + span].none { overlaps(it, e) }) span++
      out[e] = Slot(c, columns.size, span)
    }
  }
  return out.map { it!! }
}

/** Shown on top of the hour grid instead of in it: all-day events and those of a day or longer. */
val Occurrence.isBanner get() = allDay || endAt - startAt >= 24 * 3_600_000L

/** A shortest block, so an event of five minutes can still be read and tapped. */
const val MIN_BLOCK = 30

/** The part of a timed event on [day], in wall-clock minutes of it. */
fun Occurrence.minutesOn(day: Long, zone: String): Pair<Int, Int> {
  fun minute(at: Long) = Math.floorMod(Zones.wallMinutes(Zones.toLocal(at, zone)), 1440L).toInt()
  val start = if (firstDay < day) 0 else minute(startAt)
  val end = when {
    lastDay > day -> 1440
    endAt <= startAt -> start
    else -> minute(endAt).let { if (it == 0) 1440 else it }
  }
  val shownStart = minOf(start, 1440 - MIN_BLOCK)
  return shownStart to maxOf(end, shownStart + MIN_BLOCK)
}
