package com.meta.inklab

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.widget.FrameLayout
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import com.google.android.material.color.utilities.Hct
import com.google.android.material.color.utilities.SchemeTonalSpot
import kotlin.math.roundToInt

/** Application chrome only. Never used by document, ink, PDF or export code. */
internal data class ChromeAppearance(
    val source: String = "default",
    val seed: Int = 0xFF6750A4.toInt(),
    val mode: String = "dark",
) {
    fun isDark(context: Context) = when (mode) {
        "light" -> false
        "system" -> context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        else -> true
    }

    fun save(context: Context) {
        context.getSharedPreferences("material-appearance", Context.MODE_PRIVATE).edit()
            .putString("source", source).putInt("seed", seed).putString("mode", mode).apply()
    }

    companion object {
        fun load(context: Context): ChromeAppearance {
            val prefs = context.getSharedPreferences("material-appearance", Context.MODE_PRIVATE)
            return ChromeAppearance(
                prefs.getString("source", "default").takeIf { it in setOf("default", "custom", "system") } ?: "default",
                prefs.getInt("seed", 0xFF6750A4.toInt()),
                prefs.getString("mode", "dark").takeIf { it in setOf("dark", "light", "system") } ?: "dark",
            )
        }
    }
}

internal data class ChromePalette(
    val surface: Int, val low: Int, val container: Int, val high: Int, val highest: Int,
    val primary: Int, val onPrimary: Int, val selected: Int, val onSelected: Int, val text: Int, val muted: Int,
    val outline: Int, val line: Int, val error: Int, val onError: Int,
) {
    companion object {
        // MDC exposes the same Google color-utilities sources as public JVM classes but marks
        // them library-group-only. Keep this use isolated and pin MDC; never suppress app lint globally.
        @android.annotation.SuppressLint("RestrictedApi")
        fun create(context: Context, appearance: ChromeAppearance): ChromePalette {
            val scheme = SchemeTonalSpot(Hct.fromInt(if (appearance.source == "custom") appearance.seed else 0xFF6750A4.toInt()), appearance.isDark(context), 0.0)
            val dynamic = appearance.source == "system" && DynamicColors.isDynamicColorAvailable()
            // Resolve Android's light/night dynamic resources independently of the device mode.
            // Rebuilding chrome must not recreate the Activity or reset an active document.
            val themed = if (dynamic) {
                val dark = appearance.isDark(context)
                val base = android.view.ContextThemeWrapper(context,
                    if (dark) R.style.Theme_Mojian_Material else R.style.Theme_Mojian_Material_Light)
                base.applyOverrideConfiguration(Configuration(context.resources.configuration).apply {
                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                        if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                })
                DynamicColors.wrapContextIfAvailable(base)
            } else context
            fun role(attribute: Int, fallback: Int) = if (dynamic) MaterialColors.getColor(themed, attribute, fallback) else fallback
            return ChromePalette(
                role(com.google.android.material.R.attr.colorSurface, scheme.surface),
                role(com.google.android.material.R.attr.colorSurfaceContainerLow, scheme.surfaceContainerLow),
                role(com.google.android.material.R.attr.colorSurfaceContainer, scheme.surfaceContainer),
                role(com.google.android.material.R.attr.colorSurfaceContainerHigh, scheme.surfaceContainerHigh),
                role(com.google.android.material.R.attr.colorSurfaceContainerHighest, scheme.surfaceContainerHighest),
                role(androidx.appcompat.R.attr.colorPrimary, scheme.primary),
                role(com.google.android.material.R.attr.colorOnPrimary, scheme.onPrimary),
                role(com.google.android.material.R.attr.colorSecondaryContainer, scheme.secondaryContainer),
                role(com.google.android.material.R.attr.colorOnSecondaryContainer, scheme.onSecondaryContainer),
                role(com.google.android.material.R.attr.colorOnSurface, scheme.onSurface),
                role(com.google.android.material.R.attr.colorOnSurfaceVariant, scheme.onSurfaceVariant),
                role(com.google.android.material.R.attr.colorOutline, scheme.outline),
                role(com.google.android.material.R.attr.colorOutlineVariant, scheme.outlineVariant),
                role(androidx.appcompat.R.attr.colorError, scheme.error),
                role(com.google.android.material.R.attr.colorOnError, scheme.onError),
            )
        }
    }
}

internal fun chromeBackground(context: Context, fill: Int, primary: Int, radius: Float = 10f): RippleDrawable {
    fun shape(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius * context.resources.displayMetrics.density
    }
    return RippleDrawable(android.content.res.ColorStateList.valueOf((primary and 0x00FFFFFF) or 0x22000000), shape(fill), shape(Color.WHITE))
}

/** One 196 dp file tree overlays the canvas, matching Shale without changing its viewport. */
internal class MaterialWorkspaceLayout(context: Context, private var tree: View, private val canvas: View) : FrameLayout(context) {
    private var preferred = true
    private var fullPage = false
    var drawerOpen = false
        private set
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    init { addView(canvas); addView(tree) }
    fun replaceTree(next: View) { removeView(tree); tree = next; addView(tree); requestLayout() }
    fun configure(visible: Boolean, full: Boolean) {
        if (fullPage != full) drawerOpen = false
        preferred = visible; fullPage = full; requestLayout()
    }
    fun toggleDrawer(): Boolean {
        if (!fullPage && width >= dp(600)) return false
        drawerOpen = !drawerOpen; requestLayout(); return true
    }
    fun dismissDrawer() { if (drawerOpen) { drawerOpen = false; requestLayout() } }
    override fun onInterceptTouchEvent(event: android.view.MotionEvent): Boolean {
        if (drawerOpen && event.actionMasked == android.view.MotionEvent.ACTION_DOWN && event.x > tree.measuredWidth) {
            dismissDrawer()
            return true
        }
        return super.onInterceptTouchEvent(event)
    }
    override fun onTouchEvent(event: android.view.MotionEvent) = true
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        val inline = !fullPage && width >= dp(600) && preferred
        val treeWidth = minOf(dp(196), (width - dp(44)).coerceAtLeast(0))
        tree.visibility = if (inline || drawerOpen) VISIBLE else GONE
        tree.measure(MeasureSpec.makeMeasureSpec(treeWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        canvas.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        setMeasuredDimension(width, height)
    }
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        canvas.layout(0, 0, width, height)
        tree.layout(0, 0, tree.measuredWidth, height)
        tree.elevation = 0f
    }
}

internal class MaterialFloatingToolbar(context: Context) : android.widget.HorizontalScrollView(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources.displayMetrics.density
        val available = MeasureSpec.getSize(widthMeasureSpec)
        val reserve = ((if (available / density >= 600) 236 else 24) * density).roundToInt()
        val limit = (available - reserve).coerceAtLeast((44 * density).roundToInt())
        super.onMeasure(MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST), heightMeasureSpec)
    }
}
