package com.agy.log

import org.json.JSONArray
import java.util.ArrayDeque

/** Thread-safe history of recent command execution responses. */
class CommandHistory @JvmOverloads constructor(
    capacity: Int = DEFAULT_CAPACITY,
) {
    private val capacity: Int = capacity.coerceAtLeast(10)
    private val history: ArrayDeque<CommandRecord> = ArrayDeque(this.capacity)

    @Synchronized
    fun record(record: CommandRecord?) {
        record ?: return
        if (history.size >= capacity) {
            history.removeFirst()
        }
        history.addLast(record)
    }

    @Synchronized
    fun getRecent(maxCount: Int): List<CommandRecord> {
        val size = history.size
        if (size == 0) return ArrayList(0)
        val count = maxCount.coerceAtLeast(1).coerceAtMost(size)
        val skip = size - count
        val list = ArrayList<CommandRecord>(count)
        var idx = 0
        for (r in history) {
            if (idx++ >= skip) list.add(r)
        }
        return list
    }

    @Synchronized
    fun getById(id: String?): CommandRecord? {
        id ?: return null
        return history.firstOrNull { it.id == id }
    }

    companion object {
        const val DEFAULT_CAPACITY = 100

        @JvmStatic
        fun toJsonArray(records: List<CommandRecord>?): JSONArray {
            val arr = JSONArray()
            records?.forEach { arr.put(it.toJson()) }
            return arr
        }
    }
}
