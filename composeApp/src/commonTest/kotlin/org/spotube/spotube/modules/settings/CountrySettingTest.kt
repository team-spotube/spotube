/*
 * Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.spotube.spotube.modules.settings

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CountrySettingTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun `a fresh install has no chosen country and uses the device region`() {
        val settings = UserSettings()
        assertNull(settings.country)
        assertEquals(CountryCode.device, settings.effectiveCountry)
    }

    @Test
    fun `a country stored by older builds is ignored instead of forcing Bangladesh`() {
        val settings = json.decodeFromString<UserSettings>("""{"country":"BD"}""")
        assertNull(settings.country)
    }

    @Test
    fun `a chosen country is kept and wins over the device region`() {
        val saved = json.encodeToString(UserSettings(country = CountryCode.JP))
        val settings = json.decodeFromString<UserSettings>(saved)
        assertEquals(CountryCode.JP, settings.effectiveCountry)
    }

    @Test
    fun `country codes are looked up case-insensitively`() {
        assertEquals(CountryCode.MY, CountryCode.fromCode("my"))
    }
}
