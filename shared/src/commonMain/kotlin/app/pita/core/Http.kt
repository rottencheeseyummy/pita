package app.pita.core

import app.pita.BuildConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent
import io.ktor.client.statement.HttpResponse
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

const val APP_NAME = "Pita"
const val APP_VERSION = "1.0.0"

fun pitaHttp(engine: HttpClientEngine) = HttpClient(engine) {
    expectSuccess = false
    install(HttpTimeout) { connectTimeoutMillis = 12_000; requestTimeoutMillis = 25_000; socketTimeoutMillis = 20_000 }
    install(UserAgent) { agent = "$APP_NAME/$APP_VERSION (${BuildConfig.CONTACT_URL.ifBlank { "personal build" }})" }
}

/** Menjalankan permintaan dengan satu kali percobaan ulang untuk gangguan sesaat; 429 dihormati lewat pesan. */
suspend fun httpCall(retries: Int = 1, block: suspend () -> HttpResponse): HttpResponse {
    var attempt = 0
    while (true) {
        val res = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: PitaError) {
            throw e
        } catch (e: Exception) {
            if (attempt++ < retries) { delay(600); continue }
            throw PitaError.Offline()
        }
        val code = res.status.value
        if (res.status.isSuccess() || code == 404 || code == 401 || code == 403) return res
        if (code == 429) throw PitaError.RateLimited(res.headers["Retry-After"]?.toLongOrNull() ?: 30)
        if (code >= 500 && attempt++ < retries) { delay(900); continue }
        throw PitaError.Server(code)
    }
}
