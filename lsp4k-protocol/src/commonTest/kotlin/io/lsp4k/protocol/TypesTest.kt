package io.lsp4k.protocol

import io.kotest.matchers.shouldBe
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test

class TypesTest {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }

    @Test
    fun `Position serialization roundtrip`() {
        val position = Position(line = 10, character = 5)
        val encoded = json.encodeToString(position)
        val decoded = json.decodeFromString<Position>(encoded)
        decoded shouldBe position
    }

    @Test
    fun `Range serialization roundtrip`() {
        val range =
            Range(
                start = Position(0, 0),
                end = Position(10, 20),
            )
        val encoded = json.encodeToString(range)
        val decoded = json.decodeFromString<Range>(encoded)
        decoded shouldBe range
    }

    @Test
    fun `Location serialization roundtrip`() {
        val location =
            Location(
                uri = "file:///path/to/file.kt",
                range = Range(Position(1, 0), Position(1, 10)),
            )
        val encoded = json.encodeToString(location)
        val decoded = json.decodeFromString<Location>(encoded)
        decoded shouldBe location
    }

    @Test
    fun `Position comparison`() {
        val p1 = Position(1, 5)
        val p2 = Position(1, 10)
        val p3 = Position(2, 0)

        (p1 < p2) shouldBe true
        (p2 < p3) shouldBe true
        (p1 < p3) shouldBe true
    }

    @Test
    fun `Range contains position`() {
        val range = Range(Position(1, 0), Position(3, 0))

        range.contains(Position(0, 0)) shouldBe false
        range.contains(Position(1, 0)) shouldBe true
        range.contains(Position(2, 5)) shouldBe true
        range.contains(Position(3, 0)) shouldBe false
    }

    @Test
    fun `Range contains position with in operator`() {
        val range = Range(Position(1, 2), Position(3, 4))

        (Position(1, 1) in range) shouldBe false
        (Position(1, 2) in range) shouldBe true
        (Position(2, 0) in range) shouldBe true
        (Position(3, 3) in range) shouldBe true
        (Position(3, 4) in range) shouldBe false
        (Position(3, 5) in range) shouldBe false

        val empty = Range(Position(2, 5), Position(2, 5))
        (Position(2, 5) in empty) shouldBe false

        val inverted = Range(Position(3, 0), Position(1, 0))
        (Position(2, 0) in inverted) shouldBe false
    }

    @Test
    fun `Range containsInclusive position`() {
        val range = Range(Position(1, 2), Position(3, 4))

        range.containsInclusive(Position(1, 1)) shouldBe false
        range.containsInclusive(Position(1, 2)) shouldBe true
        range.containsInclusive(Position(2, 0)) shouldBe true
        range.containsInclusive(Position(3, 4)) shouldBe true
        range.containsInclusive(Position(3, 5)) shouldBe false

        val empty = Range(Position(2, 5), Position(2, 5))
        empty.containsInclusive(Position(2, 5)) shouldBe true
        empty.containsInclusive(Position(2, 4)) shouldBe false
        empty.containsInclusive(Position(2, 6)) shouldBe false

        val inverted = Range(Position(3, 0), Position(1, 0))
        inverted.containsInclusive(Position(2, 0)) shouldBe false
    }

    @Test
    fun `Range contains range with in operator`() {
        val outer = Range(Position(1, 0), Position(5, 10))

        (outer in outer) shouldBe true
        (Range(Position(2, 0), Position(4, 5)) in outer) shouldBe true
        (Range(Position(1, 0), Position(1, 0)) in outer) shouldBe true
        (Range(Position(3, 0), Position(3, 0)) in outer) shouldBe true
        (Range(Position(5, 10), Position(5, 10)) in outer) shouldBe true

        (Range(Position(0, 5), Position(0, 5)) in outer) shouldBe false
        (Range(Position(6, 0), Position(6, 0)) in outer) shouldBe false
        (Range(Position(0, 5), Position(3, 0)) in outer) shouldBe false
        (Range(Position(3, 0), Position(6, 0)) in outer) shouldBe false
        (Range(Position(6, 0), Position(7, 0)) in outer) shouldBe false
        (outer in Range(Position(2, 0), Position(4, 5))) shouldBe false

        val inverted = Range(Position(4, 0), Position(2, 0))
        val moreInverted = Range(Position(5, 0), Position(1, 0))
        (inverted in outer) shouldBe false
        (outer in inverted) shouldBe false
        (inverted in inverted) shouldBe false
        (moreInverted in inverted) shouldBe false
    }

    @Test
    fun `Range isEmpty`() {
        Range.ZERO.isEmpty() shouldBe true
        Range(Position(2, 3), Position(2, 3)).isEmpty() shouldBe true
        Range(Position(2, 3), Position(2, 4)).isEmpty() shouldBe false
        Range(Position(2, 4), Position(2, 3)).isEmpty() shouldBe false
    }

    @Test
    fun `Range isValid`() {
        Range(Position(1, 0), Position(3, 5)).isValid() shouldBe true
        Range(Position(2, 3), Position(2, 3)).isValid() shouldBe true
        Range.ZERO.isValid() shouldBe true
        Range(Position(3, 0), Position(1, 0)).isValid() shouldBe false
        Range(Position(2, 5), Position(2, 4)).isValid() shouldBe false
    }

    @Test
    fun `Range intersects and overlap for overlapping ranges`() {
        val a = Range(Position(1, 0), Position(3, 5))
        val b = Range(Position(2, 2), Position(4, 0))
        val expected = Range(Position(2, 2), Position(3, 5))

        a.intersects(b) shouldBe true
        b.intersects(a) shouldBe true
        a.overlap(b) shouldBe expected
        b.overlap(a) shouldBe expected
    }

    @Test
    fun `Range intersects and overlap for nested ranges`() {
        val outer = Range(Position(1, 0), Position(5, 0))
        val inner = Range(Position(2, 3), Position(4, 1))

        outer.intersects(inner) shouldBe true
        inner.intersects(outer) shouldBe true
        outer.overlap(inner) shouldBe inner
        inner.overlap(outer) shouldBe inner

        outer.intersects(outer) shouldBe true
        outer.overlap(outer) shouldBe outer
    }

    @Test
    fun `Range intersects and overlap for touching boundary`() {
        val left = Range(Position(0, 0), Position(0, 5))
        val right = Range(Position(0, 5), Position(0, 10))
        val boundary = Range(Position(0, 5), Position(0, 5))

        left.intersects(right) shouldBe true
        right.intersects(left) shouldBe true
        left.overlap(right) shouldBe boundary
        right.overlap(left) shouldBe boundary
    }

    @Test
    fun `Range intersects and overlap for empty ranges`() {
        val span = Range(Position(0, 0), Position(0, 10))
        val atStart = Range(Position(0, 0), Position(0, 0))
        val inside = Range(Position(0, 5), Position(0, 5))
        val atEnd = Range(Position(0, 10), Position(0, 10))
        val before = Range(Position(0, 0), Position(0, 0))
        val shifted = Range(Position(0, 2), Position(0, 10))
        val after = Range(Position(0, 11), Position(0, 11))

        span.intersects(atStart) shouldBe true
        atStart.intersects(span) shouldBe true
        span.overlap(atStart) shouldBe atStart
        atStart.overlap(span) shouldBe atStart

        span.intersects(inside) shouldBe true
        inside.intersects(span) shouldBe true
        span.overlap(inside) shouldBe inside
        inside.overlap(span) shouldBe inside

        span.intersects(atEnd) shouldBe true
        atEnd.intersects(span) shouldBe true
        span.overlap(atEnd) shouldBe atEnd
        atEnd.overlap(span) shouldBe atEnd

        inside.intersects(inside) shouldBe true
        inside.overlap(inside) shouldBe inside

        shifted.intersects(before) shouldBe false
        before.intersects(shifted) shouldBe false
        shifted.overlap(before) shouldBe null
        before.overlap(shifted) shouldBe null

        span.intersects(after) shouldBe false
        after.intersects(span) shouldBe false
        span.overlap(after) shouldBe null
        after.overlap(span) shouldBe null
    }

    @Test
    fun `Range intersects and overlap for disjoint ranges`() {
        val first = Range(Position(0, 0), Position(0, 5))
        val second = Range(Position(0, 6), Position(0, 10))

        first.intersects(second) shouldBe false
        second.intersects(first) shouldBe false
        first.overlap(second) shouldBe null
        second.overlap(first) shouldBe null
    }

    @Test
    fun `Range intersects and overlap for inverted ranges`() {
        val valid = Range(Position(0, 0), Position(0, 20))
        val inverted = Range(Position(0, 10), Position(0, 5))

        valid.intersects(inverted) shouldBe false
        inverted.intersects(valid) shouldBe false
        valid.overlap(inverted) shouldBe null
        inverted.overlap(valid) shouldBe null
        inverted.intersects(inverted) shouldBe false
        inverted.overlap(inverted) shouldBe null
    }

    @Test
    fun `Range union`() {
        val a = Range(Position(1, 0), Position(2, 5))
        val b = Range(Position(4, 0), Position(5, 3))
        val overlapping = Range(Position(2, 0), Position(3, 8))
        val nested = Range(Position(1, 2), Position(2, 1))
        val emptyInside = Range(Position(1, 5), Position(1, 5))
        val emptyOutside = Range(Position(3, 0), Position(3, 0))

        a.union(b) shouldBe Range(Position(1, 0), Position(5, 3))
        b.union(a) shouldBe Range(Position(1, 0), Position(5, 3))

        a.union(overlapping) shouldBe Range(Position(1, 0), Position(3, 8))
        overlapping.union(a) shouldBe Range(Position(1, 0), Position(3, 8))

        a.union(nested) shouldBe a
        nested.union(a) shouldBe a

        a.union(emptyInside) shouldBe a
        emptyInside.union(a) shouldBe a

        a.union(emptyOutside) shouldBe Range(Position(1, 0), Position(3, 0))
        emptyOutside.union(a) shouldBe Range(Position(1, 0), Position(3, 0))

        a.union(a) shouldBe a
    }

    @Test
    fun `TextDocumentIdentifier serialization`() {
        val doc = TextDocumentIdentifier(uri = "file:///test.kt")
        val encoded = json.encodeToString(doc)
        encoded shouldBe """{"uri":"file:///test.kt"}"""
    }

    @Test
    fun `CompletionItem serialization with optional fields`() {
        val item =
            CompletionItem(
                label = "myFunction",
                kind = CompletionItemKind.Function,
                detail = "fun myFunction(): Unit",
            )
        val encoded = json.encodeToString(item)
        val decoded = json.decodeFromString<CompletionItem>(encoded)
        decoded.label shouldBe "myFunction"
        decoded.kind shouldBe CompletionItemKind.Function
        decoded.detail shouldBe "fun myFunction(): Unit"
    }
}
