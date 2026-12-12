package com.meta.inklab

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.WindowCompat
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.DynamicColors
import java.util.Locale

internal class AppearanceSettingsDialog(
    private val context: Context,
    private val onAppearanceChange: (ChromeAppearance) -> Unit,
) {
    private val dialog = Dialog(context).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
    private lateinit var appearance: ChromeAppearance
    private val layout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24), dp(12), dp(24), dp(24))
        isFocusableInTouchMode = true
    }
    private val back = ImageButton(context).apply {
        contentDescription = "返回"
        setImageResource(R.drawable.ic_material_back)
        setOnClickListener { dialog.dismiss() }
    }
    private val title = context.settingsText("外观", R.dimen.ui_text_page_title, medium = true)
    private val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val sectionTitles = mutableListOf<TextView>()
    private val systemFallback = context.settingsText("此设备未提供系统动态配色，当前使用墨紫。", R.dimen.ui_text_body)
    private val customColors = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val seedInput = EditText(context).apply {
        setSingleLine()
        contentDescription = "主题色十六进制"
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }
    private val applyColor = MaterialButton(context).apply {
        text = "应用颜色"
        setOnClickListener {
            val value = seedInput.text.toString().trim()
            if (value.matches(Regex("#[0-9a-fA-F]{6}"))) {
                seedInput.error = null
                onAppearanceChange(appearance.copy(seed = Color.parseColor(value)))
            } else seedInput.error = "请输入 #RRGGBB 格式的颜色"
        }
    }
    private val sourceChoices: Map<String, MaterialButton>
    private val modeChoices: Map<String, MaterialButton>

    init {
        layout.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        })
        layout.addView(ScrollView(context).apply {
            addView(content)
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        section(content, "颜色来源")
        sourceChoices = choices(content, listOf("default" to "墨紫", "system" to "系统动态配色", "custom" to "自选主题色")) {
            onAppearanceChange(appearance.copy(source = it))
        }
        content.addView(systemFallback)
        section(customColors, "自定义颜色")
        val seeds = listOf(0xFF6750A4.toInt(), 0xFF2872B5.toInt(), 0xFF307B62.toInt(), 0xFFA34865.toInt(), 0xFFB16C29.toInt())
        val columns = ((context.resources.configuration.screenWidthDp - 48) / 52).coerceIn(1, seeds.size)
        seeds.chunked(columns).forEach { row ->
            customColors.addView(LinearLayout(context).apply {
                weightSum = columns.toFloat()
                for (color in row) {
                    addView(MaterialButton(context).apply {
                        contentDescription = "主题色 #${Integer.toHexString(color).takeLast(6)}"
                        backgroundTintList = ColorStateList.valueOf(color)
                        cornerRadius = dp(24)
                        minWidth = dp(48)
                        setOnClickListener { onAppearanceChange(appearance.copy(seed = color)) }
                    }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(4) })
                }
            })
        }
        customColors.addView(seedInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        customColors.addView(applyColor, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.END })
        content.addView(customColors)
        section(content, "明暗模式")
        modeChoices = choices(content, listOf("system" to "跟随系统", "light" to "浅色", "dark" to "深色")) {
            onAppearanceChange(appearance.copy(mode = it))
        }
        dialog.setContentView(layout)
        layout.requestFocus()
    }

    fun show(current: ChromeAppearance, palette: ChromePalette, onDismiss: () -> Unit) {
        dialog.setOnDismissListener { onDismiss() }
        dialog.show()
        dialog.window?.setLayout(MATCH_PARENT, MATCH_PARENT)
        applyAppearance(current, palette)
    }

    fun applyAppearance(current: ChromeAppearance, palette: ChromePalette) {
        if (!::appearance.isInitialized || appearance.seed != current.seed) {
            seedInput.setText(String.format(Locale.ROOT, "#%06X", current.seed and 0xFFFFFF))
            seedInput.error = null
        }
        appearance = current
        layout.setBackgroundColor(palette.surface)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(palette.surface))
            WindowCompat.getInsetsController(this, decorView).apply {
                isAppearanceLightStatusBars = !current.isDark(context)
                isAppearanceLightNavigationBars = !current.isDark(context)
            }
        }
        back.imageTintList = ColorStateList.valueOf(palette.text)
        back.background = chromeBackground(context, Color.TRANSPARENT, palette.primary, 24f)
        title.setTextColor(palette.text)
        sectionTitles.forEach { it.setTextColor(palette.text) }
        restyleChoices(sourceChoices, current.source, palette)
        restyleChoices(modeChoices, current.mode, palette)
        systemFallback.setTextColor(palette.muted)
        systemFallback.isVisible = current.source == "system" && !DynamicColors.isDynamicColorAvailable()
        customColors.isVisible = current.source == "custom"
        seedInput.styleDialogField(palette)
        applyColor.styleDialogAction(palette, DialogAction.PRIMARY)
    }

    private fun section(parent: LinearLayout, name: String) {
        val label = context.settingsText(name, R.dimen.ui_text_compact, medium = true)
        sectionTitles.add(label)
        parent.addView(label, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(16)
            bottomMargin = dp(4)
        })
    }

    private fun choices(parent: LinearLayout, items: List<Pair<String, String>>, choose: (String) -> Unit): Map<String, MaterialButton> {
        val row = DialogActionBar(context).apply { gravity = Gravity.START }
        val buttons = items.associate { (id, name) ->
            id to MaterialButton(context).apply {
                text = name
                isCheckable = true
                setToggleCheckedStateOnClick(false)
                setOnClickListener { choose(id) }
                row.addAction(this)
            }
        }
        parent.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        return buttons
    }

    private fun restyleChoices(buttons: Map<String, MaterialButton>, selected: String, palette: ChromePalette) {
        buttons.forEach { (id, button) ->
            button.isChecked = id == selected
            button.styleDialogAction(palette, if (id == selected) DialogAction.SUPPORTING else DialogAction.DISMISS)
        }
    }

    private fun dp(value: Int) = context.settingsDp(value)
}
