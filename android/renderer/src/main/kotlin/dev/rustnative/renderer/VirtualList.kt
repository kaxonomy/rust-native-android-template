package dev.rustnative.renderer

import android.content.Context
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.MainThread
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

@MainThread
internal class VirtualList(
    context: Context,
    id: Int,
    private val send: (Event) -> Unit,
    private val palette: ViewPalette = ViewPalette(context),
) : RecyclerView(context) {
    private val listId = id
    private val rows = VirtualListRows()
    private val rowAdapter = RowAdapter()

    init {
        layoutManager = LinearLayoutManager(context)
        itemAnimator = null
        recycledViewPool.setMaxRecycledViews(ROW_VIEW_TYPE, MAX_RECYCLED_ROWS)
        adapter = rowAdapter
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        // A scrolling parent may measure with no height bound. Limit the list to a viewport.
        val boundedHeight =
            if (MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED) {
                MeasureSpec.makeMeasureSpec(
                    resources.displayMetrics.heightPixels,
                    MeasureSpec.AT_MOST,
                )
            } else {
                heightSpec
            }
        super.onMeasure(widthSpec, boundedHeight)
    }

    override fun scrollToPosition(position: Int) {
        require(position >= 0) { "Invalid list scroll position" }
        if (position < rows.size) super.scrollToPosition(position)
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        for (index in 0 until childCount) getChildAt(index).isEnabled = enabled
    }

    fun refreshTheme() {
        for (index in 0 until childCount) (getChildAt(index) as RowView).refreshTheme()
    }

    fun splice(index: Int, remove: Int, rows: List<ListRow>) {
        check(adapter === rowAdapter) { "List is closed" }
        when (this.rows.splice(index, remove, rows)) {
            VirtualListRows.Update.None -> Unit
            VirtualListRows.Update.Changed -> rowAdapter.notifyItemRangeChanged(index, rows.size)
            VirtualListRows.Update.Spliced -> {
                if (remove > 0) rowAdapter.notifyItemRangeRemoved(index, remove)
                if (rows.isNotEmpty()) rowAdapter.notifyItemRangeInserted(index, rows.size)
            }
        }
    }

    fun close() {
        if (adapter !== rowAdapter) return
        stopScroll()
        adapter = null
        recycledViewPool.clear()
        rows.clear()
    }

    private inner class RowAdapter : Adapter<RowHolder>() {
        init {
            setHasStableIds(true)
        }

        override fun getItemCount(): Int = rows.size

        override fun getItemId(position: Int): Long = rows[position].key.toLong()

        override fun getItemViewType(position: Int): Int = ROW_VIEW_TYPE

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowHolder =
            RowHolder(RowView(parent.context, palette))

        override fun onBindViewHolder(holder: RowHolder, position: Int) {
            val row = rows[position]
            holder.rowView.bind(row)
            holder.rowView.setOnClickListener {
                val current = holder.bindingAdapterPosition
                if (
                    this@VirtualList.isEnabled &&
                        current in 0 until rows.size &&
                        rows[current].key == row.key
                ) {
                    send(Event.Select(listId, row.key))
                }
            }
        }

        override fun onViewAttachedToWindow(holder: RowHolder) {
            holder.rowView.isEnabled = this@VirtualList.isEnabled
            holder.rowView.refreshTheme()
        }

        override fun onViewRecycled(holder: RowHolder) {
            holder.rowView.setOnClickListener(null)
        }
    }

    private class RowHolder(val rowView: RowView) : ViewHolder(rowView)

    private class RowView(context: Context, private val palette: ViewPalette) :
        LinearLayout(context) {
        private val title = TextView(context)
        private val subtitle = TextView(context)
        private var styledTheme: Theme? = null

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            isFocusable = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isScreenReaderFocusable = true

            val horizontal = palette.dp(16)
            val vertical = palette.dp(8)
            setPaddingRelative(horizontal, vertical, horizontal, vertical)
            for (text in listOf(title, subtitle)) {
                text.isFocusable = false
                text.textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                text.isDuplicateParentStateEnabled = true
                addView(text, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        }

        fun bind(row: ListRow) {
            refreshTheme()
            title.text = row.title
            subtitle.text = row.subtitle
            subtitle.visibility = if (row.subtitle.isEmpty()) View.GONE else View.VISIBLE
        }

        fun refreshTheme() {
            if (styledTheme === palette.theme) return
            styledTheme = palette.theme
            minimumHeight = palette.dp(maxOf(64, palette.theme.controlHeight))
            foreground = palette.ripple(Color.Text)
            palette.applyText(title, Typography.Body)
            palette.applyText(subtitle, Typography.Label, Color.Muted)
        }
    }

    private companion object {
        const val ROW_VIEW_TYPE = 0
        const val MAX_RECYCLED_ROWS = 12
    }
}

/** The rows and stable keys owned by one adapter. Validate an entire splice before mutating it. */
internal class VirtualListRows {
    enum class Update {
        None,
        Changed,
        Spliced,
    }

    private val rows = ArrayList<ListRow>()
    private val keys = HashSet<Int>()

    val size: Int
        get() = rows.size

    operator fun get(index: Int): ListRow = rows[index]

    fun splice(index: Int, remove: Int, replacement: List<ListRow>): Update {
        require(index in 0..size && remove in 0..(size - index)) { "Invalid list splice range" }
        require(replacement.size <= Wire.MAX_ROWS - (size - remove)) { "Too many list rows" }
        if (remove == 0 && replacement.isEmpty()) return Update.None

        if (
            remove == replacement.size &&
                replacement.withIndex().all { (offset, row) -> rows[index + offset].key == row.key }
        ) {
            for ((offset, row) in replacement.withIndex()) rows[index + offset] = row
            return Update.Changed
        }

        val removed = rows.subList(index, index + remove)
        val removedKeys = removed.mapTo(HashSet()) { it.key }
        val replacementKeys = HashSet<Int>()
        for (row in replacement) {
            require(row.key > 0) { "Invalid list row key" }
            require(replacementKeys.add(row.key) && (row.key !in keys || row.key in removedKeys)) {
                "Duplicate list row key"
            }
        }

        if (remove > 0) removed.clear()
        if (replacement.isNotEmpty()) rows.addAll(index, replacement)
        keys.removeAll(removedKeys)
        keys.addAll(replacementKeys)
        return Update.Spliced
    }

    fun clear() {
        rows.clear()
        keys.clear()
    }
}
