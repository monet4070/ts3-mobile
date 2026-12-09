package io.github.ts3mobile.app.updates

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class UpdateApkDownloaderTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun downloadsAcrossTrustedRedirectVerifiesAndReusesVerifiedCacheWithoutRedownloading() =
        runBlocking {
            val payload = ByteArray(100_000) { (it * 31).toByte() }
            val digest = sha256(payload)
            val cache = temp.newFolder("updates")
            val stale = File(cache, "stale.apk").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val requests = mutableListOf<String>()
            val connections = mutableListOf<FakeHttpConnection>()
            val redirectTarget = "https://release-assets.githubusercontent.com/ts3-mobile-1.4.0-release.apk"
            val downloader =
                UpdateApkDownloader(
                    cacheDirectory = cache,
                    archiveVerifier = { file, _, _ -> file.isFile },
                    open = { url ->
                        requests += url
                        if (url.startsWith("https://github.com/")) {
                            FakeHttpConnection(url, 302, headers = mapOf("Location" to redirectTarget)).also { connections += it }
                        } else {
                            FakeHttpConnection(url, 200, body = payload).also { connections += it }
                        }
                    },
                )
            val progress = mutableListOf<Pair<Long, Long?>>()
            var verifyCount = 0
            val release = releaseWith(digest)

            val first = downloader.downloadAndVerify(release, installed(), { d, t -> progress += d to t }, { verifyCount++ })
            assertTrue(first.isFile)
            assertArrayEquals(payload, first.readBytes())
            assertFalse("Stale cached APK should be cleaned up", stale.exists())
            assertEquals(listOf(release.apkUrl, redirectTarget), requests)
            assertTrue(connections.all { it.acceptEncoding == "identity" })
            assertTrue(progress.first().first == 0L && progress.last().first == payload.size.toLong())
            assertEquals(1, verifyCount)

            // Second call reuses the verified cached APK without hitting GitHub again.
            val second = downloader.downloadAndVerify(release, installed(), { _, _ -> error("Should not re-download") }, { verifyCount++ })
            assertEquals(first, second)
            assertEquals(2, requests.size)
            assertEquals(2, verifyCount)
        }

    @Test fun rejectsUntrustedRedirectAndLeavesNoCachedArtifact() =
        runBlocking {
            val cache = temp.newFolder("untrusted")
            val downloader =
                UpdateApkDownloader(
                    cacheDirectory = cache,
                    archiveVerifier = { _, _, _ -> true },
                    open = { url -> FakeHttpConnection(url, 302, headers = mapOf("Location" to "https://evil.example.com/app.apk")) },
                )
            val failure = runCatching { downloader.downloadAndVerify(releaseWith("a".repeat(64)), installed(), { _, _ -> }, {}) }
            val error = failure.exceptionOrNull() as? UpdateInstallException
            assertEquals(UpdateInstallFailure.INTEGRITY_FAILED, error?.failure)
            assertTrue(cache.listFiles().orEmpty().isEmpty())
        }

    @Test fun rejectsDigestMismatchAndArchiveSignatureMismatchAndDeletesFiles() =
        runBlocking {
            val payload = "apk-content".encodeToByteArray()
            val cache = temp.newFolder("integrity")
            val wrongDigestDownloader =
                UpdateApkDownloader(
                    cacheDirectory = cache,
                    archiveVerifier = { _, _, _ -> true },
                    open = { url -> FakeHttpConnection(url, 200, body = payload) },
                )
            val badDigest =
                runCatching {
                    wrongDigestDownloader.downloadAndVerify(releaseWith("f".repeat(64)), installed(), { _, _ -> }, {})
                }.exceptionOrNull() as? UpdateInstallException
            assertEquals(UpdateInstallFailure.INTEGRITY_FAILED, badDigest?.failure)
            assertTrue(cache.listFiles().orEmpty().isEmpty())

            val badSignatureDownloader =
                UpdateApkDownloader(
                    cacheDirectory = cache,
                    archiveVerifier = { _, _, _ -> false },
                    open = { url -> FakeHttpConnection(url, 200, body = payload) },
                )
            val badSig =
                runCatching {
                    badSignatureDownloader.downloadAndVerify(releaseWith(sha256(payload)), installed(), { _, _ -> }, {})
                }.exceptionOrNull() as? UpdateInstallException
            assertEquals(UpdateInstallFailure.INTEGRITY_FAILED, badSig?.failure)
            assertTrue(cache.listFiles().orEmpty().isEmpty())
        }

    @Test fun enforcesSizeLimitAndMapsRateLimitResponse() =
        runBlocking {
            val payload = ByteArray(1024) { 7 }
            val cache = temp.newFolder("limits")
            val tinyLimitDownloader =
                UpdateApkDownloader(
                    cacheDirectory = cache,
                    archiveVerifier = { _, _, _ -> true },
                    open = { url -> FakeHttpConnection(url, 200, body = payload) },
                    maxBytes = 512L,
                )
            val tooBig =
                runCatching {
                    tinyLimitDownloader.downloadAndVerify(releaseWith(sha256(payload)), installed(), { _, _ -> }, {})
                }.exceptionOrNull() as? UpdateInstallException
            assertEquals(UpdateInstallFailure.INTEGRITY_FAILED, tooBig?.failure)

            val rateLimitedDownloader =
                UpdateApkDownloader(
                    cacheDirectory = cache,
                    archiveVerifier = { _, _, _ -> true },
                    open = { url -> FakeHttpConnection(url, 429) },
                )
            val limited =
                runCatching {
                    rateLimitedDownloader.downloadAndVerify(releaseWith(sha256(payload)), installed(), { _, _ -> }, {})
                }.exceptionOrNull() as? UpdateInstallException
            assertEquals(UpdateInstallFailure.RATE_LIMITED, limited?.failure)
        }

    @Test fun cancelledDownloadCannotDeleteTheImmediateRetryPart() =
        runBlocking {
            val payload = byteArrayOf(1, 2, 3, 4)
            val release = releaseWith(sha256(payload))
            val directory = temp.newFolder("retry")
            val started = List(2) { CountDownLatch(1) }
            val finishRead = List(2) { CountDownLatch(1) }
            val requests = AtomicInteger()
            val downloader =
                UpdateApkDownloader(directory, { _, _, _ -> true }, open = { url ->
                    val request = requests.getAndIncrement()
                    FakeHttpConnection(url, 200, payload, stream = {
                        object : ByteArrayInputStream(payload) {
                            override fun read(
                                buffer: ByteArray,
                                offset: Int,
                                length: Int,
                            ): Int {
                                started[request].countDown()
                                check(finishRead[request].await(10, TimeUnit.SECONDS))
                                return super.read(buffer, offset, length)
                            }
                        }
                    })
                })
            try {
                val first =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        downloader.downloadAndVerify(release, installed(), { _, _ -> }, {})
                    }
                assertTrue(started[0].await(10, TimeUnit.SECONDS))
                first.cancel()
                val retry =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        downloader.downloadAndVerify(release, installed(), { _, _ -> }, {})
                    }
                assertTrue(started[1].await(10, TimeUnit.SECONDS))
                assertEquals(2, directory.listFiles().orEmpty().count { it.extension == "part" })
                finishRead[0].countDown()
                first.cancelAndJoin()
                assertEquals(1, directory.listFiles().orEmpty().count { it.extension == "part" })
                finishRead[1].countDown()
                assertArrayEquals(payload, retry.await().readBytes())
                assertEquals(2, requests.get())
                assertEquals(0, directory.listFiles().orEmpty().count { it.extension == "part" })
            } finally {
                finishRead.forEach(CountDownLatch::countDown)
            }
        }

    @Test fun mapsInsufficientFreeSpaceAndEnospcToStorageFailure() =
        runBlocking {
            val payload = byteArrayOf(1)
            val release = releaseWith(sha256(payload))
            val directory = temp.newFolder("storage")
            val lowSpace =
                UpdateApkDownloader(directory, { _, _, _ -> true }, open = { url ->
                    FakeHttpConnection(url, 200, payload, stream = { error("Storage preflight must run before reading") })
                }, usableSpace = { 1 })
            val preflight = runCatching { lowSpace.downloadAndVerify(release, installed(), { _, _ -> }, {}) }.exceptionOrNull()
            assertEquals(UpdateInstallFailure.STORAGE_FULL, (preflight as UpdateInstallException).failure)
            val writeFailure = IOException("write failed", IOException("ENOSPC"))
            assertEquals(UpdateInstallFailure.STORAGE_FULL, (storageAwareFailure(writeFailure) as UpdateInstallException).failure)
            val transportFailure = IOException("connection reset")
            assertEquals(transportFailure, storageAwareFailure(transportFailure))
        }

    @Test fun purgeRemovesInstalledAndInvalidArchivesAndAbandonedParts() =
        runBlocking {
            val directory = temp.newFolder("sweep")
            val downloader = UpdateApkDownloader(directory, { _, _, _ -> true })
            listOf("old.apk", "future.apk", "damaged.apk", "abandoned.part", "pending-install.json").forEach { name ->
                File(directory, name).writeText("fixture")
            }
            downloader.prune(19) {
                when (it.name) {
                    "old.apk" -> 19L
                    "future.apk" -> 20L
                    else -> null
                }
            }
            assertEquals(setOf("future.apk", "pending-install.json"), directory.list().orEmpty().toSet())
        }

    @Test fun cancellingBlockedDownloadDisconnectsConnectionImmediately() =
        runBlocking {
            val payload = byteArrayOf(1, 2, 3, 4)
            val directory = temp.newFolder("cancel-disconnect")
            val reading = CountDownLatch(1)
            val disconnected = CountDownLatch(1)
            val downloader =
                UpdateApkDownloader(directory, { _, _, _ -> true }, open = { url ->
                    FakeHttpConnection(
                        url,
                        200,
                        payload,
                        onDisconnect = { disconnected.countDown() },
                        stream = {
                            object : InputStream() {
                                override fun read(): Int = error("Buffer read expected")

                                override fun read(
                                    buffer: ByteArray,
                                    offset: Int,
                                    length: Int,
                                ): Int {
                                    reading.countDown()
                                    check(disconnected.await(5, TimeUnit.SECONDS))
                                    throw IOException("Socket closed")
                                }
                            }
                        },
                    )
                })
            val job =
                async(start = CoroutineStart.UNDISPATCHED) {
                    downloader.downloadAndVerify(releaseWith(sha256(payload)), installed(), { _, _ -> }, {})
                }
            assertTrue(reading.await(5, TimeUnit.SECONDS))
            job.cancel()
            assertTrue("Cancelling download should disconnect immediately", disconnected.await(5, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        }

    private fun releaseWith(digest: String) =
        UpdateRelease(
            name = "v1.4.0",
            versionName = "1.4.0",
            versionCode = 19,
            prerelease = false,
            publishedAt = "2026-12-09T00:00:00Z",
            pageUrl = "https://github.com/monet4070/ts3-mobile/releases/tag/v1.4.0",
            apkUrl = "https://github.com/monet4070/ts3-mobile/releases/download/v1.4.0/ts3-mobile-1.4.0-release.apk",
            notes = "",
            minSdk = 26,
            certificates = setOf("b".repeat(64)),
            apkSha256 = digest,
        )

    private fun installed() = InstalledAppVersion("1.3.1", 18, OFFICIAL_APPLICATION_ID, 35, setOf("b".repeat(64)))

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private class FakeHttpConnection(
        url: String,
        private val status: Int,
        private val body: ByteArray = ByteArray(0),
        private val headers: Map<String, String> = emptyMap(),
        private val onDisconnect: () -> Unit = {},
        private val stream: () -> InputStream = { ByteArrayInputStream(body) },
    ) : HttpURLConnection(URI(url).toURL()) {
        var acceptEncoding: String? = null

        override fun setRequestProperty(
            key: String,
            value: String,
        ) {
            if (key == "Accept-Encoding") acceptEncoding = value
        }

        override fun connect() = Unit

        override fun disconnect() = onDisconnect()

        override fun usingProxy(): Boolean = false

        override fun getResponseCode(): Int = status

        override fun getContentLengthLong(): Long = body.size.toLong()

        override fun getHeaderField(name: String?): String? = headers[name]

        override fun getInputStream(): InputStream = stream()
    }
}
