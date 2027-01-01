package io.lsp4k.protocol

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class PositionEncodingTest {
    private val u8 = PositionEncodingKind.UTF8
    private val u16 = PositionEncodingKind.UTF16
    private val u32 = PositionEncodingKind.UTF32

    // a e-acute euro G-clef(surrogate pair) CJK b
    private val line = "aé€𝄞中b"

    @Test
    fun `utf16 index equals character for utf16`() {
        for (i in listOf(0, 1, 2, 3, 5, 6, 7)) {
            PositionEncodings.toUtf16Index(line, i, u16) shouldBe i
            PositionEncodings.fromUtf16Index(line, i, u16) shouldBe i
        }
    }

    @Test
    fun `utf8 byte offsets map to utf16 indices`() {
        val pairs = listOf(0 to 0, 1 to 1, 3 to 2, 6 to 3, 10 to 5, 13 to 6, 14 to 7)
        for ((bytes, utf16) in pairs) {
            PositionEncodings.toUtf16Index(line, bytes, u8) shouldBe utf16
            PositionEncodings.fromUtf16Index(line, utf16, u8) shouldBe bytes
        }
    }

    @Test
    fun `utf32 code point offsets map to utf16 indices`() {
        val pairs = listOf(0 to 0, 1 to 1, 2 to 2, 3 to 3, 4 to 5, 5 to 6, 6 to 7)
        for ((points, utf16) in pairs) {
            PositionEncodings.toUtf16Index(line, points, u32) shouldBe utf16
            PositionEncodings.fromUtf16Index(line, utf16, u32) shouldBe points
        }
    }

    @Test
    fun `convert between all encodings`() {
        PositionEncodings.convert(line, 6, u8, u16) shouldBe 3
        PositionEncodings.convert(line, 3, u16, u8) shouldBe 6
        PositionEncodings.convert(line, 5, u16, u32) shouldBe 4
        PositionEncodings.convert(line, 4, u32, u8) shouldBe 10
        PositionEncodings.convert(line, 14, u8, u32) shouldBe 6
    }

    @Test
    fun `line length per encoding`() {
        PositionEncodings.lineLength(line, u16) shouldBe 7
        PositionEncodings.lineLength(line, u8) shouldBe 14
        PositionEncodings.lineLength(line, u32) shouldBe 6
    }

    @Test
    fun `offsets past the end clamp and negatives become zero`() {
        PositionEncodings.toUtf16Index(line, 99, u16) shouldBe 7
        PositionEncodings.toUtf16Index(line, 99, u8) shouldBe 7
        PositionEncodings.toUtf16Index(line, -4, u32) shouldBe 0
        PositionEncodings.fromUtf16Index(line, 99, u8) shouldBe 14
        PositionEncodings.fromUtf16Index(line, -1, u8) shouldBe 0
    }

    @Test
    fun `offset inside a code point snaps to its start`() {
        // utf16 index 4 is between the surrogate halves
        PositionEncodings.fromUtf16Index(line, 4, u8) shouldBe 6
        PositionEncodings.fromUtf16Index(line, 4, u32) shouldBe 3
        // utf8 byte 8 is inside the 4 byte G-clef, utf16 character 4 as well
        PositionEncodings.toUtf16Index(line, 8, u8) shouldBe 3
        PositionEncodings.toUtf16Index(line, 4, u16) shouldBe 3
        // utf8 byte 2 is inside the euro sign
        PositionEncodings.toUtf16Index(line, 2, u8) shouldBe 1
    }

    @Test
    fun `lone surrogates count as one code point`() {
        val broken = "\uD834x\uDD1E"
        PositionEncodings.lineLength(broken, u32) shouldBe 3
        PositionEncodings.lineLength(broken, u16) shouldBe 3
        PositionEncodings.lineLength(broken, u8) shouldBe 7
    }

    @Test
    fun `empty line`() {
        PositionEncodings.toUtf16Index("", 3, u8) shouldBe 0
        PositionEncodings.lineLength("", u32) shouldBe 0
    }

    @Test
    fun `unknown encoding behaves like utf16`() {
        val custom = PositionEncodingKind("x-custom")
        PositionEncodings.lineLength(line, custom) shouldBe 7
    }

    @Test
    fun `line starts handle lf crlf and lone cr`() {
        LineEndings.lineStarts("a\nb\r\nc\rd").toList() shouldBe listOf(0, 2, 5, 7)
    }

    @Test
    fun `line starts with trailing terminators add an empty last line`() {
        LineEndings.lineStarts("a\n").toList() shouldBe listOf(0, 2)
        LineEndings.lineStarts("a\r\n").toList() shouldBe listOf(0, 3)
        LineEndings.lineStarts("a\r").toList() shouldBe listOf(0, 2)
        LineEndings.lineStarts("").toList() shouldBe listOf(0)
    }

    @Test
    fun `consecutive carriage returns are separate terminators`() {
        LineEndings.lineStarts("a\r\rb").toList() shouldBe listOf(0, 2, 3)
        LineEndings.lineStarts("\n\r\n").toList() shouldBe listOf(0, 1, 3)
    }

    @Test
    fun `terminator length`() {
        LineEndings.terminatorLength("a\r\n") shouldBe 2
        LineEndings.terminatorLength("a\n") shouldBe 1
        LineEndings.terminatorLength("a\r") shouldBe 1
        LineEndings.terminatorLength("a") shouldBe 0
        LineEndings.terminatorLength("") shouldBe 0
    }

    @Test
    fun `utf16 fast path matches reference scan across surrogates and edge cases`() {
        val custom = PositionEncodingKind("x-custom")
        val samples =
            listOf(
                "",
                "a",
                "hello world",
                "aé€中b",
                "😀",
                "😀a",
                "a😀",
                "a😀b",
                "😀😀𝄞",
                line,
                "\uD83D",
                "\uDE00",
                "\uD83Da",
                "a\uDE00",
                "\uDE00\uD83D",
                "\uD83D\uD83D\uDE00",
                "\uD83D\uDE00\uDE00",
                "\uD834x\uDD1E",
            )
        val encodings = listOf(u16, u8, u32, custom)
        for (sample in samples) {
            for (encoding in encodings) {
                for (offset in -2..(sample.length * 4 + 2)) {
                    PositionEncodings.toUtf16Index(sample, offset, encoding) shouldBe
                        referenceToUtf16Index(sample, offset, encoding)
                    PositionEncodings.fromUtf16Index(sample, offset, encoding) shouldBe
                        referenceFromUtf16Index(sample, offset, encoding)
                }
            }
        }
    }

    @Test
    fun `slice overloads match string overloads inside multiline text`() {
        val document = "prefix\n$line\r\n😀mid😀\r\uD83Da\uDE00\n"
        val starts = LineEndings.lineStarts(document)
        val encodings = listOf(u16, u8, u32, PositionEncodingKind("x-custom"))
        val charSeq = StringBuilder(document)

        for (lineIndex in starts.indices) {
            val start = starts[lineIndex]
            val rawEnd = if (lineIndex + 1 < starts.size) starts[lineIndex + 1] else document.length
            val sliceText = document.substring(start, rawEnd)
            val end = rawEnd - LineEndings.terminatorLength(sliceText)
            val expectedLine = document.substring(start, end)

            for (encoding in encodings) {
                for (offset in -2..(expectedLine.length * 4 + 2)) {
                    PositionEncodings.toUtf16Index(charSeq, start, end, offset, encoding) shouldBe
                        PositionEncodings.toUtf16Index(expectedLine, offset, encoding)
                    PositionEncodings.fromUtf16Index(charSeq, start, end, offset, encoding) shouldBe
                        PositionEncodings.fromUtf16Index(expectedLine, offset, encoding)
                }
            }
        }
    }

    @Test
    fun `slice overloads never read across slice boundaries`() {
        // Slice splits a surrogate pair in the surrounding string: "a" + high | low + "b"
        val surrounding = "a\uD83D\uDE00b"
        val encodings = listOf(u16, u8, u32)
        for (encoding in encodings) {
            // Left slice [0, 2) is "a\uD83D" (ends with lone high surrogate)
            for (offset in -1..10) {
                PositionEncodings.toUtf16Index(surrounding, 0, 2, offset, encoding) shouldBe
                    PositionEncodings.toUtf16Index("a\uD83D", offset, encoding)
                PositionEncodings.fromUtf16Index(surrounding, 0, 2, offset, encoding) shouldBe
                    PositionEncodings.fromUtf16Index("a\uD83D", offset, encoding)
            }
            // Right slice [2, 4) is "\uDE00b" (starts with lone low surrogate)
            for (offset in -1..10) {
                PositionEncodings.toUtf16Index(surrounding, 2, 4, offset, encoding) shouldBe
                    PositionEncodings.toUtf16Index("\uDE00b", offset, encoding)
                PositionEncodings.fromUtf16Index(surrounding, 2, 4, offset, encoding) shouldBe
                    PositionEncodings.fromUtf16Index("\uDE00b", offset, encoding)
            }
        }
    }

    @Test
    fun `slice overloads reject out of bounds indices`() {
        shouldThrow<IllegalArgumentException> {
            PositionEncodings.toUtf16Index("abc", -1, 2, 0, u16)
        }
        shouldThrow<IllegalArgumentException> {
            PositionEncodings.toUtf16Index("abc", 2, 1, 0, u16)
        }
        shouldThrow<IllegalArgumentException> {
            PositionEncodings.toUtf16Index("abc", 0, 4, 0, u16)
        }
        shouldThrow<IllegalArgumentException> {
            PositionEncodings.fromUtf16Index("abc", -1, 2, 0, u8)
        }
        shouldThrow<IllegalArgumentException> {
            PositionEncodings.fromUtf16Index("abc", 3, 2, 0, u8)
        }
        shouldThrow<IllegalArgumentException> {
            PositionEncodings.fromUtf16Index("abc", 0, 4, 0, u32)
        }
    }

    @Test
    fun `line starts grows primitive buffer past initial capacity`() {
        // Exact initial capacity boundary (16 lines = 15 terminators)
        val sixteenLines = (0 until 15).joinToString(separator = "\n", postfix = "\n") { "x" }
        LineEndings.lineStarts(sixteenLines).toList() shouldBe List(16) { it * 2 }

        // Large document exceeding 1000 lines with mixed lf crlf and lone cr terminators
        val builder = StringBuilder()
        val expected = mutableListOf(0)
        val lineTotal = 1500
        for (i in 0 until lineTotal) {
            builder.append("line")
            builder.append(i)
            val terminator =
                when (i % 3) {
                    0 -> "\n"
                    1 -> "\r\n"
                    else -> "\r"
                }
            builder.append(terminator)
            expected.add(builder.length)
        }
        LineEndings.lineStarts(builder).toList() shouldBe expected
    }

    private fun referenceToUtf16Index(
        text: String,
        character: Int,
        encoding: PositionEncodingKind,
    ): Int {
        var index = 0
        var units = 0
        while (index < text.length && units < character) {
            val len = referenceCodePointLength(text, index)
            val width = referenceUnitWidth(referenceCodePoint(text, index, len), encoding)
            if (units + width > character) break
            units += width
            index += len
        }
        return index
    }

    private fun referenceFromUtf16Index(
        text: String,
        index: Int,
        encoding: PositionEncodingKind,
    ): Int {
        val limit = index.coerceIn(0, text.length)
        var i = 0
        var units = 0
        while (i < limit) {
            val len = referenceCodePointLength(text, i)
            if (i + len > limit) break
            units += referenceUnitWidth(referenceCodePoint(text, i, len), encoding)
            i += len
        }
        return units
    }

    private fun referenceCodePointLength(
        text: String,
        index: Int,
    ): Int = if (text[index].isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate()) 2 else 1

    private fun referenceCodePoint(
        text: String,
        index: Int,
        len: Int,
    ): Int =
        if (len == 2) {
            0x10000 + ((text[index].code - 0xD800) shl 10) + (text[index + 1].code - 0xDC00)
        } else {
            text[index].code
        }

    private fun referenceUnitWidth(
        codePoint: Int,
        encoding: PositionEncodingKind,
    ): Int =
        when (encoding) {
            PositionEncodingKind.UTF32 -> 1
            PositionEncodingKind.UTF8 ->
                when {
                    codePoint < 0x80 -> 1
                    codePoint < 0x800 -> 2
                    codePoint < 0x10000 -> 3
                    else -> 4
                }
            else -> if (codePoint >= 0x10000) 2 else 1
        }
}
