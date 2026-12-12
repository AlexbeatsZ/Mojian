package com.meta.inklab

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.loadingindicator.LoadingIndicator

/** The scope/format/layout choices mirror the desktop export surface. */
internal class ExportOptionsDialog(private val context: Context, private val palette: ChromePalette, private val printing: Boolean,
    private val describe: (ExportOptions) -> String, private val action: (ExportOptions, Boolean) -> Unit,
    private val images: (ExportOptions) -> Pair<Boolean,List<ExportImageChoice>> = { false to emptyList() },
    private val summaryExecutor: java.util.concurrent.Executor? = null,
    private val onDismiss: () -> Unit = {},
    initialOptions: ExportOptions = ExportOptions(),
    private val onOptionsChanged: (ExportOptions) -> Unit = {}) {
    @Volatile private var refreshGeneration = 0
    @Volatile private var dismissed = false
    private var options = initialOptions.copy(printing=printing, marginMm=if(printing) 0f else initialOptions.marginMm,
        format=if(printing) ExportFormat.PDF else initialOptions.format, invertedImageIds=null)
    private lateinit var summary: TextView
    private lateinit var summaryProgress: LoadingIndicator
    private lateinit var layout: LinearLayout
    private lateinit var preview: MaterialButton
    private lateinit var submit: MaterialButton
    private lateinit var colorPanel: LinearLayout
    private val imageSelection=mutableMapOf<String,Boolean>()
    private val groups = mutableListOf<Pair<() -> Int,List<TextView>>>()
    private fun dp(value: Int) = (context.resources.displayMetrics.density*value).toInt()
    private fun column() = LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
    private fun text(value: String, @androidx.annotation.DimenRes role: Int = R.dimen.ui_text_body) = TextView(context).apply { text=value; setUiTextSize(role); setTextColor(palette.text); setPadding(dp(12),dp(10),dp(12),dp(10)) }
    private fun heading(parent: LinearLayout, value: String) { parent.addView(text(value,R.dimen.ui_text_section).apply { setTextColor(palette.primary) }) }
    private fun choices(parent: LinearLayout, labels: List<String>, selected: () -> Int, pick: (Int) -> Unit, horizontal: Boolean=false) {
        val rows = LinearLayout(context).apply { orientation=if(horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }
        val views = labels.mapIndexed { i, label -> text(label).apply {
            if (horizontal) gravity = Gravity.CENTER
            setOnClickListener { pick(i); refresh() }
        } }
        views.forEach { rows.addView(it, if(horizontal) LinearLayout.LayoutParams(0, -2,1f) else LinearLayout.LayoutParams(-1,-2)) }
        groups += selected to views
        parent.addView(rows)
    }
    private fun refresh() {
        if (!::summary.isInitialized) return
        onOptionsChanged(options)
        groups.forEach { (selected, views) ->
            views.forEachIndexed { i, view ->
                view.isSelected = i == selected()
                view.setTextColor(if (view.isSelected) palette.onSelected else palette.text)
                view.background = chromeBackground(context, if (view.isSelected) palette.selected else palette.container, palette.primary)
            }
        }
        val packageFormat = !printing && options.format==ExportFormat.PACKAGE
        layout.visibility=if(packageFormat) View.GONE else View.VISIBLE
        preview.visibility=if(packageFormat) View.GONE else View.VISIBLE
        val request = ++refreshGeneration
        val snapshot = options
        val selections = imageSelection.toMap()
        val executor = summaryExecutor
        if (executor != null) {
            colorPanel.removeAllViews()
            summary.text="正在计算分页…"
            summaryProgress.visibility = View.VISIBLE
            submit.isEnabled=false
            preview.isEnabled=false
            executor.execute {
                if (request == refreshGeneration && !dismissed) {
                    val result = runCatching {
                        val metadata = if(printing) images(snapshot) else false to emptyList()
                        val resolved = snapshot.copy(invertedImageIds=metadata.second.filter {
                            selections[it.id] ?: it.displayInverted
                        }.map { it.id }.toSet())
                        Triple(metadata, resolved, describe(resolved))
                    }
                    summary.post {
                        if (!dismissed && request == refreshGeneration) {
                            summaryProgress.visibility = View.GONE
                            result.onSuccess { (metadata, resolved, description) ->
                                options=resolved
                                updateColorPanel(metadata)
                                summary.text=description
                                submit.isEnabled=true
                                preview.isEnabled=true
                            }.onFailure {
                                summary.text=it.message
                                submit.isEnabled=false
                                preview.isEnabled=false
                            }
                        }
                    }
                }
            }
        } else {
            summaryProgress.visibility = View.GONE
            runCatching {
                updateColorPanel(if(printing) images(options) else false to emptyList())
                describe(options)
            }.onSuccess { summary.text=it; submit.isEnabled=true; preview.isEnabled=true }
                .onFailure { summary.text=it.message; submit.isEnabled=false; preview.isEnabled=false }
        }
    }
    private fun updateColorPanel(metadata: Pair<Boolean,List<ExportImageChoice>>) {
        colorPanel.removeAllViews()
        val (darkPages,imageRows)=metadata
        colorPanel.visibility=if(darkPages) View.VISIBLE else View.GONE
        if(darkPages) {
            heading(colorPanel,"深色页面打印")
            colorPanel.addView(text("白色笔迹转黑、背景转白，其他颜色保持不变",R.dimen.ui_text_caption))
            if(imageRows.isNotEmpty()) colorPanel.addView(text("选择要反色的图片（相对当前显示效果）",R.dimen.ui_text_caption))
            imageRows.forEach { image ->
                colorPanel.addView(CheckBox(context).apply {
                    styleDialogCheck(palette); text=image.label; isChecked=imageSelection[image.id] ?: image.displayInverted
                    setOnCheckedChangeListener { _,checked -> imageSelection[image.id]=checked
                        options=options.copy(invertedImageIds=imageRows.filter { imageSelection[it.id] ?: it.displayInverted }.map { it.id }.toSet()) }
                })
            }
        }
        options=options.copy(invertedImageIds=imageRows.filter { imageSelection[it.id] ?: it.displayInverted }.map { it.id }.toSet())
    }
    fun show() {
        dismissed=false
        val root=column().apply { setPadding(dp(20),dp(12),dp(20),dp(20)); setBackgroundColor(palette.high) }
        val body=LinearLayout(context).apply { orientation=if(context.resources.configuration.screenWidthDp>=600) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }
        val left=column(); val right=column()
        heading(left,"范围")
        choices(left,ExportScope.entries.map { it.label },{ options.scope.ordinal },{ options=options.copy(scope=ExportScope.entries[it]) })
        body.addView(left,LinearLayout.LayoutParams(if(body.orientation==LinearLayout.HORIZONTAL) dp(190) else -1,-2))
        body.addView(right,if(body.orientation==LinearLayout.HORIZONTAL) LinearLayout.LayoutParams(0,-2,1f) else LinearLayout.LayoutParams(-1,-2))
        if(!printing) {
            heading(right,"格式")
            choices(right,ExportFormat.entries.map { it.label },{ options.format.ordinal },{ options=options.copy(format=ExportFormat.entries[it]) })
        }
        layout=column(); right.addView(layout)
        heading(layout,"分页设置")
        choices(layout,ExportPaper.entries.map { it.label },{ options.paper.ordinal },{ options=options.copy(paper=ExportPaper.entries[it]) })
        layout.addView(text("方向"))
        choices(layout,listOf("纵向","横向"),{ if(options.landscape) 1 else 0 },{ options=options.copy(landscape=it==1) },true)
        if (!printing) {
            layout.addView(text("边距（mm）"))
            val margins=listOf(0f,6f,12f,20f)
            choices(layout,margins.map { it.toInt().toString() },{ margins.indexOf(options.marginMm) },{ options=options.copy(marginMm=margins[it]) },true)
        }
        layout.addView(CheckBox(context).apply { styleDialogCheck(palette); text="省略 A4 末尾空白页"; isChecked=options.trimTrailingBlank; setOnCheckedChangeListener { _,checked -> options=options.copy(trimTrailingBlank=checked); refresh() } })
        if(printing) layout.addView(CheckBox(context).apply { styleDialogCheck(palette); text="不打印参考线（横线、网格、点阵）"; isChecked=options.hideBackgroundFormat; setOnCheckedChangeListener { _,checked -> options=options.copy(hideBackgroundFormat=checked); refresh() } })
        layout.addView(text("输出页码（留空为全部，例如 1-3,5）",R.dimen.ui_text_caption))
        layout.addView(EditText(context).apply { setSingleLine(); styleDialogField(palette); setText(options.pageRange); addTextChangedListener(object: android.text.TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int) {}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) { options=options.copy(pageRange=s.toString()); refresh() }
            override fun afterTextChanged(s:android.text.Editable?) {}
        }) })
        colorPanel=column(); right.addView(colorPanel)
        summaryProgress = LoadingIndicator(context).apply {
            setIndicatorColor(palette.primary)
            containerColor = Color.TRANSPARENT
            visibility = View.GONE
        }
        summary = text("").apply { setTextColor(palette.muted) }
        right.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(summaryProgress, LinearLayout.LayoutParams(dp(24), dp(24)))
            addView(summary, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        })
        root.addView(body)
        val dialog = Dialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCanceledOnTouchOutside(true)
        }
        dialog.setOnDismissListener { dismissed = true; refreshGeneration++; onDismiss() }
        fun button(label: String, role: DialogAction, click: () -> Unit) = MaterialButton(context).apply {
            text = label
            styleDialogAction(palette, role)
            setOnClickListener { click() }
        }
        preview = button("分页预览", DialogAction.SUPPORTING) { dialog.dismiss(); action(options, true) }
        val cancel = button("取消", DialogAction.DISMISS) { dialog.dismiss() }
        submit = button(if (printing) "打印…" else "导出…", DialogAction.PRIMARY) { dialog.dismiss(); action(options, false) }
        val footer = DialogActionBar(context).apply {
            addAction(preview)
            addAction(cancel)
            addAction(submit)
        }
        val surface = column().apply {
            background = GradientDrawable().apply { setColor(palette.high); cornerRadius = dp(28).toFloat() }
            clipToOutline = true
            addView(text(if (printing) "打印" else "导出", R.dimen.ui_text_dialog_title).apply {
                setPadding(dp(24), dp(16), dp(24), dp(8))
                androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(ScrollView(context).apply {
                addView(root, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(footer, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        dialog.setContentView(surface)
        refresh()
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(minOf(dp(850), context.resources.displayMetrics.widthPixels - dp(32)), WRAP_CONTENT)
        }
    }
}
