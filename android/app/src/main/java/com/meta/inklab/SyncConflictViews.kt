package com.meta.inklab

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke
import com.google.android.material.button.MaterialButton

internal object ConflictColors {
    val REMOTE = ConflictMark.ADD.color
    val LOCAL = ConflictMark.DELETE.color
    val CHANGED = ConflictMark.MODIFY.color
}

/**
 * Read-only diff over the canvas: strokes the server lacks tinted red, strokes changed on both sides
 * yellow, server-only strokes as a translucent green layer. Never consumes input.
 */
internal class ConflictPreviewLayer(context: Context) : View(context) {
    private val renderer = CanvasStrokeRenderer.create()
    private val documentToView = Matrix()
    private var remote: List<Stroke> = emptyList()
    private var local: List<Stroke> = emptyList()
    private var changed: List<Stroke> = emptyList()
    private val remotePaint = Paint().apply { colorFilter = PorterDuffColorFilter(ConflictColors.REMOTE, PorterDuff.Mode.SRC_IN); alpha = 210 }
    private val localPaint = Paint().apply { colorFilter = PorterDuffColorFilter(ConflictColors.LOCAL, PorterDuff.Mode.SRC_IN); alpha = 230 }
    private val changedPaint = Paint().apply { colorFilter = PorterDuffColorFilter(ConflictColors.CHANGED, PorterDuff.Mode.SRC_IN); alpha = 230 }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    val active get() = remote.isNotEmpty() || local.isNotEmpty() || changed.isNotEmpty()

    fun show(remote: List<Stroke>, local: List<Stroke>, changed: List<Stroke>) {
        this.remote = remote
        this.local = local
        this.changed = changed
        invalidate()
    }

    fun clear() = show(emptyList(), emptyList(), emptyList())

    fun setViewport(matrix: Matrix) {
        documentToView.set(matrix)
        if (active) invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        draw(canvas, local, localPaint)
        draw(canvas, changed, changedPaint)
        draw(canvas, remote, remotePaint)
    }

    private fun draw(canvas: Canvas, strokes: List<Stroke>, paint: Paint) {
        if (strokes.isEmpty()) return
        val save = canvas.saveLayer(null, paint)
        canvas.concat(documentToView)
        strokes.forEach { if (!SharedStrokeCodec.draw(canvas, it)) renderer.draw(canvas, it, documentToView) }
        canvas.restoreToCount(save)
    }
}

/** Top-of-canvas review bar: letter, counts, and the per-file choices. */
internal class ConflictReviewBar(context: Context, private var palette: ChromePalette) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).toInt()
    private val letter = TextView(context)
    private val summary = TextView(context)
    private val keepLocal = MaterialButton(context).apply { text = "保留本机" }
    private val takeRemote = MaterialButton(context).apply { text = "采用服务器" }
    private val keepBoth = MaterialButton(context).apply { text = "两边都要" }
    private var current: ConflictEntry? = null
    var onChoice: ((NativeSyncChoice) -> Unit)? = null

    init {
        orientation = VERTICAL
        isClickable = true // the bar sits on the canvas: touches on it must not draw
        setPadding(dp(10), dp(5), dp(6), dp(5))
        elevation = dp(3).toFloat()
        letter.apply {
            gravity = Gravity.CENTER
            setUiTextSize(R.dimen.ui_text_caption)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        summary.apply {
            setUiTextSize(R.dimen.ui_text_body)
            gravity = Gravity.CENTER_VERTICAL
        }
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(letter, LayoutParams(dp(18), LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
            addView(summary, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        applyPalette(palette)
        addView(DialogActionBar(context).apply {
            listOf(keepLocal to NativeSyncChoice.LOCAL, takeRemote to NativeSyncChoice.REMOTE, keepBoth to NativeSyncChoice.BOTH)
                .forEach { (view, choice) ->
                    view.setOnClickListener { onChoice?.invoke(choice) }
                    addAction(view)
                }
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun bind(entry: ConflictEntry) {
        if (current != entry) {
            current = entry
            styleActions(entry)
        }
        letter.text = entry.mark.letter
        letter.setTextColor(entry.mark.colorForBackground(palette.high))
        summary.text = SyncConflictReview.summaryText(entry.item.summary).ifEmpty { entry.label }
        keepBoth.visibility = if (entry.canKeepBoth) VISIBLE else GONE
        contentDescription = "同步冲突 ${entry.label} ${summary.text}"
    }

    fun setBusy(busy: Boolean) {
        listOf(keepLocal, takeRemote, keepBoth).forEach { it.isEnabled = !busy }
    }

    fun applyPalette(palette: ChromePalette) {
        this.palette = palette
        background = chromeSurface(context, palette.high, 16f, palette.line)
        summary.setTextColor(palette.text)
        current?.let { entry ->
            letter.setTextColor(entry.mark.colorForBackground(palette.high))
            styleActions(entry)
        }
    }

    private fun styleActions(entry: ConflictEntry) {
        keepLocal.styleDialogAction(palette, if (entry.canKeepBoth) DialogAction.SUPPORTING else DialogAction.PRIMARY)
        takeRemote.styleDialogAction(palette, if (entry.mark == ConflictMark.DELETE) DialogAction.DESTRUCTIVE else DialogAction.SUPPORTING)
        keepBoth.styleDialogAction(palette, DialogAction.PRIMARY)
    }
}

/** Colored M/A/D letter at the right of a navigation row. */
internal fun conflictLetter(context: Context, mark: ConflictMark, backgroundColor: Int): TextView = TextView(context).apply {
    text = mark.letter
    gravity = Gravity.CENTER
    setTextColor(mark.colorForBackground(backgroundColor))
    setUiTextSize(R.dimen.ui_text_caption)
    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    contentDescription = when (mark) { ConflictMark.MODIFY -> "冲突：两边都改过"; ConflictMark.ADD -> "冲突：服务器新增"; ConflictMark.DELETE -> "冲突：服务器已删除" }
}
