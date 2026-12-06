package eu.kanade.tachiyomi.data.download.downloader

import eu.kanade.tachiyomi.data.download.downloader.HttpDownloader.Companion.retryDelay
import eu.kanade.tachiyomi.network.HttpException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

class HttpDownloaderTest {

    private fun delays(cause: Throwable) = generateSequence(0L) { it + 1 }
        .map { retryDelay(cause, it) }
        .takeWhile { it != null }
        .toList()

    @Test
    fun `other errors retry 3 times`() {
        assertEquals(listOf(2, 4, 8).map { it.seconds }, delays(IOException()))
        assertEquals(listOf(2, 4, 8).map { it.seconds }, delays(HttpException(503)))
    }

    @Test
    fun `rate limiting waits longer`() {
        assertEquals(listOf(2, 4, 8, 16, 32, 60, 60, 60).map { it.seconds }, delays(HttpException(429)))
    }
}
