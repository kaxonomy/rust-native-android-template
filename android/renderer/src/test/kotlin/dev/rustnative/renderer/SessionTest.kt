package dev.rustnative.renderer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionTest {
    @Test
    fun reattachDrainsOldActionsAndMountsWithCommittedSnapshot() {
        val harness = Harness()
        var oldFrames = 0
        var newFrames = 0
        harness.attach { oldFrames++ }
        harness.accept(harness.next(), snapshot = 1)
        harness.session.send(Event.Tap(3))
        val oldBatch = harness.next()
        harness.session.send(Event.Edit(4, "old screen"))
        harness.session.send(Event.Back)
        harness.session.detach()
        harness.attach(saved = byteArrayOf(99)) { newFrames++ }
        harness.session.send(Event.Link("app://new"))
        assertTrue(harness.requests.isEmpty())

        harness.accept(oldBatch, snapshot = 2)
        val drained = harness.next()
        assertEquals(oldBatch.epoch, drained.epoch)
        assertEquals(oldBatch.serial + 1, drained.serial)
        assertEquals(2, drained.base)
        assertEquals(listOf(Event.Edit(4, "old screen"), Event.Back), batch(drained))
        harness.accept(drained, snapshot = 3)

        val remount = harness.next()
        assertNotEquals(drained.epoch, remount.epoch)
        assertEquals(0, remount.base)
        assertArrayEquals(byteArrayOf(3), (remount.body as Body.Mount).snapshot)
        assertEquals(1, oldFrames)
        assertEquals(0, newFrames)
        harness.accept(remount, snapshot = 4)

        val newBatch = harness.next()
        assertEquals(remount.epoch, newBatch.epoch)
        assertEquals(listOf(Event.Link("app://new")), batch(newBatch))
        assertEquals(1, newFrames)
    }

    @Test
    fun mountsOnlyTheLatestWaitingAttachmentAndKeepsItsStartupEvents() {
        val harness = Harness()
        harness.attach()
        val first = harness.next()
        harness.session.detach()
        harness.attach { error("The superseded renderer drew a frame") }
        harness.session.send(Event.Link("app://during-recreation"))
        harness.session.detach()
        harness.attach()
        harness.session.send(Event.Foreground(true))
        assertTrue(harness.requests.isEmpty())

        harness.accept(first, snapshot = 1)
        val latest = harness.next()
        assertEquals(first.epoch + 2, latest.epoch)
        harness.accept(latest, snapshot = 2)
        assertEquals(
            listOf(Event.Link("app://during-recreation"), Event.Foreground(true)),
            batch(harness.next()),
        )
    }

    @Test
    fun coalescesOnlyAdjacentEditsToTheSameFieldAndAdjacentForegroundChanges() {
        val harness = Harness()
        harness.attach()
        val mount = harness.next()
        harness.session.send(Event.Edit(1, "a"))
        harness.session.send(Event.Edit(1, "ab"))
        harness.session.send(Event.Edit(2, "x"))
        harness.session.send(Event.Edit(1, "abc"))
        harness.session.send(Event.Foreground(false))
        harness.session.send(Event.Foreground(true))
        harness.session.send(Event.Tap(3))
        harness.session.send(Event.Edit(1, "abcd"))
        harness.accept(mount, snapshot = 1)

        assertEquals(
            listOf(
                Event.Edit(1, "ab"),
                Event.Edit(2, "x"),
                Event.Edit(1, "abc"),
                Event.Foreground(true),
                Event.Tap(3),
                Event.Edit(1, "abcd"),
            ),
            batch(harness.next()),
        )
    }

    @Test
    fun acknowledgesAnEditOnlyAfterItsFrameAndWaitsForUiApplyBeforeSendingAgain() {
        val harness = Harness()
        val pendingDuringRender = mutableListOf<Boolean>()
        harness.attach { frame ->
            pendingDuringRender.add(harness.session.hasPendingEdit(1))
            if (frame.revision == 3) harness.session.send(Event.Back)
            assertTrue(harness.requests.isEmpty())
        }
        harness.accept(harness.next(), snapshot = 1)
        harness.session.send(Event.Edit(1, "a"))
        val one = harness.next()
        assertTrue(harness.session.hasPendingEdit(1))
        assertFalse(harness.session.hasPendingEdit(2))
        harness.session.send(Event.Edit(1, "ab"))
        harness.accept(one, snapshot = 2)
        val two = harness.next()
        assertTrue(harness.session.hasPendingEdit(1))
        harness.accept(two, snapshot = 3)

        assertEquals(listOf(false, true, false), pendingDuringRender)
        assertEquals(listOf(Event.Back), batch(harness.next()))
    }

    @Test
    fun capsBatchesByActionCountAndEncodedSize() {
        val harness = Harness()
        harness.attach()
        val mount = harness.next()
        repeat(Wire.MAX_ACTIONS + 1) { harness.session.send(Event.Tap(1)) }
        val edits = List(20) { index -> Event.Edit(index + 1, "a".repeat(Wire.MAX_TEXT_BYTES)) }
        edits.forEach(harness.session::send)
        harness.accept(mount, snapshot = 1)

        val countLimited = harness.next()
        assertEquals(Wire.MAX_ACTIONS, batch(countLimited).size)
        harness.accept(countLimited, snapshot = 2)

        val byteLimited = harness.next()
        assertTrue(batch(byteLimited).size in 2..20)
        assertTrue(Wire.encode(byteLimited).size <= Wire.MAX_REQUEST_BYTES)
        harness.accept(byteLimited, snapshot = 3)
        val remainder = harness.next()
        assertTrue(Wire.encode(remainder).size <= Wire.MAX_REQUEST_BYTES)
        assertEquals(listOf(Event.Tap(1)) + edits, batch(byteLimited) + batch(remainder))
    }

    @Test
    fun aSequenceGapRemountsOnceWithoutReplayingActions() {
        val harness = Harness()
        val rendered = mutableListOf<Int>()
        harness.attach { rendered.add(it.revision) }
        harness.accept(harness.next(), snapshot = 1)
        harness.session.send(Event.Tap(1))
        val gap = harness.next()
        harness.session.send(Event.Edit(2, "pending"))
        harness.accept(gap, snapshot = 9, revision = 3)

        val recovery = harness.next()
        assertNotEquals(gap.epoch, recovery.epoch)
        assertEquals(0, recovery.base)
        assertArrayEquals(byteArrayOf(1), (recovery.body as Body.Mount).snapshot)
        assertFalse(harness.session.hasPendingEdit(2))
        harness.accept(recovery, snapshot = 9, revision = 2)

        assertTrue(harness.requests.isEmpty())
        assertEquals(listOf(1), rendered)
        assertEquals(listOf(SessionProblem.Sequence, SessionProblem.Sequence), harness.problems)
        assertEquals(1, harness.failures)
    }

    @Test
    fun aFailureFromAnOldAttachmentDoesNotDiscardNewStartupEvents() {
        val harness = Harness()
        harness.attach()
        harness.accept(harness.next(), snapshot = 1)
        harness.session.send(Event.Tap(1))
        val oldBatch = harness.next()
        harness.session.send(Event.Back)
        harness.session.detach()
        harness.attach()
        harness.session.send(Event.Link("app://new"))

        harness.session.receive(oldBatch, SessionReply.Failed(SessionProblem.Exchange))
        val mount = harness.next()
        assertArrayEquals(byteArrayOf(1), (mount.body as Body.Mount).snapshot)
        harness.accept(mount, snapshot = 2)
        assertEquals(listOf(Event.Link("app://new")), batch(harness.next()))
        assertEquals(0, harness.failures)
        assertEquals(listOf(SessionProblem.Exchange), harness.problems)
    }

    @Test
    fun overflowSignalsFailureAndDropsTheUnsentQueue() {
        val harness = Harness()
        harness.attach { error("Rendering should stop after overflow") }
        val mount = harness.next()
        repeat(255) { harness.session.send(Event.Tap(1)) }
        harness.session.send(Event.Edit(2, "first"))
        harness.session.send(Event.Edit(2, "coalesced"))
        assertEquals(0, harness.failures)
        harness.session.send(Event.Tap(3))
        assertEquals(1, harness.failures)
        assertFalse(harness.session.hasPendingEdit(2))
        harness.accept(mount, snapshot = 1)
        assertTrue(harness.requests.isEmpty())
        assertEquals(listOf(SessionProblem.Overloaded), harness.problems)
    }

    @Test
    fun closeClearsPendingEditsAndIgnoresLateReplies() {
        val harness = Harness()
        harness.attach { error("A closed session drew a frame") }
        val mount = harness.next()
        harness.session.send(Event.Edit(1, "pending"))
        assertTrue(harness.session.hasPendingEdit(1))

        harness.session.close()
        harness.accept(mount, snapshot = 1)
        harness.attach()
        harness.session.send(Event.Tap(1))
        assertTrue(harness.requests.isEmpty())
        assertFalse(harness.session.hasPendingEdit(1))
        assertArrayEquals(ByteArray(0), harness.session.snapshot)
    }

    private fun batch(request: Request): List<Event> = (request.body as Body.Batch).events

    private class Harness {
        val requests = ArrayDeque<Request>()
        val problems = mutableListOf<SessionProblem>()
        val session = Session(requests::addLast, { problems.add(it) })
        var failures = 0

        fun attach(saved: ByteArray? = null, render: (Frame) -> Unit = {}) {
            session.attach(ENVIRONMENT, saved, render) { failures++ }
        }

        fun next(): Request = requests.removeFirst()

        fun accept(request: Request, snapshot: Int, revision: Int = request.base + 1) {
            val frame =
                Frame(
                    request.epoch,
                    request.base,
                    revision,
                    request.serial,
                    false,
                    byteArrayOf(snapshot.toByte()),
                    emptyList(),
                )
            session.receive(request, SessionReply.FrameReceived(frame))
        }
    }

    private companion object {
        val ENVIRONMENT = Environment("Example", "", "en", false, false, false, "", "", "")
    }
}
