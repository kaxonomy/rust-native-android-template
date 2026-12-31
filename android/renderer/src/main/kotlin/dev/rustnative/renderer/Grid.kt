package dev.rustnative.renderer

import android.content.Context
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.GridLayout

internal data class GridChild(
    val view: View,
    val style: Style,
    val visible: Boolean,
    val textual: Boolean,
)

internal class NativeGrid(context: Context) : GridLayout(context), NativeViews.Reorderable {
    fun position(columns: Int, gap: Int, children: List<GridChild>, palette: ViewPalette) {
        if (columnCount != columns) {
            for (child in children) child.view.layoutParams = LayoutParams()
            columnCount = columns
        }
        var cell = 0
        for (child in children) {
            if (!child.visible) {
                child.view.layoutParams = LayoutParams()
                continue
            }
            val row = cell / columns
            val column = cell % columns
            val style = child.style
            val margin = palette.dp(style.margin)
            child.view.layoutParams =
                LayoutParams(spec(row, TOP), spec(column, FILL, 1f)).apply {
                    width = if (style.width == 0 || child.textual) 0 else palette.dp(style.width)
                    height =
                        if (style.height == 0 || child.textual) WRAP_CONTENT
                        else palette.dp(style.height)
                    marginStart = margin + if (column == 0) 0 else gap / 2
                    marginEnd = margin + if (column == columns - 1) 0 else gap - gap / 2
                    topMargin = margin + if (row == 0) 0 else gap
                    bottomMargin = margin
                }
            cell++
        }
    }

    override fun move(view: View, index: Int) {
        val params = view.layoutParams
        detachViewFromParent(view)
        attachViewToParent(view, index, params)
        requestLayout()
        invalidate()
    }
}
