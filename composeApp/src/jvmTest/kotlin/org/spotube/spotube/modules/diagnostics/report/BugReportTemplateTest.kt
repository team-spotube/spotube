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
package org.spotube.spotube.modules.diagnostics.report

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The report link fills the form in by id and option text, so the two must not drift apart. */
class BugReportTemplateTest {
    private val template = File("../.github/ISSUE_TEMPLATE/bug_report.yml").readText()
    private val ids = Regex("""(?m)^ {4}id: (\S+)$""").findAll(template).map { it.groupValues[1] }.toList()

    @Test
    fun everyFieldHasItsOwnId() {
        assertEquals(Regex("""(?m)^ {2}- type: """).findAll(template).count(), ids.size)
        assertEquals(ids.distinct(), ids)
        assertTrue(ids.none { it in setOf("title", "template", "labels", "assignees", "projects", "milestone") })
    }

    @Test
    fun theFieldsOfTheLinkExist() {
        assertEquals(emptyList(), IssueField.entries.map { it.id } - ids.toSet())
    }

    @Test
    fun installSourcesAreExactlyTheTemplatesOptions() {
        val options = Regex("""(?m)^ {8}- "(.+)"$""").findAll(template).map { it.groupValues[1] }.toList()
        assertEquals(options, InstallSource.entries.map { it.option })
    }
}
