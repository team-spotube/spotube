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

package org.spotube.spotube.core.diagnostics

private const val REDACTED = "<redacted>"

/**
 * Removes secrets and personal data from text before it is written to disk: tokens, cookies, auth headers, URL queries
 * and credentials, home directories, user names, emails and IP addresses. Hosts, paths, status codes and versions stay
 * readable. When unsure it removes too much rather than too little, and redacting twice changes nothing.
 *
 * Every pattern has bounded repetition, and [redact] clips its input first, so the cost is linear in at most
 * [MAX_INPUT_LENGTH] characters.
 *
 * @param homeDirectories replaced with `~` wherever they appear.
 * @param userNames replaced as whole words. Generic account names ("user", "root") are ignored.
 */
class LogRedactor(
    homeDirectories: Collection<String> = emptyList(),
    userNames: Collection<String> = emptyList(),
) {
    // Windows paths are often logged with escaped or forward slashes
    private val homes = homeDirectories.map { it.trimEnd('/', '\\') }.filter { it.length > 3 }
        .flatMap { listOf(it, it.replace("\\", "\\\\"), it.replace('\\', '/')) }
        .distinct().sortedByDescending { it.length }
    private val names = userNames.map { it.trim() }
        .filter { it.length >= 3 && it.lowercase() !in GENERIC_USER_NAMES }.distinct()

    fun redact(text: String): String {
        if (text.isBlank()) return text
        var out = clipMiddle(text, MAX_INPUT_LENGTH)
        out = redactUrls(out)
        if ('%' in out) out = ENCODED_URL.replace(out, ::redactEncodedUrl)
        out = RELATIVE_QUERY.replace(out) { "?$REDACTED${trailingPunctuation(it.value)}" }
        out = AUTH_SCHEME.replace(out, ::redactAuthScheme)
        out = redactKeyValues(out)
        out = redactNamedValues(out)
        out = redactHeaderPairs(out)
        out = OAUTH_CODE.replace(out) { if (looksRandom(it.groupValues[2])) "${it.groupValues[1]}$REDACTED" else it.value }
        out = KNOWN_TOKEN.replace(out, REDACTED)
        if ('@' in out) out = EMAIL.replace(out, "<email>")
        out = redactHomes(out)
        for (name in names) out = replaceWord(out, name, "<user>")
        return redactAddresses(out)
    }

    private fun redactUrls(text: String): String {
        if (":" !in text) return text
        return URL.replace(text) { match ->
            val scheme = match.groupValues[1]
            val rest = match.groupValues[2]
            val authorityEnd = rest.indexOfAny(charArrayOf('/', '?', '#', '\\')).let { if (it < 0) rest.length else it }
            val authority = rest.substring(0, authorityEnd)
            val host = if ('@' in authority) "$REDACTED@${authority.substringAfterLast('@')}" else authority
            val tail = rest.substring(authorityEnd)
            val queryStart = tail.indexOfAny(charArrayOf('?', '#'))
            val path = SECRET_PATH_SEGMENT.replace(if (queryStart < 0) tail else tail.substring(0, queryStart)) {
                "${it.groupValues[1]}$REDACTED"
            }
            val query = if (queryStart < 0) "" else tail.substring(queryStart)
            // An empty query is either really empty or already redacted ("?<redacted>" stops the match)
            val cleanQuery = if (query.length <= 1) query else "${query[0]}$REDACTED${trailingPunctuation(query)}"
            "$scheme$host$path$cleanQuery"
        }
    }

    /** A URL inside another one's query: `https%3A%2F%2Fuser%40host%2Fpath%3Fquery`, possibly encoded more than once. */
    private fun redactEncodedUrl(match: MatchResult): String {
        val rest = match.groupValues[2]
        val query = ENCODED_QUERY.find(rest)
        var location = if (query == null) rest else rest.substring(0, query.range.first)
        val userInfoEnd = ENCODED_AT.find(location.substring(0, ENCODED_SLASH.find(location)?.range?.first ?: location.length))
        if (userInfoEnd != null) location = REDACTED + location.substring(userInfoEnd.range.first)
        location = ENCODED_SECRET_SEGMENT.replace(location) { "${it.groupValues[1]}$REDACTED" }
        val cleanQuery = when {
            query == null -> ""
            query.range.last == rest.lastIndex -> query.value
            else -> "${query.value}$REDACTED${trailingPunctuation(rest)}"
        }
        return "${match.groupValues[1]}$location$cleanQuery"
    }

    /** Authorization codes, as opposed to 404, ERR_FAILED or SomeException. */
    private fun looksRandom(value: String) = value.any { it.isLowerCase() } && value.any { it.isDigit() || it.isUpperCase() } &&
        !value.endsWith("Exception") && !value.endsWith("Error")

    /** `Cookie(name=…, value=…)` and `{"name": …, "value": …}`, where the key next to the secret doesn't tell what it is. */
    private fun redactNamedValues(text: String): String {
        // Most matches are left alone and the next one starts a few characters on: the scans to the end of the value
        // are remembered, or text full of `value=` would be read once per match
        val lineEnds = ForwardScan { lineEnd(text, it) }
        val tokenEnds = ForwardScan { tokenEnd(text, it) }
        val fieldEnds = ForwardScan { UNQUOTED_VALUE_END.find(text, it)?.range?.first ?: text.length }
        return replaceValues(text, VALUE_KEY) { match -> namedValue(text, match, lineEnds, tokenEnds, fieldEnds) }
    }

    private fun namedValue(
        text: String,
        match: MatchResult,
        lineEnds: ForwardScan,
        tokenEnds: ForwardScan,
        fieldEnds: ForwardScan,
    ): Pair<Int, Int>? {
        val start = match.range.last + 1
        val value = findValue(text, start, wholeLine = false, lineEnds.next(start), tokenEnds::next)
        val isQuoted = text.getOrNull(start).let { it == '"' || it == '\'' || it == '\\' }
        // A cookie may contain & and quotes, so an unquoted one ends where the next field starts
        val bounds = if (isQuoted) value else start to maxOf(value.second, fieldEnds.next(start))
        val before = text.substring((match.range.first - PAIR_SEARCH).coerceAtLeast(0), match.range.first)
        val after = text.substring(bounds.second, (bounds.second + PAIR_SEARCH).coerceAtMost(text.length))
        // Both patterns need one of the words, and checking for them is much cheaper than the patterns
        val named = (mentionsName(before) && NAME_BEFORE.containsMatchIn(before)) || (mentionsName(after) && NAME_AFTER.matchesAt(after, 0))
        return if (named) bounds else null
    }

    private fun mentionsName(window: String) = NAME_WORDS.any { window.contains(it, ignoreCase = true) }

    /** `(Cookie, a=b; c=d)` and `["Authorization", "…"]`. */
    private fun redactHeaderPairs(text: String): String = replaceValues(text, HEADER_PAIR) { match ->
        val start = match.range.last + 1
        if (text.getOrNull(start).let { it == '"' || it == '\'' }) {
            findValue(text, start, wholeLine = false)
        } else {
            start to (text.indexOfAny(charArrayOf(')', ']', '\n'), start).takeIf { it >= 0 } ?: text.length)
        }
    }

    /** @param find the bounds of the value to redact after a match of [key], or null to leave it. */
    private fun replaceValues(text: String, key: Regex, find: (MatchResult) -> Pair<Int, Int>?): String {
        var match = key.find(text) ?: return text
        val out = StringBuilder(text.length)
        var copied = 0
        while (true) {
            var next = match.range.last + 1
            val bounds = find(match)
            if (bounds != null) {
                val content = text.substring(bounds.first, bounds.second)
                if (content.isNotBlank() && content !in HARMLESS_VALUES && !content.startsWith(REDACTED)) {
                    out.append(text, copied, bounds.first).append(REDACTED)
                    copied = bounds.second
                    next = bounds.second
                }
            }
            match = (if (next < text.length) key.find(text, next) else null) ?: break
        }
        return out.append(text, copied, text.length).toString()
    }

    private fun redactAuthScheme(match: MatchResult): String {
        val (scheme, space, value) = match.destructured
        // "Basic authentication" and "Token refreshed" are prose, base64 and hex are not
        val looksLikeWord = value.length < 20 && value.drop(1).all { it.isLowerCase() || it == '.' }
        return if (looksLikeWord) match.value else "$scheme$space$REDACTED"
    }

    /** `token=…`, `"apiKey": "…"`, `Cookie: …`. The value is scanned by hand: nested quoting is what regexes blow up on. */
    private fun redactKeyValues(text: String): String = replaceValues(text, SENSITIVE_KEY) { match ->
        val key = match.groupValues[1]
        val wholeLine = match.groupValues[2].isNotEmpty()
        val start = match.range.last + 1
        when {
            // InvalidTokenException: message
            key.endsWith("Exception") || key.endsWith("Error") -> null
            isRestOfLineBlank(text, start) -> indentedLines(text, match.range.first)
            else -> {
                val bounds = findValue(text, start, wholeLine)
                val isPlain = wholeLine && bounds.first == start && bounds.second == lineEnd(text, start)
                // A folded header goes on in the next lines
                val folded = if (isPlain) indentedLines(text, match.range.first) else null
                if (folded == null) bounds else bounds.first to folded.second
            }
        }
    }

    private fun lineEnd(text: String, from: Int) = text.indexOf('\n', from).let { if (it < 0) text.length else it }

    /** Where an unquoted value starting at [from] ends. A line break counts as white space, so it never passes the line's end. */
    private fun tokenEnd(text: String, from: Int): Int {
        var end = from
        while (end < text.length && !text[end].isWhitespace() && text[end] !in "&\"'") end++
        return end
    }

    private fun isRestOfLineBlank(text: String, start: Int) = (start until lineEnd(text, start)).all { text[it].isWhitespace() }

    /** The lines after the one at [position] that are indented deeper, except stack frames. Null if there are none. */
    private fun indentedLines(text: String, position: Int): Pair<Int, Int>? {
        fun indent(lineStart: Int): Int {
            var i = lineStart
            while (i < text.length && (text[i] == ' ' || text[i] == '\t')) i++
            return i - lineStart
        }
        val ownIndent = indent(text.lastIndexOf('\n', position) + 1)
        var first = -1
        var end = -1
        var lineStart = lineEnd(text, position) + 1
        while (lineStart < text.length && lineStart - position < MAX_VALUE_LENGTH) {
            val contentStart = lineStart + indent(lineStart)
            val isFrame = text.startsWith("at ", contentStart) || text.startsWith("...", contentStart)
            if (contentStart - lineStart <= ownIndent || isFrame) break
            if (first < 0) first = contentStart
            end = lineEnd(text, contentStart)
            lineStart = end + 1
        }
        return if (first < 0) null else first to end
    }

    /** The bounds of the value at [start], without its quotes. */
    private fun findValue(
        text: String,
        start: Int,
        wholeLine: Boolean,
        lineEnd: Int = lineEnd(text, start),
        tokenEndAt: (Int) -> Int = { tokenEnd(text, it) },
    ): Pair<Int, Int> {
        var quoteAt = start
        while (quoteAt < lineEnd && text[quoteAt] == '\\') quoteAt++
        val first = text.getOrNull(quoteAt)
        if (quoteAt < lineEnd && (first == '"' || first == '\'')) {
            // A quote ends at the next one with the same escaping: "…" or, in JSON inside JSON, \"…\"
            val escaping = quoteAt - start
            var i = quoteAt + 1
            while (i < lineEnd) {
                if (text[i] == first) {
                    var slashes = 0
                    while (i - 1 - slashes > quoteAt && text[i - 1 - slashes] == '\\') slashes++
                    if (slashes <= escaping) return quoteAt + 1 to i - slashes
                }
                i++
            }
            return quoteAt + 1 to lineEnd
        }
        if (first == '[' || first == '{') {
            val close = if (first == '[') ']' else '}'
            var depth = 0
            var quoted = false
            var i = quoteAt
            // Pretty-printed values span lines
            val limit = (quoteAt + MAX_VALUE_LENGTH).coerceAtMost(text.length)
            while (i < limit) {
                val char = text[i]
                if (char == '\\') i++
                else if (char == '"') quoted = !quoted
                else if (!quoted && char == first) depth++
                else if (!quoted && char == close && --depth == 0) return start to i + 1
                i++
            }
            return start to (indentedLines(text, start)?.second ?: lineEnd)
        }
        if (wholeLine) return start to lineEnd
        var end = tokenEndAt(start)
        while (end > start && text[end - 1] in ",;)}]") end--
        return start to end
    }

    private fun redactHomes(text: String): String {
        var out = text
        for (home in homes) out = out.replace(home, "~")
        out = UNIX_HOME.replace(out) { "${it.groupValues[1]}<user>" }
        return WINDOWS_HOME.replace(out) { "${it.groupValues[1]}<user>" }
    }

    private fun replaceWord(text: String, word: String, replacement: String): String {
        var at = text.indexOf(word)
        if (at < 0) return text
        val out = StringBuilder(text.length)
        var copied = 0
        while (at >= 0) {
            val end = at + word.length
            val isWord = text.getOrNull(at - 1)?.isLetterOrDigit() != true && text.getOrNull(end)?.isLetterOrDigit() != true
            if (isWord) {
                out.append(text, copied, at).append(replacement)
                copied = end
            }
            at = text.indexOf(word, end)
        }
        return out.append(text, copied, text.length).toString()
    }

    private fun redactAddresses(text: String): String {
        var out = text
        if ('.' in out) {
            out = IPV4.replace(out) { it.groupValues[1] + redactIpv4(out, it.groupValues[2], it.range.first + it.groupValues[1].length) }
            // In a dotted name, such as an audio device's, a low number is more likely a version
            out = EMBEDDED_IPV4.replace(out) {
                if (it.value.substringBefore('.').toInt() < 10) it.value else redactIpv4(out, it.value, it.range.first)
            }
        }
        if (':' in out) {
            out = FULL_IPV6.replace(out) { "<ip>${it.groupValues[1]}" }
            out = COLON_ADDRESS.replace(out, ::redactColonAddress)
            out = PREFIXED_IPV6.replace(out, ::redactColonAddress)
        }
        return SEPARATED_MAC.replace(out, "<mac>")
    }

    /** @param value the address, found at [start] in [text]. */
    private fun redactIpv4(text: String, value: String, start: Int): String {
        val octets = value.split('.').map { it.toInt() }
        val (a, b) = octets
        return when {
            octets.any { it > 255 } -> value
            // Loopback and bind-all identify nobody; x.0.0.0 is a version (Chrome/120.0.0.0)
            a == 127 || a == 0 || octets.drop(1).all { it == 0 } -> value
            VERSION_PREFIX.containsMatchIn(text.substring((start - 12).coerceAtLeast(0), start)) -> value
            a == 10 || (a == 192 && b == 168) || (a == 172 && b in 16..31) || (a == 169 && b == 254) -> "<lan-ip>"
            else -> "<ip>"
        }
    }

    /** IPv6 and MAC addresses, told apart from times (10:15:30) and `::` in code. */
    private fun redactColonAddress(match: MatchResult): String {
        val value = match.value
        val groups = value.split(':').filter { it.isNotEmpty() }
        if (groups.size == 6 && "::" !in value && groups.all { it.length == 2 }) return "<mac>"
        val isIpv6 = if ("::" in value) {
            groups.size in 1..7 && value != "::1" && (groups.size >= 3 || groups.any { group -> group.any { it.isDigit() } })
        } else {
            groups.size == 8
        }
        return if (isIpv6) "<ip>" else value
    }

    private fun trailingPunctuation(value: String): String = value.takeLastWhile { it in ",;.)]}\\" }

    companion object {
        /** Longer text is clipped in the middle before any pattern runs. */
        const val MAX_INPUT_LENGTH = 48 * 1024

        /** How far a value may go on over several lines. */
        private const val MAX_VALUE_LENGTH = 8 * 1024
        /** How far apart a name and its value may be. */
        private const val PAIR_SEARCH = 160

        private val GENERIC_USER_NAMES = setOf(
            "user", "root", "admin", "administrator", "guest", "home", "test", "default", "mobile", "android", "linux",
            "windows", "spotube", "music", "org", "com", "app", "java", "kotlin")
        private val HARMLESS_VALUES = setOf("null", "true", "false", "[]", "{}")

        // JSON may escape the slashes, so \/ counts as /
        private val URL = Regex("""\b([a-zA-Z][a-zA-Z0-9+.-]{1,15}:\\?/\\?/)([^\s"'<>]+)""")
        /** googlevideo and similar CDNs put the signature and the client's address in the path. */
        private val SECRET_PATH_SEGMENT =
            Regex("""(/(?:sig|lsig|signature|token|access_token|pot|ip|key)/)[^/]+""", RegexOption.IGNORE_CASE)
        // %2F, or %252F when encoded twice
        private val ENCODED_URL =
            Regex("""([a-z][a-z0-9+.-]{1,15}%(?:25){0,3}3A%(?:25){0,3}2F%(?:25){0,3}2F)([^\s"'<>&]+)""", RegexOption.IGNORE_CASE)
        private val ENCODED_QUERY = Regex("""%(?:25){0,3}(?:3F|23)|[?#]""", RegexOption.IGNORE_CASE)
        private val ENCODED_SLASH = Regex("""%(?:25){0,3}2F|/""", RegexOption.IGNORE_CASE)
        private val ENCODED_AT = Regex("""%(?:25){0,3}40|@""", RegexOption.IGNORE_CASE)
        private val ENCODED_SECRET_SEGMENT = Regex(
            """(%(?:25){0,3}2F(?:sig|lsig|signature|token|access_token|pot|ip|key)%(?:25){0,3}2F)[^%/]+""", RegexOption.IGNORE_CASE)
        private val RELATIVE_QUERY = Regex("""(?<=[\w/)])\?(?=[\w.%~\[\]-]{1,64}=)[^\s"'<>]+""")
        private val AUTH_SCHEME =
            Regex("""\b(Bearer|Basic|Digest|Token|OAuth|SAPISIDHASH)(\s{1,3})([A-Za-z0-9+/_=.~-]{6,})""", RegexOption.IGNORE_CASE)

        /** Group 1 is the key, group 2 is set for headers whose unquoted value runs to the end of the line. */
        private val SENSITIVE_KEY = Regex(
            """((?:(authorization|set-cookie|cookies?)|(?:token|secret|passw(?:or)?d|passphrase|credentials?|signature|""" +
                """(?:api|private|device|access|session)[_-]?key|session[_-]?id|visitor[_-]?data|code[_-]?verifier|""" +
                """sp_dc|sp_key|sapisid)[\w-]{0,12}|(?:\b|%[0-9a-f]{2})(?:sid|hsid|ssid|sig|pwd|auth|sk|jwt|csrf|otp)))""" +
                """[\\"']{0,4}\s{0,3}(?:[:=]|%3d)[ \t]{0,3}""",
            RegexOption.IGNORE_CASE)
        private val OAUTH_CODE = Regex(
            """((?<![\w-])(?:auth(?:orization)?[_-]?)?code["'\\]{0,4}\s{0,3}(?:[:=]|%3d)\s{0,3}["'\\]{0,4})([\w.~/+%=-]{16,})""",
            RegexOption.IGNORE_CASE)
        private val VALUE_KEY = Regex("""(?<![\w-])value["'\\]{0,4}\s{0,3}[:=][ \t]{0,3}""", RegexOption.IGNORE_CASE)
        private val UNQUOTED_VALUE_END = Regex(""",\s|[)}\n]""")
        /** The words of [NAME_KEY]. */
        private val NAME_WORDS = listOf("name", "key", "header")
        private const val NAME_KEY = """(?<![\w-])(?:name|key|header)["'\\]{0,4}\s{0,3}[:=]"""
        private val NAME_BEFORE = Regex("""$NAME_KEY[^{}()\[\]]*$""", RegexOption.IGNORE_CASE)
        /** Only ever tried at the start of a short window ([PAIR_SEARCH]): over a whole line it is quadratic. */
        private val NAME_AFTER = Regex("""[^{}()\[\]]*?$NAME_KEY""", RegexOption.IGNORE_CASE)
        private val HEADER_PAIR = Regex(
            """[(\[]\s{0,3}["']?[\w-]{0,24}(?:cookie|authorization|token|secret|api-?key)["']?\s{0,3},\s{0,3}""", RegexOption.IGNORE_CASE)
        private val KNOWN_TOKEN = Regex(
            """\b(?:eyJ[A-Za-z0-9_-]{8,}(?:\.[A-Za-z0-9_-]*){0,2}|gh[pousr]_[A-Za-z0-9]{16,}|github_pat_\w{16,}|""" +
                """AIza[A-Za-z0-9_-]{20,}|ya29\.[A-Za-z0-9_-]{10,}|xox[a-z]-[A-Za-z0-9-]{10,})""")
        // The last label must be alphabetic, so package@1.2.3 is not an address
        private val EMAIL = Regex("""\b[\w.+-]{1,64}@[A-Za-z0-9-]{1,63}(?:\.[A-Za-z0-9-]{1,63}){0,4}\.[A-Za-z]{2,24}\b""")
        private val UNIX_HOME =
            Regex("""(?<![\w.])((?:/var|/mnt/[a-z]|/run)?/(?:home|Users|media)/(?!<user>))[^/\s"'<>:,;)\]]{1,64}""")
        // Windows account folders may contain spaces, which only count when a separator follows
        private val WINDOWS_HOME = Regex(
            """([a-z]:[\\/]{1,2}users[\\/]{1,2})(?:[^\\/\r\n:"'<>|]{1,64}(?=[\\/])|[^\\/\s:"'<>|]{1,64})""",
            RegexOption.IGNORE_CASE)
        // Group 1 is an escape before the address, group 2 the address
        private val IPV4 = Regex("""(?:(?<![A-Za-z0-9.])|(%[0-9A-Fa-f]{2}))(\d{1,3}(?:\.\d{1,3}){3})(?!\d|\.\d)""")
        private val EMBEDDED_IPV4 =
            Regex("""(?<![A-Za-z0-9])(?<!\d\.)\d{1,3}(?:\.\d{1,3}){3}(?=\.\d{2,5}(?!\.?\d)|(?!\.?\d))""")
        private val VERSION_PREFIX = Regex("""(?:version|ver|release)["']?[\s:=]{0,3}["']?$""", RegexOption.IGNORE_CASE)
        private val COLON_ADDRESS = Regex("""(?<![\w:.])[0-9A-Fa-f]{0,4}(?::[0-9A-Fa-f]{0,4}){2,7}(?![\w:])""")
        /** All eight groups, which is clear enough to allow a word before and a port after them. */
        private val FULL_IPV6 =
            Regex("""(?<![0-9A-Za-z])(?:[0-9A-Fa-f]{1,4}:){7}[0-9A-Fa-f]{1,4}(:\d{1,5})?(?![\w:])""")
        private val PREFIXED_IPV6 = Regex("""(?<=\w:)[0-9A-Fa-f]{4}(?::[0-9A-Fa-f]{0,4}){2,7}(?![\w:])""")
        private val SEPARATED_MAC =
            Regex("""(?<![0-9A-Za-z])[0-9A-Fa-f]{2}([_-])[0-9A-Fa-f]{2}(?:\1[0-9A-Fa-f]{2}){4}(?![0-9A-Za-z])""")
    }
}

