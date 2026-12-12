package com.meta.inklab

import android.content.DialogInterface
import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.materialswitch.MaterialSwitch
import java.io.File

internal class WorkspaceSyncOptionsDialog(
    private val context: Context,
    private val palette: ChromePalette,
    private val root: File,
    private val status: String,
    private val configure: (NativeSyncConfiguration, File?) -> Unit,
) {
    fun show() {
        val dedicated = File(root, ".mojian-native-workspace").isFile
        val configuration = if (dedicated) NativeSyncConfiguration.load(context, root) else NativeSyncConfiguration()
        fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(8))
        }
        if (status.isNotBlank()) body.addView(TextView(context).apply {
            text = status
            setUiTextSize(R.dimen.ui_text_body)
            setTextColor(palette.muted)
        })
        fun field(label: String, value: String, placeholder: String, multiline: Boolean = false, password: Boolean = false): EditText {
            val field = EditText(context).apply {
                id = View.generateViewId()
                hint = placeholder
                setHintTextColor(palette.muted)
                styleDialogField(palette)
                setSingleLine(!multiline)
                inputType = InputType.TYPE_CLASS_TEXT or when {
                    password -> InputType.TYPE_TEXT_VARIATION_PASSWORD
                    multiline -> InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_VARIATION_URI
                    else -> InputType.TYPE_TEXT_VARIATION_URI
                }
                if (multiline) {
                    minLines = 2
                    maxLines = 5
                    gravity = Gravity.TOP or Gravity.START
                }
                setText(value)
            }
            body.addView(TextView(context).apply {
                text = label
                labelFor = field.id
                setUiTextSize(R.dimen.ui_text_body)
                setTextColor(palette.text)
                setPadding(0, dp(12), 0, dp(2))
            })
            body.addView(field, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return field
        }
        val endpoint = field("服务器地址", configuration.serverAddresses.joinToString("\n"), "每行一个，按顺序尝试", multiline = true)
        val token = field("访问令牌", configuration.token, "输入访问令牌", password = true)
        val target = if (dedicated) null else field("独立副本目录", File(root.parentFile, "${root.name}-native").path, "输入尚不存在的本机目录")
        val enabled = MaterialSwitch(context).apply {
            text = "启用原生同步"
            minHeight = dp(48)
            isChecked = configuration.enabled || !dedicated
            styleChromeSwitch(palette)
        }
        body.addView(enabled, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        if (!dedicated) body.addView(TextView(context).apply {
            text = "首次接入时，请先让一台设备上传完毕。"
            setUiTextSize(R.dimen.ui_text_body)
            setTextColor(palette.muted)
        })
        val error = TextView(context).apply { setUiTextSize(R.dimen.ui_text_body); setTextColor(palette.error) }
        body.addView(error)
        val dialog = palette.dialog(context).setTitle("原生 HTTPS 同步")
            .setView(ScrollView(context).apply { addView(body) }).setNegativeButton("取消", null)
            .setPositiveButton(if (dedicated) "保存" else "创建副本并启用", null)
            .showStyled(
                palette,
                DialogInterface.BUTTON_NEGATIVE to DialogAction.DISMISS,
                DialogInterface.BUTTON_POSITIVE to DialogAction.PRIMARY,
            )
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            try {
                val next = configuration.copy(addresses = NativeSyncConfiguration.parseAddresses(endpoint.text.toString()), token = token.text.toString(), enabled = enabled.isChecked)
                if (next.enabled) { next.serverAddresses; require(next.token.isNotBlank()) { "请输入访问令牌" } }
                require(dedicated || next.enabled) { "尚未创建专用副本，无需停用" }
                val destination = target?.let { File(it.text.toString()).canonicalFile }
                configure(next, destination)
                dialog.dismiss()
            } catch (failure: Exception) { error.text = failure.message }
        }
    }
}
