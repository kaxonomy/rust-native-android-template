package dev.rustnative.renderer

import dev.rustnative.platform.Outcome
import dev.rustnative.platform.Service
import dev.rustnative.platform.ServiceCall
import dev.rustnative.platform.ServiceReply
import java.io.ByteArrayOutputStream
import java.nio.charset.CharacterCodingException

data class Environment(
    val name: String,
    val filesDir: String,
    val language: String,
    val night: Boolean,
    val highContrast: Boolean,
    val reducedMotion: Boolean,
    val version: String,
    val modules: String,
    val link: String,
)

data class Request(val epoch: Int, val base: Int, val serial: Int, val body: Body)

sealed interface Body {
    data class Mount(val environment: Environment, val snapshot: ByteArray) : Body

    data class Batch(val events: List<Event>) : Body
}

sealed interface Event {
    data class Tap(val id: Int) : Event

    data class Edit(val id: Int, val value: String) : Event

    data object Back : Event

    data class Foreground(val active: Boolean) : Event

    data class Link(val uri: String) : Event

    data class Toggle(val id: Int, val checked: Boolean) : Event

    data class Select(val id: Int, val value: Int) : Event

    data class Dismiss(val id: Int) : Event

    data class Appearance(val darkAccent: Int, val lightAccent: Int) : Event

    data class Platform(val reply: ServiceReply) : Event
}

data class Frame(
    val epoch: Int,
    val base: Int,
    val revision: Int,
    val serial: Int,
    val canGoBack: Boolean,
    val snapshot: ByteArray,
    val operations: List<Op>,
)

enum class Kind {
    Screen,
    ScrollView,
    Column,
    Text,
    Button,
    TextField,
    Row,
    Stack,
    Container,
    Spacer,
    Divider,
    VirtualizedList,
    Grid,
    RichText,
    Image,
    Icon,
    Avatar,
    Badge,
    Card,
    IconButton,
    PasswordField,
    SearchField,
    Checkbox,
    Switch,
    RadioButton,
    Slider,
    Dropdown,
    TopAppBar,
    BottomNavigation,
    NavigationDrawer,
    Tabs,
    NavigationStack,
    Dialog,
    BottomSheet,
    Snackbar,
    Tooltip,
    ProgressIndicator,
    SkeletonLoader,
    EmptyState,
    ErrorState,
}

enum class Color {
    Inherit,
    Background,
    Surface,
    Raised,
    Subtle,
    Text,
    Muted,
    Outline,
    Accent,
    OnAccent,
    Danger,
    Success,
    Transparent,
}

enum class Typography {
    Inherit,
    Display,
    Title,
    Section,
    Body,
    Label,
    Caption,
    Counter,
}

enum class Align {
    Start,
    Center,
    End,
    Stretch,
}

enum class Motion {
    Fade,
    Slide,
    Pulse,
}

enum class Easing {
    Standard,
    Linear,
    Emphasized,
}

data class Font(val sizeSp: Int, val weight: Int)

data class Theme(
    val dark: Boolean,
    val highContrast: Boolean,
    val reducedMotion: Boolean,
    val colors: List<Int>,
    val fonts: List<Font>,
    val durationMs: Int,
    val easing: Easing,
    val iconSize: Int,
    val controlHeight: Int,
)

data class Style(
    val foreground: Color = Color.Inherit,
    val background: Color = Color.Inherit,
    val typography: Typography = Typography.Inherit,
    val padding: Int = 0,
    val gap: Int = 0,
    val radius: Int = 0,
    val border: Int = 0,
    val elevation: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val weight: Int = 0,
    val align: Align = Align.Start,
    val margin: Int = 0,
)

data class ListRow(val key: Int, val title: String, val subtitle: String)

sealed interface Property {
    data class Enabled(val value: Boolean) : Property

    data class Clickable(val value: Boolean) : Property

    data class Checked(val value: Boolean) : Property

    data class Loading(val value: Boolean) : Property

    data class Value(val value: Int) : Property

