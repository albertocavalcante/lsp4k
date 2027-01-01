package io.lsp4k.protocol

/**
 * Pure helpers for LSP line terminators.
 *
 * The specification recognises three terminators: `\n`, `\r\n` and a lone `\r`.
 * A `\r\n` pair is a single terminator, never two.
 */
public object LineEndings {
    private const val INITIAL_LINE_CAPACITY = 16

    /**
     * Returns the UTF-16 offset at which each line of [text] starts.
     * The first entry is always `0`; a trailing terminator yields a final empty line.
     */
    public fun lineStarts(text: CharSequence): IntArray {
        val length = text.length
        if (length == 0) return intArrayOf(0)
        var starts = IntArray(INITIAL_LINE_CAPACITY)
        starts[0] = 0
        var count = 1
        var i = 0
        while (i < length) {
            val c = text[i]
            if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < length && text[i + 1] == '\n') {
                    i++
                }
                if (count == starts.size) {
                    starts = starts.copyOf(starts.size * 2)
                }
                starts[count++] = i + 1
            }
            i++
        }
        return if (count == starts.size) starts else starts.copyOf(count)
    }

    /**
     * Returns the length of the terminator at the end of [line], or `0` when there is none.
     */
    public fun terminatorLength(line: CharSequence): Int =
        when {
            line.endsWith("\r\n") -> 2
            line.endsWith('\n') || line.endsWith('\r') -> 1
            else -> 0
        }
}

/**
 * Pure conversions between the three LSP position encodings for the text of a single line.
 *
 * A line is the text of one line **without** its terminator. Character offsets count code units of
 * the given encoding: UTF-16 code units, UTF-8 bytes or Unicode code points (UTF-32).
 *
 * Policies:
 * - Offsets below zero are treated as zero; offsets past the end of the line are clamped to the line end.
 * - An offset that falls inside a code point (for example between the two UTF-16 halves of a surrogate
 *   pair, or inside a multi-byte UTF-8 sequence) snaps to the start of that code point.
 * - A lone surrogate counts as one code point and is encoded as the 3 byte UTF-8 replacement sequence.
 * - An unknown [PositionEncodingKind] is treated as UTF-16, the mandatory default.
 */
public object PositionEncodings {
    private const val UTF8_ONE_BYTE_LIMIT = 0x80
    private const val UTF8_TWO_BYTE_LIMIT = 0x800

    /**
     * Converts [character], expressed in [encoding], to a UTF-16 index into [line].
     */
    public fun toUtf16Index(
        line: String,
        character: Int,
        encoding: PositionEncodingKind,
    ): Int = toUtf16Index(line, 0, line.length, character, encoding)

    /**
     * Converts [character], expressed in [encoding], to a UTF-16 offset relative to [lineStart]
     * within the slice `text[lineStart, lineEnd)` (a single line without its terminator).
     *
     * @throws IllegalArgumentException if [lineStart] or [lineEnd] are out of bounds for [text].
     */
    public fun toUtf16Index(
        text: CharSequence,
        lineStart: Int,
        lineEnd: Int,
        character: Int,
        encoding: PositionEncodingKind,
    ): Int {
        requireSlice(text, lineStart, lineEnd)
        if (encoding != PositionEncodingKind.UTF8 && encoding != PositionEncodingKind.UTF32) {
            return snapUtf16Offset(text, lineStart, lineEnd, character)
        }
        if (character <= 0) return 0
        var i = lineStart
        var units = 0
        while (i < lineEnd && units < character) {
            val c = text[i]
            val isPair = c.isHighSurrogate() && i + 1 < lineEnd && text[i + 1].isLowSurrogate()
            val width = if (encoding == PositionEncodingKind.UTF32) 1 else utf8Width(c, isPair)
            if (units + width > character) break
            units += width
            i += if (isPair) 2 else 1
        }
        return i - lineStart
    }

    /**
     * Converts a UTF-16 [index] into [line] to a character offset in [encoding].
     */
    public fun fromUtf16Index(
        line: String,
        index: Int,
        encoding: PositionEncodingKind,
    ): Int = fromUtf16Index(line, 0, line.length, index, encoding)

    /**
     * Converts a UTF-16 [index] relative to [lineStart] within the slice `text[lineStart, lineEnd)`
     * (a single line without its terminator) to a character offset in [encoding].
     *
     * @throws IllegalArgumentException if [lineStart] or [lineEnd] are out of bounds for [text].
     */
    public fun fromUtf16Index(
        text: CharSequence,
        lineStart: Int,
        lineEnd: Int,
        index: Int,
        encoding: PositionEncodingKind,
    ): Int {
        requireSlice(text, lineStart, lineEnd)
        if (encoding != PositionEncodingKind.UTF8 && encoding != PositionEncodingKind.UTF32) {
            return snapUtf16Offset(text, lineStart, lineEnd, index)
        }
        val limit = lineStart + index.coerceIn(0, lineEnd - lineStart)
        var i = lineStart
        var units = 0
        while (i < limit) {
            val c = text[i]
            val isPair = c.isHighSurrogate() && i + 1 < lineEnd && text[i + 1].isLowSurrogate()
            val length = if (isPair) 2 else 1
            if (i + length > limit) break
            units += if (encoding == PositionEncodingKind.UTF32) 1 else utf8Width(c, isPair)
            i += length
        }
        return units
    }

    /**
     * Converts [character] on [line] from encoding [from] to encoding [to].
     */
    public fun convert(
        line: String,
        character: Int,
        from: PositionEncodingKind,
        to: PositionEncodingKind,
    ): Int = fromUtf16Index(line, toUtf16Index(line, character, from), to)

    /**
     * Length of [line] in [encoding] units.
     */
    public fun lineLength(
        line: String,
        encoding: PositionEncodingKind,
    ): Int = fromUtf16Index(line, line.length, encoding)

    private fun requireSlice(
        text: CharSequence,
        lineStart: Int,
        lineEnd: Int,
    ) {
        require(lineStart >= 0 && lineEnd >= lineStart && lineEnd <= text.length) {
            "Invalid slice [$lineStart, $lineEnd) for text of length ${text.length}"
        }
    }

    private fun snapUtf16Offset(
        text: CharSequence,
        lineStart: Int,
        lineEnd: Int,
        offset: Int,
    ): Int {
        if (offset <= 0) return 0
        val lineLength = lineEnd - lineStart
        if (offset >= lineLength) return lineLength
        return if (text[lineStart + offset].isLowSurrogate() && text[lineStart + offset - 1].isHighSurrogate()) {
            offset - 1
        } else {
            offset
        }
    }

    private fun utf8Width(
        char: Char,
        isSurrogatePair: Boolean,
    ): Int =
        when {
            isSurrogatePair -> 4
            char.code < UTF8_ONE_BYTE_LIMIT -> 1
            char.code < UTF8_TWO_BYTE_LIMIT -> 2
            else -> 3
        }
}
