package com.meta.inklab

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT as MATCH
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT as WRAP
import android.view.Window
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.button.MaterialButton

internal class ShortcutOptions(
    private val context: Context,
    private val palette: ChromePalette,
    private val pen: XiaomiPenShortcutSettings,
    private val keyboard: KeyboardShortcutSettings,
    private val tools: List<ToolPreset>,
    private val drawingTools: List<ToolPreset>,
    private val onChanged: () -> Unit,
    private val refresh: () -> Unit,
) {
    private val stacked: Boolean
        get() = with(context.resources.configuration) {
            screenWidthDp - context.optionsSidebarWidthDp() - 36 < 290 || fontScale > 1.25f
        }

    fun build(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(20), dp(18), dp(24))
        addView(
            TextView(context).apply {
                text = "快捷键"
                setTextColor(palette.text)
                setUiTextSize(R.dimen.ui_text_page_title)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            },
            LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) },
        )
        addView(sectionTitle("触控笔"), LinearLayout.LayoutParams(MATCH, dp(36)))
        addView(horizontalDivider(), LinearLayout.LayoutParams(MATCH, dp(1)))
        addView(
            shortcutTimingRow("双击间隔", 150, 600, pen.doubleTapMillis.toInt()) { value ->
                pen.doubleTapMillis = value.toLong()
                onChanged()
            },
            LinearLayout.LayoutParams(MATCH, WRAP),
        )
        addView(
            shortcutTimingRow("按住阈值", 200, 1_200, pen.holdMillis.toInt()) { value ->
                pen.holdMillis = value.toLong()
                onChanged()
            },
            LinearLayout.LayoutParams(MATCH, WRAP),
        )
        XiaomiStylusKey.entries.forEach { key ->
            val profile = pen.profile(key)
            val label = if (key == XiaomiStylusKey.PAGE_UP) "上键（远离笔尖）" else "下键（靠近笔尖）"
            addView(sectionTitle(label), LinearLayout.LayoutParams(MATCH, dp(42)).apply { topMargin = dp(8) })
            addView(stylusBindingSettingsRow("单击", profile.single, holdOnly = false, allowLassoContext = true), LinearLayout.LayoutParams(MATCH, WRAP))
            addView(stylusBindingSettingsRow("双击", profile.double, holdOnly = false, allowLassoContext = false), LinearLayout.LayoutParams(MATCH, WRAP))
            addView(stylusBindingSettingsRow("按住", profile.hold, holdOnly = true, allowLassoContext = false), LinearLayout.LayoutParams(MATCH, WRAP))
        }

        addView(sectionTitle("键盘"), LinearLayout.LayoutParams(MATCH, dp(54)).apply { topMargin = dp(16) })
        addView(horizontalDivider(), LinearLayout.LayoutParams(MATCH, dp(1)))
        val actionsByCategory = ShortcutActionCatalog.actions(tools).groupBy(ShortcutActionDescriptor::category)
        ShortcutCategory.entries.forEach { category ->
            val actions = actionsByCategory[category].orEmpty()
            if (actions.isEmpty()) return@forEach
            addView(sectionTitle(category.label), LinearLayout.LayoutParams(MATCH, dp(38)))
            actions.forEach { descriptor ->
                addView(shortcutBindingRow(descriptor), LinearLayout.LayoutParams(MATCH, WRAP))
            }
        }
    }

    private fun shortcutTimingRow(title: String, minimum: Int, maximum: Int, current: Int, onChanged: (Int) -> Unit): View =
        LinearLayout(context).apply {
            orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            val valueLabel = context.settingsText("$current ms", R.dimen.ui_text_caption).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                setTextColor(palette.primary)
            }
            val titleLabel = context.settingsText(title, R.dimen.ui_text_compact).apply {
                setTextColor(palette.text)
            }
            val slider = SeekBar(context).apply {
                contentDescription = title
                styleChromeSeekBar(palette)
                max = maximum - minimum
                progress = current.coerceIn(minimum, maximum) - minimum
                setOnSeekBarChangeListener(
                    object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                            val value = minimum + progress
                            valueLabel.text = "$value ms"
                            if (fromUser) onChanged(value)
                        }

                        override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                        override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
                    },
                )
            }
            if (stacked) {
                addView(LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(titleLabel, LinearLayout.LayoutParams(0, WRAP, 1f))
                    addView(valueLabel, LinearLayout.LayoutParams(WRAP, WRAP))
                }, LinearLayout.LayoutParams(MATCH, WRAP))
                addView(slider, LinearLayout.LayoutParams(MATCH, dp(48)))
            } else {
                addView(titleLabel, LinearLayout.LayoutParams(dp(100), WRAP))
                addView(slider, LinearLayout.LayoutParams(0, dp(48), 1f))
                addView(valueLabel, LinearLayout.LayoutParams(dp(82), WRAP))
            }
        }

    private fun stylusBindingSettingsRow(
        title: String,
        binding: StylusActionBinding,
        holdOnly: Boolean,
        allowLassoContext: Boolean,
    ): View =
        bindingRow(title, R.dimen.ui_text_compact) {
            addView(
                valueButton(stylusBindingLabel(binding)).apply {
                    setOnClickListener { showStylusBindingChooser(this, binding, holdOnly, allowLassoContext) }
                },
                LinearLayout.LayoutParams(if (stacked) MATCH else dp(170), WRAP),
            )
        }

    private fun stylusBindingLabel(binding: StylusActionBinding): String =
        when (binding.type) {
            StylusBindingType.TOGGLE_TOOL,
            StylusBindingType.HOLD_TOOL -> tools.firstOrNull { it.id == binding.toolId }?.displayName ?: binding.type.label
            else -> binding.type.label
        }

    private fun showStylusBindingChooser(
        anchor: View,
        binding: StylusActionBinding,
        holdOnly: Boolean,
        allowLassoContext: Boolean,
    ) {
        val types =
            if (holdOnly) listOf(StylusBindingType.NONE, StylusBindingType.HOLD_TOOL)
            else buildList {
                add(StylusBindingType.NONE)
                add(StylusBindingType.TOGGLE_TOOL)
                if (allowLassoContext) add(StylusBindingType.LASSO_CONTEXT)
                add(StylusBindingType.UNDO)
                add(StylusBindingType.REDO)
                add(StylusBindingType.NEXT_TOOL)
                add(StylusBindingType.PREVIOUS_TOOL)
            }
        val items = types.map { type ->
            val toolSubmenu =
                if (type == StylusBindingType.TOGGLE_TOOL || type == StylusBindingType.HOLD_TOOL) {
                    drawingTools.map { tool ->
                        MojianCommandMenu.Item(
                            label = tool.displayName,
                            icon = when (tool.kind) {
                                DrawingToolKind.PEN -> "pen"
                                DrawingToolKind.HIGHLIGHTER -> "highlight"
                                DrawingToolKind.ERASER -> "eraser"
                                DrawingToolKind.SHAPE -> "shapes"
                                DrawingToolKind.LASSO -> "lasso"
                            },
                            checked = binding.type == type && binding.toolId == tool.id,
                            action = {
                                binding.type = type
                                binding.toolId = tool.id
                                onChanged()
                                refresh()
                            },
                        )
                    }
                } else emptyList()
            MojianCommandMenu.Item(
                label = type.label,
                icon = when (type) {
                    StylusBindingType.NONE -> "eye_off"
                    StylusBindingType.TOGGLE_TOOL, StylusBindingType.HOLD_TOOL -> "pen"
                    StylusBindingType.LASSO_CONTEXT -> "lasso"
                    StylusBindingType.UNDO, StylusBindingType.PREVIOUS_TOOL -> "arrow_undo"
                    StylusBindingType.REDO, StylusBindingType.NEXT_TOOL -> "arrow_redo"
                },
                checked = binding.type == type,
                submenu = toolSubmenu,
                action = if (toolSubmenu.isEmpty()) {
                    {
                        binding.type = type
                        binding.toolId = null
                        onChanged()
                        refresh()
                    }
                } else null,
            )
        }
        MojianCommandMenu.show(context, anchor, items, widthDp = 238)
    }

    private fun shortcutBindingRow(descriptor: ShortcutActionDescriptor): View =
        bindingRow(descriptor.label, R.dimen.ui_text_caption) {
            val chord = keyboard.bindings[descriptor.id]
            addView(
                valueButton(chord?.displayName ?: "未设置").apply {
                    setOnClickListener { showShortcutCaptureDialog(descriptor) }
                },
                if (stacked) LinearLayout.LayoutParams(0, WRAP, 1f) else LinearLayout.LayoutParams(dp(132), WRAP),
            )
            addView(
                context.settingsText("×", R.dimen.ui_text_body).apply {
                    gravity = Gravity.CENTER
                    contentDescription = "清除${descriptor.label}"
                    setTextColor(if (chord == null) palette.muted else palette.text)
                    isEnabled = chord != null
                    setOnClickListener {
                        keyboard.clear(descriptor.id)
                        onChanged()
                        refresh()
                    }
                },
                LinearLayout.LayoutParams(dp(48), dp(48)),
            )
        }

    private fun bindingRow(title: String, textSize: Int, controls: LinearLayout.() -> Unit): View =
        LinearLayout(context).apply {
            orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(4), dp(6), dp(4))
            addView(
                context.settingsText(title, textSize).apply { setTextColor(palette.text) },
                if (stacked) LinearLayout.LayoutParams(MATCH, WRAP) else LinearLayout.LayoutParams(0, WRAP, 1f),
            )
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                controls()
            }, LinearLayout.LayoutParams(if (stacked) MATCH else WRAP, WRAP))
        }

    private fun showShortcutCaptureDialog(descriptor: ShortcutActionDescriptor) {
        val capture = Dialog(context)
        capture.requestWindowFeature(Window.FEATURE_NO_TITLE)
        capture.setContentView(
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(24), dp(20), dp(20), dp(16))
                background = chromeSurface(context, palette.high, 28f, palette.line)
                addView(
                    TextView(context).apply {
                        text = "设置 ${descriptor.label}"
                        setTextColor(palette.text)
                        setUiTextSize(R.dimen.ui_text_dialog_title)
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    },
                    LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) },
                )
                addView(
                    TextView(context).apply {
                        text = "按下新的组合键"
                        setTextColor(palette.muted)
                        setUiTextSize(R.dimen.ui_text_body)
                        gravity = Gravity.CENTER_VERTICAL
                    },
                    LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) },
                )
                addView(
                    MaterialButton(context).apply {
                        text = "取消"
                        styleDialogAction(palette, DialogAction.DISMISS)
                        setOnClickListener { capture.dismiss() }
                    },
                    LinearLayout.LayoutParams(WRAP, WRAP).apply { gravity = Gravity.END },
                )
            },
        )
        capture.setOnKeyListener { _, _, event ->
            if (event.device?.name == "Xiaomi Smart Pen Keyboard") {
                Toast.makeText(context, "触控笔按键请在上方设置", Toast.LENGTH_SHORT).show()
                return@setOnKeyListener true
            }
            val chord = ShortcutKeyChord.fromEvent(event) ?: return@setOnKeyListener false
            keyboard.assign(descriptor.id, chord)
            onChanged()
            capture.dismiss()
            refresh()
            true
        }
        capture.show()
        capture.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(minOf(dp(420), context.resources.displayMetrics.widthPixels - dp(32)), WRAP)
        }
    }

    private fun sectionTitle(label: String) = context.settingsSectionTitle(label, palette)
    private fun valueButton(label: String) = context.settingsValueButton(label, palette)
    private fun horizontalDivider() = View(context).apply { setBackgroundColor(palette.line) }
    private fun dp(value: Int) = context.settingsDp(value)
}