    data class Hint(val value: String) : Property

    data class Icon(val value: String) : Property

    data class Options(val value: List<String>) : Property

    data class Source(val value: String) : Property

    data class Heading(val value: Boolean) : Property

    data class Live(val value: Boolean) : Property

    data class Icons(val value: List<String>) : Property
}

sealed interface Op {
    data class CreateView(val id: Int, val kind: Kind) : Op

    data class InsertChild(val parent: Int, val id: Int, val index: Int) : Op

    data class UpdateText(val id: Int, val text: String) : Op

    data class SetLabel(val id: Int, val label: String) : Op

    data class ReplaceScreen(val id: Int) : Op

    data class RemoveView(val id: Int) : Op

    data class RemoveChild(val parent: Int, val id: Int) : Op

    data class MoveChild(val parent: Int, val id: Int, val index: Int) : Op

    data class UpdateProperties(val id: Int, val properties: List<Property>) : Op

    data class UpdateVisibility(val id: Int, val visible: Boolean) : Op

    data class UpdateStyle(val id: Int, val style: Style) : Op

    data class RequestFocus(val id: Int) : Op

    data class ScrollTo(val id: Int, val position: Int) : Op

    data class StartAnimation(val id: Int, val motion: Motion) : Op

    data class SpliceRows(val id: Int, val index: Int, val remove: Int, val rows: List<ListRow>) :
        Op

    data class SetTheme(val theme: Theme) : Op

    data class Platform(val call: ServiceCall) : Op
}

class BridgeException(val code: Int) : Exception("Bridge error $code")

object Wire {
    const val MAX_REQUEST_BYTES = 128 * 1024
    const val MAX_TEXT_BYTES = 8192
    const val MAX_ACTIONS = 64
    const val MAX_SNAPSHOT_BYTES = 48 * 1024
    const val MAX_NODES = 1024
    const val MAX_DEPTH = 32
    const val MAX_ROWS = 20_000
    const val MAX_OPTIONS = 32

    private const val MAX_FRAME_BYTES = 2 * 1024 * 1024
    private const val MAX_OPERATIONS = 4096
    private const val PROPERTY_COUNT = 12
    private const val MAX_DP = 2048
    private const val MAX_WEIGHT = 100
    private const val MAX_RGB = 0xffffff
    private const val MAX_SERVICE_BYTES = 8192
    private const val THEME_COLOR_COUNT = 11
    private const val THEME_FONT_COUNT = 7
    private const val REQUEST = 0
    private const val FRAME = 1
    private const val ERROR = 2
    private const val MALFORMED = 1
    private val header = byteArrayOf(0x52, 0x4e, 1)

    fun encode(request: Request): ByteArray = Writer().encode(request)

    fun decode(bytes: ByteArray): Frame {
        if (bytes.size > MAX_FRAME_BYTES) malformed()
        val reader = Reader(bytes)
        for (expected in header) {
            if (reader.readByte() != expected.toInt()) malformed()
        }
        return when (reader.readByte()) {
            FRAME -> reader.readFrame().also { reader.requireEnd() }
            ERROR -> {
                val code = reader.readByte()
                reader.requireEnd()
                if (code !in 1..5) malformed()
                throw BridgeException(code)
            }
            else -> malformed()
        }
    }

    private class Writer {
        private val output = ByteArrayOutputStream()

        fun encode(request: Request): ByteArray {
            writeRaw(header)
            writeByte(REQUEST)
            writePositiveInt(request.epoch)
            writeVarint(request.base)
            writePositiveInt(request.serial)
            when (val body = request.body) {
                is Body.Mount -> {
                    writeVarint(0)
                    writeEnvironment(body.environment)
                    writeBytes(body.snapshot, MAX_SNAPSHOT_BYTES)
                }
                is Body.Batch -> {
                    writeVarint(1)
                    if (body.events.size > MAX_ACTIONS) malformed()
                    writeVarint(body.events.size)
                    for (event in body.events) writeEvent(event)
                }
            }
            return output.toByteArray()
        }

