package com.flickq.keyboard

/** Pure helpers shared by the Japanese lattice and the bounded neural scorer. */
internal object HybridSearchSupport {
    fun withReadingFirst(reading: String, candidates: List<String>): List<String> =
        if (reading.isEmpty()) candidates else listOf(reading) + candidates.filter { it != reading }

    fun displayCandidate(base: String, suffix: String): String = base + suffix

    fun resolveCandidate(displayed: String, bases: List<String>, suffix: String): String =
        bases.firstOrNull { displayCandidate(it, suffix) == displayed } ?: displayed

    fun lowerBound(sorted: List<String>, key: String): Int {
        var low = 0
        var high = sorted.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (sorted[mid] < key) low = mid + 1 else high = mid
        }
        return low
    }

    /** Reserve one edge per end position before filling remaining homophones.
     * Input order is priority order (longest reading, then dictionary rank).
     */
    fun <T> coverEndpoints(values: List<T>, limit: Int, end: (T) -> Int): List<T> {
        if (limit <= 0) return emptyList()
        val groups = values.groupBy(end).values.map { it.iterator() }
        val result = ArrayList<T>()
        while (result.size < limit) {
            var advanced = false
            for (group in groups) {
                if (group.hasNext()) {
                    result += group.next()
                    advanced = true
                    if (result.size == limit) break
                }
            }
            if (!advanced) break
        }
        return result
    }

    data class TokenWindow(val ids: LongArray, val targetStart: Int, val targetCount: Int)

    /** Score every target exactly once. Previous target tokens become context.
     * Oversized input returns null: callers preserve statistical order instead
     * of silently evaluating only a prefix. Each window has bounded logits size.
     */
    fun tokenWindows(
        context: List<Long>, target: List<Long>, bos: Long,
        contextLimit: Int = 32, chunkSize: Int = 48, totalLimit: Int = 512
    ): List<TokenWindow>? {
        require(contextLimit >= 0 && chunkSize > 0 && totalLimit > 0)
        if (target.isEmpty() || target.size > totalLimit) return null
        val result = ArrayList<TokenWindow>()
        var offset = 0
        while (offset < target.size) {
            val prefix = (context.takeLast(contextLimit) + target.subList(0, offset)).takeLast(contextLimit)
            val count = minOf(chunkSize, target.size - offset)
            val ids = (listOf(bos) + prefix + target.subList(offset, offset + count)).toLongArray()
            result += TokenWindow(ids, prefix.size + 1, count)
            offset += count
        }
        return result
    }
}
