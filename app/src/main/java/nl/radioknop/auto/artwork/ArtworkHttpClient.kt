package nl.radioknop.auto.artwork

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

interface ArtworkHttpFetcher {
    suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray?
}

class OkHttpArtworkFetcher(
    baseClient: OkHttpClient,
    private val userAgent: String
) : ArtworkHttpFetcher {

    internal val httpClient: OkHttpClient = baseClient.newBuilder()
        .followRedirects(true)
        .followSslRedirects(false)
        .build()

    override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? {
        if (maxBytes <= 0 || callTimeoutMs <= 0L) return null
        val parsedUrl = url.toHttpUrlOrNull() ?: return null
        if (parsedUrl.scheme != HTTPS_SCHEME) return null

        return withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(parsedUrl)
                .header("User-Agent", userAgent)
                .get()
                .build()

            val callClient = if (httpClient.callTimeoutMillis.toLong() == callTimeoutMs) {
                httpClient
            } else {
                httpClient.newBuilder()
                    .callTimeout(callTimeoutMs, TimeUnit.MILLISECONDS)
                    .build()
            }

            val call = callClient.newCall(request)
            val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause != null) {
                    call.cancel()
                }
            }
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) return@withContext null
                    if (response.request.url.scheme != HTTPS_SCHEME) return@withContext null

                    val headerContentLength = response.header("Content-Length")?.toLongOrNull()
                    if (headerContentLength != null && headerContentLength > maxBytes) return@withContext null

                    val body = response.body
                    val contentLength = body.contentLength()
                    if (contentLength > maxBytes) return@withContext null

                    readBounded(body.byteStream(), maxBytes)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                null
            } finally {
                cancelHandle?.dispose()
            }
        }
    }

    private fun readBounded(input: InputStream, maxBytes: Int): ByteArray? {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        val output = ByteArrayOutputStream()
        var totalRead = 0
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            if (read > maxBytes - totalRead) {
                return null
            }
            totalRead += read
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private companion object {
        const val HTTPS_SCHEME = "https"
    }
}
