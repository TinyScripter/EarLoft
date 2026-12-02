package de.kleinabersmart.earloft.core.network.podcast

import java.io.BufferedInputStream
import java.io.InputStream
import java.nio.charset.Charset

/**
 * Rejects XML with custom entity declarations before the parser sees it. RSS and OPML don't need any; a hostile feed
 * could use them to multiply text ("Billion Laughs") and blow up memory on every sync. A bare `<!DOCTYPE …>`
 * (old RSS 0.91 feeds) stays allowed, one with an internal subset (`[…]`, where declarations live) doesn't. Declarations
 * only occur in the prolog, so the start of the file is enough – read in its encoding (UTF-16 has null bytes between the characters).
 * If the prolog (comments, processing instructions) extends beyond the start, it's not a feed (review D24).
 * @return the stream to continue reading, `null` for custom entities.
 */
internal fun InputStream.rejectingEntityDeclarations(): InputStream? {
    val buffered = if (this is BufferedInputStream) this else BufferedInputStream(this, PROLOG_BYTES)
    buffered.mark(PROLOG_BYTES)
    val head = ByteArray(PROLOG_BYTES)
    var read = 0
    while (read < head.size) {
        val n = buffered.read(head, read, head.size - read)
        if (n < 0) break
        read += n
    }
    buffered.reset()
    val text = String(head, 0, read, charsetOf(head, read))
    return buffered.takeUnless { declaresEntities(text, whole = read < head.size) }
}

/**
 * Whether the prolog in [text] (the start of the file) can declare entities: an `<!ENTITY` or a `<!DOCTYPE` with an internal subset.
 * Without [whole] (the file is longer), a prolog that extends beyond [text] also counts as suspicious. Only the prolog counts: after
 * the root element no declaration can follow, and `<!ENTITY` in a comment or in CDATA there is just text, e.g. shownotes that
 * explain an XML attack (review6 X55).
 */
internal fun declaresEntities(text: String, whole: Boolean): Boolean {
    var at = 0
    while (true) {
        val open = text.indexOf('<', at)
        if (open < 0) return !whole
        val end = when {
            text.startsWith("<?", open) -> text.indexOf("?>", open + 2).let { if (it < 0) -1 else it + 2 }
            text.startsWith("<!--", open) -> text.indexOf("-->", open + 4).let { if (it < 0) -1 else it + 3 }
            text.startsWith("<!DOCTYPE", open, ignoreCase = true) -> {
                val (close, subset) = endOfDoctype(text, open)
                if (subset) return true
                close
            }
            // A declaration outside a DOCTYPE: not well-formed, and nothing the parser should see.
            text.startsWith("<!", open) -> return true
            // The root element: the prolog has ended.
            else -> return false
        }
        if (end < 0) return !whole
        at = end
    }
}

/**
 * The position behind the `>` that closes the DOCTYPE starting at [open] (-1 if it doesn't close within [text]), and whether it
 * opens an internal subset before that. `>` and `[` inside the quoted identifiers are text.
 */
private fun endOfDoctype(text: String, open: Int): Pair<Int, Boolean> {
    var quote: Char? = null
    for (i in open until text.length) {
        val c = text[i]
        when {
            quote != null -> if (c == quote) quote = null
            c == '"' || c == '\'' -> quote = c
            c == '[' -> return -1 to true
            c == '>' -> return i + 1 to false
        }
    }
    return -1 to false
}

/**
 * Whether the document names its encoding itself: a byte order mark, a non-ASCII-compatible start or `encoding=` in the XML
 * declaration. Only then does it take precedence over the charset of the HTTP header (review G53). The stream must support
 * `mark` (as the one from [rejectingEntityDeclarations]).
 */
internal fun InputStream.declaresEncoding(): Boolean {
    mark(DECLARATION_BYTES)
    val head = ByteArray(DECLARATION_BYTES)
    var read = 0
    while (read < head.size) {
        val n = read(head, read, head.size - read)
        if (n < 0) break
        read += n
    }
    reset()
    val charset = charsetOf(head, read)
    if (charset != Charsets.ISO_8859_1) return true
    if (read >= 3 && head[0] == 0xEF.toByte() && head[1] == 0xBB.toByte() && head[2] == 0xBF.toByte()) return true
    val text = String(head, 0, read, charset).trimStart()
    return text.startsWith("<?xml") && text.substringBefore("?>").contains("encoding")
}

private const val DECLARATION_BYTES = 256

/** The encoding of the start [head]: UTF-16/UTF-32 by byte order mark or null bytes, otherwise ISO-8859-1 (for the prolog's ASCII characters same as UTF-8). */
private fun charsetOf(head: ByteArray, length: Int): Charset {
    fun at(i: Int) = if (i < length) head[i].toInt() and 0xFF else -1
    val (b0, b1, b2, b3) = listOf(at(0), at(1), at(2), at(3))
    return when {
        b0 == 0 && b1 == 0 && (b2 == 0xFE || b2 == 0) -> Charset.forName("UTF-32BE")
        b0 == 0xFF && b1 == 0xFE && b2 == 0 && b3 == 0 -> Charset.forName("UTF-32LE")
        b0 != 0 && b1 == 0 && b2 == 0 && b3 == 0 -> Charset.forName("UTF-32LE")
        b0 == 0xFE && b1 == 0xFF -> Charsets.UTF_16BE
        b0 == 0xFF && b1 == 0xFE -> Charsets.UTF_16LE
        b0 == 0 && b1 != 0 -> Charsets.UTF_16BE
        b0 != 0 && b0 != -1 && b1 == 0 -> Charsets.UTF_16LE
        else -> Charsets.ISO_8859_1
    }
}

private const val PROLOG_BYTES = 64 * 1024
