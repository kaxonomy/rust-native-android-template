package dev.rustnative.renderer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class VirtualListTest {
    @Test
    fun changesOneRowInTenThousandWithoutReplacingOtherRows() {
        val source = List(10_000) { row(it + 1) }
        val rows = VirtualListRows()
        assertEquals(VirtualListRows.Update.Spliced, rows.splice(0, 0, source))

        val position = 5_000
        val edited = source[position].copy(title = "Updated", subtitle = "Details")
        assertEquals(VirtualListRows.Update.Changed, rows.splice(position, 1, listOf(edited)))

        assertEquals(source.size, rows.size)
        source.forEachIndexed { index, row ->
            assertSame(if (index == position) edited else row, rows[index])
        }
    }

    @Test
    fun splicesOnlyTheAffectedRangeAndAllowsReusingItsKeys() {
        val rows = VirtualListRows()
        rows.splice(0, 0, listOf(row(1), row(2), row(3), row(4)))

        assertEquals(
            VirtualListRows.Update.Spliced,
            rows.splice(1, 2, listOf(row(3), row(5), row(2))),
        )
        assertEquals(listOf(1, 3, 5, 2, 4), keys(rows))

        assertEquals(VirtualListRows.Update.Spliced, rows.splice(1, 1, emptyList()))
        assertEquals(VirtualListRows.Update.Spliced, rows.splice(rows.size, 0, listOf(row(3))))
        assertEquals(VirtualListRows.Update.None, rows.splice(rows.size, 0, emptyList()))
        assertEquals(listOf(1, 5, 2, 4, 3), keys(rows))
    }

    @Test
    fun leavesRowsAndKeysIntactAfterAnInvalidSplice() {
        val rows = VirtualListRows()
        val source = listOf(row(1), row(2), row(3))
        rows.splice(0, 0, source)

        val invalid =
            listOf(
                Triple(-1, 1, listOf(row(4))),
                Triple(4, 0, listOf(row(4))),
                Triple(1, -1, listOf(row(4))),
                Triple(1, Int.MAX_VALUE, emptyList()),
                Triple(1, 1, listOf(row(4), row(0))),
                Triple(1, 1, listOf(row(4), row(3))),
                Triple(1, 1, listOf(row(4), row(4))),
            )
        for ((index, remove, replacement) in invalid) {
            assertThrows(IllegalArgumentException::class.java) {
                rows.splice(index, remove, replacement)
            }
            assertEquals(source, List(rows.size) { rows[it] })
        }

        assertEquals(VirtualListRows.Update.Spliced, rows.splice(1, 1, listOf(row(4))))
        assertEquals(listOf(1, 4, 3), keys(rows))
    }

    @Test
    fun rejectsGrowthPastTheRowLimitBeforeMutatingEitherCollection() {
        val rows = VirtualListRows()
        val source = List(Wire.MAX_ROWS) { row(it + 1) }
        rows.splice(0, 0, source)
        assertEquals(Wire.MAX_ROWS, rows.size)

        val highestKey = row(Int.MAX_VALUE)
        assertThrows(IllegalArgumentException::class.java) {
            rows.splice(rows.size - 1, 1, listOf(highestKey, row(Wire.MAX_ROWS + 1)))
        }
        assertEquals(source, List(rows.size) { rows[it] })

        assertEquals(
            VirtualListRows.Update.Spliced,
            rows.splice(rows.size - 1, 1, listOf(highestKey)),
        )
        assertEquals(highestKey, rows[rows.size - 1])
        assertEquals(Wire.MAX_ROWS, rows.size)

        rows.clear()
        assertEquals(0, rows.size)
        assertEquals(VirtualListRows.Update.Spliced, rows.splice(0, 0, listOf(highestKey)))
    }

    private fun row(key: Int) = ListRow(key, "Row $key", "")

    private fun keys(rows: VirtualListRows) = List(rows.size) { rows[it].key }
}
