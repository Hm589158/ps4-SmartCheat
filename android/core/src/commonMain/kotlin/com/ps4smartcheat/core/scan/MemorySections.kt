package com.ps4smartcheat.core.scan

import com.ps4smartcheat.platform.compareUnsigned
import com.ps4smartcheat.core.model.MemoryRegion
import com.ps4smartcheat.core.util.Address

/**
 * One part of a memory region in the scanner's section list: `[start, end)` inside [region], part [part] of [parts].
 * Regions larger than the part size are split; smaller ones are one section.
 */
data class MemorySection(
    /** Position in the list (0-based), stable only for the list it came from. */
    val index: Int,
    val region: MemoryRegion,
    val start: Long,
    val end: Long,
    val part: Int,
    val parts: Int,
) {
    val size: Long get() = end - start
    fun contains(address: Long): Boolean = Address.le(start, address) && Address.lt(address, end)
    /** "heap [rw-]" or "heap [rw-] 3/12". */
    val label: String get() = "${region.name.ifBlank { "anon" }} [${region.protString()}]" + if (parts > 1) " ${part + 1}/$parts" else ""
}

/**
 * Address ranges a first scan is limited to, sorted and merged: adjacent or overlapping ranges become one, so a value
 * that straddles the border of two selected sections is still found. Kept as addresses (not section numbers) so it
 * stays meaningful when the section list is rebuilt (new memory map, other part size).
 */
class ScanRanges private constructor(val ranges: List<Pair<Long, Long>>) {
    val isEmpty: Boolean get() = ranges.isEmpty()
    val totalBytes: Long get() = ranges.sumOf { it.second - it.first }

    /** [regions] cut to these ranges (each piece keeps its region's name and protection), in address order. */
    fun clip(regions: List<MemoryRegion>): List<MemoryRegion> {
        val out = ArrayList<MemoryRegion>()
        for (r in regions.sortedWith { a, b -> compareUnsigned(a.start, b.start) }) {
            if (!r.isValid) continue
            for ((s, e) in ranges) {
                if (!Address.lt(s, r.end)) break
                if (!Address.lt(r.start, e)) continue
                val from = umax(s, r.start)
                val to = umin(e, r.end)
                if (Address.lt(from, to)) out += r.copy(start = from, end = to, offset = r.offset + (from - r.start))
            }
        }
        return out
    }

    /** True when all of `[start, end)` is selected. */
    fun covers(start: Long, end: Long): Boolean =
        ranges.any { (s, e) -> Address.le(s, start) && Address.le(end, e) }

    /** True when some of `[start, end)` is selected. */
    fun overlaps(start: Long, end: Long): Boolean =
        ranges.any { (s, e) -> Address.lt(s, end) && Address.lt(start, e) }

    fun plus(start: Long, end: Long): ScanRanges = of(ranges + (start to end))

    fun minus(start: Long, end: Long): ScanRanges = of(ranges.flatMap { (s, e) ->
        if (!Address.lt(s, end) || !Address.lt(start, e)) listOf(s to e)
        else listOfNotNull((s to start).takeIf { Address.lt(s, start) }, (end to e).takeIf { Address.lt(end, e) })
    })

    override fun equals(other: Any?): Boolean = other is ScanRanges && other.ranges == ranges
    override fun hashCode(): Int = ranges.hashCode()
    override fun toString(): String = ranges.joinToString(", ", "ScanRanges(", ")") { (s, e) -> "${Address.format(s)}..${Address.format(e)}" }

    companion object {
        val NONE = ScanRanges(emptyList())

        /** Sorted, empty ranges dropped, overlapping or touching ranges merged. */
        fun of(ranges: Collection<Pair<Long, Long>>): ScanRanges {
            val sorted = ranges.filter { Address.lt(it.first, it.second) }.sortedWith { a, b -> compareUnsigned(a.first, b.first) }
            val out = ArrayList<Pair<Long, Long>>()
            for ((s, e) in sorted) {
                val last = out.lastOrNull()
                if (last != null && Address.le(s, last.second)) out[out.size - 1] = last.first to umax(last.second, e)
                else out += s to e
            }
            return ScanRanges(out)
        }

        fun ofSections(sections: Collection<MemorySection>): ScanRanges = of(sections.map { it.start to it.end })

        private fun umax(a: Long, b: Long) = if (Address.lt(a, b)) b else a
        private fun umin(a: Long, b: Long) = if (Address.lt(a, b)) a else b
    }
}