        private fun writeEnvironment(environment: Environment) {
            writeString(environment.name)
            writeString(environment.filesDir)
            writeString(environment.language)
            writeBool(environment.night)
            writeBool(environment.highContrast)
            writeBool(environment.reducedMotion)
            writeString(environment.version)
            writeString(environment.modules)
            writeString(environment.link)
        }

        private fun writeEvent(event: Event) {
            when (event) {
                is Event.Tap -> {
                    writeVarint(0)
                    writePositiveInt(event.id)
                }
                is Event.Edit -> {
                    writeVarint(1)
                    writePositiveInt(event.id)
                    writeString(event.value)
                }
                Event.Back -> writeVarint(2)
                is Event.Foreground -> {
                    writeVarint(3)
                    writeBool(event.active)
                }
                is Event.Link -> {
                    writeVarint(4)
                    writeString(event.uri)
                }
                is Event.Toggle -> {
                    writeVarint(5)
                    writePositiveInt(event.id)
                    writeBool(event.checked)
                }
                is Event.Select -> {
                    writeVarint(6)
                    writePositiveInt(event.id)
                    writeVarint(event.value)
                }
                is Event.Dismiss -> {
                    writeVarint(7)
                    writePositiveInt(event.id)
                }
                is Event.Appearance -> {
                    if (event.darkAccent !in 0..MAX_RGB || event.lightAccent !in 0..MAX_RGB)
                        malformed()
                    writeVarint(8)
                    writeVarint(event.darkAccent)
                    writeVarint(event.lightAccent)
                }
                is Event.Platform -> {
                    writeVarint(9)
                    writeServiceReply(event.reply)
                }
            }
        }

        private fun writeServiceReply(reply: ServiceReply) {
            writePositiveInt(reply.ticket)
            when (val outcome = reply.outcome) {
                Outcome.Done -> writeVarint(0)
                is Outcome.Flag -> {
                    writeVarint(1)
                    writeBool(outcome.value)
                }
                is Outcome.Text -> {
                    writeVarint(2)
                    writeString(outcome.value)
                }
                is Outcome.Bytes -> {
                    writeVarint(3)
                    writeBytes(outcome.value, MAX_SERVICE_BYTES)
                }
                is Outcome.Failed -> {
                    writeVarint(4)
                    writeVarint(outcome.reason.ordinal)
                }
            }
        }

        private fun writeBool(value: Boolean) = writeByte(if (value) 1 else 0)

        private fun writePositiveInt(value: Int) {
            if (value <= 0) malformed()
            writeVarint(value)
        }

        private fun writeVarint(value: Int) {
            if (value < 0) malformed()
            var remaining = value
            while (remaining >= 0x80) {
                writeByte((remaining and 0x7f) or 0x80)
                remaining = remaining ushr 7
            }
            writeByte(remaining)
        }

        private fun writeString(value: String) {
            if (value.length > MAX_TEXT_BYTES) malformed()
            val bytes = strictUtf8 { value.encodeToByteArray(throwOnInvalidSequence = true) }
            writeBytes(bytes, MAX_TEXT_BYTES)
        }

        private fun writeBytes(value: ByteArray, limit: Int) {
            if (value.size > limit) malformed()
            writeVarint(value.size)
            writeRaw(value)
        }

        private fun writeRaw(value: ByteArray) {
            if (value.size > MAX_REQUEST_BYTES - output.size()) malformed()
            output.write(value, 0, value.size)
        }

        private fun writeByte(value: Int) {
            if (output.size() == MAX_REQUEST_BYTES) malformed()
            output.write(value)
        }
    }

    private class Reader(private val bytes: ByteArray) {
        private var position = 0

        fun readFrame(): Frame =
            Frame(
                epoch = readPositiveInt(),
                base = readVarint(),
                revision = readPositiveInt(),
                serial = readPositiveInt(),
                canGoBack = readBool(),
                snapshot = readBytes(MAX_SNAPSHOT_BYTES),
                operations = readOperations(),
            )

