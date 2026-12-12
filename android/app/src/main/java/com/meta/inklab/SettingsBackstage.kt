package com.meta.inklab

import android.content.Context
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

internal class SettingsBackstage(context: Context, rootPath: String, onCommand: (Command) -> Unit) : LinearLayout(context) {
    enum class Command { NEW_FOLDER, OPEN_FOLDER, PRINT, EXPORT, OPTIONS }

    private val navigation = ScrollView(context).apply { isFillViewport = true }
    private val information = context.settingsNavigationItem("信息") {}
    private val commands = mutableListOf<TextView>()
    private val divider = View(context)
    private val title = context.settingsText("文件夹信息", R.dimen.ui_text_page_title, medium = true)
    private val path = context.settingsText("笔记文件夹：$rootPath", R.dimen.ui_text_caption)

    init {
        orientation = HORIZONTAL
        navigation.addView(LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(10))
            fun command(label: String, command: Command) {
                val button = context.settingsNavigationItem(label) { onCommand(command) }
                commands.add(button)
                addView(button, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            addView(information, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            command("新建", Command.NEW_FOLDER)
            command("打开文件夹", Command.OPEN_FOLDER)
            addView(divider, LayoutParams(MATCH_PARENT, dp(1)).apply { setMargins(dp(4), dp(8), dp(4), dp(8)) })
            command("打印", Command.PRINT)
            command("导出", Command.EXPORT)
            addView(View(context), LayoutParams(MATCH_PARENT, 0, 1f))
            command("选项", Command.OPTIONS)
        })
        addView(navigation, LayoutParams(dp(124), MATCH_PARENT))
        addView(ScrollView(context).apply {
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(18), dp(20), dp(18), dp(24))
                addView(title, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) })
                addView(path, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            })
        }, LayoutParams(0, MATCH_PARENT, 1f))
    }

    fun applyPalette(palette: ChromePalette) {
        setBackgroundColor(palette.surface)
        navigation.setBackgroundColor(palette.low)
        information.styleSettingsNavigation(palette, selected = true)
        commands.forEach { it.styleSettingsNavigation(palette) }
        divider.setBackgroundColor(palette.line)
        title.setTextColor(palette.text)
        path.setTextColor(palette.muted)
    }

    private fun dp(value: Int) = context.settingsDp(value)
}
