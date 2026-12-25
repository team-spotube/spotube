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

import co.touchlab.kermit.Severity
import org.spotube.spotube.core.diagnostics.CrashKind
import org.spotube.spotube.core.diagnostics.CrashReport
import org.spotube.spotube.core.diagnostics.LogEntry
import org.spotube.spotube.core.diagnostics.LogFormat
import org.spotube.spotube.core.diagnostics.SessionEnd
import org.spotube.spotube.core.diagnostics.SessionInfoKeys
import org.spotube.spotube.core.diagnostics.SessionLog
import org.spotube.spotube.core.diagnostics.letter

/** What the user typed. */
data class IssueDescription(
    val title: String,
    val whatHappened: String,
    val expected: String = "",
    val steps: String = "",
)

/*
 * The text below ends up in a GitHub issue for the maintainers, so it is always English, whatever the app's language.
 */

private const val MAX_LOG_LINES = 150
private const val MAX_LINE_LENGTH = 300
private const val MAX_THROWABLE_LINES = 3
private const val MAX_TITLE_FROM_TEXT = 80

/** Empty when nothing is known that would make a better title than the user's own words. */
internal fun suggestedIssueTitle(crash: CrashReport?, session: SessionLog?): String = when {
    crash?.kind == CrashKind.NotResponding -> "App stops responding: ${crash.title}"
    crash != null -> "Crash: ${crash.title}"
    session?.session?.end == SessionEnd.Unexpected -> "App closed unexpectedly"
    else -> ""
}

internal fun issueDraft(description: IssueDescription, crash: CrashReport?, session: SessionLog?): IssueDraft {
    val info = crash?.info?.ifEmpty { null } ?: session?.session?.info.orEmpty()
    val channel = info[SessionInfoKeys.CHANNEL]
    return IssueDraft(
        title = description.title.ifBlank {
            val line = description.whatHappened.trim().lineSequence().first()
            if (line.length <= MAX_TITLE_FROM_TEXT) line else line.take(MAX_TITLE_FROM_TEXT).substringBeforeLast(' ').trimEnd { it.isHighSurrogate() } + "..."
        },
        currentBehavior = description.whatHappened,
        expectedBehavior = description.expected,
        steps = description.steps,
        crashSummary = crash?.let(::crashSummary).orEmpty(),
        stackTrace = crash?.stackTrace?.let(::compactTrace).orEmpty(),
        logLines = relevantLogLines(session?.entries.orEmpty(), crash?.timestampMs),
        operatingSystem = listOfNotNull(info[SessionInfoKeys.OS], info[SessionInfoKeys.ARCHITECTURE]).joinToString(", "),
        version = listOfNotNull(info[SessionInfoKeys.APP], channel?.takeIf { it != "stable" }).joinToString(" "),
        installSource = installSourceOf(info[SessionInfoKeys.INSTALL_SOURCE], nightly = channel == "nightly"),
        additionalInfo = (info - KEYS_WITH_OWN_FIELD).entries.joinToString("\n") { "${it.key}: ${it.value}" })
}

private val KEYS_WITH_OWN_FIELD = setOf(SessionInfoKeys.APP, SessionInfoKeys.CHANNEL, SessionInfoKeys.OS, SessionInfoKeys.ARCHITECTURE)

/** The signature is what [ExistingIssueFinder] searches for. */
private fun crashSummary(crash: CrashReport): String = buildString {
    append("Crash signature: ").append(crash.signature)
    append("\nTime: ").append(LogFormat.timestamp(crash.timestampMs))
    if (crash.threadName.isNotEmpty()) append("\nThread: ").append(crash.threadName)
    // Most traces start with the exception, native ones and ANRs don't
    if (crash.exceptionType !in crash.stackTrace.lineSequence().firstOrNull().orEmpty()) {
        append('\n').append(crash.exceptionType)
        if (crash.message.isNotEmpty()) append(": ").append(crash.message)
    }
}

/** Indentation is expensive in a URL. */
private fun compactTrace(trace: String): String = trace.trim().lineSequence()
    .map { it.trim() }.filter { it.isNotEmpty() }
    .joinToString("\n") { if (it.startsWith("at ") || it.startsWith("... ")) " $it" else it }

/** The last lines before the crash, oldest first. Debug output is left to the zip unless there is nothing else. */
internal fun relevantLogLines(entries: List<LogEntry>, until: Long?): List<String> {
    val before = if (until == null) entries else entries.filter { it.timestampMs <= until + 1_000 }
    val chosen = before.filter { it.breadcrumb != null || it.severity >= Severity.Info }.ifEmpty { before }
    return chosen.takeLast(MAX_LOG_LINES).flatMap { entry ->
        val time = LogFormat.timestamp(entry.timestampMs).substring(11, 19)
        val head = "$time ${entry.severity.letter} ${entry.tag}: ${entry.message.replace('\n', ' ')}"
        val throwable = entry.throwable?.lineSequence()?.take(MAX_THROWABLE_LINES)?.map { " " + it.trim() }?.toList().orEmpty()
        (listOf(head) + throwable).map(::clipLine)
    }
}

private fun clipLine(line: String): String =
    if (line.length <= MAX_LINE_LENGTH) line else line.take(MAX_LINE_LENGTH).trimEnd { it.isHighSurrogate() } + "..."

/** Null when unsure: the user then picks it on GitHub, where it is a required field. */
internal fun installSourceOf(text: String?, nightly: Boolean): InstallSource? {
    if (text.isNullOrBlank()) return null
    InstallSource.entries.find { it.option.equals(text.trim(), ignoreCase = true) }?.let { return it }
    val source = text.lowercase()
    fun has(vararg words: String) = words.any { it in source }
    return when {
        has("f-droid", "fdroid") -> InstallSource.FDroid
        has("play store", "com.android.vending", "google play") -> InstallSource.PlayStore
        has("flathub", "flatpak") -> InstallSource.Flathub
        has("arch user", "pacman") || Regex("""\baur\b""") in source -> InstallSource.Aur
        has("chocolatey") -> InstallSource.Chocolatey
        has("winget") -> InstallSource.WinGet
        has("scoop") -> InstallSource.Scoop
        has("github") -> if (nightly || "actions" in source) InstallSource.GitHubActions else InstallSource.GitHubReleases
        has("spotube.org") -> InstallSource.Website
        else -> null
    }
}
