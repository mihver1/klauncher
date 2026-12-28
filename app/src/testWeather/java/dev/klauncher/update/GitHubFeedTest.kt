package dev.klauncher.update

import java.io.ByteArrayInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
internal class GitHubFeedTest {
    @get:Rule val folder = TemporaryFolder()
    private val requests = mutableListOf<FakeConnection>()
    private val api = "https://api.github.com/repos/mihver1/klauncher/releases"
    private val cdn = "https://release-assets.githubusercontent.com/file.apk?signature=example%2Bvalue"
    private val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad" // abc
    private val release = Release("1.10.0", 4_200_000_001L, 3, hash)
    private val asset = """{
        "name":"KLauncher-1.10.0-debug.apk", "state":"uploaded", "id":4200000001, "size":3,
        "digest":"sha256:$hash", "url":"https://ignored.invalid", "browser_download_url":"https://ignored.invalid"
    }"""

    private fun metadata(assets: String = asset) =
        """{"tag_name":"v1.10.0","draft":false,"prerelease":false,"assets":[$assets]}"""

    private fun temp() = File.createTempFile("partial-", ".apk", folder.root)

    private fun feed(vararg replies: Reply): GitHubFeed {
        val responses = replies.iterator()
        return GitHubFeed("1.9.9") { url ->
            check(responses.hasNext()) { "Unexpected request" }
            FakeConnection(url, responses.next()).also { requests += it }
        }
    }

    private suspend fun latest(body: String) = feed(Reply(body)).latest()

    private suspend fun expect(issue: UpdateIssue, block: suspend () -> Unit) {
        try {
            block()
            fail("Expected $issue")
        } catch (error: UpdateError) {
            assertEquals(issue, error.issue)
            assertEquals(issue.message, error.message)
            assertNull(error.cause)
        }
    }

    @Test fun selectsOnlyTheExactWeatherAssetAndUsesTheFixedApi() = runBlocking {
        val offline = asset.replace("debug.apk", "offline-debug.apk").replace("4200000001", "1")
        val client = feed(Reply(metadata("$offline,$asset")), Reply(status = 302, location = cdn), Reply("abc"))
        val found = client.latest() ?: error("Expected update")
        assertEquals(release, found)
        val file = temp()
        client.download(found, file)
        assertArrayEquals("abc".toByteArray(), file.readBytes())
        assertEquals(listOf("$api/latest", "$api/assets/4200000001", cdn), requests.map { it.url.toString() })
        requests.forEachIndexed { index, connection ->
            assertEquals("GET", connection.requestMethod)
            assertFalse(connection.instanceFollowRedirects)
            assertFalse(connection.useCaches)
            assertTrue(connection.connectTimeout in 1..15_000)
            assertTrue(connection.readTimeout in 1..15_000)
            assertEquals("identity", connection.getRequestProperty("Accept-Encoding"))
            assertEquals(if (index == 0) "application/vnd.github+json" else "application/octet-stream",
                connection.getRequestProperty("Accept"))
            assertNull(connection.getRequestProperty("Authorization"))
            assertTrue(connection.disconnected)
            assertEquals(index != 1, connection.closed)
        }
    }

    @Test fun showsOnlyPlainChangesFromThePublicReleaseBody() = runBlocking {
        val body = listOf(
            "# KLauncher 1.10.0", "## Что нового",
            "- **Быстрый** [поиск](https://example.invalid/search)",
            "* <b>Подсказки</b> для `команд`",
            "\u202EНовый вид\u0001 https://example.invalid/",
            "![Снимок](https://example.invalid/private.png)",
            "<!-- скрыто -->", "<script>bad()</script>",
            "<details><summary>Файлы</summary>", "секрет", "</details>",
            "KLauncher-1.10.0-debug.apk", hash,
            "## Установка", "Скачай файл и подтверди установку.",
        ).joinToString("\r\n")
        val found = latest(JSONObject(metadata()).put("body", body).toString())
        assertEquals(release.copy(notes = "• Быстрый поиск\n• Подсказки для команд\nНовый вид"), found)
    }

    @Test fun notesAreOptionalAndBoundedWithoutSplittingEmoji() = runBlocking {
        for (body in listOf(JSONObject.NULL, 123, "", "## SHA-256\n$hash", "```\ncommands\n```")) {
            assertEquals(release, latest(JSONObject(metadata()).put("body", body).toString()))
        }
        val text = "я".repeat(1798)
        val long = JSONObject(metadata()).put("body", text + "🚀".repeat(10_000))
        assertEquals("$text…", latest(long.toString())?.notes)
        assertEquals(24, releaseNotes("- Изменение\n".repeat(100)).lines().size)
    }

    @Test fun comparesEveryComponentNumericallyAndSkipsOldAssets() = runBlocking {
        for (version in listOf("1.9.9", "1.9.8", "1.8.11", "0.99.99")) {
            assertNull(latest(metadata("").replace("1.10.0", version)))
        }
        for (version in listOf("2.0.0", "1.10.0", "1.9.10")) {
            assertEquals(release.copy(version = version), latest(metadata().replace("1.10.0", version)))
        }
    }

    @Test fun requiresStableCanonicalTagsAndExplicitBooleanFlags() = runBlocking {
        val body = metadata()
        for (tag in listOf("1.10.0", "V1.10.0", "v1.10", "v1.10.0.1", "v1.10.0-rc1", "v1.10.0+build",
            "v01.9.9", "v1.-1.0", "v1.9.+9", "v1.9.9 ", "v1.2147483648.0")) {
            expect(UpdateIssue.INVALID) { latest(body.replace("v1.10.0", tag)) }
        }
        for (bad in listOf("", "[]", "$body trailing", body.replaceFirst("false", "true"),
            body.replace("prerelease\":false", "prerelease\":true"), body.replace("false", "\"false\""),
            body.replace("draft", "unknown"), body.replace("prerelease", "unknown"))) {
            expect(UpdateIssue.INVALID) { latest(bad) }
        }
    }

