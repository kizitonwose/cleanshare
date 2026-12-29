package eu.hxreborn.cleanshare.hook.pinning

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import eu.hxreborn.cleanshare.util.findMethodByName
import eu.hxreborn.cleanshare.util.log
import java.text.Collator

// Built from framework views only: the module's AndroidX and Compose classes would not
// match the share sheet's own copies.
internal object PinReorderDialog {
    private const val TITLE = "Reorder pinned apps"
    private const val RESET = "Reset"
    private const val HANDLE_DESCRIPTION = "Drag to reorder"
    private const val MOVE_UP = "Move up"
    private const val MOVE_DOWN = "Move down"

    private class Item(
        val key: String,
        val label: CharSequence,
        val icon: Drawable?,
    )

    fun show(activity: Activity) {
        runCatching { build(activity)?.show() }
            .onFailure { log("pin reorder dialog failed", it) }
    }

    private fun build(activity: Activity): AlertDialog? {
        val items = loadItems(activity)
        if (items.size < 2) return null

        val builder = AlertDialog.Builder(activity)
        val ctx = builder.context
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        // Set by Reset, cleared by any move after it
        var resetPending = false
        val dragColor = ctx.resolveColor(android.R.attr.colorBackgroundFloating)
        val reorder = DragReorder(list, dragColor) { resetPending = false }
        val rowsByKey = items.associate { it.key to createRow(ctx, it, reorder) }
        rowsByKey.values.forEach(list::addView)

        val dialog =
            builder
                .setTitle(TITLE)
                .setView(ScrollView(ctx).apply { addView(list) })
                .setNeutralButton(RESET, null)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    // An empty order hands every pin back to the share sheet's own A-Z
                    val order =
                        if (resetPending) {
                            emptyList()
                        } else {
                            (0 until list.childCount).map { list.getChildAt(it).tag as String }
                        }
                    PinStore.save(activity, order)
                    recreateTargets(activity)
                }.create()

