package dev.rustnative.renderer

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.MainThread
import androidx.lifecycle.ViewModel
import dev.rustnative.platform.Outcome
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

/** Owns the native session across Activity recreation. The renderer callbacks run on main. */
class NativeSession : ViewModel() {
    private val worker = SessionWorker(WeakReference(this))
    private val session = Session(worker::submit, ::reportSessionProblem)

    @MainThread
    fun attach(
        environment: Environment,
        saved: ByteArray?,
        render: (Frame) -> Unit,
        failed: () -> Unit,
    ) {
        session.attach(environment, saved, render, failed)
    }

    @MainThread fun detach() = session.detach()

    @MainThread fun send(event: Event) = session.send(event)

    @MainThread fun hasPendingEdit(id: Int): Boolean = session.hasPendingEdit(id)

    @get:MainThread
    val snapshot: ByteArray
        get() = session.snapshot

    override fun onCleared() {
        session.close()
        worker.close()
    }

    private class SessionWorker(private val owner: WeakReference<NativeSession>) {
        private val main = Handler(Looper.getMainLooper())
        private val executor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "NativeSession")
        }
        private var loaded = false

        fun submit(request: Request) {
            executor.execute {
                val reply = exchange(request)
                main.post { owner.get()?.session?.receive(request, reply) }
            }
        }

        private fun exchange(request: Request): SessionReply {
            return try {
                if (!loaded) {
                    NativeBridge.load()
                    loaded = true
                }
                SessionReply.FrameReceived(Wire.decode(NativeBridge.exchange(Wire.encode(request))))
            } catch (error: BridgeException) {
                SessionReply.Failed(SessionProblem.Protocol(error.code))
            } catch (_: LinkageError) {
                SessionReply.Failed(SessionProblem.Unavailable)
            } catch (_: Exception) {
                SessionReply.Failed(SessionProblem.Exchange)
            }
        }

        fun close() {
            executor.execute {
                if (loaded) {
                    try {
                        NativeBridge.close()
                    } catch (_: LinkageError) {
                        reportSessionProblem(SessionProblem.Close)
                    } catch (_: Exception) {
                        reportSessionProblem(SessionProblem.Close)
                    }
                }
            }
            executor.shutdown()
        }
    }
}

/** Redacted categories only. Never include packets, activity objects or exception messages. */
sealed interface SessionProblem {
    data class Protocol(val code: Int) : SessionProblem

    data object Unavailable : SessionProblem

    data object Exchange : SessionProblem

    data object Sequence : SessionProblem

    data object Render : SessionProblem

    data object Overloaded : SessionProblem

    data object Close : SessionProblem
}

/**
 * Optional app-owned sink. Install at process startup. Enqueue work without blocking the caller.
 */
object NativeDiagnostics {
    @Volatile var reporter: ((SessionProblem) -> Unit)? = null

    internal fun notify(problem: SessionProblem) {
        try {
            reporter?.invoke(problem)
        } catch (_: Exception) {
            Log.w("NativeSession", "Diagnostic reporter failed")
        }
    }
}

private fun reportSessionProblem(problem: SessionProblem) {
    val message =
        when (problem) {
            is SessionProblem.Protocol -> "Native protocol error ${problem.code}"
            SessionProblem.Unavailable -> "Native session unavailable"
            SessionProblem.Exchange -> "Native session exchange failed"
            SessionProblem.Sequence -> "Native session sequence mismatch"
            SessionProblem.Render -> "Native session frame could not be applied"
            SessionProblem.Overloaded -> "Native session event queue is full"
            SessionProblem.Close -> "Native session close failed"
        }
    Log.w("NativeSession", message)
    NativeDiagnostics.notify(problem)
}

internal sealed interface SessionReply {
    data class FrameReceived(val frame: Frame) : SessionReply

    data class Failed(val problem: SessionProblem) : SessionReply
}

