package nl.radioknop.auto.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

interface RadioknopApi {
    suspend fun fetchCatalogJson(): String
}

class RadioknopApiClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val apiUrl: String = DEFAULT_API_URL,
    private val userAgent: String = "RADIOKNOP_AndroidAuto/1.0"
) : RadioknopApi {

    override suspend fun fetchCatalogJson(): String = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(apiUrl)
            .header("User-Agent", userAgent)
            .header("Accept", "application/json")
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} fetching $apiUrl")
            }
            val body = response.body.string()
            if (body.isBlank()) {
                throw IOException("Empty response body from $apiUrl")
            }
            body
        }
    }

    companion object {
        const val DEFAULT_API_URL = "https://www.radioknop.nl/api.php"

        fun defaultHttpClient(baseClient: OkHttpClient = OkHttpClient()): OkHttpClient =
            baseClient.newBuilder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .callTimeout(15, TimeUnit.SECONDS)
                .build()
    }
}
