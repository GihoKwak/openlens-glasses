// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.update

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class AppVersionComparatorTest {
    @Test
    fun `detects newer semantic versions with or without v prefix`() {
        assertTrue(AppVersionComparator.isNewer("v0.2.0", "0.1.0"))
        assertTrue(AppVersionComparator.isNewer("V1.0.0", "0.9.9"))
        assertTrue(AppVersionComparator.isNewer("0.1.1", "0.1.0"))
        assertTrue(AppVersionComparator.isNewer("0.1.0.1", "0.1.0"))
        assertFalse(AppVersionComparator.isNewer("v0.1.0", "0.1.0"))
        assertFalse(AppVersionComparator.isNewer("0.0.9", "0.1.0"))
    }

    @Test
    fun `handles pre-release suffixes cleanly`() {
        assertTrue(AppVersionComparator.isNewer("v0.2.0", "0.2.0-beta.1"))
        assertFalse(AppVersionComparator.isNewer("v0.2.0-beta.1", "0.2.0"))
        assertTrue(AppVersionComparator.isNewer("v0.2.0-beta.2", "0.2.0-beta.1"))
        assertEquals("0.2.0", AppVersionComparator.normalize("  v0.2.0 "))
    }
}