/** Main-thread transaction state, independent of Android and the JNI transport. */
internal class Session(
    private val submit: (Request) -> Unit,
    private val report: (SessionProblem) -> Unit,
) {
    private data class Attachment(
        val epoch: Int,
        val environment: Environment,
        val render: (Frame) -> Unit,
        val failed: () -> Unit,
        val recovered: Boolean = false,
    )

    private val pending = PendingEvents()
    private var attachment: Attachment? = null
    private var inFlight: Request? = null
    private var lastEpoch = 0
    private var serial = 0
    private var mountedEpoch = 0
    private var revision = 0
    private var lastSnapshot: ByteArray? = null
    private var closed = false

    val snapshot: ByteArray
        get() = lastSnapshot?.copyOf() ?: ByteArray(0)

    fun attach(
        environment: Environment,
        saved: ByteArray?,
        render: (Frame) -> Unit,
        failed: () -> Unit,
    ) {
        if (closed) return
        attachment = Attachment(++lastEpoch, environment, render, failed)
        if (lastSnapshot == null && saved != null) {
            if (saved.size > Wire.MAX_SNAPSHOT_BYTES) {
                report(SessionProblem.Protocol(5))
                stopRendering()
                return
            }
            lastSnapshot = saved.copyOf()
        }
        advance()
    }

    fun detach() {
        attachment = null
    }

    fun send(event: Event) {
        val current = attachment ?: return
        // A mount already sent can own its events even if its first frame has not arrived.
        val eventEpoch =
            if (current.epoch == mountedEpoch || current.epoch == inFlight?.epoch) current.epoch
            else 0
        if (textLength(event) > Wire.MAX_TEXT_BYTES) {
            report(SessionProblem.Protocol(5))
            stopRendering()
        } else if (pending.offer(eventEpoch, event)) {
            advance()
        } else {
            report(SessionProblem.Overloaded)
            stopRendering()
        }
    }

    fun hasPendingEdit(id: Int): Boolean {
        val epoch = attachment?.epoch ?: return false
        val request = inFlight
        // Once the revision advances, the request remains in flight only for the View
        // acknowledgment.
        val sending =
            if (request?.epoch == epoch && request.base == revision) {
                (request.body as? Body.Batch)?.events.orEmpty()
            } else {
                emptyList()
            }
        return pending.hasEdit(epoch, id) || sending.any { it is Event.Edit && it.id == id }
    }

    fun receive(request: Request, reply: SessionReply) {
        if (inFlight !== request) return
        try {
            when (reply) {
                is SessionReply.FrameReceived -> accept(request, reply.frame)
                is SessionReply.Failed -> {
                    val problem = reply.problem
                    reject(request, problem, recover = problem == SessionProblem.Protocol(3))
                }
            }
        } finally {
            inFlight = null
            advance()
        }
    }

    private fun accept(request: Request, frame: Frame) {
        if (
            frame.epoch != request.epoch ||
                frame.base != request.base ||
                frame.serial != request.serial ||
                frame.revision.toLong() != request.base.toLong() + 1
        ) {
            reject(request, SessionProblem.Sequence, recover = true)
            return
        }
        mountedEpoch = frame.epoch
        revision = frame.revision
        lastSnapshot = frame.snapshot.copyOf()
        val current = attachment?.takeIf { it.epoch == frame.epoch } ?: return
        try {
            current.render(frame)
        } catch (_: Exception) {
            report(SessionProblem.Render)
            if (attachment === current) stopRendering()
        }
    }

    private fun reject(request: Request, problem: SessionProblem, recover: Boolean) {
        mountedEpoch = 0
        revision = 0
        pending.discard(request.epoch)
        report(problem)
        val current = attachment?.takeIf { it.epoch == request.epoch } ?: return
        if (recover && !current.recovered) {
            attachment = current.copy(epoch = ++lastEpoch, recovered = true)
        } else {
            stopRendering()
        }
    }

    private fun advance() {
        if (closed || inFlight != null) return
        val events = if (mountedEpoch == 0) emptyList() else pending.take(mountedEpoch)
        if (events.isNotEmpty()) {
            sendRequest(mountedEpoch, revision, Body.Batch(events))
            return
        }

        val current = attachment ?: return
        if (current.epoch != mountedEpoch) {
            pending.bind(current.epoch)
            sendRequest(current.epoch, 0, Body.Mount(current.environment, snapshot))
        }
    }

    private fun sendRequest(epoch: Int, base: Int, body: Body) {
        val request = Request(epoch, base, ++serial, body)
        inFlight = request
        submit(request)
    }

    private fun stopRendering() {
        pending.clear()
        val current = attachment
        attachment = null
        current?.failed?.invoke()
    }

    fun close() {
        closed = true
        attachment = null
        inFlight = null
        lastSnapshot = null
        pending.clear()
    }
}

private class PendingEvents {
    private data class Entry(val epoch: Int, val event: Event)

    private val entries = ArrayDeque<Entry>()

    fun offer(epoch: Int, event: Event): Boolean {
        val tail = entries.lastOrNull()
        if (tail?.epoch == epoch && coalesces(tail.event, event)) {
            entries.removeLast()
        } else if (entries.size == MAX_QUEUED_ACTIONS) {
            return false
        }
        entries.addLast(Entry(epoch, event))
        return true
    }

    fun bind(epoch: Int) {
        for (index in entries.indices) {
            val entry = entries[index]
            if (entry.epoch == 0) entries[index] = entry.copy(epoch = epoch)
        }
    }

    fun take(epoch: Int): List<Event> {
        if (entries.firstOrNull()?.epoch != epoch) return emptyList()
        val batch = ArrayList<Event>()
        var size = BATCH_HEADER_BYTES
        while (batch.size < Wire.MAX_ACTIONS) {
            val entry = entries.firstOrNull() ?: break
            if (entry.epoch != epoch) break
            val bound =
                ACTION_HEADER_BYTES + minOf(Wire.MAX_TEXT_BYTES, textLength(entry.event) * 3)
            if (size + bound > Wire.MAX_REQUEST_BYTES) break
            size += bound
            batch.add(entries.removeFirst().event)
        }
        return batch
    }

    fun hasEdit(epoch: Int, id: Int): Boolean = entries.any {
        it.epoch == epoch && it.event is Event.Edit && it.event.id == id
    }

    fun discard(epoch: Int) {
        entries.removeAll { it.epoch == epoch }
    }

    fun clear() = entries.clear()

    private fun coalesces(previous: Event, next: Event): Boolean =
        (previous is Event.Edit && next is Event.Edit && previous.id == next.id) ||
            (previous is Event.Foreground && next is Event.Foreground)

    private companion object {
        const val MAX_QUEUED_ACTIONS = 256

        // Conservative Postcard bounds for variable-width IDs, tags and the action count.
        const val BATCH_HEADER_BYTES = 4 + 3 * 5 + 1 + 5
        const val ACTION_HEADER_BYTES = 1 + 5 + 5
    }
}

private fun textLength(event: Event): Int =
    when (event) {
        is Event.Edit -> event.value.length
        is Event.Link -> event.uri.length
        is Event.Platform ->
            when (val value = event.reply.outcome) {
                is Outcome.Text -> value.value.length
                is Outcome.Bytes -> value.value.size
                else -> 0
            }
        else -> 0
    }
