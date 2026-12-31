package dev.rustnative.renderer

import dev.rustnative.platform.Failure
import dev.rustnative.platform.Outcome
import dev.rustnative.platform.Service
import dev.rustnative.platform.ServiceCall
import dev.rustnative.platform.ServiceReply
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
    fun encodesAdditionalEvents() {
        val request = batch(Event.Toggle(300, true), Event.Select(1, 0), Event.Dismiss(1))

        assertArrayEquals(
            packet(0, 1, 0, 1, 1, 3, 5, 0xac, 2, 1, 6, 1, 0, 7, 1),
            Wire.encode(request),
        )
    }

    @Test
    fun encodesAppearanceWithRgbAccentsOrZero() {
        val request = batch(Event.Appearance(0xffffff, 0), Event.Appearance(0, 0x123456))

        assertArrayEquals(
            packet(0, 1, 0, 1, 1, 2, 8, 0xff, 0xff, 0xff, 7, 0, 8, 0, 0xd6, 0xe8, 0x48),
            Wire.encode(request),
        )
        for (invalid in listOf(Event.Appearance(-1, 0), Event.Appearance(0, 0x1000000))) {
            assertEquals(1, bridgeError { Wire.encode(batch(invalid)) })
        }
    }

    @Test
    fun encodesPlatformOutcomesInOrdinalOrder() {
        val outcomes =
            listOf(
                Outcome.Done,
                Outcome.Flag(true),
                Outcome.Text("水"),
                Outcome.Bytes(bytes(0, 0x80, 0xff)),
                Outcome.Failed(Failure.Unavailable),
            )
        val events = outcomes.map { Event.Platform(ServiceReply(Int.MAX_VALUE, it)) }
        val ticket = bytes(9, 0xff, 0xff, 0xff, 0xff, 7)
        val expected =
            packet(0, 1, 0, 1, 1, 5) +
                ticket +
                bytes(0) +
                ticket +
                bytes(1, 1) +
                ticket +
                bytes(2, 3, 0xe6, 0xb0, 0xb4) +
                ticket +
                bytes(3, 3, 0, 0x80, 0xff) +
                ticket +
                bytes(4, 7)

        assertArrayEquals(expected, Wire.encode(Request(1, 0, 1, Body.Batch(events))))
    }

    @Test
    fun decodesPlatformCallsInOrdinalOrder() {
        val services =
            listOf(
                bytes(0, 1, 0x70) to Service.Permission("p"),
                bytes(1, 1, 0x61, 1, 0x62) to Service.Notify("a", "b"),
                bytes(2, 1, 0x63) to Service.Clipboard("c"),
                bytes(3) to Service.Haptic,
                bytes(4, 1, 0x6d) to Service.PickFile("m"),
                bytes(5, 1, 0x64) to Service.Camera("d"),
                bytes(6, 3, 0xe6, 0xb0, 0xb4) to Service.Share("水"),
                bytes(7, 1, 0x75) to Service.OpenUrl("u"),
                bytes(8, 1) to Service.Keyboard(true),
                bytes(9, 0) to Service.SystemBars(false),
                bytes(10) to Service.DeviceInfo,
                bytes(11) to Service.Connectivity,
                bytes(12, 1, 0x6a) to Service.Background("j"),
                bytes(14, 1, 0x67) to Service.SecureGet("g"),
                bytes(15, 1, 0x64) to Service.SecureDelete("d"),
            )
        val prefix = frameWithOperations(1, 16, 0xff, 0xff, 0xff, 0xff, 7)
        for ((encoded, service) in services) {
            assertEquals(
                listOf(Op.Platform(ServiceCall(Int.MAX_VALUE, service))),
                Wire.decode(prefix + encoded).operations,
            )
        }
    }

    @Test
    fun validatesPlatformBinaryLimits() {
        val secret = ByteArray(8192) { it.toByte() }
        val put = frameWithOperations(1, 16, 0xac, 2, 13, 1, 0x6b, 0x80, 0x40) + secret
        val call = (Wire.decode(put).operations.single() as Op.Platform).call
        val service = call.service as Service.SecurePut
        assertEquals(300, call.ticket)
        assertEquals("k", service.key)
        assertArrayEquals(secret, service.value)

        val result = batch(Event.Platform(ServiceReply(300, Outcome.Bytes(secret))))
        assertArrayEquals(
            packet(0, 1, 0, 1, 1, 1, 9, 0xac, 2, 3, 0x80, 0x40) + secret,
            Wire.encode(result),
        )
        val oversized = secret.copyOf(8193)
        val oversizedCall = frameWithOperations(1, 16, 1, 13, 1, 0x6b, 0x81, 0x40) + oversized
        assertEquals(1, bridgeError { Wire.decode(oversizedCall) })
        assertEquals(
            1,
            bridgeError {
                Wire.encode(batch(Event.Platform(ServiceReply(1, Outcome.Bytes(oversized)))))
            },
        )
    }

    @Test
    fun rejectsMalformedPlatformCallsAndOutcomes() {
        val cases =
            listOf(
                "zero ticket" to frameWithOperations(1, 16, 0, 3),
                "overflowing ticket" to frameWithOperations(1, 16, 0xff, 0xff, 0xff, 0xff, 8, 3),
                "unknown service" to frameWithOperations(1, 16, 1, 16),
                "invalid service boolean" to frameWithOperations(1, 16, 1, 8, 2),
                "invalid service text" to frameWithOperations(1, 16, 1, 6, 1, 0xff),
                "truncated notify message" to frameWithOperations(1, 16, 1, 1, 1, 0x61, 2, 0x62),
                "truncated secure input" to frameWithOperations(1, 16, 1, 13, 1, 0x6b, 2, 0xff),
                "oversized service string" to
                    (frameWithOperations(1, 16, 1, 2, 0x81, 0x40) + ByteArray(8193)),
            )
        for ((description, payload) in cases) {
            assertEquals(description, 1, bridgeError { Wire.decode(payload) })
        }
        val replies =
            listOf(
                ServiceReply(0, Outcome.Done),
                ServiceReply(-1, Outcome.Flag(false)),
                ServiceReply(1, Outcome.Text("\ud800")),
                ServiceReply(1, Outcome.Text("a".repeat(8193))),
            )
        for (reply in replies) assertEquals(
            1,
            bridgeError { Wire.encode(batch(Event.Platform(reply))) },
        )
    }

    @Test
    fun decodesAdditionalOperations() {
        val frame =
            frameWithOperations(12, 0, 9, 11, 0, 10, 39) +
                bytes(5, 2, 6, 1, 3, 7, 1, 4, 0, 8, 9, 0, 9, 9, 0) +
                bytes(10, 9, 8, 2, 7, 0x80, 0x10, 3, 4, 5, 6, 7, 8, 100, 3, 9) +
                bytes(11, 4, 12, 7, 0xac, 2, 13, 8, 2) +
                bytes(14, 9, 2, 1, 1, 0xac, 2, 3, 0xe6, 0xb0, 0xb4, 1, 0x61)

        assertEquals(
            listOf(
                Op.CreateView(9, Kind.VirtualizedList),
                Op.CreateView(10, Kind.ErrorState),
                Op.RemoveView(2),
                Op.RemoveChild(1, 3),
                Op.MoveChild(1, 4, 0),
                Op.UpdateProperties(9, emptyList()),
                Op.UpdateVisibility(9, false),
                Op.UpdateStyle(
                    9,
                    Style(
                        foreground = Color.Accent,
                        background = Color.Surface,
                        typography = Typography.Counter,
                        padding = 2048,
                        gap = 3,
                        radius = 4,
                        border = 5,
                        elevation = 6,
                        width = 7,
                        height = 8,
                        weight = 100,
                        align = Align.Stretch,
                        margin = 9,
                    ),
                ),
                Op.RequestFocus(4),
                Op.ScrollTo(7, 300),
                Op.StartAnimation(8, Motion.Pulse),
                Op.SpliceRows(9, 2, 1, listOf(ListRow(300, "水", "a"))),
            ),
            Wire.decode(frame).operations,
        )
    }

    @Test
    fun decodesAllPropertyOrdinals() {
        val frame =
            frameWithOperations(1, 8, 9, 12) +
                bytes(0, 1, 1, 0, 2, 1, 3, 0, 4, 0xac, 2) +
                bytes(5, 1, 0x61, 6, 1, 0x62, 7, 2, 0, 1, 0x63, 8, 1, 0x64, 9, 1, 10, 0) +
                bytes(11, 2, 0, 1, 0x65)

        assertEquals(
            listOf(
                Op.UpdateProperties(
                    9,
                    listOf(
                        Property.Enabled(true),
                        Property.Clickable(false),
                        Property.Checked(true),
                        Property.Loading(false),
                        Property.Value(300),
                        Property.Hint("a"),
                        Property.Icon("b"),
                        Property.Options(listOf("", "c")),
                        Property.Source("d"),
                        Property.Heading(true),
                        Property.Live(false),
                        Property.Icons(listOf("", "e")),
                    ),
                )
            ),
            Wire.decode(frame).operations,
        )
    }

    @Test
    fun decodesThemeInTokenOrder() {
        val colors = bytes(11, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 0xff, 0xff, 0xff, 7)
        val fonts =
            bytes(
                7,
                8,
                100,
                9,
                101,
                12,
                0xc8,
                1,
                16,
                0xde,
                2,
                20,
                0x90,
                3,
                24,
                0xbc,
                5,
                100,
                0x84,
                7,
            )
        val frame =
            themeFrame(
                colors = colors,
                fonts = fonts,
                motion = bytes(0xd0, 0x0f, 2),
                sizes = bytes(100, 0xc8, 1),
            )
        assertEquals(
            listOf(
                Op.SetTheme(
                    Theme(
                        dark = true,
                        highContrast = false,
                        reducedMotion = true,
                        colors = (0..9).toList() + 0xffffff,
                        fonts =
                            listOf(
                                Font(8, 100),
                                Font(9, 101),
                                Font(12, 200),
                                Font(16, 350),
                                Font(20, 400),
                                Font(24, 700),
                                Font(100, 900),
                            ),
                        durationMs = 2000,
                        easing = Easing.Emphasized,
                        iconSize = 100,
                        controlHeight = 200,
                    )
                )
            ),
            Wire.decode(frame).operations,
        )
    }

    @Test
    fun rejectsMalformedThemes() {
        val fontTail = ByteArray(12) { if (it % 2 == 0) 8 else 100 }
        val cases =
            listOf(
                "invalid flag" to themeFrame(flags = bytes(2, 0, 1)),
                "missing color" to themeFrame(colors = bytes(10) + ByteArray(10)),
                "extra color" to themeFrame(colors = bytes(12) + ByteArray(12)),
                "out of range color" to
                    themeFrame(colors = bytes(11, 0x80, 0x80, 0x80, 8) + ByteArray(10)),
                "missing font" to themeFrame(fonts = bytes(6) + fontTail),
                "extra font" to themeFrame(fonts = bytes(8, 8, 100, 8, 100) + fontTail),
                "font below size range" to themeFrame(fonts = bytes(7, 7, 100) + fontTail),
                "font above size range" to themeFrame(fonts = bytes(7, 101, 100) + fontTail),
                "font below weight range" to themeFrame(fonts = bytes(7, 8, 99) + fontTail),
                "font above weight range" to themeFrame(fonts = bytes(7, 8, 0x85, 7) + fontTail),
                "oversized duration" to themeFrame(motion = bytes(0xd1, 0x0f, 0)),
                "unknown easing" to themeFrame(motion = bytes(0, 3)),
                "icon below size range" to themeFrame(sizes = bytes(7, 48)),
                "icon above size range" to themeFrame(sizes = bytes(101, 48)),
                "control below height range" to themeFrame(sizes = bytes(8, 47)),
                "control above height range" to themeFrame(sizes = bytes(8, 0xc9, 1)),
            )
        for ((description, payload) in cases) {
            assertEquals(description, 1, bridgeError { Wire.decode(payload) })
        }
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
                "unknown operation" to frameWithOperations(1, 127, 1),
                "unknown kind" to frameWithOperations(1, 0, 1, 40),
                "zero view ID" to frameWithOperations(1, 4, 0),
            )
        for ((description, payload) in cases) {
            assertEquals(description, 1, bridgeError { Wire.decode(payload) })
        }
    }

    @Test
    fun rejectsMalformedAdditionalOperations() {
        val stylePrefix = frameWithOperations(1, 10, 1)
        val cases =
            listOf(
                "missing property value" to frameWithOperations(1, 8, 1, 1, 0),
                "unknown property" to frameWithOperations(1, 8, 1, 1, 12, 0),
                "duplicate property" to frameWithOperations(1, 8, 1, 2, 0, 1, 0, 0),
                "duplicate icons" to frameWithOperations(1, 8, 1, 2, 11, 0, 11, 0),
                "invalid property boolean" to frameWithOperations(1, 8, 1, 1, 10, 2),
                "invalid visibility" to frameWithOperations(1, 9, 1, 2),
                "unknown color" to (stylePrefix + bytes(13) + ByteArray(12)),
                "unknown typography" to (stylePrefix + bytes(0, 0, 8) + ByteArray(10)),
                "oversized padding" to (stylePrefix + bytes(0, 0, 0, 0x81, 0x10) + ByteArray(9)),
                "oversized weight" to (stylePrefix + ByteArray(10) + bytes(101, 0, 0)),
                "unknown alignment" to (stylePrefix + ByteArray(11) + bytes(4, 0)),
                "unknown motion" to frameWithOperations(1, 13, 1, 3),
                "zero row key" to frameWithOperations(1, 14, 1, 0, 0, 1, 0, 0, 0),
                "duplicate row key" to frameWithOperations(1, 14, 1, 0, 0, 2, 1, 0, 0, 1, 0, 0),
                "invalid row title" to frameWithOperations(1, 14, 1, 0, 0, 1, 1, 1, 0xff, 0),
                "impossible removal" to frameWithOperations(1, 14, 1, 0xa0, 0x9c, 1, 1, 0),
                "impossible insertion" to
                    frameWithOperations(1, 14, 1, 0xa0, 0x9c, 1, 0, 1, 1, 0, 0),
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
                batch(Event.Toggle(0, false)),
                batch(Event.Select(1, -1)),
                batch(Event.Dismiss(-1)),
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
    fun validatesOptionAndRowCounts() {
        val options = frameWithOperations(1, 8, 1, 1, 7, 32) + ByteArray(32)
        assertEquals(
            listOf(Op.UpdateProperties(1, listOf(Property.Options(List(32) { "" })))),
            Wire.decode(options).operations,
        )
        val oversizedOptions = frameWithOperations(1, 8, 1, 1, 7, 33) + ByteArray(33)
        assertEquals(1, bridgeError { Wire.decode(oversizedOptions) })
        val icons = frameWithOperations(1, 8, 1, 1, 11, 32) + ByteArray(32)
        assertEquals(
            listOf(Op.UpdateProperties(1, listOf(Property.Icons(List(32) { "" })))),
            Wire.decode(icons).operations,
        )
        val oversizedIcons = frameWithOperations(1, 8, 1, 1, 11, 33) + ByteArray(33)
        assertEquals(1, bridgeError { Wire.decode(oversizedIcons) })

        val rows =
            ByteArray(20_001 * 5) { offset ->
                val key = 0x4000 + offset / 5
                when (offset % 5) {
                    0 -> ((key and 0x7f) or 0x80).toByte()
                    1 -> (((key shr 7) and 0x7f) or 0x80).toByte()
                    2 -> (key shr 14).toByte()
                    else -> 0
                }
            }
        val atLimit = frameWithOperations(1, 14, 1, 0, 0, 0xa0, 0x9c, 1) + rows.copyOf(20_000 * 5)
        val splice = Wire.decode(atLimit).operations.single() as Op.SpliceRows
        assertEquals(20_000, splice.rows.size)
        assertEquals(ListRow(16_384, "", ""), splice.rows.first())
        assertEquals(ListRow(36_383, "", ""), splice.rows.last())
        val oversizedSplice = frameWithOperations(1, 14, 1, 0, 0, 0xa1, 0x9c, 1) + rows
        assertEquals(1, bridgeError { Wire.decode(oversizedSplice) })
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
            ByteArray(255 * fullOperation.size) { fullOperation[it % fullOperation.size] }
        val framePrefix = frameWithOperations(0x80, 2) + fullOperations
        val exactFrame = framePrefix + textOperation(7156)
        assertEquals(2 * 1024 * 1024, exactFrame.size)
        assertEquals(256, Wire.decode(exactFrame).operations.size)
        assertEquals(1, bridgeError { Wire.decode(framePrefix + textOperation(7157)) })
    }

    private fun batch(vararg events: Event): Request = Request(1, 0, 1, Body.Batch(events.toList()))

    private fun frameWithOperations(vararg contents: Int): ByteArray =
        packet(1, 1, 0, 1, 1, 0, 0) + bytes(*contents)

    private fun themeFrame(
        flags: ByteArray = bytes(1, 0, 1),
        colors: ByteArray = bytes(11) + ByteArray(11),
        fonts: ByteArray = bytes(7) + ByteArray(14) { if (it % 2 == 0) 8 else 100 },
        motion: ByteArray = bytes(0, 0),
        sizes: ByteArray = bytes(8, 48),
    ): ByteArray = frameWithOperations(1, 15) + flags + colors + fonts + motion + sizes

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
