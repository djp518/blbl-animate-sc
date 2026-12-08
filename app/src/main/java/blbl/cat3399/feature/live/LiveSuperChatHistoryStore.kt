package blbl.cat3399.feature.live

import blbl.cat3399.core.model.LiveSuperChat

internal class LiveSuperChatHistoryStore(
    private val maxItems: Int = DEFAULT_MAX_ITEMS,
) {
    private val entries = ArrayList<LiveSuperChat>()

    val size: Int
        get() = entries.size

    fun snapshot(): List<LiveSuperChat> = entries.toList()

    fun add(item: LiveSuperChat): Boolean {
        if (item.id > 0L) {
            val existingIndex = entries.indexOfFirst { it.id == item.id }
            if (existingIndex >= 0) {
                entries[existingIndex] = item
                return false
            }
        }
        entries.add(0, item)
        if (entries.size > maxItems) {
            entries.subList(maxItems, entries.size).clear()
        }
        return true
    }

    fun addAll(items: List<LiveSuperChat>): Boolean {
        var changed = false
        for (item in items) {
            if (add(item)) changed = true
        }
        return changed
    }

    fun delete(ids: Set<Long>): Boolean {
        if (ids.isEmpty()) return false
        val before = entries.size
        entries.removeAll { it.id in ids }
        return entries.size != before
    }

    fun clear() {
        entries.clear()
    }

    private companion object {
        const val DEFAULT_MAX_ITEMS = 200
    }
}
