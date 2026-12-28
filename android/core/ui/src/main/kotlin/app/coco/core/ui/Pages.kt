package app.coco.core.ui

/**
 * Closes [page] of the open pages, if it is the one on top; every app's way back. While a page slides away it can still be tapped: a
 * second time must not take the page below with it, nor the last one, without which NavDisplay crashes.
 */
fun <T> MutableList<T>.close(page: T) {
  if (size > 1 && last() == page) removeAt(lastIndex)
}

/** Back to the first page. */
fun <T> MutableList<T>.closeAll() {
  while (size > 1) removeAt(lastIndex)
}
