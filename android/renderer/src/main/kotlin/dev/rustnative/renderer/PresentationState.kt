package dev.rustnative.renderer

import android.os.Bundle
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

internal sealed interface ViewportAnchor {
    val id: Int

    data class Scroll(override val id: Int, val offset: Int) : ViewportAnchor

    data class Rows(
        override val id: Int,
        val index: Int,
        val key: Int,
        val offset: Int,
    ) : ViewportAnchor
}

internal data class EditorAnchor(val id: Int, val kind: Kind, val start: Int, val end: Int)

/** A versioned bundle of integers. The renderer stores no text or Android hierarchy state. */
internal data class PresentationState(
    val rootId: Int,
    val viewports: List<ViewportAnchor>,
    val editor: EditorAnchor?,
) {
    fun toBundle(): Bundle =
        Bundle().apply {
            putInt("version", VERSION)
            putInt("root", rootId)
            val viewportData = IntArray(viewports.size * ENTRY_SIZE)
            for ((index, anchor) in viewports.withIndex()) {
                val start = index * ENTRY_SIZE
                viewportData[start] = anchor.id
                when (anchor) {
                    is ViewportAnchor.Scroll -> {
                        viewportData[start + 1] = SCROLL
                        viewportData[start + 2] = anchor.offset
                    }
                    is ViewportAnchor.Rows -> {
                        viewportData[start + 1] = ROWS
                        viewportData[start + 2] = anchor.offset
                        viewportData[start + 3] = anchor.index
                        viewportData[start + 4] = anchor.key
                    }
                }
            }
            putIntArray("viewports", viewportData)
            editor?.let {
                putIntArray("editor", intArrayOf(it.id, it.kind.ordinal, it.start, it.end))
            }
        }

    companion object {
        const val MAX_VIEWPORTS = 64
        const val MAX_SCROLL = 0x00ff_ffff
        private const val VERSION = 1
        private const val ENTRY_SIZE = 5
        private const val SCROLL = 1
        private const val ROWS = 2
        private const val MAX_ROW_OFFSET = 0x000f_ffff

        fun fromBundle(bundle: Bundle?): PresentationState? {
            if (bundle == null) return null
            return try {
                val root = bundle.getInt("root")
                if (bundle.getInt("version") != VERSION || root <= 0) return null
                val views = decodeViewports(bundle.getIntArray("viewports"))
                val editor = decodeEditor(bundle.getIntArray("editor"))
                PresentationState(root, views, editor)
            } catch (_: RuntimeException) {
                // A malformed saved Bundle should not prevent mounting the screen.
                null
            }
        }

        private fun decodeViewports(data: IntArray?): List<ViewportAnchor> {
            if (
                data == null ||
                    data.size > MAX_VIEWPORTS * ENTRY_SIZE ||
                    data.size % ENTRY_SIZE != 0
            ) {
                return emptyList()
            }
            val seen = mutableSetOf<Int>()
            return buildList {
                for (start in data.indices step ENTRY_SIZE) {
                    val id = data[start]
                    if (id <= 0 || !seen.add(id)) continue
                    val offset = data[start + 2]
                    when (data[start + 1]) {
                        SCROLL ->
                            if (offset in 0..MAX_SCROLL) add(ViewportAnchor.Scroll(id, offset))
                        ROWS -> {
                            val index = data[start + 3]
                            val key = data[start + 4]
                            if (
                                offset in -MAX_ROW_OFFSET..MAX_ROW_OFFSET &&
                                    index in 0 until Wire.MAX_ROWS &&
                                    key >= 0
                            ) {
                                add(ViewportAnchor.Rows(id, index, key, offset))
                            }
                        }
                    }
                }
            }
        }

        private fun decodeEditor(data: IntArray?): EditorAnchor? {
            if (
                data?.size != 4 ||
                    data[0] <= 0 ||
                    data[2] !in 0..Wire.MAX_TEXT_BYTES ||
                    data[3] !in 0..Wire.MAX_TEXT_BYTES
            ) {
                return null
            }
            val kind = Kind.entries.getOrNull(data[1])
            if (kind != Kind.TextField && kind != Kind.SearchField) return null
            return EditorAnchor(data[0], kind, data[2], data[3])
        }

        fun captureRows(id: Int, list: RecyclerView): ViewportAnchor.Rows? {
            val layout = list.layoutManager as? LinearLayoutManager ?: return null
            val first = layout.findFirstVisibleItemPosition()
            if (first == RecyclerView.NO_POSITION) return null
            val child = layout.findViewByPosition(first) ?: return null
            val position =
                list.getChildAdapterPosition(child).takeIf { it != RecyclerView.NO_POSITION }
                    ?: first
            if (position !in 0 until Wire.MAX_ROWS) return null
            val key =
                list.getChildItemId(child).takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt() ?: 0
            val topMargin = (child.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0
            val offset =
                (layout.getDecoratedTop(child) - topMargin - list.paddingTop).coerceIn(
                    -MAX_ROW_OFFSET,
                    MAX_ROW_OFFSET,
                )
            return ViewportAnchor.Rows(id, position, key, offset)
        }

        fun restoreRows(anchor: ViewportAnchor.Rows, list: RecyclerView): ViewportAnchor.Rows? {
            val layout = list.layoutManager as? LinearLayoutManager ?: return null
            val adapter = list.adapter ?: return null
            val count = adapter.itemCount
            if (count == 0) return null
            val fallback = anchor.index.coerceAtMost(count - 1)
            val key = anchor.key.toLong()
            val position =
                if (key == 0L || !adapter.hasStableIds() || adapter.getItemId(fallback) == key) {
                    fallback
                } else {
                    (0 until count).firstOrNull { adapter.getItemId(it) == key } ?: fallback
                }
            list.stopScroll()
            layout.scrollToPositionWithOffset(position, anchor.offset)
            val restoredKey =
                adapter.getItemId(position).takeIf { it in 1L..Int.MAX_VALUE.toLong() }
            return anchor.copy(index = position, key = restoredKey?.toInt() ?: 0)
        }
    }
}
