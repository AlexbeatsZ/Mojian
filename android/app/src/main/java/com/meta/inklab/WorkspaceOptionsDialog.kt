package com.meta.inklab

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DimenRes
import androidx.core.view.WindowCompat
import androidx.core.view.doOnNextLayout

internal class WorkspaceOptionsDialog(
    private val context: Context,
    private val onAppearanceChange: (ChromeAppearance) -> Unit,
    private val onSync: () -> Unit,
    private val generalContent: (ChromePalette, Boolean, () -> Unit) -> View,
    private val shortcutContent: (ChromePalette, () -> Unit) -> View,
) {
    private val dialog = Dialog(context).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
    private val layout = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    private val sidebar = ScrollView(context)
    private val backButton = context.settingsNavigationItem("←  返回") { dialog.dismiss() }
    private val navigation = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(8), dp(8), dp(8), dp(14))
        addView(backButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    private val divider = View(context)
    private val generalButton = context.settingsNavigationItem("常规") { select(Page.GENERAL) }
    private val shortcutButton = context.settingsNavigationItem("快捷键") { select(Page.SHORTCUTS) }
    private val appearanceButton = context.settingsNavigationItem("外观") { showAppearance() }
    private val syncButton = context.settingsNavigationItem("同步", onSync)
    private val body = ScrollView(context).apply { isFillViewport = true }
    private var appearanceDialog: AppearanceSettingsDialog? = null
    private lateinit var appearance: ChromeAppearance
    private lateinit var palette: ChromePalette
    private enum class Page { GENERAL, SHORTCUTS }
    private var page = Page.GENERAL
    private val pageScroll = mutableMapOf<Page, Int>()
    private var pendingScrollY: Int? = null
    private var currentBody: View? = null

    init {
        navigation.addView(divider, LinearLayout.LayoutParams(MATCH_PARENT, dp(1)).apply {
            setMargins(dp(4), dp(4), dp(4), dp(8))
        })
        listOf(generalButton, shortcutButton, appearanceButton, syncButton).forEach {
            navigation.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        sidebar.addView(navigation, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        layout.addView(sidebar, LinearLayout.LayoutParams(dp(context.optionsSidebarWidthDp()), MATCH_PARENT))
        layout.addView(body, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        dialog.setContentView(layout)
    }

    fun show(current: ChromeAppearance, colors: ChromePalette, focusDefaultBackground: Boolean, onDismiss: () -> Unit) {
        appearance = current
        palette = colors
        dialog.setOnDismissListener { onDismiss() }
        replaceBody(focusDefaultBackground, 0)
        dialog.show()
        dialog.window?.setLayout(MATCH_PARENT, MATCH_PARENT)
        restyle()
    }

    fun applyAppearance(current: ChromeAppearance, colors: ChromePalette) {
        appearance = current
        palette = colors
        restyle()
        refreshBody()
        appearanceDialog?.applyAppearance(current, colors)
    }

    private fun restyle() {
        layout.setBackgroundColor(palette.surface)
        sidebar.setBackgroundColor(palette.low)
        divider.setBackgroundColor(palette.line)
        backButton.styleSettingsNavigation(palette)
        generalButton.styleSettingsNavigation(palette, page == Page.GENERAL)
        shortcutButton.styleSettingsNavigation(palette, page == Page.SHORTCUTS)
        appearanceButton.styleSettingsNavigation(palette)
        syncButton.styleSettingsNavigation(palette)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(palette.surface))
            WindowCompat.getInsetsController(this, decorView).apply {
                isAppearanceLightStatusBars = !appearance.isDark(context)
                isAppearanceLightNavigationBars = !appearance.isDark(context)
            }
        }
    }

    private fun showAppearance() {
        if (appearanceDialog != null) return
        appearanceDialog = AppearanceSettingsDialog(context, onAppearanceChange).also {
            it.show(appearance, palette) { appearanceDialog = null }
        }
    }

    private fun select(next: Page) {
        if (page == next) return
        pageScroll[page] = pendingScrollY ?: body.scrollY
        page = next
        restyle()
        replaceBody(false, pageScroll[next] ?: 0)
    }

    private fun refreshBody() = replaceBody(false, pendingScrollY ?: body.scrollY)

    private fun replaceBody(focusDefaultBackground: Boolean, scrollY: Int) {
        val next = when (page) {
            Page.GENERAL -> generalContent(palette, focusDefaultBackground, ::refreshBody)
            Page.SHORTCUTS -> shortcutContent(palette, ::refreshBody)
        }
        pendingScrollY = scrollY
        currentBody = next
        body.removeAllViews()
        body.addView(next, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        body.doOnNextLayout {
            if (currentBody === next) {
                body.scrollTo(0, scrollY)
                pendingScrollY = null
            }
        }
    }

    private fun dp(value: Int) = context.settingsDp(value)
}

internal fun Context.optionsSidebarWidthDp() = if (resources.configuration.screenWidthDp >= 600) 160 else 112

internal fun Context.settingsDp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

internal fun Context.settingsText(value: String, @DimenRes size: Int, medium: Boolean = false) =
    TextView(this).apply {
        text = value
        setUiTextSize(size)
        if (medium) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

internal fun Context.settingsNavigationItem(label: String, action: () -> Unit) =
    settingsText(label, R.dimen.ui_text_body).apply {
        gravity = Gravity.CENTER_VERTICAL
        minHeight = settingsDp(48)
        setPadding(settingsDp(12), settingsDp(4), settingsDp(8), settingsDp(4))
        setOnClickListener { action() }
    }

internal fun TextView.styleSettingsNavigation(palette: ChromePalette, selected: Boolean = false) {
    setTextColor(if (selected) palette.onSelected else palette.text)
    typeface = if (selected) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
    background = chromeBackground(context, if (selected) palette.selected else Color.TRANSPARENT, palette.primary, 12f)
}

internal fun Context.settingsSectionTitle(label: String, palette: ChromePalette) =
    settingsText(label, R.dimen.ui_text_compact, medium = true).apply {
        gravity = Gravity.CENTER_VERTICAL
        setTextColor(palette.text)
    }

internal fun Context.settingsValueButton(value: String, palette: ChromePalette) =
    settingsText(value, R.dimen.ui_text_body).apply {
        gravity = Gravity.CENTER
        minHeight = settingsDp(48)
        minWidth = settingsDp(48)
        setPadding(settingsDp(10), settingsDp(4), settingsDp(10), settingsDp(4))
        setTextColor(palette.onSelected)
        background = chromeBackground(context, palette.selected, palette.primary, 12f)
    }
