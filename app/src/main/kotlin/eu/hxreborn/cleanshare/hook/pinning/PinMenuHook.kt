package eu.hxreborn.cleanshare.hook.pinning

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import eu.hxreborn.cleanshare.hook.pinOrderEnabled
import eu.hxreborn.cleanshare.util.log
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field

// Adds "Reorder pinned apps" to the long-press menu of a pinned app
internal object PinMenuHook {
    private const val TARGET_ACTIONS_DIALOG =
        "com.android.intentresolver.ChooserTargetActionsDialogFragment"
    private const val ROW_TAG = "cleanshare_pin_reorder"
    private const val ROW_LABEL = "Reorder pinned apps"

    fun install(
        module: XposedModule,
        classLoader: ClassLoader,
    ) {
        val fragment = classLoader.loadClass(TARGET_ACTIONS_DIALOG)
        val targetInfos = fragment.getDeclaredField("mTargetInfos").apply { isAccessible = true }
        // Set for Direct Share shortcuts, which have their own pinning
        val shortcutId = fragment.getDeclaredField("mShortcutId").apply { isAccessible = true }
        val displayInfo = classLoader.loadClass(PinOrderHooks.DISPLAY_RESOLVE_INFO)
        val pinned = displayInfo.getDeclaredField("mPinned").apply { isAccessible = true }
        val onCreateView =
            fragment
                .getDeclaredMethod(
                    "onCreateView",
                    LayoutInflater::class.java,
                    ViewGroup::class.java,
                ).apply { isAccessible = true }

        module.hook(onCreateView).intercept { chain ->
            val root = chain.proceed()
            if (pinOrderEnabled) {
                runCatching {
                    val self = chain.thisObject ?: return@runCatching
                    val inflater = chain.args[0] as? LayoutInflater ?: return@runCatching
                    val container = root as? LinearLayout ?: return@runCatching
                    if (shortcutId.get(self) != null) return@runCatching
                    val target = (targetInfos.get(self) as? List<*>)?.firstOrNull()
                    if (!displayInfo.isInstance(target) ||
                        !pinned.getBoolean(target)
                    ) {
                        return@runCatching
                    }
                    addRow(self, inflater, container)
                }.onFailure { log("pin-menu row failed", it) }
            }
            root
        }
        log("hooked pin-menu")
    }

    @SuppressLint("DiscouragedApi")
    private fun addRow(
        fragment: Any,
        inflater: LayoutInflater,
        container: LinearLayout,
    ) {
        if (container.findViewWithTag<View>(ROW_TAG) != null) return
        val activity = container.context.findActivity() ?: return
        // Reordering needs at least two pins
        if (PinStore.pinnedComponents(activity).size < 2) return

        val res = activity.resources
        val pkg = activity.packageName
        // Reuse the menu's own item layout so the row matches the Pin row
        val layoutId = res.getIdentifier("chooser_dialog_item", "layout", pkg)
        val textId = res.getIdentifier("text", "id", pkg)
        if (layoutId == 0 || textId == 0) return

        val row = inflater.inflate(layoutId, container, false)
        row.tag = ROW_TAG
        val label = row.findViewById<TextView>(textId) ?: return
        label.text = ROW_LABEL
        row.findViewById<ImageView>(android.R.id.icon)?.setImageDrawable(
            DragHandleDrawable(label.currentTextColor, res.displayMetrics.density),
        )
        row.setOnClickListener {
            findDialog(fragment)?.dismiss()
            PinReorderDialog.show(activity)
        }
        container.addView(row)
    }

    private fun findDialog(fragment: Any): Dialog? =
        generateSequence<Class<*>>(fragment.javaClass) { it.superclass }
            .flatMap { it.declaredFields.asSequence() }
            .firstOrNull { Dialog::class.java.isAssignableFrom(it.type) }
            ?.let { field: Field ->
                field.isAccessible = true
                field.get(fragment) as? Dialog
            }
}

internal fun Context.findActivity(): Activity? =
    generateSequence(this) { (it as? ContextWrapper)?.baseContext }
        .firstNotNullOfOrNull { it as? Activity }
