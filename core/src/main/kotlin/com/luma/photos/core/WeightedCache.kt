package com.luma.photos.core

private const val INITIAL_CAPACITY = 16
private const val LOAD_FACTOR = 0.75f

/** Synchronized byte-weighted LRU. Values are shared references, never forcibly disposed on eviction. */
class WeightedCache<K : Any, V : Any>(initialBudget: Long, private val weigh: (V) -> Long) {
    init {
        require(initialBudget >= 0)
    }

    private data class Entry<V>(val value: V, val bytes: Long)

    private val entries = LinkedHashMap<K, Entry<V>>(INITIAL_CAPACITY, LOAD_FACTOR, true)
    private var budget = initialBudget
    private var used = 0L

    @Synchronized fun get(key: K): V? = entries[key]?.value

    @Synchronized fun bytes(): Long = used

    fun put(
        key: K,
        value: V,
    ) {
        val weight = weigh(value)
        require(weight > 0)
        synchronized(this) {
            entries.remove(key)?.let { used -= it.bytes }
            if (weight > budget) return
            evictTo(budget - weight)
            entries[key] = Entry(value, weight)
            used += weight
        }
    }

    @Synchronized fun resize(bytes: Long) {
        require(bytes >= 0)
        budget = bytes
        evictTo(budget)
    }

    @Synchronized fun clear() {
        entries.clear()
        used = 0
    }

    private fun evictTo(target: Long) {
        val iterator = entries.entries.iterator()
        while (used > target && iterator.hasNext()) {
            used -= iterator.next().value.bytes
            iterator.remove()
        }
    }
}
