package io.github.ts3mobile.app.ui

import android.graphics.Bitmap
import io.github.ts3mobile.protocol.ChannelFileFailure
import io.github.ts3mobile.protocol.ChannelFileResult
import io.github.ts3mobile.protocol.ServerImage
import io.github.ts3mobile.protocol.ServerImages
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.concurrent.TimeUnit

class ServerImagePreviewCacheTest {
    @Test fun uploadedPreviewReplacesFailureWithoutDownloadingAndIsConnectionScoped() =
        runBlocking {
            val cache = ServerImagePreviewCache()
            val avatar = checkNotNull(ServerImage.avatar("AAAAAAAAAAAAAAAAAAAAAAAAAAA=", "0".repeat(32)))
            val first = FakeImages { ChannelFileResult.Failed(ChannelFileFailure.REJECTED) }
            val second = FakeImages { ChannelFileResult.Success(previewPng(2)) }
            assertEquals(ImagePreviewResult.Unavailable, cache.load(avatar) { first })
            val bitmap = Bitmap.createBitmap(3, 3, Bitmap.Config.ARGB_8888)
            cache.put(avatar, bitmap) { first }
            assertSame(bitmap, cache.cached(avatar) { first })
            assertSame(bitmap, (cache.load(avatar) { first } as ImagePreviewResult.Ready).bitmap)
            assertEquals(1, first.requests)
            assertNull(cache.cached(avatar) { second })
        }

    @Test fun deduplicatesAndNeverCarriesCachedBytesAcrossHandles() =
        runBlocking {
            val cache = ServerImagePreviewCache()
            val key = checkNotNull(ServerImage.icon("1000"))
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val first =
                FakeImages {
                    started.complete(Unit)
                    finish.await()
                    ChannelFileResult.Success(previewPng())
                }
            val second = FakeImages { ChannelFileResult.Success(previewPng(2)) }
            val pending = async { cache.load(key) { first } }
            started.await()
            val duplicate = async { cache.load(key) { first } }
            finish.complete(Unit)
            assertEquals(1, (pending.await() as ImagePreviewResult.Ready).bitmap.width)
            assertEquals(1, (duplicate.await() as ImagePreviewResult.Ready).bitmap.width)
            assertEquals(1, first.requests)
            assertNotNull(cache.cached(key) { first })
            assertNull(cache.cached(key) { second })
            assertNull(cache.cached(key) { null })
            assertEquals(2, (cache.load(key) { second } as ImagePreviewResult.Ready).bitmap.width)
            assertEquals(1, second.requests)
            assertNotNull(cache.cached(key) { second })
            assertNull(cache.cached(key) { first })
        }

    @Test fun rejectsOverlargeImageBoundsAndCoolsFailuresButNotBusyTransfers() =
        runBlocking {
            var time = 0L
            val cache = ServerImagePreviewCache { time }
            val key = checkNotNull(ServerImage.icon("1000"))
            var reply: ChannelFileResult<ByteArray> = ChannelFileResult.Failed(ChannelFileFailure.BUSY)
            val files = FakeImages { reply }
            assertEquals(ImagePreviewResult.Busy, cache.load(key) { files })
            reply = ChannelFileResult.Success(previewPng(2049))
            assertEquals(ImagePreviewResult.Unavailable, cache.load(key) { files })
            reply = ChannelFileResult.Success(previewPng(1024))
            assertEquals(ImagePreviewResult.Unavailable, cache.load(key) { files })
            assertEquals(2, files.requests)
            time = TimeUnit.SECONDS.toNanos(11)
            assertEquals(256, (cache.load(key) { files } as ImagePreviewResult.Ready).bitmap.width)
            assertEquals(3, files.requests)
        }

    @Test fun customIconsDoNotEvictCachedAvatarsAcrossSeparateBuckets() =
        runBlocking {
            val cache = ServerImagePreviewCache()
            val avatar = checkNotNull(ServerImage.avatar("AAAAAAAAAAAAAAAAAAAAAAAAAAA=", "1".repeat(32)))
            val files = FakeImages { ChannelFileResult.Success(previewPng(32)) }
            assertNotNull((cache.load(avatar) { files } as? ImagePreviewResult.Ready)?.bitmap)
            for (index in 1..24) {
                val icon = checkNotNull(ServerImage.icon((1000 + index).toString()))
                assertNotNull((cache.load(icon) { files } as? ImagePreviewResult.Ready)?.bitmap)
            }
            assertNotNull(cache.cached(avatar) { files })
            assertNotNull(cache.cached(checkNotNull(ServerImage.icon("1001"))) { files })
            assertNotNull(cache.cached(checkNotNull(ServerImage.icon("1024"))) { files })
        }

    private class FakeImages(private val response: suspend () -> ChannelFileResult<ByteArray>) : ServerImages {
        var requests = 0

        override suspend fun download(image: ServerImage): ChannelFileResult<ByteArray> {
            requests++
            return response()
        }
    }
}
