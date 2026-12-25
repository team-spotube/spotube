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

/** The ids of `.github/ISSUE_TEMPLATE/bug_report.yml` that can be filled in through the URL. */
enum class IssueField(val id: String) {
    CurrentBehavior("current-behavior"),
    ExpectedBehavior("expected-behavior"),
    Steps("steps-to-reproduce"),
    Logs("logs"),
    OperatingSystem("operating-system"),
    Version("spotube-version"),
    InstallSource("installation-source"),
    AdditionalInfo("additional-information"),
}

/** The template's "Installation source" options. GitHub ignores a prefilled value that isn't exactly one of them. */
enum class InstallSource(val option: String) {
    Website("Website (spotube.org)"),
    GitHubReleases("GitHub Releases (Binary)"),
    GitHubActions("GitHub Actions (Nightly Binary)"),
    PlayStore("Play Store (Android)"),
    FDroid("F-Droid (Android)"),
    Aur("Arch User Repository (AUR)"),
    Flathub("Flathub (Flatpak)"),
    Chocolatey("chocolatey (Windows)"),
    WinGet("WinGet (Windows)"),
    Scoop("Scoop (Windows)"),
}

/** Everything a report could say, before it is cut to what a URL can carry. */
data class IssueDraft(
    val title: String,
    val currentBehavior: String,
    val expectedBehavior: String = "",
    val steps: String = "",
    /** Short facts about the crash, always kept: signature, thread. */
    val crashSummary: String = "",
    val stackTrace: String = "",
    /** Oldest first. */
    val logLines: List<String> = emptyList(),
    val operatingSystem: String = "",
    val version: String = "",
    val installSource: InstallSource? = null,
    val additionalInfo: String = "",
)

/** [title] and [fields] are exactly what [url] fills in, so they can be shown as the preview. */
data class IssueUrl(
    val url: String,
    val title: String,
    val fields: Map<IssueField, String>,
    /** True when something was left out to make it fit. */
    val shortened: Boolean,
)

/**
 * Builds the link that opens the prefilled bug report form.
 *
 * What a URL can carry is limited by GitHub, and least of all when the user is logged out: GitHub then redirects to its
 * login page with the whole URL encoded a second time. Measured in December 2026, redirects of about 6 650 characters
 * worked, while longer ones failed with a 500 or silently lost the prefilled values. So the budget counts what each
 * character costs after that second encoding, which also keeps the URL itself well under [MAX_URL_LENGTH].
 */
object IssueUrlBuilder {
    const val MAX_URL_LENGTH = 7_000
    const val MAX_LOGIN_URL_LENGTH = 6_500

    private const val FORM_URL = "https://github.com/team-spotube/spotube/issues/new?template=bug_report.yml"
    private const val LOGIN_URL = "https://github.com/login?return_to="
    private const val FALLBACK_TITLE = "Bug report"

    private const val LOG_START = "<details>\n<summary>Logs</summary>\n\n```\n"
    private const val LOG_END = "\n```\n</details>"
    private const val NO_LOG = "No log was recorded."
    private const val FENCE = "```"
    private const val CUT = "... (shortened)"

    private const val TITLE_COST = 350
    private const val SHORT_FIELD_COST = 250
    private const val ADDITIONAL_INFO_COST = 1_000
    private const val CRASH_SUMMARY_COST = 300
    /** Long descriptions can't push the logs out completely. */
    private const val LOG_RESERVE = 1_500