    @Test fun rejectsMissingAmbiguousOrMalformedAssets() = runBlocking {
        for (bad in listOf("", "$asset,$asset", asset.replace("debug.apk", "offline-debug.apk"),
            asset.replace("1.10.0", "1.10.1"), asset.replace("uploaded", "new"), asset.replace("digest", "other"),
            asset.replace("sha256:", "sha512:"), asset.replace(hash, hash.uppercase()), asset.replace(hash, hash.drop(1)),
            asset.replace("4200000001", "0"), asset.replace("4200000001", "1.5"), asset.replace("4200000001", "\"99\""),
            asset.replace(":3,", ":0,"), asset.replace(":3,", ":3.5,"), asset.replace(":3,", ":67108865,"))) {
            expect(UpdateIssue.INVALID) { latest(metadata(bad)) }
        }
        assertEquals(67_108_864L, latest(metadata(asset.replace(":3,", ":67108864,")))?.size)
    }

    @Test fun rejectsUntrustedLocationsMetadataRedirectsAndExtraHops() = runBlocking {
        for (location in listOf(null, "/local", "//objects.githubusercontent.com/path", "http://objects.githubusercontent.com/a",
            "https://objects.githubusercontent.com.evil.invalid/a", "https://evil.invalid@objects.githubusercontent.com/a",
            "https://objects.githubusercontent.com@evil.invalid/a", "https://objects.githubusercontent.com:8443/a",
            "https://api.github.com/other", "$cdn#fragment", "https://bad host/")) {
            expect(UpdateIssue.INVALID) { feed(Reply(status = 302, location = location)).download(release, temp()) }
        }
        val redirect = Reply(status = 307, location = cdn)
        expect(UpdateIssue.INVALID) { feed(redirect).latest() }
        expect(UpdateIssue.INVALID) { feed(redirect, redirect).download(release, temp()) }
        assertNull(requests.last().getRequestProperty("Authorization"))
        assertTrue(requests.all { it.disconnected })
    }

    @Test fun verifiesLengthAndDigestEvenWhenTheApiStreamsDirectly() = runBlocking {
        val file = temp()
        feed(Reply("abc", length = 3)).download(release, file)
        assertArrayEquals("abc".toByteArray(), file.readBytes())
        for (reply in listOf(Reply("ab"), Reply("abcd"), Reply("abd"), Reply("abc", length = 4), Reply("abc", status = 206))) {
            val partial = temp()
            expect(UpdateIssue.INVALID) { feed(reply).download(release, partial) }
            assertTrue(partial.length() <= release.size)
        }
        assertTrue(requests.all { it.disconnected })
    }

    @Test fun boundsMetadataAndRechecksRestoredReleasesBeforeAnyDownload() = runBlocking {
        val source = ByteArrayInputStream((metadata() + " ".repeat(600_000)).toByteArray())
        val length = source.available()
        expect(UpdateIssue.INVALID) { feed(Reply(input = source)).latest() }
        assertEquals(512 * 1024 + 1, length - source.available())
        expect(UpdateIssue.INVALID) { feed(Reply(metadata(), length = 600_000)).latest() }
        for (bad in listOf(release.copy(version = "1.9.9"), release.copy(assetId = -1), release.copy(sha256 = ""),
            release.copy(size = 0), release.copy(size = 67_108_865))) {
            expect(UpdateIssue.INVALID) { feed().download(bad, temp()) }
        }
    }

    @Test fun classifiesFailuresWithoutExposingResponseOrTransportDetails() = runBlocking {
        for (status in listOf(401, 403, 404, 429)) {
            expect(UpdateIssue.ACCESS) { feed(Reply("ignored", status)).latest() }
        }
        expect(UpdateIssue.NETWORK) { feed(Reply(status = 503)).latest() }
        expect(UpdateIssue.NETWORK) { GitHubFeed { throw IOException("private details") }.latest() }
        expect(UpdateIssue.STORAGE) { feed().download(release, File(folder.root, "absent/temp.apk")) }
        assertTrue(requests.all { it.disconnected })
    }

    @Test fun cancellationInterruptsBlockedTransferAndClosesConnection() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val latch = CountDownLatch(1)
        val source = object : InputStream() {
            override fun read(): Int {
                started.complete(Unit)
                latch.await()
                return -1
            }
        }
        val job = launch { feed(Reply(input = source)).download(release, temp()) }
        try {
            withTimeout(10_000) {
                started.await()
                job.cancelAndJoin()
            }
        } finally {
            latch.countDown()
        }
        assertTrue(job.isCancelled)
        assertTrue(requests.single().let { it.closed && it.disconnected })
    }

    private class Reply(
        val body: String = "",
        val status: Int = 200,
        val location: String? = null,
        val length: Long = -1,
        val input: InputStream? = null,
    )

    private class FakeConnection(url: URL, private val reply: Reply) : HttpURLConnection(url) {
        var disconnected = false
        var closed = false
        override fun connect() = Unit
        override fun disconnect() { disconnected = true }
        override fun usingProxy() = false
        override fun getResponseCode() = reply.status
        override fun getContentLengthLong() = reply.length
        override fun getHeaderField(name: String?): String? = if (name == "Location") reply.location else null
        override fun getInputStream(): InputStream = object : FilterInputStream(reply.input ?: reply.body.byteInputStream()) {
            override fun close() {
                closed = true
                super.close()
            }
        }
    }
}
