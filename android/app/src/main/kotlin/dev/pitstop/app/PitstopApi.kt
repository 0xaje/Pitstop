package dev.pitstop.app

import dev.pitstop.core.Source
import dev.pitstop.core.Stop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** The backend's stream for one question: live stops, an evidence trace, then OpenUI Lang deltas. */
class PitstopApi(private val base: String = BuildConfig.PITSTOP_SERVER) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()

    data class Ask(
        val query: String,
        val lat: Double?,
        val lng: Double?,
        val moving: Boolean,
        val rowCap: Int,
        /** Set for a tile tap: the server runs that tile's fixed search and skips the intent call. */
        val kind: String? = null,
        /** Compass heading in degrees, sent only while moving: turns on "on the way" ranking. */
        val heading: Float? = null,
    )

    sealed class Frame {
        data class Stops(val stops: List<Stop>) : Frame()
        data class Trace(val step: String, val detail: String, val costUsd: Double?) : Frame()
        data class Delta(val text: String) : Frame()
        data class Failure(val code: String, val message: String) : Frame()
        data object Done : Frame()
    }

    /** Streams frames to [onFrame] on the main thread. Throws [IOException] if the stream breaks. */
    suspend fun ask(ask: Ask, onFrame: suspend (Frame) -> Unit) {
        val body = JSONObject()
            .put("query", ask.query)
            .put("lat", ask.lat ?: JSONObject.NULL)
            .put("lng", ask.lng ?: JSONObject.NULL)
            .put("moving", ask.moving)
            .put("rowCap", ask.rowCap)
            .put("kind", ask.kind ?: JSONObject.NULL)
            .put("heading", ask.heading?.toDouble() ?: JSONObject.NULL)
            .toString()
            .toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url("$base/api/ask").post(body).header("Accept", "text/event-stream").build()
        withContext(Dispatchers.IO) {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Server answered ${response.code}")
                val source = response.body.source()
                while (true) {
                    val line = source.readUtf8Line() ?: throw IOException("The answer ended before it was done")
                    if (!line.startsWith("data: ")) continue
                    val frame = parse(JSONObject(line.removePrefix("data: ")))
                    withContext(Dispatchers.Main) { onFrame(frame) }
                    if (frame is Frame.Done || frame is Frame.Failure) return@use
                }
            }
        }
    }

    /** Warms the server's cache for these tiles around a position. Returns the server's JSON summary. */
    suspend fun prefetch(lat: Double, lng: Double, kinds: List<String>): JSONObject = withContext(Dispatchers.IO) {
        val body = JSONObject().put("lat", lat).put("lng", lng).put("kinds", JSONArray(kinds)).toString()
            .toRequestBody("application/json".toMediaType())
        http.newCall(Request.Builder().url("$base/api/prefetch").post(body).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            JSONObject(r.body.string())
        }
    }

    suspend fun health(): String = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url("$base/api/health").build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body.string()
        }
    }

    companion object {
        fun parse(o: JSONObject): Frame = when (o.optString("type")) {
            "stops" -> Frame.Stops(o.optJSONArray("stops").objects().map(::stop))
            "trace" -> Frame.Trace(o.optString("step"), o.optString("detail"), o.optDoubleOrNull("costUsd"))
            "delta" -> Frame.Delta(o.optString("delta"))
            "done" -> Frame.Done
            "error" -> Frame.Failure(o.optString("code", "ERROR"), o.optString("message", "Something went wrong"))
            else -> Frame.Trace("unknown", o.toString(), null)
        }

        fun stop(o: JSONObject): Stop {
            val s = o.optJSONObject("source") ?: JSONObject()
            return Stop(
                id = o.getString("id"),
                name = o.getString("name"),
                category = o.optStringOrNull("category"),
                lat = o.optDoubleOrNull("lat"),
                lng = o.optDoubleOrNull("lng"),
                distanceMeters = o.optDoubleOrNull("distanceMeters"),
                etaMinutes = o.optDoubleOrNull("etaMinutes"),
                rating = o.optDoubleOrNull("rating"),
                ratingCount = o.optDoubleOrNull("ratingCount")?.toInt(),
                priceText = o.optStringOrNull("priceText"),
                address = o.optStringOrNull("address"),
                phone = o.optStringOrNull("phone"),
                openNow = if (o.has("openNow") && !o.isNull("openNow")) o.optBoolean("openNow") else null,
                hoursText = o.optStringOrNull("hoursText"),
                direction = o.optStringOrNull("direction"),
                facts = o.optJSONArray("facts").strings(),
                source = Source(
                    provider = s.optString("provider", "unknown"),
                    endpoint = s.optString("endpoint", ""),
                    costUsd = s.optDoubleOrNull("costUsd"),
                    fetchedAtEpochMs = s.optDoubleOrNull("fetchedAt")?.toLong(),
                    sample = s.optBoolean("sample", false),
                ),
            )
        }

        private fun JSONObject.optDoubleOrNull(k: String): Double? =
            if (has(k) && !isNull(k)) optDouble(k).takeIf { !it.isNaN() } else null

        private fun JSONObject.optStringOrNull(k: String): String? =
            if (has(k) && !isNull(k)) optString(k).takeIf { it.isNotBlank() } else null

        private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
        private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).mapNotNull { optString(it).takeIf(String::isNotBlank) }
    }
}
