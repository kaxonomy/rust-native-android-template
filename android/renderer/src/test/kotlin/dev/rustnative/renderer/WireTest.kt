package dev.rustnative.renderer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WireTest {
    private val text = "Café 😀"
    private val snapshot = bytes(0, 0x80, 0xff)
    private val environment =
        Environment("Café 😀", "/tmp/rnat", "en-US", true, false, true, "1.0", "core", "app://x")

    @Test
    fun encodesSharedRequests() {
        val mount = Request(300, 0, 129, Body.Mount(environment, snapshot))
        val batch =
            batch(
                    Event.Tap(300),
                    Event.Edit(300, text),
                    Event.Back,
                    Event.Foreground(false),
                    Event.Link("app://x"),
                )
                .copy(epoch = 300, base = 1, serial = 130)

        assertArrayEquals(fixture("mount"), Wire.encode(mount))
        assertArrayEquals(fixture("batch"), Wire.encode(batch))
    }

    @Test
    fun decodesSharedFrame() {
        val frame = Wire.decode(fixture("frame"))

        assertEquals(300, frame.epoch)
        assertEquals(0, frame.base)
        assertEquals(1, frame.revision)
        assertEquals(129, frame.serial)
        assertTrue(frame.canGoBack)
        assertArrayEquals(snapshot, frame.snapshot)
        assertEquals(
            listOf(
                Op.CreateView(1, Kind.Screen),
                Op.CreateView(300, Kind.TextField),
                Op.InsertChild(1, 300, 0),
                Op.UpdateText(300, text),
                Op.SetLabel(300, "入力"),
                Op.ReplaceScreen(1),
            ),
            frame.operations,
        )
    }

    @Test
    fun decodesOnlyCompleteKnownErrorPackets() {
        for (code in 1..5) {
            assertEquals(code, bridgeError { Wire.decode(packet(2, code)) })
        }
        for (invalid in listOf(packet(2), packet(2, 0), packet(2, 6), packet(2, 3, 0))) {
            assertEquals(1, bridgeError { Wire.decode(invalid) })
        }
    }

    @Test
    fun rejectsMalformedFrames() {
        val cases =
            listOf(
                "short header" to bytes(0x52, 0x4e),
                "wrong version" to bytes(0x52, 0x4e, 2, 1),
                "request in response" to packet(0),
                "unknown packet" to packet(3),
                "trailing byte" to frameWithOperations(0, 0),
                "invalid boolean" to packet(1, 1, 0, 1, 1, 2, 0, 0),
                "zero epoch" to packet(1, 0, 0, 1, 1, 0, 0, 0),
                "zero revision" to packet(1, 1, 0, 0, 1, 0, 0, 0),
                "zero serial" to packet(1, 1, 0, 1, 0, 0, 0, 0),
                "overlong epoch" to packet(1, 0x81, 0, 0, 1, 1, 0, 0, 0),
                "overflowing epoch" to packet(1, 0xff, 0xff, 0xff, 0xff, 0x08, 0, 1, 1, 0, 0, 0),
                "unterminated epoch" to packet(1, 0x80, 0x80, 0x80, 0x80, 0x80),
                "truncated snapshot" to packet(1, 1, 0, 1, 1, 0, 2, 0),
                "truncated operations" to frameWithOperations(1),
                "unknown operation" to frameWithOperations(1, 5),
                "unknown kind" to frameWithOperations(1, 0, 1, 6),
                "zero view ID" to frameWithOperations(1, 4, 0),
            )
        for ((description, payload) in cases) {
            assertEquals(description, 1, bridgeError { Wire.decode(payload) })
        }
    }

    @Test
    fun validatesUtf8AndByteLimits() {
        val textAtLimit = "😀".repeat(2048)
        val payload = textAtLimit.encodeToByteArray()
        assertEquals(
            listOf(Op.UpdateText(1, textAtLimit)),
            Wire.decode(frameWithOperations(1, 2, 1, 0x80, 0x40) + payload).operations,
        )
        Wire.encode(batch(Event.Edit(1, textAtLimit)))

        assertEquals(1, bridgeError { Wire.encode(batch(Event.Edit(1, textAtLimit + "a"))) })
        assertEquals(1, bridgeError { Wire.encode(batch(Event.Edit(1, "\ud800"))) })
        val cases =
            listOf(
                frameWithOperations(1, 2, 1, 0x81, 0x40) + payload + bytes(0x61),
                frameWithOperations(1, 2, 1, 2, 0xc0, 0xaf),
                frameWithOperations(1, 2, 1, 3, 0xed, 0xa0, 0x80),
                frameWithOperations(1, 3, 1, 2, 0xf0, 0x9f),
            )
        for (invalid in cases) assertEquals(1, bridgeError { Wire.decode(invalid) })
    }

    @Test
    fun validatesRequestFields() {
        val request = batch(Event.Back)
        val cases =
            listOf(
                request.copy(epoch = 0),
                request.copy(base = -1),
                request.copy(serial = 0),
                batch(Event.Tap(0)),
                batch(Event.Edit(-1, "")),
                request.copy(body = Body.Mount(environment, ByteArray(48 * 1024 + 1))),
                request.copy(body = Body.Batch(List(65) { Event.Back })),
            )
        for (invalid in cases) assertEquals(1, bridgeError { Wire.encode(invalid) })

        Wire.encode(request.copy(body = Body.Mount(environment, ByteArray(48 * 1024))))
        Wire.encode(request.copy(body = Body.Batch(List(64) { Event.Back })))
    }

    @Test
    fun acceptsLargestNonnegativeInt() {
        val largest = bytes(0xff, 0xff, 0xff, 0xff, 0x07)
        val request = Request(Int.MAX_VALUE, 0, 1, Body.Batch(listOf(Event.Tap(Int.MAX_VALUE))))
        assertArrayEquals(
            packet(0) + largest + bytes(0, 1, 1, 1, 0) + largest,
            Wire.encode(request),
        )

        val frame = Wire.decode(packet(1) + largest + bytes(0, 1, 1, 0, 0, 1, 4) + largest)
        assertEquals(Int.MAX_VALUE, frame.epoch)
        assertEquals(listOf(Op.ReplaceScreen(Int.MAX_VALUE)), frame.operations)
    }

    @Test
    fun validatesFrameFieldLimits() {
        val snapshot = ByteArray(48 * 1024)
        val frameHeader = packet(1, 1, 0, 1, 1, 0)
        assertArrayEquals(
            snapshot,
            Wire.decode(frameHeader + bytes(0x80, 0x80, 0x03) + snapshot + bytes(0)).snapshot,
        )
        assertEquals(
            1,
            bridgeError {
                Wire.decode(frameHeader + bytes(0x81, 0x80, 0x03) + snapshot + bytes(0, 0))
            },
        )

        val operations = ByteArray(4096 * 2) { if (it % 2 == 0) 4 else 1 }
        assertEquals(
            4096,
            Wire.decode(frameWithOperations(0x80, 0x20) + operations).operations.size,
        )
        assertEquals(
            1,
            bridgeError { Wire.decode(frameWithOperations(0x81, 0x20) + operations + bytes(4, 1)) },
        )
    }

    @Test
    fun validatesAggregatePacketSizes() {
        val events = List(15) { Event.Link("a".repeat(8192)) }
        val request = batch().copy(body = Body.Batch(events + Event.Link("a".repeat(8135))))
        assertEquals(128 * 1024, Wire.encode(request).size)
        val oversized = request.copy(body = Body.Batch(events + Event.Link("a".repeat(8136))))
        assertEquals(1, bridgeError { Wire.encode(oversized) })

        fun textOperation(length: Int): ByteArray =
            bytes(2, 1, (length and 0x7f) or 0x80, length shr 7) + ByteArray(length) { 0x61 }

        val fullOperation = textOperation(8192)
        val fullOperations =
            ByteArray(15 * fullOperation.size) { fullOperation[it % fullOperation.size] }
        val framePrefix = frameWithOperations(16) + fullOperations
        val exactFrame = framePrefix + textOperation(8117)
        assertEquals(128 * 1024, exactFrame.size)
        assertEquals(16, Wire.decode(exactFrame).operations.size)
        assertEquals(1, bridgeError { Wire.decode(framePrefix + textOperation(8118)) })
    }

    private fun batch(vararg events: Event): Request = Request(1, 0, 1, Body.Batch(events.toList()))

    private fun frameWithOperations(vararg contents: Int): ByteArray =
        packet(1, 1, 0, 1, 1, 0, 0) + bytes(*contents)

    private fun packet(type: Int, vararg contents: Int): ByteArray =
        bytes(0x52, 0x4e, 1, type) + bytes(*contents)

    private fun bytes(vararg values: Int): ByteArray =
        ByteArray(values.size) { values[it].toByte() }

    private fun fixture(name: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/$name.bin")) {
                "Missing wire fixture $name.bin"
            }
            .use { it.readBytes() }

    private fun bridgeError(action: () -> Unit): Int =
        assertThrows(BridgeException::class.java) { action() }.code
}
