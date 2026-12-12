package com.meta.inklab

import android.content.Context
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import com.google.android.material.materialswitch.MaterialSwitch

internal class GeneralOptions(
    private val context: Context,
    private val palette: ChromePalette,
    private val state: State,
    private val onAction: (Action) -> Unit,
) {
    data class State(
        val appearance: AppearancePreferences,
        val predictionEnabled: Boolean,
        val undoDoubleTapRedoEnabled: Boolean,
        val imageImportMode: ImageImportDisplayMode,
        val pdfDisplayMode: ImageImportDisplayMode,
        val syncStatus: String,
        val folderName: String,
    )

    sealed interface Action {
        data class ChooseBackground(val anchor: View, val selected: (CanvasBackgroundFormat) -> Unit) : Action
        data object TogglePageTheme : Action
        data class SetPrediction(val enabled: Boolean) : Action
        data class SetUndoDoubleTap(val enabled: Boolean) : Action
        data object CycleImageImport : Action
        data object CyclePdfDisplay : Action
        data object ConfigureToolbar : Action
        data object ConfigureSync : Action
        data object SelectFolder : Action
        data object ReloadFolder : Action
        data object ManageFolderPermission : Action
    }

    fun build(focusDefaultBackground: Boolean): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(20), dp(18), dp(28))
        addView(context.settingsText("墨笺选项", R.dimen.ui_text_page_title, medium = true).apply {
            setTextColor(palette.text)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(16) })

        addSection("绘图与页面")
        val backgroundValue = context.settingsValueButton(state.appearance.defaultBackground.label, palette)
        backgroundValue.setOnClickListener { anchor ->
            onAction(Action.ChooseBackground(anchor) { format -> backgroundValue.text = format.label })
        }
        val backgroundRow = settingsRow("默认页面背景", "用于以后新建的页面；页面中的背景菜单只修改当前页。", backgroundValue)
        addView(backgroundRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        if (focusDefaultBackground) backgroundRow.post {
            backgroundRow.requestRectangleOnScreen(Rect(0, 0, backgroundRow.width, backgroundRow.height), true)
            backgroundValue.requestFocus()
        }
        addView(settingsRow("页面暗色模式", "应用于所有页面", optionSwitch(state.appearance.darkBackground) {
            onAction(Action.TogglePageTheme)
        }))
        addView(settingsRow("笔迹预测", "降低快速书写延迟", optionSwitch(state.predictionEnabled) {
            onAction(Action.SetPrediction(it))
        }))
        addView(settingsRow("双击撤销重做", "开启后，单击撤销会等待 0.3 秒。", optionSwitch(state.undoDoubleTapRedoEnabled) {
            onAction(Action.SetUndoDoubleTap(it))
        }))
        if (state.appearance.darkBackground) {
            addView(valueRow("暗色模式图片导入", "默认自动反色，不询问；可改为询问或保持原图。",
                state.imageImportMode.label, Action.CycleImageImport))
            addView(valueRow("暗色模式 PDF 显示", "导入 PDF 和插入打印样式时的显示方式；保留原始 PDF 文件。",
                state.pdfDisplayMode.label, Action.CyclePdfDisplay))
        }
        addSection("整页视图", spaced = true)
        addView(valueRow("快捷工具栏", "添加或移除任意开始、绘图按钮；整页视图中可横向滑动使用。",
            "配置", Action.ConfigureToolbar))
        addSection("同步", spaced = true)
        addView(valueRow("原生 HTTPS 同步", state.syncStatus, "配置", Action.ConfigureSync))
        addView(valueRow("笔记文件夹", state.folderName, "选择", Action.SelectFolder))
        addView(valueRow("重新加载笔记文件夹", "重新扫描当前文件夹中的笔记。", "重新加载", Action.ReloadFolder))
        addView(valueRow("笔记文件夹权限", "授予或检查本机存储访问权限。", "设置", Action.ManageFolderPermission))
    }

    private fun LinearLayout.addSection(title: String, spaced: Boolean = false) {
        addView(context.settingsSectionTitle(title, palette), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            if (spaced) topMargin = dp(16)
            bottomMargin = dp(6)
        })
        addView(View(context).apply { setBackgroundColor(palette.line) }, LinearLayout.LayoutParams(MATCH_PARENT, dp(1)))
    }

    private fun optionSwitch(checked: Boolean, onToggle: (Boolean) -> Unit) = MaterialSwitch(context).apply {
        minHeight = dp(48)
        minWidth = dp(48)
        isChecked = checked
        styleChromeSwitch(palette)
        setOnCheckedChangeListener { _, active -> onToggle(active) }
    }

    private fun valueRow(title: String, description: String, value: String, action: Action) =
        settingsRow(title, description, context.settingsValueButton(value, palette).apply {
            setOnClickListener { onAction(action) }
        })

    private fun settingsRow(title: String, description: String, valueView: View): View =
        LinearLayout(context).apply {
            val config = resources.configuration
            val stacked = config.screenWidthDp < 600 && config.fontScale > 1.25f && valueView !is MaterialSwitch
            orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
            val labels = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(context.settingsText(title, R.dimen.ui_text_body).apply { setTextColor(palette.text) })
                if (description.isNotBlank()) addView(context.settingsText(description, R.dimen.ui_text_compact).apply {
                    setTextColor(palette.muted)
                })
            }
            addView(labels, if (stacked) LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT) else LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            if (valueView is MaterialSwitch) valueView.contentDescription = title
            addView(valueView, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                if (stacked) {
                    gravity = Gravity.END
                    topMargin = dp(4)
                } else marginStart = dp(8)
            })
        }

    private fun dp(value: Int) = context.settingsDp(value)
}
