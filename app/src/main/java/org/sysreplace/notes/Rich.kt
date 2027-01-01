package org.sysreplace.notes

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em

/*
 * Formatting is kept as light marks inside the note's text, so a note stays readable anywhere (the simple
 * style, an export, another app):
 *   # Heading   ## Smaller heading   - bullet   1. numbered   [ ] to do   [x] done   > quote   --- line
 *   **bold**   *italic*   ~~crossed out~~   ==highlighted==
 */

enum class Kind { Text, H1, H2, Bullet, Number, Todo, Done, Quote, Rule }

/** One line of a note: what it is, the mark at its start, and the rest. */
data class Line(val kind: Kind, val mark: String, val text: String)

private val NUMBER = Regex("""^(\d{1,3})\. """)

fun parseLine(s: String): Line = when {
    s.startsWith("## ") -> Line(Kind.H2, "## ", s.substring(3))
    s.startsWith("# ") -> Line(Kind.H1, "# ", s.substring(2))
    s.startsWith("- ") -> Line(Kind.Bullet, "- ", s.substring(2))
    s.startsWith("[ ] ") -> Line(Kind.Todo, "[ ] ", s.substring(4))
    s.startsWith("[x] ") || s.startsWith("[X] ") -> Line(Kind.Done, s.substring(0, 4), s.substring(4))
    s.startsWith("> ") -> Line(Kind.Quote, "> ", s.substring(2))
    s.trim() == "---" -> Line(Kind.Rule, s, "")
    else -> NUMBER.find(s)?.let { Line(Kind.Number, it.value, s.substring(it.value.length)) } ?: Line(Kind.Text, "", s)
}

/** Checklist progress of a note: done to total, or null when it has no checklist. */
fun checklist(body: String): Pair<Int, Int>? {
    var done = 0; var all = 0
    body.lineSequence().forEach { when (parseLine(it).kind) { Kind.Todo -> all++; Kind.Done -> { all++; done++ }; else -> {} } }
    return if (all == 0) null else done to all
}

/** The note's text without marks, for the list preview and search. */
fun plain(body: String): String = body.lineSequence().map { l ->
    val p = parseLine(l)
    when (p.kind) { Kind.Rule -> ""; Kind.Todo -> "☐ " + strip(p.text); Kind.Done -> "☑ " + strip(p.text); else -> strip(p.text) }
}.filter { it.isNotBlank() }.joinToString("\n")

private val INLINE = listOf(
    Regex("""\*\*(.+?)\*\*""") to SpanStyle(fontWeight = FontWeight.Bold),
    Regex("""(?<![*\w])\*(?![\s*])(.+?)(?<![\s*])\*(?![*\w])""") to SpanStyle(fontStyle = FontStyle.Italic),
    Regex("""~~(.+?)~~""") to SpanStyle(textDecoration = TextDecoration.LineThrough),
    Regex("""==(.+?)==""") to SpanStyle(),
)

private fun strip(s: String): String { var t = s; INLINE.forEach { (r, _) -> t = r.replace(t) { it.groupValues[1] } }; return t }

/** Where the inline marks of [s] are: their inner text's style, and the mark characters themselves. */
private class Inline(val spans: List<Triple<Int, Int, SpanStyle>>, val marks: BooleanArray)

private fun inline(s: String, highlight: Color): Inline {
    val marks = BooleanArray(s.length)
    val spans = mutableListOf<Triple<Int, Int, SpanStyle>>()
    INLINE.forEachIndexed { i, (r, style) ->
        r.findAll(s).forEach { m ->
            val g = m.groups[1]!!.range
            // A mark already used by an earlier kind (the ** of bold) isn't read again as italics.
            if ((m.range.first until g.first).any { marks[it] } || (g.last + 1..m.range.last).any { marks[it] }) return@forEach
            (m.range.first until g.first).forEach { marks[it] = true }
            (g.last + 1..m.range.last).forEach { marks[it] = true }
            spans += Triple(g.first, g.last + 1, if (i == 3) SpanStyle(background = highlight) else style)
        }
    }
    return Inline(spans, marks)
}

/** A line's text ready to show, marks hidden. */
fun styled(s: String, highlight: Color): AnnotatedString {
    val inl = inline(s, highlight)
    // Index in the shown text for each character of the original.
    val at = IntArray(s.length + 1)
    var n = 0
    for (i in s.indices) { at[i] = n; if (!inl.marks[i]) n++ }
    at[s.length] = n
    return buildAnnotatedString {
        s.forEachIndexed { i, c -> if (!inl.marks[i]) append(c) }
        inl.spans.forEach { (a, b, st) -> if (at[b] > at[a]) addStyle(st, at[a], at[b]) }
    }
}

/**
 * Shows the editor's text formatted while every mark stays where it is (faint), so the cursor and the
 * text the user typed always line up: nothing is hidden, nothing moves.
 */
class MarkupTransformation(private val faint: Color, private val highlight: Color, private val h1: TextUnit = 1.45.em, private val h2: TextUnit = 1.2.em) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val s = text.text
        val out = buildAnnotatedString {
            append(s)
            var start = 0
            s.split('\n').forEach { raw ->
                val line = parseLine(raw)
                val end = start + raw.length
                val markEnd = start + line.mark.length
                if (line.mark.isNotEmpty()) addStyle(SpanStyle(color = faint, fontWeight = FontWeight.Normal), start, markEnd)
                when (line.kind) {
                    Kind.H1 -> addStyle(SpanStyle(fontSize = h1, fontWeight = FontWeight.Bold), markEnd, end)
                    Kind.H2 -> addStyle(SpanStyle(fontSize = h2, fontWeight = FontWeight.SemiBold), markEnd, end)
                    Kind.Done -> addStyle(SpanStyle(color = faint, textDecoration = TextDecoration.LineThrough), markEnd, end)
                    Kind.Quote -> addStyle(SpanStyle(fontStyle = FontStyle.Italic), markEnd, end)
                    else -> {}
                }
                val inl = inline(line.text, highlight)
                inl.spans.forEach { (a, b, st) -> addStyle(st, markEnd + a, markEnd + b) }
                inl.marks.forEachIndexed { i, m -> if (m) addStyle(SpanStyle(color = faint), markEnd + i, markEnd + i + 1) }
                start = end + 1
            }
        }
        return TransformedText(out, OffsetMapping.Identity)
    }
}