        fun requireEnd() {
            if (position != bytes.size) malformed()
        }

        fun readByte(): Int {
            if (position == bytes.size) malformed()
            return bytes[position++].toInt() and 0xff
        }

        private fun readBool(): Boolean =
            when (readByte()) {
                0 -> false
                1 -> true
                else -> malformed()
            }

        private fun readPositiveInt(): Int = readVarint().also { if (it == 0) malformed() }

        private fun readBoundedInt(limit: Int, minimum: Int = 0): Int =
            readVarint().also { if (it !in minimum..limit) malformed() }

        private fun <T : Enum<T>> readEnum(values: List<T>): T =
            values.getOrNull(readVarint()) ?: malformed()

        private fun readVarint(): Int {
            var value = 0
            for (shift in 0..28 step 7) {
                val byte = readByte()
                // Only three payload bits fit in the last byte of a nonnegative Int.
                if (shift == 28 && byte > 7) malformed()
                value = value or ((byte and 0x7f) shl shift)
                if ((byte and 0x80) == 0) {
                    if (shift != 0 && byte == 0) malformed()
                    return value
                }
            }
            malformed()
        }

        private fun readBytes(limit: Int): ByteArray {
            val end = readFieldEnd(limit)
            return bytes.copyOfRange(position, end).also { position = end }
        }

        private fun readString(): String {
            val end = readFieldEnd(MAX_TEXT_BYTES)
            val value = strictUtf8 {
                bytes.decodeToString(position, end, throwOnInvalidSequence = true)
            }
            position = end
            return value
        }

        private fun readFieldEnd(limit: Int): Int {
            val size = readCount(limit)
            return position + size
        }

        private fun readCount(limit: Int, minElementBytes: Int = 1): Int {
            val count = readBoundedInt(limit)
            if (count > (bytes.size - position) / minElementBytes) malformed()
            return count
        }

        private fun readExactCount(expected: Int, minElementBytes: Int = 1): Int =
            readCount(expected, minElementBytes).also { if (it != expected) malformed() }

        private fun readOperations(): List<Op> =
            List(readCount(MAX_OPERATIONS, minElementBytes = 2)) { readOperation() }

        private fun readOperation(): Op =
            when (readVarint()) {
                0 -> Op.CreateView(readPositiveInt(), readEnum(Kind.entries))
                1 -> Op.InsertChild(readPositiveInt(), readPositiveInt(), readVarint())
                2 -> Op.UpdateText(readPositiveInt(), readString())
                3 -> Op.SetLabel(readPositiveInt(), readString())
                4 -> Op.ReplaceScreen(readPositiveInt())
                5 -> Op.RemoveView(readPositiveInt())
                6 -> Op.RemoveChild(readPositiveInt(), readPositiveInt())
                7 -> Op.MoveChild(readPositiveInt(), readPositiveInt(), readVarint())
                8 -> Op.UpdateProperties(readPositiveInt(), readProperties())
                9 -> Op.UpdateVisibility(readPositiveInt(), readBool())
                10 -> Op.UpdateStyle(readPositiveInt(), readStyle())
                11 -> Op.RequestFocus(readPositiveInt())
                12 -> Op.ScrollTo(readPositiveInt(), readVarint())
                13 -> Op.StartAnimation(readPositiveInt(), readEnum(Motion.entries))
                14 -> readSpliceRows()
                15 -> Op.SetTheme(readTheme())
                16 -> Op.Platform(readServiceCall())
                else -> malformed()
            }