    fun build(draft: IssueDraft): IssueUrl {
        var shortened = false
        fun fit(text: String, budget: Int, keepEnd: Boolean = false): String {
            val result = if (keepEnd) keepEnd(text, budget) else keepStart(text, budget)
            if (result != text) shortened = true
            return result
        }

        val title = fit(clean(draft.title).toLine().ifEmpty { FALLBACK_TITLE }, TITLE_COST)
        val info = fit(quote(draft.additionalInfo), ADDITIONAL_INFO_COST)
        val short = mapOf(
            IssueField.OperatingSystem to fit(quote(draft.operatingSystem).toLine(), SHORT_FIELD_COST),
            IssueField.Version to fit(quote(draft.version).toLine(), SHORT_FIELD_COST),
            IssueField.InstallSource to draft.installSource?.option.orEmpty(),
            IssueField.AdditionalInfo to if (info.isEmpty()) "" else "$FENCE\n$info\n$FENCE")
        val summary = fit(quote(draft.crashSummary), CRASH_SUMMARY_COST)
        val trace = quote(draft.stackTrace)
        val lines = quote(draft.logLines.joinToString("\n"))

        val written = listOf(draft.currentBehavior, draft.expectedBehavior, draft.steps).map(::userText)
        val writtenFields = listOf(IssueField.CurrentBehavior, IssueField.ExpectedBehavior, IssueField.Steps)

        // Everything but the user's words, the trace and the log lines, with every separator that could be needed
        val frame = short + writtenFields.associateWith { "" } + (IssueField.Logs to logField(summary, NO_LOG, "", separators = true))
        val emptyParameters = writtenFields.sumOf { loginCost("&${it.id}=") + CLOSING_COST }
        var left = MAX_LOGIN_URL_LENGTH - LOGIN_URL.length - loginCost(url(title, frame)) - emptyParameters

        val reserve = minOf(LOG_RESERVE, cost(trace) + cost(lines))
        val shares = share(written.map(::cost), left - reserve)
        val fittedWritten = written.mapIndexed { index, text ->
            closeFence(fit(text, shares[index]))
        }
        // CLOSING_COST is already taken for each, so this errs on the short side
        left -= fittedWritten.sumOf(::cost)
        val (traceShare, linesShare) = share(listOf(cost(trace), cost(lines)), left)
        val logs = logField(
            summary,
            fit(trace, traceShare).ifEmpty { if (lines.isEmpty() && summary.isEmpty()) NO_LOG else "" },
            fit(lines, linesShare, keepEnd = true))

        val texts = short + writtenFields.zip(fittedWritten) + (IssueField.Logs to logs)
        val fields = IssueField.entries.mapNotNull { field ->
            texts[field]?.takeIf { it.isNotEmpty() }?.let { field to it }
        }.toMap()
        return IssueUrl(url(title, fields), title, fields, shortened)
    }

    /** The length of the page GitHub redirects logged-out users to. */
    internal fun loginUrlLength(url: String): Int = LOGIN_URL.length + loginCost(url)

    private fun url(title: String, fields: Map<IssueField, String>): String = buildString {
        append(FORM_URL)
        if (title.isNotEmpty()) append("&title=").append(encode(title))
        for ((field, text) in fields) if (text.isNotEmpty()) append('&').append(field.id).append('=').append(encode(text))
    }

    private fun logField(summary: String, trace: String, lines: String, separators: Boolean = false): String =
        LOG_START + listOf(summary, trace, lines).filter { separators || it.isNotEmpty() }.joinToString("\n\n") + LOG_END

    /** Gives each text what it needs, or an equal part of the budget when that isn't enough for all. */
    private fun share(costs: List<Int>, budget: Int): List<Int> {
        var left = budget.coerceAtLeast(0)
        val shares = IntArray(costs.size)
        costs.indices.sortedBy { costs[it] }.forEachIndexed { position, index ->
            shares[index] = minOf(costs[index], left / (costs.size - position))
            left -= shares[index]
        }
        return shares.asList()
    }

    // ---- text --------------------------------------------------------------------------------------------------------

    /** Text the user didn't write: it must neither end the code block it is in nor notify anybody. */
    private fun quote(text: String): String = clean(text).replace(FENCE, "'''").replace(MENTION, "@\u200B")

    private val MENTION = Regex("@(?=[A-Za-z0-9])")

    /** The user may use Markdown, but an open code block would swallow the fields after it. */
    private fun userText(text: String): String = clean(text).replace(LONG_FENCE) { it.value.take(FENCE.length) }

