package com.meta.inklab

import android.annotation.SuppressLint
import android.content.ClipData
import android.os.Handler
import android.view.DragEvent
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.math.hypot

/** Bridges row gestures and single-tree drops to the workspace's directory save boundary. */
internal class DirectoryTreeInteraction(private val handler: Handler) {
    @SuppressLint("ClickableViewAccessibility")
    fun bindRow(view: View, row: NavigationRowTag, canOpenMenu: () -> Boolean, openMenu: () -> Unit) {
        view.tag = row
        view.setOnContextClickListener {
            openMenu()
            true
        }
        val slop = ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()
        var downX = 0f
        var downY = 0f
        val gesture = NavigationLongPressGesture()
        val armDrag = Runnable(gesture::armDrag)
        val showMenu = Runnable {
            if (!gesture.showMenu()) return@Runnable
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            view.parent?.requestDisallowInterceptTouchEvent(true)
            view.isPressed = false
            if (canOpenMenu()) openMenu()
        }
        fun cancelTimers() {
            handler.removeCallbacks(armDrag)
            handler.removeCallbacks(showMenu)
        }
        view.setOnTouchListener { _, event ->
            if (event.isFromSource(InputDevice.SOURCE_MOUSE)) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    gesture.reset()
                    handler.postDelayed(armDrag, DRAG_ARM_MILLIS)
                    handler.postDelayed(showMenu, ViewConfiguration.getLongPressTimeout().toLong())
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val distance = hypot(event.rawX - downX, event.rawY - downY)
                    if (!gesture.isDragArmed && !gesture.isMenuShown && distance > slop) cancelTimers()
                    if (gesture.isDragArmed && !gesture.isDragging && distance > slop) {
                        handler.removeCallbacks(showMenu)
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                        gesture.recordDragStart(view.startDragAndDrop(
                            ClipData.newPlainText("navigation", ""), View.DragShadowBuilder(view), row, 0,
                        ))
                    }
                    gesture.isDragArmed || gesture.isDragging || gesture.isMenuShown
                }
                MotionEvent.ACTION_UP -> {
                    cancelTimers()
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    val consumed = gesture.release() != NavigationReleaseAction.CLICK
                    if (consumed) view.isPressed = false
                    consumed
                }
                MotionEvent.ACTION_CANCEL -> {
                    cancelTimers()
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    gesture.reset()
                    false
                }
                else -> gesture.isDragArmed || gesture.isDragging || gesture.isMenuShown
            }
        }
    }

    fun bindDrops(
        container: LinearLayout,
        library: () -> NotebookLibrary,
        mutate: (NotebookLibrary.() -> Boolean) -> Boolean,
    ) {
        container.setOnDragListener { _, event ->
            val source = event.localState as? NavigationRowTag ?: return@setOnDragListener false
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> when (source) {
                    is SectionRowTag -> library().findFolder(source.sectionId) != null
                    is PageRowTag -> library().findPage(source.pageId) != null
                }
                DragEvent.ACTION_DRAG_LOCATION -> {
                    autoScroll(container, event.y)
                    true
                }
                DragEvent.ACTION_DROP -> {
                    val hit = findDropTarget(container, event) ?: return@setOnDragListener false
                    when (source) {
                        is SectionRowTag -> {
                            val target = hit.row as? SectionRowTag ?: return@setOnDragListener false
                            mutate {
                                if (hit.insideFolder) moveFolder(source.sectionId, target.sectionId)
                                else moveFolderAdjacent(source.sectionId, target.sectionId, hit.after)
                            }
                        }
                        is PageRowTag -> {
                            val destination = hit.pageDestination(source) ?: return@setOnDragListener false
                            mutate { destination.move(this, source) }
                        }
                    }
                }
                else -> true
            }
        }
    }

    private fun findDropTarget(container: LinearLayout, event: DragEvent): NavigationDropTarget? {
        for (index in 0 until container.childCount) {
            val child = container.getChildAt(index)
            val row = child.tag as? NavigationRowTag ?: continue
            if (child.visibility != View.VISIBLE) continue
            NavigationDropTarget.hit(row, event.x, event.y, child.left, child.top, child.right, child.bottom)?.let { return it }
        }
        return null
    }

    private fun autoScroll(container: LinearLayout, y: Float) {
        val scroll = container.parent as? ScrollView ?: return
        val density = container.resources.displayMetrics.density
        val edge = (44 * density).toInt()
        val step = (12 * density).toInt()
        when {
            y - scroll.scrollY < edge -> scroll.scrollBy(0, -step)
            scroll.scrollY + scroll.height - y < edge -> scroll.scrollBy(0, step)
        }
    }

    private companion object {
        const val DRAG_ARM_MILLIS = 180L
    }
}