        private fun readServiceCall(): ServiceCall {
            val ticket = readPositiveInt()
            val service =
                when (readVarint()) {
                    0 -> Service.Permission(readString())
                    1 -> Service.Notify(readString(), readString())
                    2 -> Service.Clipboard(readString())
                    3 -> Service.Haptic
                    4 -> Service.PickFile(readString())
                    5 -> Service.Camera(readString())
                    6 -> Service.Share(readString())
                    7 -> Service.OpenUrl(readString())
                    8 -> Service.Keyboard(readBool())
                    9 -> Service.SystemBars(readBool())
                    10 -> Service.DeviceInfo
                    11 -> Service.Connectivity
                    12 -> Service.Background(readString())
                    13 -> Service.SecurePut(readString(), readBytes(MAX_SERVICE_BYTES))
                    14 -> Service.SecureGet(readString())
                    15 -> Service.SecureDelete(readString())
                    else -> malformed()
                }
            return ServiceCall(ticket, service)
        }

        private fun readProperties(): List<Property> {
            val count = readCount(PROPERTY_COUNT, minElementBytes = 2)
            var seen = 0
            return List(count) {
                val tag = readBoundedInt(PROPERTY_COUNT - 1)
                val bit = 1 shl tag
                if ((seen and bit) != 0) malformed()
                seen = seen or bit
                readProperty(tag)
            }
        }

        private fun readProperty(tag: Int): Property =
            when (tag) {
                0 -> Property.Enabled(readBool())
                1 -> Property.Clickable(readBool())
                2 -> Property.Checked(readBool())
                3 -> Property.Loading(readBool())
                4 -> Property.Value(readVarint())
                5 -> Property.Hint(readString())
                6 -> Property.Icon(readString())
                7 -> Property.Options(readOptionStrings())
                8 -> Property.Source(readString())
                9 -> Property.Heading(readBool())
                10 -> Property.Live(readBool())
                11 -> Property.Icons(readOptionStrings())
                else -> malformed()
            }

        private fun readOptionStrings(): List<String> =
            List(readCount(MAX_OPTIONS)) { readString() }

        private fun readTheme(): Theme =
            Theme(
                dark = readBool(),
                highContrast = readBool(),
                reducedMotion = readBool(),
                colors = List(readExactCount(THEME_COLOR_COUNT)) { readBoundedInt(MAX_RGB) },
                fonts =
                    List(readExactCount(THEME_FONT_COUNT, minElementBytes = 2)) {
                        Font(readBoundedInt(100, minimum = 8), readBoundedInt(900, minimum = 100))
                    },
                durationMs = readBoundedInt(2000),
                easing = readEnum(Easing.entries),
                iconSize = readBoundedInt(100, minimum = 8),
                controlHeight = readBoundedInt(200, minimum = 48),
            )

        private fun readStyle(): Style =
            Style(
                foreground = readEnum(Color.entries),
                background = readEnum(Color.entries),
                typography = readEnum(Typography.entries),
                padding = readBoundedInt(MAX_DP),
                gap = readBoundedInt(MAX_DP),
                radius = readBoundedInt(MAX_DP),
                border = readBoundedInt(MAX_DP),
                elevation = readBoundedInt(MAX_DP),
                width = readBoundedInt(MAX_DP),
                height = readBoundedInt(MAX_DP),
                weight = readBoundedInt(MAX_WEIGHT),
                align = readEnum(Align.entries),
                margin = readBoundedInt(MAX_DP),
            )

        private fun readSpliceRows(): Op.SpliceRows {
            val id = readPositiveInt()
            val index = readBoundedInt(MAX_ROWS)
            val remaining = MAX_ROWS - index
            val remove = readBoundedInt(remaining)
            val count = readCount(remaining, minElementBytes = 3)
            val keys = HashSet<Int>(count)
            val rows =
                List(count) {
                    val key = readPositiveInt()
                    if (!keys.add(key)) malformed()
                    ListRow(key, readString(), readString())
                }
            return Op.SpliceRows(id, index, remove, rows)
        }
    }

    private inline fun <T> strictUtf8(convert: () -> T): T =
        try {
            convert()
        } catch (exception: CharacterCodingException) {
            throw BridgeException(MALFORMED).apply { initCause(exception) }
        }

    private fun malformed(): Nothing = throw BridgeException(MALFORMED)
}