/**
 * Remembers the last answer of [find], which must give the first position at or after its argument where something
 * holds that doesn't depend on where the search started. Searching again from anywhere up to that position gives the
 * same answer, so a run of nearby searches reads the text once.
 */
private class ForwardScan(private val find: (Int) -> Int) {
    private var from = Int.MAX_VALUE
    private var found = -1

    fun next(start: Int): Int {
        if (start < from || start > found) {
            found = find(start)
            from = start
        }
        return found
    }
}

/**
 * Shortens [text] to about [max] characters, keeping the start and the end: a stack trace has its message first and its
 * root cause last. Cuts at white space where it can, so no secret is left half recognisable.
 */
internal fun clipMiddle(text: String, max: Int): String {
    if (text.length <= max) return text
    val headEnd = (max * 3 / 4).let { limit ->
        text.lastIndexOfAny(charArrayOf('\n', ' ', '\t'), limit).takeIf { it > limit - CUT_SEARCH } ?: (limit - CUT_SEARCH).coerceAtLeast(0)
    }
    val tailStart = (text.length - max / 4).let { limit ->
        text.indexOfAny(charArrayOf('\n', ' ', '\t'), limit).takeIf { it in limit until limit + CUT_SEARCH } ?: text.length
    }
    return buildString {
        append(text, 0, headEnd)
        append("\n... ").append(tailStart - headEnd).append(" characters left out ...")
        append(text, tailStart, text.length)
    }
}

private const val CUT_SEARCH = 512
