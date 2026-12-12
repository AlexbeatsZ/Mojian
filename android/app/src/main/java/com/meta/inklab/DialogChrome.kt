package com.meta.inklab

import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.shape.MaterialShapeDrawable
import kotlin.math.roundToInt

/** Dialog controls only. Keep the compact editor and document presentation independent. */
internal enum class DialogAction { PRIMARY, SUPPORTING, DISMISS, DESTRUCTIVE }

private fun enabledColors(normal: Int, disabled: Int) = ColorStateList(
    arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
    intArrayOf(disabled, normal),
)

internal fun Button.styleDialogAction(palette: ChromePalette, role: DialogAction) {
    fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    val (fill, label) = when (role) {
        DialogAction.PRIMARY -> palette.primary to palette.onPrimary
        DialogAction.SUPPORTING -> palette.selected to palette.onSelected
        DialogAction.DISMISS -> Color.TRANSPARENT to palette.primary
        DialogAction.DESTRUCTIVE -> palette.error to palette.onError
    }
    val disabledFill = if (role == DialogAction.DISMISS) Color.TRANSPARENT else ColorUtils.setAlphaComponent(palette.text, 31)
    val fills = enabledColors(fill, disabledFill)
    setTextColor(enabledColors(label, ColorUtils.setAlphaComponent(palette.text, 97)))
    setUiTextSize(R.dimen.ui_text_body)
    isAllCaps = false
    minHeight = dp(48)
    minimumHeight = dp(48)
    minWidth = dp(72)
    setPaddingRelative(dp(16), dp(8), dp(16), dp(8))
    if (this is MaterialButton) {
        backgroundTintList = fills
        rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(label, 31))
        strokeWidth = 0
        cornerRadius = dp(24)
    } else {
        // An Activity without an AppCompat inflater can receive platform AlertDialog buttons.
        background = InsetDrawable(chromeBackground(context, Color.WHITE, label, 24f), dp(2), dp(4), dp(2), dp(4))
        backgroundTintList = fills
    }
}

internal fun ChromePalette.dialog(context: Context) = MaterialAlertDialogBuilder(context).apply {
    (background as? MaterialShapeDrawable)?.fillColor = ColorStateList.valueOf(high)
}

internal fun MaterialAlertDialogBuilder.showStyled(
    palette: ChromePalette,
    style: Pair<Int, DialogAction>,
    vararg styles: Pair<Int, DialogAction>,
): AlertDialog = show().apply {
    getButton(style.first)?.styleDialogAction(palette, style.second)
    styles.forEach { (button, role) -> getButton(button)?.styleDialogAction(palette, role) }
}

/** Keeps all actions in one footer, stacking them when their scaled labels no longer fit. */
internal class DialogActionBar(context: Context) : LinearLayout(context) {
    private val gap = (8 * resources.displayMetrics.density).roundToInt()

    init {
        gravity = Gravity.END
        setPadding(gap, gap, gap, gap)
    }

    fun addAction(button: Button) {
        addView(button, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        val actions = (0 until childCount).map(::getChildAt).filter { it.visibility != View.GONE }
        val required = actions.sumOf { button ->
            button.measure(unspecified, unspecified)
            button.measuredWidth
        } + (actions.size - 1).coerceAtLeast(0) * gap
        val available = View.MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val stacked = required > available
        orientation = if (stacked) VERTICAL else HORIZONTAL
        actions.forEachIndexed { index, action ->
            val params = action.layoutParams as LayoutParams
            params.width = if (stacked) LayoutParams.MATCH_PARENT else LayoutParams.WRAP_CONTENT
            params.marginStart = if (!stacked && index > 0) gap else 0
            params.topMargin = if (stacked && index > 0) gap else 0
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

internal fun EditText.styleDialogField(palette: ChromePalette) {
    setUiTextSize(R.dimen.ui_text_body)
    setTextColor(palette.text)
    backgroundTintList = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
        intArrayOf(palette.primary, palette.outline),
    )
}

internal fun CheckBox.styleDialogCheck(palette: ChromePalette) {
    setUiTextSize(R.dimen.ui_text_body)
    setTextColor(palette.text)
    buttonTintList = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
        intArrayOf(palette.primary, palette.muted),
    )
}

internal fun MaterialSwitch.styleChromeSwitch(palette: ChromePalette) {
    val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
    thumbTintList = ColorStateList(states, intArrayOf(palette.onPrimary, palette.outline))
    trackTintList = ColorStateList(states, intArrayOf(palette.primary, palette.high))
    setUiTextSize(R.dimen.ui_text_body)
    setTextColor(palette.text)
}
