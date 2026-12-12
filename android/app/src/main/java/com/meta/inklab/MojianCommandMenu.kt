package com.meta.inklab

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.content.ContextCompat
import java.lang.ref.WeakReference

/** App-owned command surface shared by ribbon drop-downs and context menus. */
class MojianCommandMenu private constructor(
    private val context: Context,
    private val items: List<Item>,
    private val width: Int,
    private val pointerButtonHandler: ((MotionEvent) -> Boolean)?,
) {
    data class Item(
        val label: String,
        val icon: String = "document_page",
        val enabled: Boolean = true,
        val checked: Boolean = false,
        val dividerBefore: Boolean = false,
        val destructive: Boolean = false,
        val trailingText: String? = null,
        val submenu: List<Item> = emptyList(),
        val action: (() -> Unit)? = null,
    )

    private val palette by lazy { ChromePalette.create(context, ChromeAppearance.load(context)) }
    private val MENU_BACKGROUND get() = palette.high
    private val MENU_BORDER get() = palette.line
    private val PRESSED_BACKGROUND get() = palette.highest
    private val DIVIDER get() = palette.line
    private val TEXT_PRIMARY get() = palette.text
    private val TEXT_SECONDARY get() = palette.muted
    private val ICON_COLOR get() = palette.muted
    private val ACCENT get() = palette.primary
    private val DESTRUCTIVE get() = palette.error

    private var rootPopup: PopupWindow? = null
    private var childPopup: PopupWindow? = null
    private var hostAnchor: View? = null

    fun show(anchor: View, windowAnchor: View = anchor) {
        dismiss()
        val popup = createPopup(items, isRoot = true)
        rootPopup = popup
        hostAnchor = windowAnchor
        activeMenu = WeakReference(this)
        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val metrics = context.resources.displayMetrics
        val expectedHeight = popup.height
        val x = location[0].coerceIn(dp(8), (metrics.widthPixels - width - dp(8)).coerceAtLeast(dp(8)))
        val below = location[1] + anchor.height + dp(2)
        val y = if (below + expectedHeight <= metrics.heightPixels - dp(8)) below else (location[1] - expectedHeight - dp(2)).coerceAtLeast(dp(8))
        popup.showAtLocation(windowAnchor, Gravity.TOP or Gravity.START, x, y)
    }

    fun showAt(anchor: View, screenX: Int, screenY: Int) {
        dismiss()
        val popup = createPopup(items, isRoot = true)
        rootPopup = popup
        hostAnchor = anchor
        activeMenu = WeakReference(this)
        val metrics = context.resources.displayMetrics
        val expectedHeight = popup.height
        val x = screenX.coerceIn(dp(8), (metrics.widthPixels - width - dp(8)).coerceAtLeast(dp(8)))
        val y = screenY.coerceIn(dp(8), (metrics.heightPixels - expectedHeight - dp(8)).coerceAtLeast(dp(8)))
        popup.showAtLocation(anchor, Gravity.TOP or Gravity.START, x, y)
    }

    fun dismiss() {
        childPopup?.dismiss()
        childPopup = null
        rootPopup?.dismiss()
        rootPopup = null
        hostAnchor = null
        if (activeMenu?.get() === this) activeMenu = null
    }

    private fun createPopup(menuItems: List<Item>, isRoot: Boolean): PopupWindow {
        val rows = buildContent(menuItems)
        rows.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val height = rows.measuredHeight
        val available = (context.resources.displayMetrics.heightPixels - dp(64)).coerceAtLeast(dp(80))
        val content = if (height <= available) rows else android.widget.ScrollView(context).apply {
            addView(rows, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        return PopupWindow(content, width, height.coerceAtMost(available), true).apply {
            isOutsideTouchable = true
            elevation = dp(8).toFloat()
            setBackgroundDrawable(rounded(MENU_BACKGROUND, dp(12).toFloat(), MENU_BORDER))
            if (isRoot) {
                // The submenu is a separate window above the root. A tap inside it reaches the root
                // as ACTION_OUTSIDE; letting that dismiss the root would also remove the submenu
                // mid-tap and silently drop the chosen item.
                setTouchInterceptor { _, event ->
                    event.actionMasked == MotionEvent.ACTION_OUTSIDE && childContains(event.rawX, event.rawY)
                }
                setOnDismissListener {
                    childPopup?.dismiss()
                    childPopup = null
                    rootPopup = null
                    hostAnchor = null
                    if (activeMenu?.get() === this@MojianCommandMenu) activeMenu = null
                }
            }
        }
    }

    private fun buildContent(menuItems: List<Item>): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(5), dp(6), dp(5), dp(6))
            background = rounded(MENU_BACKGROUND, dp(12).toFloat(), MENU_BORDER)
            setOnGenericMotionListener { _, event -> forwardPointerButton(event) }
            setOnTouchListener { _, event -> forwardPointerButton(event) }
            menuItems.forEach { item ->
                if (item.dividerBefore) {
                    addView(
                        View(context).apply { setBackgroundColor(DIVIDER) },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                            setMargins(dp(36), dp(3), dp(4), dp(3))
                        },
                    )
                }
                addView(commandRow(item), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }

    private fun forwardPointerButton(event: MotionEvent): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_MOUSE)) return false
        val buttonMask = MotionEvent.BUTTON_SECONDARY or MotionEvent.BUTTON_TERTIARY
        val isButtonEvent =
            when (event.actionMasked) {
                MotionEvent.ACTION_BUTTON_PRESS,
                MotionEvent.ACTION_BUTTON_RELEASE -> event.actionButton and buttonMask != 0
                MotionEvent.ACTION_DOWN,
                MotionEvent.ACTION_MOVE -> event.buttonState and buttonMask != 0
                else -> false
            }
        return isButtonEvent && pointerButtonHandler?.invoke(event) == true
    }

    private fun commandRow(item: Item): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(40)
            setPadding(dp(8), dp(5), dp(8), dp(5))
            isEnabled = item.enabled
            alpha = if (item.enabled) 1f else 0.38f
            background = selectableBackground()
            setOnGenericMotionListener { _, event -> forwardPointerButton(event) }
            setOnTouchListener { _, event -> forwardPointerButton(event) }

            addView(
                ImageView(context).apply {
                    setImageDrawable(icon(item.icon))
                    imageTintList = ColorStateList.valueOf(if (item.destructive) DESTRUCTIVE else ICON_COLOR)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                },
                LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(11) },
            )
            addView(
                TextView(context).apply {
                    text = item.label
                    gravity = Gravity.CENTER_VERTICAL
                    setTextColor(if (item.destructive) DESTRUCTIVE else if (item.checked) ACCENT else TEXT_PRIMARY)
                    setUiTextSize(R.dimen.ui_text_body)
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            if (item.submenu.isNotEmpty()) {
                addView(
                    FrameLayout(context).apply {
                        addView(
                            ImageView(context).apply {
                                setImageDrawable(icon("chevron_right"))
                                imageTintList = ColorStateList.valueOf(TEXT_SECONDARY)
                            },
                            FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER),
                        )
                    },
                    LinearLayout.LayoutParams(dp(24), dp(20)),
                )
            } else if (item.trailingText != null) {
                addView(
                    TextView(context).apply {
                        text = item.trailingText
                        gravity = Gravity.CENTER
                        setTextColor(TEXT_SECONDARY)
                        setUiTextSize(R.dimen.ui_text_caption)
                    },
                    LinearLayout.LayoutParams(dp(82), ViewGroup.LayoutParams.WRAP_CONTENT),
                )
            }
            setOnClickListener {
                if (!item.enabled) return@setOnClickListener
                if (item.submenu.isNotEmpty()) {
                    showSubmenu(this, item.submenu)
                } else {
                    dismiss()
                    item.action?.invoke()
                }
            }
        }

    private fun childContains(screenX: Float, screenY: Float): Boolean {
        val content = childPopup?.takeIf(PopupWindow::isShowing)?.contentView ?: return false
        val location = IntArray(2)
        content.getLocationOnScreen(location)
        return screenX >= location[0] && screenX < location[0] + content.width &&
            screenY >= location[1] && screenY < location[1] + content.height
    }

    private fun showSubmenu(anchor: View, submenu: List<Item>) {
        // Attach to the root's host window: a row inside the root popup is itself a panel, and
        // Android rejects a panel parented to another panel with BadTokenException.
        val host = hostAnchor ?: return
        childPopup?.dismiss()
        val popup = createPopup(submenu, isRoot = false)
        childPopup = popup
        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val metrics = context.resources.displayMetrics
        val expectedHeight = popup.height
        val openRight = location[0] + anchor.width + width <= metrics.widthPixels - dp(8)
        val x = if (openRight) location[0] + anchor.width - dp(3) else location[0] - width + dp(3)
        val y = location[1].coerceIn(dp(8), (metrics.heightPixels - expectedHeight - dp(8)).coerceAtLeast(dp(8)))
        popup.showAtLocation(host, Gravity.TOP or Gravity.START, x, y)
    }

    private fun icon(name: String): android.graphics.drawable.Drawable? {
        val material = context.resources.getIdentifier("ic_material_$name", "drawable", context.packageName)
        if (material != 0) return ContextCompat.getDrawable(context, material)
        return ContextCompat.getDrawable(
            context,
            when (name) {
                "add" -> R.drawable.ic_fluent_add_24_regular
                "chevron_right" -> R.drawable.ic_fluent_chevron_right_24_regular
                "arrow_redo" -> R.drawable.ic_fluent_arrow_redo_24_regular
                "arrow_undo" -> R.drawable.ic_fluent_arrow_undo_24_regular
                "clipboard_paste" -> R.drawable.ic_fluent_clipboard_paste_24_regular
                "copy" -> R.drawable.ic_fluent_copy_24_regular
                "crop" -> R.drawable.ic_fluent_crop_24_regular
                "cut" -> R.drawable.ic_fluent_cut_24_regular
                "delete_dismiss" -> R.drawable.ic_fluent_delete_dismiss_24_regular
                "document_pdf" -> R.drawable.ic_fluent_document_pdf_24_regular
                "eraser" -> R.drawable.ic_fluent_eraser_24_regular
                "eye_off" -> R.drawable.ic_fluent_eye_off_24_regular
                "full_screen_maximize" -> R.drawable.ic_fluent_full_screen_maximize_24_regular
                "full_screen_minimize" -> R.drawable.ic_fluent_full_screen_minimize_24_regular
                "hand_left" -> R.drawable.ic_fluent_hand_left_24_regular
                "highlight" -> R.drawable.ic_fluent_highlight_24_regular
                "image" -> R.drawable.ic_fluent_image_24_regular
                "lasso" -> R.drawable.ic_fluent_lasso_24_regular
                "link" -> R.drawable.ic_fluent_link_24_regular
                "navigation" -> R.drawable.ic_fluent_navigation_24_regular
                "notebook" -> R.drawable.ic_fluent_notebook_24_regular
                "pen" -> R.drawable.ic_fluent_pen_24_regular
                "rule_lines" -> R.drawable.ic_fluent_rule_lines_24_regular
                "split_view" -> R.drawable.ic_fluent_split_view_24_regular
                "style_guide" -> R.drawable.ic_fluent_style_guide_24_regular
                "tag" -> R.drawable.ic_fluent_tag_24_regular
                "tag_search" -> R.drawable.ic_fluent_tag_search_24_regular
                "zoom_in" -> R.drawable.ic_fluent_zoom_in_24_regular
                else -> R.drawable.ic_fluent_document_page_24_regular
            },
        )
    }

    private fun selectableBackground(): StateListDrawable =
        StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), rounded(PRESSED_BACKGROUND, dp(3).toFloat(), Color.TRANSPARENT))
            addState(intArrayOf(), rounded(Color.TRANSPARENT, dp(3).toFloat(), Color.TRANSPARENT))
        }

    private fun rounded(fill: Int, radius: Float, stroke: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fill)
            cornerRadius = radius
            setStroke(dp(1), stroke)
        }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()

    companion object {
        private var activeMenu: WeakReference<MojianCommandMenu>? = null

        fun dismissActive(): Boolean {
            val menu = activeMenu?.get() ?: return false
            menu.dismiss()
            return true
        }

        fun show(
            context: Context,
            anchor: View,
            items: List<Item>,
            widthDp: Int = 232,
            windowAnchor: View = anchor,
            pointerButtonHandler: ((MotionEvent) -> Boolean)? = null,
        ): MojianCommandMenu {
            dismissActive()
            return MojianCommandMenu(
                context,
                items,
                TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, widthDp.toFloat(), context.resources.displayMetrics).toInt(),
                pointerButtonHandler,
            ).also { it.show(anchor, windowAnchor) }
        }

        fun showAt(
            context: Context,
            anchor: View,
            screenX: Int,
            screenY: Int,
            items: List<Item>,
            widthDp: Int = 232,
            pointerButtonHandler: ((MotionEvent) -> Boolean)? = null,
        ): MojianCommandMenu {
            dismissActive()
            return MojianCommandMenu(
                context,
                items,
                TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, widthDp.toFloat(), context.resources.displayMetrics).toInt(),
                pointerButtonHandler,
            ).also { it.showAt(anchor, screenX, screenY) }
        }
    }
}
