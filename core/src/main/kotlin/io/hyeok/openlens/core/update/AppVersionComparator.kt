// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.update

/**
 * Pure semantic-ish version comparator for GitHub release tags (e.g. `v0.2.0` vs `0.1.0`).
 * Supports arbitrary dotted numeric segments and optional pre-release suffixes (`0.2.0-beta.1 < 0.2.0`).
 */
object AppVersionComparator {

    fun normalize(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V")

    /** Returns true iff [remoteVersion] is strictly newer than [currentVersion]. */
    fun isNewer(remoteVersion: String, currentVersion: String): Boolean =
        compare(remoteVersion, currentVersion) > 0

    fun compare(a: String, b: String): Int {
        val pa = parse(a)
        val pb = parse(b)
        val maxLen = maxOf(pa.numbers.size, pb.numbers.size)
        for (i in 0 until maxLen) {
            val na = pa.numbers.getOrElse(i) { 0 }
            val nb = pb.numbers.getOrElse(i) { 0 }
            if (na != nb) return na.compareTo(nb)
        }
        // Release beats pre-release when numeric segments match (e.g. 1.0.0 > 1.0.0-rc1).
        val aPre = pa.preRelease
        val bPre = pb.preRelease
        if (aPre == null && bPre == null) return 0
        if (aPre == null) return 1
        if (bPre == null) return -1
        return aPre.compareTo(bPre, ignoreCase = true)
    }

    private data class Parsed(val numbers: List<Int>, val preRelease: String?)

    private fun parse(raw: String): Parsed {
        val clean = normalize(raw).substringBefore('+')
        val dashIdx = clean.indexOf('-')
        val core = if (dashIdx >= 0) clean.substring(0, dashIdx) else clean
        val pre = if (dashIdx >= 0) clean.substring(dashIdx + 1).takeIf { it.isNotBlank() } else null
        val nums = core.split('.').map { seg -> seg.filter { it.isDigit() }.toIntOrNull() ?: 0 }
        return Parsed(nums, pre)
    }
}
