package dev.rustnative.renderer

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
}

sealed interface Op {
    data class CreateView(val id: Int, val kind: Kind) : Op

    data class InsertChild(val parent: Int, val id: Int, val index: Int) : Op

    data class UpdateText(val id: Int, val text: String) : Op

    data class SetLabel(val id: Int, val label: String) : Op

    data class ReplaceScreen(val id: Int) : Op
}

class BridgeException(val code: Int) : Exception("Bridge error $code")

object Wire {
    const val MAX_REQUEST_BYTES = 128 * 1024
    const val MAX_TEXT_BYTES = 8192
    const val MAX_ACTIONS = 64
    const val MAX_SNAPSHOT_BYTES = 48 * 1024

    private const val MAX_FRAME_BYTES = 128 * 1024
    private const val MAX_OPERATIONS = 4096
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
                snapshot = readSnapshot(),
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

        private fun readSnapshot(): ByteArray {
            val end = readFieldEnd(MAX_SNAPSHOT_BYTES)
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
            val size = readVarint()
            if (size > limit || size > bytes.size - position) malformed()
            return position + size
        }

        private fun readOperations(): List<Op> {
            val count = readVarint()
            if (count > MAX_OPERATIONS || count > bytes.size - position) malformed()
            return List(count) { readOperation() }
        }

        private fun readOperation(): Op =
            when (readVarint()) {
                0 ->
                    Op.CreateView(
                        readPositiveInt(),
                        Kind.entries.getOrNull(readVarint()) ?: malformed(),
                    )
                1 -> Op.InsertChild(readPositiveInt(), readPositiveInt(), readVarint())
                2 -> Op.UpdateText(readPositiveInt(), readString())
                3 -> Op.SetLabel(readPositiveInt(), readString())
                4 -> Op.ReplaceScreen(readPositiveInt())
                else -> malformed()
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
