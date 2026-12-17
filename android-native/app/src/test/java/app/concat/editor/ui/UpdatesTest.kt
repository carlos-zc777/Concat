// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {
    @Test
    fun versionsCompareByTheirNumbers() {
        assertTrue(Updates.newer("1.10", "1.9.2"))
        assertTrue(Updates.newer("1.9.1", "1.9"))
        assertTrue(Updates.newer("2.0", "1.9"))
        assertFalse(Updates.newer("1.9", "1.9"))
        assertFalse(Updates.newer("1.9", "1.9.0"))
        assertFalse(Updates.newer("1.8", "1.9"))
        assertFalse(Updates.newer("mobile-3", "1.9"))
        assertFalse(Updates.newer("", "1.9"))
    }
}
