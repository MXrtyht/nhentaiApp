package com.example.nhentai.data.preferences

import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingProgressClearEntriesTest {

    @Test
    fun `clearProgressEntries removes valid corrupted and wrong-typed progress keys only`() {
        val validKey = stringPreferencesKey("progress_10")
        val corruptStringKey = stringPreferencesKey("progress_20")
        val corruptFormatKey = stringPreferencesKey("progress_bad")
        val wrongTypeKey = intPreferencesKey("progress_30")
        val unrelatedKey = stringPreferencesKey("other_setting")

        val prefs = mutablePreferencesOf(
            validKey to "5|20|1700000000000",
            corruptStringKey to "broken",
            corruptFormatKey to "1|2",
            wrongTypeKey to 42,
            unrelatedKey to "keep",
        )

        prefs.clearProgressEntries()

        assertFalse(prefs.contains(validKey))
        assertFalse(prefs.contains(corruptStringKey))
        assertFalse(prefs.contains(corruptFormatKey))
        assertFalse(prefs.contains(wrongTypeKey))
        assertTrue(prefs.contains(unrelatedKey))
        assertEquals("keep", prefs[unrelatedKey])
    }
}
