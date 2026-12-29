package eu.hxreborn.cleanshare.hook.pinning

import android.content.ComponentName
import android.content.Context
import android.os.UserHandle
import eu.hxreborn.cleanshare.hook.pinOrderEnabled
import eu.hxreborn.cleanshare.util.log
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.ceil

// Hook points checked against the Android 17 IntentResolver (CP4A.261205.008.B2).
// R8 inlines the small pin getters there, so pin flags are read from their fields.
internal object PinOrderHooks {
    private const val PKG = "com.android.intentresolver"
    const val RESOLVED_COMPONENT_INFO = "$PKG.ResolvedComponentInfo"
    const val RESOLVER_COMPARATOR = "$PKG.model.AbstractResolverComparator"
    const val CHOOSER_ACTIVITY = "$PKG.ChooserActivity"
    const val CHOOSER_LIST_CONTROLLER = "$PKG.ChooserListController"
    const val CHOOSER_LIST_ADAPTER = "$PKG.ChooserListAdapter"
    const val RESOLVER_LIST_ADAPTER = "$PKG.ResolverListAdapter"
    const val APP_TARGET_LOADER = "$PKG.AppTargetLoader"
    const val DISPLAY_RESOLVE_INFO = "$PKG.chooser.DisplayResolveInfo"

    fun install(
        module: XposedModule,
        classLoader: ClassLoader,
    ) {
        tryHook("pin-order") { hookPinOrder(module, classLoader) }
        tryHook("pin-sort-size") { hookSortSize(module, classLoader) }
        tryHook("pin-rows") { hookPinnedRows(module, classLoader) }
        tryHook("pin-menu") { PinMenuHook.install(module, classLoader) }
    }

    // Pinned apps already sort first; among themselves the share sheet sorts them A-Z.
    // Replace that tie-break with the saved order. Pins without a saved place keep A-Z, last.
    private fun hookPinOrder(
        module: XposedModule,
        classLoader: ClassLoader,
    ) {
        val info = classLoader.loadClass(RESOLVED_COMPONENT_INFO)
        val pinned = info.field("mPinned")
        val name = info.field("name")
        val comparator = classLoader.loadClass(RESOLVER_COMPARATOR)
        val compare =
            comparator.getDeclaredMethod("compare", info, info).apply {
                isAccessible =
                    true
            }

        module.hook(compare).intercept { chain ->
            if (!pinOrderEnabled) return@intercept chain.proceed()
            val lhs = chain.args[0]
            val rhs = chain.args[1]
            if (lhs == null || rhs == null || !pinned.getBoolean(lhs) || !pinned.getBoolean(rhs)) {
                return@intercept chain.proceed()
            }
            val left = PinStore.indexOf((name.get(lhs) as ComponentName).flattenToString())
            val right = PinStore.indexOf((name.get(rhs) as ComponentName).flattenToString())
            if (left == right) chain.proceed() else left.compareTo(right)
        }
        // ART can inline the typed compare into the Comparator bridge methods
        val deoptimized =
            comparator.declaredMethods
                .filter { it.name == "compare" && it != compare }
                .count { module.deoptimize(it) }
        log("hooked pin-order deoptimized=$deoptimized")
    }

    // The share sheet only sorts one row's worth of apps (topK), so pins past the first row
    // would come out unsorted. Sort enough whole rows to hold every pin.
    private fun hookSortSize(
        module: XposedModule,
        classLoader: ClassLoader,
    ) {
        val activity = classLoader.loadClass(CHOOSER_ACTIVITY)
        val perRowField = activity.field("mMaxTargetsPerRow")
        val controller = classLoader.loadClass(CHOOSER_LIST_CONTROLLER)
        val groupSize = controller.field("mRankedGroupSize")
        val create =
            activity.method("createListController", UserHandle::class.java)

        module.hook(create).intercept { chain ->
            val result = chain.proceed()
            val self = chain.thisObject as? Context
            if (pinOrderEnabled && self != null && controller.isInstance(result)) {
                runCatching {
                    val perRow = perRowField.getInt(self)
                    val pins = PinStore.pinnedComponents(self).size
                    val needed = wholeRows(pins, perRow) * perRow
                    if (needed > groupSize.getInt(result)) groupSize.setInt(result, needed)
                }.onFailure { log("pin-sort-size failed", it) }
            }
            result
        }
        log("hooked pin-sort-size")
    }

    // Grow the top section to fit every pin, in whole rows. The grid derives its row count
    // from this, and gaps in the last row keep the usual ranked apps.
    private fun hookPinnedRows(
        module: XposedModule,
        classLoader: ClassLoader,
    ) {
        val adapter = classLoader.loadClass(CHOOSER_LIST_ADAPTER)
        val maxRanked = adapter.field("mMaxRankedTargets")
        val callerCount = adapter.method("getCallerTargetCount")
        val sorted =
            adapter.method("onComponentsSorted", Boolean::class.javaPrimitiveType)
        val displayList =
            classLoader.loadClass(RESOLVER_LIST_ADAPTER).field("mDisplayList")
        val displayInfo = classLoader.loadClass(DISPLAY_RESOLVE_INFO)
        val pinned = displayInfo.field("mPinned")
        val perRowByAdapter = Collections.synchronizedMap(WeakHashMap<Any, Int>())

        module.hook(sorted).intercept { chain ->
            val self = chain.thisObject
            if (self != null) {
                runCatching {
                    val perRow = perRowByAdapter.getOrPut(self) { maxRanked.getInt(self) }
                    val target =
                        if (!pinOrderEnabled || perRow <= 0) {
                            perRow
                        } else {
                            val pins =
                                (displayList.get(self) as? List<*>).orEmpty().count {
                                    displayInfo.isInstance(it) && pinned.getBoolean(it)
                                }
                            val callers = callerCount.invoke(self) as Int
                            wholeRows(callers + pins, perRow) * perRow
                        }
                    if (maxRanked.getInt(self) != target) maxRanked.setInt(self, target)
                }.onFailure { log("pin-rows resize failed", it) }
            }
            chain.proceed()
        }
        val loaderDeoptimized =
            runCatching {
                classLoader
                    .loadClass(APP_TARGET_LOADER)
                    .declaredMethods
                    .filter { it.name == "onTargetsReady" }
                    .count { module.deoptimize(it) }
            }.getOrDefault(0)
        log("hooked pin-rows deoptimized=$loaderDeoptimized")
    }

    // At least the single row the share sheet always shows
    private fun wholeRows(
        items: Int,
        perRow: Int,
    ): Int = if (perRow <= 0) 1 else ceil(items.toDouble() / perRow).toInt().coerceAtLeast(1)

    private fun Class<*>.field(name: String): Field =
        getDeclaredField(name).apply { isAccessible = true }

    private fun Class<*>.method(
        name: String,
        vararg types: Class<*>?,
    ): Method = getDeclaredMethod(name, *types).apply { isAccessible = true }

    private inline fun tryHook(
        name: String,
        block: () -> Unit,
    ) {
        try {
            block()
        } catch (e: Exception) {
            log("hook $name failed", e)
        } catch (e: LinkageError) {
            log("hook $name failed", e)
        }
    }
}
