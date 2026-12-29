package eu.hxreborn.cleanshare.hook.pinning

import android.content.ComponentName
import android.content.Context

// Lives in the share sheet's own data, next to its pins, so every profile keeps its own order
internal object PinStore {
    // IntentResolver stores app pins here, keyed by ComponentName.flattenToString()
    private const val CHOOSER_PINS_FILE = "chooser_pin_settings"
    private const val ORDER_FILE = "cleanshare_pin_order"
    private const val KEY_ORDER = "order"

    @Volatile private var orderIndex: Map<String, Int> = emptyMap()

    fun load(context: Context) {
        val saved = prefs(context).getString(KEY_ORDER, null).orEmpty()
        setOrder(saved.split('\n').filter { it.isNotEmpty() })
    }

    fun save(
        context: Context,
        order: List<String>,
    ) {
        prefs(context).edit().putString(KEY_ORDER, order.joinToString("\n")).apply()
        setOrder(order)
    }

    // Unordered pins sort after ordered ones
    fun indexOf(flattenedComponent: String): Int = orderIndex[flattenedComponent] ?: Int.MAX_VALUE

    fun pinnedComponents(context: Context): List<ComponentName> =
        context
            .getSharedPreferences(CHOOSER_PINS_FILE, Context.MODE_PRIVATE)
            .all
            .filterValues { it == true }
            .keys
            .mapNotNull(ComponentName::unflattenFromString)

    private fun prefs(context: Context) =
        context.getSharedPreferences(ORDER_FILE, Context.MODE_PRIVATE)

    private fun setOrder(order: List<String>) {
        orderIndex = order.withIndex().associate { it.value to it.index }
    }
}