/** Splits memory into sections and relates scan results to them. */
object MemorySections {
    /** Part sizes offered (MiB); 0 = whole regions. */
    val PART_SIZES_MIB = listOf(0, 4, 16, 64, 256)
    const val DEFAULT_PART_MIB = 16
    /** Sections are page-aligned: a split never cuts a 4 KiB page (values are at most 8 bytes, so ≤ 7 can straddle). */
    const val PAGE = 4096L
    /** A scan that leaves at most this many results selects their sections automatically (when enabled). */
    const val AUTO_SELECT_MAX_RESULTS = 20

    /**
     * [regions] (already filtered, e.g. by [RegionFilter.select]) in address order, each split into parts of
     * [partBytes] (rounded up to whole pages; ≤ 0 = one section per region). The last part takes the remainder.
     */
    fun split(regions: List<MemoryRegion>, partBytes: Long): List<MemorySection> {
        val part = if (partBytes <= 0) 0L else ((partBytes + PAGE - 1) / PAGE) * PAGE
        val out = ArrayList<MemorySection>()
        for (r in regions.filter { it.isValid }.sortedWith { a, b -> compareUnsigned(a.start, b.start) }) {
            val size = r.size
            val n = if (part <= 0 || size <= part) 1 else ((size + part - 1) / part).toInt()
            for (i in 0 until n) {
                val s = if (n == 1) r.start else r.start + i * part
                val e = if (n == 1 || i == n - 1) r.end else s + part
                out += MemorySection(out.size, r, s, e, i, n)
            }
        }
        return out
    }

    /** Index of the section holding [address] in [sections] (sorted, as [split] returns them), or null. */
    fun indexOf(sections: List<MemorySection>, address: Long): Int? {
        var lo = 0
        var hi = sections.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val s = sections[mid]
            when {
                Address.lt(address, s.start) -> hi = mid - 1
                !Address.lt(address, s.end) -> lo = mid + 1
                else -> return mid
            }
        }
        return null
    }

    /** How many of [addresses] fall into each section. */
    fun counts(sections: List<MemorySection>, addresses: Sequence<Long>): IntArray {
        val out = IntArray(sections.size)
        for (a in addresses) indexOf(sections, a)?.let { out[it]++ }
        return out
    }

    /**
     * The selection "search near the last results" makes after a scan, or null when it should not change anything:
     * only while new scans search everything ([current] null — a selection the user made, or an earlier automatic one,
     * is never widened or replaced), when [results] is the complete list of 1..[AUTO_SELECT_MAX_RESULTS] addresses, and
     * when every one of them lies in a listed section (otherwise the list is out of date and a result would be left out).
     */
    fun autoSelection(sections: List<MemorySection>, results: ScanResults?, current: ScanRanges?, neighbours: Int = 1): ScanRanges? {
        if (current != null || results == null || results.truncated) return null
        if (results.count !in 1..AUTO_SELECT_MAX_RESULTS) return null
        val addrs = addresses(results).toList()
        if (addrs.any { indexOf(sections, it) == null }) return null
        val picked = around(sections, addrs.asSequence(), neighbours)
        if (picked.isEmpty() || picked.size == sections.size) return null
        return ScanRanges.ofSections(picked)
    }

    /** The addresses of the local result list (Turbo: the fetched part). */
    fun addresses(results: ScanResults?): Sequence<Long> =
        if (results == null) emptySequence() else (0 until results.count).asSequence().map { results.address(it) }

    /**
     * The sections holding [addresses], plus [neighbours] sections on each side within the same region (a structure
     * can cross a section border). Empty when none of them lies in a section.
     */
    fun around(sections: List<MemorySection>, addresses: Sequence<Long>, neighbours: Int = 1): List<MemorySection> {
        val picked = HashSet<Int>()
        for (a in addresses) {
            val i = indexOf(sections, a) ?: continue
            for (j in i - neighbours..i + neighbours) {
                val s = sections.getOrNull(j) ?: continue
                if (s.region == sections[i].region) picked += j
            }
        }
        return picked.sorted().map { sections[it] }
    }
}
