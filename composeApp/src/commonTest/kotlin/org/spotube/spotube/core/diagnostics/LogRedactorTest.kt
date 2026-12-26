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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class LogRedactorTest {
    private val redactor = LogRedactor(homeDirectories = listOf("/home/alice", "C:\\Users\\Alice Doe"), userNames = listOf("alice", "root"))

    private fun check(
        expected: String,
        input: String,
    ) {
        val once = redactor.redact(input)
        assertEquals(expected, once)
        assertEquals(once, redactor.redact(once), "redacting twice must change nothing")
    }

    private fun hides(
        input: String,
        vararg secrets: String,
    ) {
        val out = redactor.redact(input)
        for (secret in secrets) assertFalse(secret in out, "'$secret' leaked: $out")
        assertEquals(out, redactor.redact(out), "redacting twice must change nothing")
    }

    @Test
    fun ordinaryLogLinesAreUntouched() {
        val lines =
            listOf(
                "Playback proxy server started at http://127.0.0.1:14769",
                "GET https://api.example.com/v1/tracks/42 -> 403 Forbidden",
                "Spotube 6.2.0 (49), plugin YouTube 1.2.3, api 2.0.0-beta.1",
                "Chrome/120.0.0.0 Safari/537.36",
                "version 1.2.3.4",
                "version: 10.0.22631.4460",
                "v1.2.3.4",
                "1.2.3.4.5",
                "started at 10:15:30, took 00:03:12.250",
                "at org.spotube.spotube.Foo::bar(Foo.kt:12)",
                "std::vec::Vec",
                "e::d",
                "com.example.Foo@1a2b3c",
                "package@1.2.3",
                "::1",
                "0.0.0.0:8080",
                "InvalidTokenException: The session expired",
                "Basic authentication failed",
                "Token refreshed",
                "token=null",
                "cookies=[]",
                "status code: 500",
                "code=404",
                "error code: 1234567890123456",
                "code=ERR_HTTP2_PROTOCOL_ERROR",
                "code=InsufficientPermissionException",
                "name=YouTube version=1.0",
                "libfoo.so.1.2.3.4",
                "2026-12-25-10-15-30",
                "Missing token:\n\tat a.B.c(D.kt:1)\n\t... 3 more",
                "id 123e4567-e89b-12d3-a456-426614174000",
                "What happened? Nothing",
                "a ? b : c",
                "rust panicked at src/engine.rs:10:5",
            )
        for (line in lines) check(line, line)
    }

    @Test
    fun urlsKeepHostAndPathOnly() {
        check("GET https://cdn.example.com/a/b.m4a?<redacted> -> 200", "GET https://cdn.example.com/a/b.m4a?expire=1&sig=abc -> 200")
        check("(see https://example.com/x?<redacted>).", "(see https://example.com/x?a=b).")
        check("https://<redacted>@example.com:8443/x", "https://bob:hunter2@example.com:8443/x")
        check("https://example.com/cb#<redacted>", "https://example.com/cb#access_token=abc")
        check("wss://jam.example.com/room?<redacted>", "wss://jam.example.com/room?plainvalue")
        check("GET /stream/abc?<redacted> 200", "GET /stream/abc?quality=high&t=9 200")
        check("https://example.com/x?", "https://example.com/x?")
        hides("https://m.googlevideo.com/api/manifest/ip/81.2.69.142/sig/AJfQdSswRQIh/file.m3u8", "81.2.69.142", "AJfQdSswRQIh")
        hides("""{"url":"https:\/\/x.com\/a?b=secretvalue"}""", "secretvalue")
        hides("https://x.com/a?b=1\\u0026sig=secretvalue", "secretvalue")
    }

    @Test
    fun headersAndCookies() {
        check("-> Authorization: <redacted>\n-> Accept: */*", "-> Authorization: Bearer abc.def-123\n-> Accept: */*")
        check("Cookie: <redacted>\nnext", "Cookie: SID=abc; HSID=def; theme=dark\nnext")
        hides("set-cookie: id=abc123; Path=/; HttpOnly", "abc123")
        hides("""{"Cookie":"a=b; c=secret","Accept":"x"}""", "secret")
        hides("Authorization=[Bearer zzz999xx], Accept=[a]", "zzz999xx")
        hides("Proxy-Authorization: Basic dXNlcjpwYXNz", "dXNlcjpwYXNz")
        hides("sent Bearer q1w2e3r4t5", "q1w2e3r4t5")
        hides("using Basic dXNlcjpwYXNz now", "dXNlcjpwYXNz")
    }

    @Test
    fun keysAndValues() {
        check("Session(accessToken=<redacted>, expires=5)", "Session(accessToken=abc123, expires=5)")
        check("""{"refresh_token":"<redacted>","expires_in":3600}""", """{"refresh_token":"abc","expires_in":3600}""")
        check("""{\"apiKey\":\"<redacted>\",\"n\":1}""", """{\"apiKey\":\"abc\",\"n\":1}""")
        hides("password: hunter2,extra", "hunter2", "extra")
        hides("""client_secret = 'a b c' done""", "a b c")
        hides("""{"password":"with \" quote inside"}""", "quote inside")
        hides("""{"token":{"value":"deep"},"x":1}""", "deep")
        hides("""token: "never closed value""", "never closed")
        hides("jamDeviceKey=0011aabb sp_dc=AQDx sid=zz9", "0011aabb", "AQDx", "zz9")
        hides("redirect access_token%3Dabcdef", "abcdef")
        hides("token=<weird>", "weird")
        hides("x-goog-api-key: qwe123", "qwe123")
    }

    @Test
    fun namedValuesAndPairs() {
        check(
            "[Cookie(name=sp_dc, value=<redacted>, domain=.x.com), Cookie(name=a, value=<redacted>, domain=y)]",
            "[Cookie(name=sp_dc, value=AQB&sec\"ret=, domain=.x.com), Cookie(name=a, value=b, domain=y)]",
        )
        check("""{"name":"sp_dc","value":"<redacted>","path":"/"}""", """{"name":"sp_dc","value":"AQBsecret","path":"/"}""")
        check("""{\"name\":\"sp_dc\",\"value\":\"<redacted>\"}""", """{\"name\":\"sp_dc\",\"value\":\"AQBsecret\"}""")
        check("""{"value":"<redacted>","domain":"x","name":"sp_dc"}""", """{"value":"AQBsecret","domain":"x","name":"sp_dc"}""")
        hides("{\n  \"name\": \"sp_dc\",\n  \"value\": \"AQBsecret\"\n}", "AQBsecret")
        check("value: 5, other value=6", "value: 5, other value=6")
        check("[(Cookie, <redacted>), (Accept, text)]", "[(Cookie, foo=secretval; bar=2), (Accept, text)]")
        hides("""["Authorization","rawsecret"]""", "rawsecret")
    }

    @Test
    fun valuesOverSeveralLines() {
        check("\"Cookie\": <redacted>,\n\"Accept\": 1", "\"Cookie\": [\n    \"a=secretval; b=]secret2\"\n  ],\n\"Accept\": 1")
        check("Authorization:\n  <redacted>\nnext", "Authorization:\n  AQBrawsecretvalue\nnext")
        check("cookies: \n <redacted>\nnext", "cookies: \n SID=abc\n foo=secretval\nnext")
        check("Cookie: <redacted>\nnext", "Cookie: a=b;\n  foo=secretval\nnext")
        hides("{\n  \"token\": {\n    \"value\": \"deep\"", "deep")
    }

    @Test
    fun encodedUrlsAndAuthorizationCodes() {
        check("url=https%3A%2F%2Fhost%2Fvideoplayback%3F<redacted>", "url=https%3A%2F%2Fhost%2Fvideoplayback%3Fexpire%3D1%26sig%3DAJsecret%26ip%3D81.2.69.142")
        check("https%3A%2F%2F<redacted>%40example.com%2Fx", "https%3A%2F%2Fbob%3Ahunter2%40example.com%2Fx")
        check("https%3a%2f%2fexample.com%2fx", "https%3a%2f%2fexample.com%2fx")
        hides("https%253A%252F%252Fhost%252Fx%253Fa%253Dsecretval", "secretval")
        hides("https%3A%2F%2Fhost%2Fsig%2FAJsecret%2Fx", "AJsecret")
        hides("a%26sig%3DAJsecretsig", "AJsecretsig")
        check(""""code":"<redacted>"""", """"code":"AQDoauthcodeSecret"""")
        hides("code=4/0AX4XfWhsecretsecret", "4/0AX4")
    }

    @Test
    fun knownTokenShapesWithoutAKey() {
        hides("got eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.c2lnbmF0dXJl", "eyJhbGci", "c2lnbmF0dXJl")
        hides("cut off eyJhbGciOiJIUzI1NiJ9.eyJzd", "eyJhbGci")
        hides("ghp_abcdefghijklmnopqrstuvwxyz0123456789", "abcdefghij")
        check("mail <email> bounced", "mail bob.smith+x@mail.example.co.uk bounced")
    }

    @Test
    fun homesAndUserNames() {
        check("open ~/Music/a.mp3", "open /home/alice/Music/a.mp3")
        check("""open ~\AppData\x and ~\\AppData""", """open C:\Users\Alice Doe\AppData\x and C:\\Users\\Alice Doe\\AppData""")
        check("file:///home/<user>/x", "file:///home/bob/x")
        check("/Users/<user>/Library", "/Users/bob/Library")
        check("/var/home/<user>/x", "/var/home/bob/x")
        check("""D:\Users\<user>\Music""", """D:\Users\Bob Smith\Music""")
        check("hello <user>, malice stays, root too", "hello alice, malice stays, root too")
        check("https://example.com/home/feed", "https://example.com/home/feed")
    }

    @Test
    fun ipAddresses() {
        check("Failed to connect to example.com/<ip>:443", "Failed to connect to example.com/93.184.216.34:443")
        check("peer /<lan-ip>:5050.", "peer /192.168.1.23:5050.")
        check("http://<lan-ip>:14769/x", "http://10.0.0.5:14769/x")
        check("from <ip>, <ip>%wlan0", "from 2a02:8108:1234:5678:9abc:def0:1234:5678, fe80::1c2d:3eff:fe4a:5b6c%wlan0")
        check("[<ip>]:443 <mac>", "[2001:db8::1]:443 aa:bb:cc:dd:ee:ff")
        check("999.1.1.1", "999.1.1.1")
        check("remote:<ip> closed", "remote:2a02:8108:1234:5678:9abc:def0:1234:5678 closed")
        check("host/<ip>:443 refused", "host/2a02:8108:1234:5678:9abc:def0:1234:5678:443 refused")
        check("remote:<ip> closed", "remote:fe80::1c2d:3eff:fe4a:5b6c closed")
        check("raop_sink.Air.local.<lan-ip>.7000", "raop_sink.Air.local.192.168.1.103.7000")
        check("bluez_output.<mac>.1 <mac>:output", "bluez_output.AA_BB_CC_DD_EE_FF.1 AA-BB-CC-DD-EE-FF:output")
    }

    @Test
    fun costIsBoundedOnHostileInput() {
        val size = 2_000_000
        val inputs =
            listOf(
                "a".repeat(size),
                "a.".repeat(size / 2),
                "1.".repeat(size / 2),
                ":".repeat(size),
                "a@".repeat(size / 2),
                "token=".repeat(size / 6),
                "http://".repeat(size / 7),
                "\"token\":\"".repeat(size / 9),
                "\\".repeat(size),
                "token:" + "\\\"".repeat(size / 2),
                "token:" + "{".repeat(size),
                "C:\\Users\\".repeat(size / 9),
                "a:".repeat(size / 2),
                "value=".repeat(size / 6),
                "name=value=".repeat(size / 11),
                "token:\n ".repeat(size / 8),
                "token:[\n ".repeat(size / 9),
                "%2F".repeat(size / 3),
                "a%3A%2F%2F".repeat(size / 10),
                "(cookie,".repeat(size / 8),
                "code=".repeat(size / 5),
                "ab_".repeat(size / 3),
            ) +
                // Dense text right at the clipping limit, for the patterns that only run when '.', ':', '%' or '@' is present
                listOf(
                    ".",
                    ":",
                    "0123456789",
                    "%",
                    "%3A",
                    "%201.2.3.4",
                    "1.2.3.4.",
                    "@",
                    "a.b@",
                    "/home/",
                    "code=",
                    "sid=",
                    "%2Fsid%3D",
                    "value=x, ",
                    "value=x\n",
                ).map { it.repeat(LogRedactor.MAX_INPUT_LENGTH / it.length + 1).take(LogRedactor.MAX_INPUT_LENGTH) }
        for (input in inputs) {
            val took =
                measureTime {
                    assertTrue(redactor.redact(input).length <= input.length)
                }
            assertTrue(took < 10.seconds, "${input.take(12)}... took $took")
        }
    }

    @Test
    fun longTextKeepsBothEnds() {
        val out = clipMiddle("first " + "word ".repeat(10_000) + "last", 1_000)
        assertTrue(out.length < 1_100)
        assertTrue(out.startsWith("first ") && out.endsWith("last"))
        assertTrue("characters left out" in out)
    }
}
