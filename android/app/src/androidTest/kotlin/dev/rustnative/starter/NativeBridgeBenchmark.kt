package dev.rustnative.starter

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.rustnative.renderer.Body
import dev.rustnative.renderer.BridgeException
import dev.rustnative.renderer.Environment
import dev.rustnative.renderer.Event
import dev.rustnative.renderer.Frame
import dev.rustnative.renderer.Kind
import dev.rustnative.renderer.NativeBridge
import dev.rustnative.renderer.Op
import dev.rustnative.renderer.Request
import dev.rustnative.renderer.Wire
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeBridgeBenchmark {
    @Test
    fun measureVersionMountAndBatch() = onNativeWorker {
        measure("jni_version", warmup = 64, samples = 200) {
            val start = System.nanoTime()
            val version = NativeBridge.version()
            val elapsed = System.nanoTime() - start
            assertEquals(1, version)
            elapsed
        }

        val mount = mountRequest()
        measure("jni_mount", warmup = 3, samples = 15) {
            val start = System.nanoTime()
            val frame = exchange(mount)
            val elapsed = System.nanoTime() - start
            assertMount(mount, frame)
            NativeBridge.close()
            elapsed
        }

        val mounted = exchange(mount)
        assertMount(mount, mounted)
        var revision = mounted.revision
        measure("jni_batch", warmup = 12, samples = 50) {
            val request = batchRequest(revision)
            val start = System.nanoTime()
            val frame = exchange(request)
            val elapsed = System.nanoTime() - start
            assertBatch(request, frame, mounted.snapshot)
            revision = frame.revision
            elapsed
        }
    }

    @Test
    fun reattachesAcknowledgedSnapshotAfterCloseAndRejectsInvalidPackets() = onNativeWorker {
        val mount = mountRequest()
        val initial = exchange(mount)
        assertMount(mount, initial)

        val batch = batchRequest(initial.revision)
        val committed = exchange(batch)
        assertBatch(batch, committed, initial.snapshot)
        assertRejected(3, Wire.encode(batch))

        val next = batchRequest(committed.revision)
        val nextBytes = Wire.encode(next)
        assertRejected(1, nextBytes + 0.toByte())
        assertRejected(5, ByteArray(Wire.MAX_REQUEST_BYTES + 1))
        val latest = exchange(next)
        assertBatch(next, latest, initial.snapshot)

        NativeBridge.close()
        assertRejected(3, Wire.encode(batchRequest(latest.revision)))
        val restore = mountRequest(latest.snapshot)
        val restored = exchange(restore)
        assertMount(restore, restored)
        assertArrayEquals(latest.snapshot, restored.snapshot)
        assertEquals(initial.canGoBack, restored.canGoBack)
        assertEquals(initial.operations, restored.operations)

        val resumed = batchRequest(restored.revision)
        assertBatch(resumed, exchange(resumed), latest.snapshot)
    }

    private fun mountRequest(snapshot: ByteArray = byteArrayOf()): Request {
        // An empty files directory keeps this transport test independent of persistent settings.
        val environment =
            Environment("Transport café", "", "en", false, true, true, "1", BuildConfig.MODULES, "")
        return Request(epoch = 1, base = 0, serial = 1, body = Body.Mount(environment, snapshot))
    }

    private val lifecycleBatch = Body.Batch(listOf(Event.Foreground(false), Event.Foreground(true)))

    private fun batchRequest(base: Int) =
        Request(epoch = 1, base = base, serial = base + 128, body = lifecycleBatch)

    private fun exchange(request: Request): Frame =
        Wire.decode(NativeBridge.exchange(Wire.encode(request)))

    private fun assertSequence(request: Request, frame: Frame) {
        assertEquals(request.epoch, frame.epoch)
        assertEquals(request.base, frame.base)
        assertEquals(request.base + 1, frame.revision)
        assertEquals(request.serial, frame.serial)
    }

    private fun assertMount(request: Request, frame: Frame) {
        assertSequence(request, frame)
        assertTrue(frame.snapshot.isNotEmpty())
        val root = frame.operations.filterIsInstance<Op.ReplaceScreen>().single()
        assertTrue(frame.operations.contains(Op.CreateView(root.id, Kind.Screen)))
        val theme = frame.operations.filterIsInstance<Op.SetTheme>().single().theme
        assertTrue(theme.highContrast)
        assertTrue(theme.reducedMotion)
    }

    private fun assertBatch(request: Request, frame: Frame, snapshot: ByteArray) {
        assertSequence(request, frame)
        assertTrue(frame.operations.isEmpty())
        assertArrayEquals(snapshot, frame.snapshot)
    }

    private fun assertRejected(code: Int, packet: ByteArray) {
        val error =
            assertThrows(BridgeException::class.java) { Wire.decode(NativeBridge.exchange(packet)) }
        assertEquals(code, error.code)
    }

    private fun measure(name: String, warmup: Int, samples: Int, sample: () -> Long) {
        repeat(warmup) { check(sample() >= 0L) }
        val durations = LongArray(samples) { sample() }.apply { sort() }
        val p50 = durations[(samples * 50 + 99) / 100 - 1]
        val p95 = durations[(samples * 95 + 99) / 100 - 1]
        Log.i("NativeBenchmark", "BENCH $name $p50 $p95 $samples")
    }

    private fun onNativeWorker(action: () -> Unit) {
        val task = FutureTask {
            NativeBridge.load()
            try {
                action()
            } finally {
                NativeBridge.close()
            }
        }
        val worker = Thread(task, "NativeBenchmark").apply { isDaemon = true }
        worker.start()
        try {
            task.get(30, TimeUnit.SECONDS)
        } catch (error: ExecutionException) {
            throw error.cause ?: error
        } finally {
            task.cancel(true)
        }
    }
}
