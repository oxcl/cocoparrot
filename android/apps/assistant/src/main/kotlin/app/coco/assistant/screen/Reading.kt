package app.coco.assistant.screen

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/** Something on the screen that can be used. [label]: what it says, or else what the app calls it; empty if it says nothing. */
class Element(val number: Int, val node: AccessibilityNodeInfo, val label: String)

/** What an app's window shows, in words for the model. [elements] are what the numbers in [text] stand for. */
class Reading(val text: String, val elements: List<Element>, val written: String?)

private const val MAX_ELEMENTS = 250
private const val MAX_CHARS = 16_000
private const val MAX_LABEL = 300

/** Reads the window under [root], and numbers what can be used from [first] on. */
internal fun read(root: AccessibilityNodeInfo, first: Int): Reading {
  val lines = mutableListOf<String>()
  val elements = mutableListOf<Element>()
  var written: String? = null
  var size = 0
  fun add(line: String) {
    lines += line
    size += line.length + 1
  }
  fun visit(node: AccessibilityNodeInfo, depth: Int) {
    if (!node.isVisibleToUser || depth > 60 || size > MAX_CHARS || elements.size >= MAX_ELEMENTS) return
    val usable = node.isEnabled && (node.isClickable || node.isLongClickable || node.isEditable || node.isCheckable || node.isScrollable)
    // A row says what is in it, unless that can be used by itself.
    val label = if (node.isScrollable && !node.isClickable) node.words() else node.words().ifEmpty { if (usable) node.inner() else "" }
    if (usable) {
      val element = Element(first + elements.size, node, label.ifEmpty { node.idName() })
      elements += element
      if (node.isEditable && !node.isPassword && !node.isShowingHintText && !node.text.isNullOrBlank()) written = node.text.toString()
      add("[${element.number}] ${node.kind()}${if (element.label.isEmpty()) " without a name${node.place()}" else " \"${element.label}\""}${node.state()}")
    } else if (label.isNotEmpty()) add(label)
    val told = usable && !node.isScrollable && node.words().isEmpty()
    for (i in 0 until node.childCount) node.getChild(i)?.let { if (told) visitUsable(it, depth + 1, ::visit) else visit(it, depth + 1) }
  }
  visit(root, 0)
  if (size > MAX_CHARS || elements.size >= MAX_ELEMENTS) lines += "(there is more, which is left out)"
  return Reading(lines.joinToString("\n"), elements, written)
}

private fun AccessibilityNodeInfo.isUsable() = isEnabled && (isClickable || isLongClickable || isEditable || isCheckable || isScrollable)

/** Only what can be used by itself in something whose words were already told. */
private fun visitUsable(node: AccessibilityNodeInfo, depth: Int, visit: (AccessibilityNodeInfo, Int) -> Unit) {
  if (depth > 60) return
  if (node.isUsable()) return visit(node, depth)
  for (i in 0 until node.childCount) node.getChild(i)?.let { visitUsable(it, depth + 1, visit) }
}

/** What it says itself. Never what is in a password field. */
private fun AccessibilityNodeInfo.words(): String {
  if (isPassword) return "password"
  return (text?.takeIf { it.isNotBlank() } ?: contentDescription ?: hintText ?: "").toString().trim().replace(Regex("\\s+"), " ").take(MAX_LABEL)
}

private fun AccessibilityNodeInfo.inner(depth: Int = 0): String {
  if (depth > 12) return ""
  return (0 until childCount).mapNotNull { getChild(it) }.filter { it.isVisibleToUser && !it.isUsable() }
    .map { it.words().ifEmpty { it.inner(depth + 1) } }.filter { it.isNotEmpty() }.joinToString(", ").take(MAX_LABEL)
}

/** "com.example:id/send_button" is "send button". */
private fun AccessibilityNodeInfo.idName() = viewIdResourceName?.substringAfterLast('/').orEmpty().replace(Regex("([a-z])([A-Z])"), "$1 $2").replace('_', ' ').lowercase().trim()

private fun AccessibilityNodeInfo.kind(): String {
  val name = className?.toString().orEmpty().substringAfterLast('.')
  return when {
    isEditable -> "field"
    isCheckable -> if ("Switch" in name || "Toggle" in name) "switch" else "choice"
    isScrollable && !isClickable -> "list"
    "Button" in name -> "button"
    "Image" in name -> "picture"
    else -> "item"
  }
}

private fun AccessibilityNodeInfo.state() = buildString {
  @Suppress("DEPRECATION") // the newer one needs Android 16
  if (isCheckable) append(if (isChecked) ", on" else ", off")
  if (isSelected) append(", selected")
  if (isFocused && isEditable) append(", being written in")
}

private fun AccessibilityNodeInfo.place() = Rect().also(::getBoundsInScreen).let { " at ${it.centerX()},${it.centerY()} of the screen" }