// ------------------------------------------------------------------------------------- editing tools

private fun lineStart(s: String, i: Int) = s.lastIndexOf('\n', (i - 1).coerceAtLeast(-1)).let { if (i == 0) 0 else it + 1 }
private fun lineEnd(s: String, i: Int) = s.indexOf('\n', i).let { if (it < 0) s.length else it }

/** Puts [mark] around the selection, or takes it away if it's already there; with nothing selected, places the cursor between a pair. */
fun TextFieldValue.toggleInline(mark: String): TextFieldValue {
    val s = text; val a = selection.min; val b = selection.max
    if (a >= mark.length && s.startsWith(mark, b) && s.regionMatches(a - mark.length, mark, 0, mark.length)) {
        val t = s.removeRange(b, b + mark.length).removeRange(a - mark.length, a)
        return copy(text = t, selection = TextRange(a - mark.length, b - mark.length))
    }
    // Typed inside a pair (the cursor just before its closing mark): tapping again steps out of it.
    if (a == b && s.startsWith(mark, a)) {
        val before = s.substring(lineStart(s, a), a)
        if (countMarks(before, mark) % 2 == 1) return copy(selection = TextRange(a + mark.length))
    }
    val t = s.substring(0, a) + mark + s.substring(a, b) + mark + s.substring(b)
    return copy(text = t, selection = TextRange(a + mark.length, b + mark.length))
}

/** How many times [mark] appears in [s], not overlapping ("****" holds two "**"). */
private fun countMarks(s: String, mark: String): Int {
    var n = 0; var i = s.indexOf(mark)
    while (i >= 0) { n++; i = s.indexOf(mark, i + mark.length) }
    return n
}

/**
 * Gives every selected line the start [mark] (a heading, bullet, to-do…), replacing another one;
 * if they all have it already, takes it away.
 */
fun TextFieldValue.toggleLine(kind: Kind): TextFieldValue {
    val s = text
    val from = lineStart(s, selection.min); val to = lineEnd(s, selection.max)
    val lines = s.substring(from, to).split('\n')
    val all = lines.all { parseLine(it).kind == kind || (kind == Kind.Todo && parseLine(it).kind == Kind.Done) }
    var n = 0
    val changed = lines.map { l ->
        val p = parseLine(l)
        val body = if (p.kind == Kind.Rule) "" else p.text
        if (all) body else when (kind) {
            Kind.H1 -> "# $body"; Kind.H2 -> "## $body"; Kind.Bullet -> "- $body"; Kind.Number -> "${++n}. $body"
            Kind.Todo -> "[ ] $body"; Kind.Quote -> "> $body"; else -> body
        }
    }.joinToString("\n")
    val t = s.substring(0, from) + changed + s.substring(to)
    val cursor = (from + changed.length).coerceAtMost(t.length)
    return copy(text = t, selection = if (selection.collapsed) TextRange(lineEnd(t, from.coerceAtMost(t.length))) else TextRange(from, cursor))
}

/** Adds a dividing line below the current one. */
fun TextFieldValue.insertRule(): TextFieldValue {
    val e = lineEnd(text, selection.max)
    val t = text.substring(0, e) + "\n---\n" + text.substring(e)
    return copy(text = t, selection = TextRange(e + 5))
}

/** Ticks or unticks the to-do on line [index] of [body]. */
fun toggleTodo(body: String, index: Int): String = body.split('\n').toMutableList().also { l ->
    val p = parseLine(l[index])
    l[index] = when (p.kind) { Kind.Todo -> "[x] " + p.text; Kind.Done -> "[ ] " + p.text; else -> l[index] }
}.joinToString("\n")

/**
 * Pressing Enter on a list line starts the next item (the next number, an unticked box); pressing it on an
 * empty item ends the list. Called with the text before and after an edit.
 */
fun continueList(old: TextFieldValue, new: TextFieldValue): TextFieldValue {
    val c = new.selection.start
    if (!new.selection.collapsed || new.text.length != old.text.length + 1 || c == 0 || new.text[c - 1] != '\n') return new
    if (new.text.removeRange(c - 1, c) != old.text) return new
    val prevStart = lineStart(new.text, c - 1)
    val prev = parseLine(new.text.substring(prevStart, c - 1))
    val next = when (prev.kind) {
        Kind.Bullet -> "- "; Kind.Todo, Kind.Done -> "[ ] "; Kind.Quote -> "> "
        Kind.Number -> "${(NUMBER.find(prev.mark)?.groupValues?.get(1)?.toIntOrNull() ?: 0) + 1}. "
        else -> return new
    }
    if (prev.text.isBlank()) {
        // An empty item: the list ends here, and the empty mark goes away.
        val t = new.text.removeRange(prevStart, c)
        return new.copy(text = t, selection = TextRange(prevStart))
    }
    val t = new.text.substring(0, c) + next + new.text.substring(c)
    return new.copy(text = t, selection = TextRange(c + next.length))
}