        // Reset only rearranges the list; OK applies it and Cancel backs out
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                list.removeAllViews()
                items.sortedWith(alphabetical()).forEach { list.addView(rowsByKey[it.key]) }
                resetPending = true
            }
        }
        return dialog
    }

    private fun alphabetical(): Comparator<Item> {
        val collator = Collator.getInstance()
        return compareBy(collator) { it.label.toString() }
    }

    // Current order: saved places first, then the share sheet's A-Z for the rest
    private fun loadItems(activity: Activity): List<Item> {
        val pm = activity.packageManager
        return PinStore
            .pinnedComponents(activity)
            .mapNotNull { component ->
                val info =
                    runCatching { pm.getActivityInfo(component, 0) }.getOrNull()
                        ?: return@mapNotNull null
                Item(component.flattenToString(), info.loadLabel(pm), info.loadIcon(pm))
            }.sortedWith(
                compareBy<Item> { PinStore.indexOf(it.key) }.then(alphabetical()),
            )
    }

    private fun createRow(
        ctx: Context,
        item: Item,
        reorder: DragReorder,
    ): View {
        val label =
            TextView(ctx).apply {
                text = item.label
                setTextAppearance(android.R.style.TextAppearance_DeviceDefault)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
        val handle =
            ImageView(ctx).apply {
                setImageDrawable(DragHandleDrawable(label.currentTextColor, ctx.density))
                alpha = 0.6f
                contentDescription = HANDLE_DESCRIPTION
                val pad = ctx.dp(12)
                setPadding(pad, pad, pad, pad)
            }
        val row =
            LinearLayout(ctx).apply {
                tag = item.key
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = ctx.dp(56)
                setPaddingRelative(ctx.dp(24), 0, ctx.dp(12), 0)
                val iconSize = ctx.dp(36)
                addView(
                    ImageView(ctx).apply { setImageDrawable(item.icon) },
                    LinearLayout.LayoutParams(iconSize, iconSize).apply { marginEnd = ctx.dp(16) },
                )
                addView(
                    label,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                addView(handle, LinearLayout.LayoutParams(ctx.dp(48), ctx.dp(48)))
            }
        reorder.attach(row, handle)
        return row
    }

    // Same redraw the share sheet runs after pinning or unpinning
    private fun recreateTargets(activity: Activity) {
        runCatching {
            val method =
                findMethodByName(activity.javaClass, "recreatePagerAdapter")
                    ?: error("recreatePagerAdapter missing")
            method.isAccessible = true
            method.invoke(activity)
        }.onFailure { log("pin reorder refresh failed", it) }
    }

    // Moves the dragged row by re-inserting its neighbours, so the touched view stays
    // attached and keeps receiving the gesture.
    private class DragReorder(
        private val list: LinearLayout,
        private val dragColor: Int,
        private val onReordered: () -> Unit,
    ) {
        private var dragged: View? = null
        private var lastY = 0f
        private var offset = 0f

        @SuppressLint("ClickableViewAccessibility")
        fun attach(
            row: View,
            handle: View,
        ) {
            handle.setOnTouchListener { _, event -> onTouch(row, event) }
            row.accessibilityDelegate =
                object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(
                        host: View,
                        info: AccessibilityNodeInfo,
                    ) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        val index = list.indexOfChild(host)
                        if (index > 0) info.addAction(AccessibilityAction(R_ID_MOVE_UP, MOVE_UP))
                        if (index < list.childCount - 1) {
                            info.addAction(AccessibilityAction(R_ID_MOVE_DOWN, MOVE_DOWN))
                        }
                    }

                    override fun performAccessibilityAction(
                        host: View,
                        action: Int,
                        args: Bundle?,
                    ): Boolean {
                        val index = list.indexOfChild(host)
                        val target =
                            when (action) {
                                R_ID_MOVE_UP -> index - 1
                                R_ID_MOVE_DOWN -> index + 1
                                else -> return super.performAccessibilityAction(host, action, args)
                            }
                        if (target !in 0 until list.childCount) return false
                        list.removeView(host)
                        list.addView(host, target)
                        onReordered()
                        host.sendAccessibilityEvent(
                            android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED,
                        )
                        return true
                    }
                }
        }

        private fun onTouch(
            row: View,
            event: MotionEvent,
        ): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragged = row
                    lastY = event.rawY
                    offset = 0f
                    row.parent?.requestDisallowInterceptTouchEvent(true)
                    row.animate().cancel()
                    row.background = ColorDrawable(dragColor)
                    row.translationZ = row.context.dp(8).toFloat()
                }

                MotionEvent.ACTION_MOVE -> {
                    if (dragged !== row) return false
                    offset += event.rawY - lastY
                    lastY = event.rawY
                    swapPastNeighbours(row)
                    row.translationY = offset
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragged !== row) return false
                    dragged = null
                    row
                        .animate()
                        .translationY(0f)
                        .translationZ(0f)
                        .setDuration(150)
                        .withEndAction { row.background = null }
                        .start()
                }
            }
            return true
        }

        private fun swapPastNeighbours(row: View) {
            while (true) {
                val index = list.indexOfChild(row)
                if (offset > 0 && index < list.childCount - 1) {
                    val next = list.getChildAt(index + 1)
                    if (offset < next.height / 2f) return
                    list.removeViewAt(index + 1)
                    list.addView(next, index)
                    offset -= next.height
                    onReordered()
                } else if (offset < 0 && index > 0) {
                    val previous = list.getChildAt(index - 1)
                    if (-offset < previous.height / 2f) return
                    list.removeViewAt(index - 1)
                    list.addView(previous, index)
                    offset += previous.height
                    onReordered()
                } else {
                    return
                }
            }
        }
    }

    private const val R_ID_MOVE_UP = 0x7e000001
    private const val R_ID_MOVE_DOWN = 0x7e000002
}

private val Context.density: Float get() = resources.displayMetrics.density

private fun Context.dp(value: Int): Int = (value * density).toInt()

private fun Context.resolveColor(attr: Int): Int {
    val value = TypedValue()
    if (!theme.resolveAttribute(attr, value, true)) return 0
    if (value.resourceId != 0) runCatching { return getColor(value.resourceId) }
    return value.data
}