    private val LONG_FENCE = Regex("`{4,}|~{4,}")
    private val FENCE_LINE = Regex("""^ {0,3}(```|~~~)(.*)$""")
    private val CLOSING_COST = cost("\n$FENCE")

    private fun closeFence(text: String): String {
        var open: String? = null
        for (line in text.lineSequence()) {
            val (fence, rest) = FENCE_LINE.find(line)?.destructured ?: continue
            if (open == null) {
                // Inline code such as ```x``` opens nothing
                if (fence != FENCE || '`' !in rest) open = fence
            } else if (fence == open && rest.isBlank()) {
                open = null
            }
        }
        return if (open == null) text else "$text\n$open"
    }

    /** No control characters or half emoji, which have no valid encoding. */
    private fun clean(text: String): String = buildString(text.length) {
        val source = text.replace("\r\n", "\n").replace('\r', '\n').trim('\n', ' ')
        var i = 0
        while (i < source.length) {
            val char = source[i]
            when {
                char.isHighSurrogate() && i + 1 < source.length && source[i + 1].isLowSurrogate() -> append(char).append(source[++i])
                char.isSurrogate() -> append('\uFFFD')
                char == '\n' || char >= ' ' && char != '\u007F' -> append(char)
                else -> append(' ')
            }
            i++
        }
    }

    private fun String.toLine() = replace('\n', ' ').trim()

    private fun keepStart(text: String, budget: Int): String {
        if (cost(text) <= budget) return text
        val marker = if ('\n' in text) "\n$CUT" else " $CUT"
        var left = budget - cost(marker)
        var end = 0
        while (end < text.length) {
            val size = if (text[end].isHighSurrogate()) 2 else 1
            left -= cost(text, end)
            if (left < 0) break
            end += size
        }
        if (end == 0) return ""
        val lineEnd = text.lastIndexOf('\n', end)
        return text.substring(0, if (lineEnd > end / 2) lineEnd else end).trimEnd() + marker
    }

    private fun keepEnd(text: String, budget: Int): String {
        if (cost(text) <= budget) return text
        val marker = "$CUT\n"
        var left = budget - cost(marker)
        var start = text.length
        while (start > 0) {
            val next = if (text[start - 1].isLowSurrogate()) start - 2 else start - 1
            left -= cost(text, next)
            if (left < 0) break
            start = next
        }
        if (start == text.length) return ""
        val nextLine = text.indexOf('\n', start)
        val from = if (nextLine >= 0 && nextLine - start < (text.length - start) / 2) nextLine + 1 else start
        return marker + text.substring(from)
    }

    // ---- encoding ----------------------------------------------------------------------------------------------------

    private const val HEX = "0123456789ABCDEF"

    private fun isUnreserved(char: Char) =
        char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char == '-' || char == '.' || char == '_' || char == '~'

    /** Form encoding, as GitHub documents for these links: a space is `+`, everything else UTF-8 with `%XX`. */
    internal fun encode(text: String): String = buildString(text.length * 2) {
        for (byte in text.encodeToByteArray()) {
            val value = byte.toInt() and 0xFF
            val char = value.toChar()
            when {
                value < 0x80 && isUnreserved(char) -> append(char)
                char == ' ' -> append('+')
                else -> append('%').append(HEX[value shr 4]).append(HEX[value and 0xF])
            }
        }
    }

    /** What an already encoded URL costs once it is encoded again. */
    private fun loginCost(encoded: String): Int = encoded.length + 2 * encoded.count { !isUnreserved(it) }

    /** What the character at [index] costs after both encodings. `%XX` becomes `%25XX` and `+` becomes `%2B`. */
    private fun cost(text: String, index: Int): Int {
        val char = text[index]
        return when {
            isUnreserved(char) -> 1
            char == ' ' -> 3
            char.code < 0x80 -> 5
            char.code < 0x800 -> 10
            char.isHighSurrogate() -> 20
            else -> 15
        }
    }

    private fun cost(text: String): Int {
        var total = 0
        // A low surrogate is part of the pair already counted
        for (i in text.indices) if (!text[i].isLowSurrogate()) total += cost(text, i)
        return total
    }
}
