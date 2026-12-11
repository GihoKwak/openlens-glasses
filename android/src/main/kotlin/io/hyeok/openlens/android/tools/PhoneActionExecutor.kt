package io.hyeok.openlens.android.tools

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import io.hyeok.openlens.android.data.SecurePreferences
import io.hyeok.openlens.android.data.TimelineDatabase
import io.hyeok.openlens.android.data.TimelineEntry
import io.hyeok.openlens.core.realtime.FreeWebSearchBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.time.Instant

/**
 * Executes phone-side actions requested by RealtimeProvider function calls
 * (navigation, local notes, calendar events, optional Home Assistant webhook).
 */
class PhoneActionExecutor(
    private val context: Context,
    private val prefs: SecurePreferences,
    private val timelineDb: TimelineDatabase,
    private val httpClient: OkHttpClient,
    private val onGlassesTool: suspend (toolName: String, args: JsonObject) -> JsonObject,
) {
    private val webSearchBridge = FreeWebSearchBridge(client = httpClient)

    suspend fun execute(name: String, args: JsonObject): JsonObject = when (name) {
        "capture_snapshot",
        "start_live_vision",
        "stop_live_vision",
        "take_photo",
        "keep_snapshot",
        "start_video" -> onGlassesTool(name, args)

        "web_search" -> runWebSearch(
            query = (args["query"] ?: args["q"])?.jsonPrimitive?.contentOrNull.orEmpty()
        )

        "start_navigation" -> startNavigation(
            destination = (args["destination"] ?: args["place"])?.jsonPrimitive?.contentOrNull.orEmpty(),
            mode = args["mode"]?.jsonPrimitive?.contentOrNull ?: "walking",
            provider = args["provider"]?.jsonPrimitive?.contentOrNull ?: "naver"
        )

        "save_note" -> {
            val body = (args["text"] ?: args["content"])?.jsonPrimitive?.contentOrNull.orEmpty()
            val title = args["title"]?.jsonPrimitive?.contentOrNull
                ?: body.lineSequence().firstOrNull()?.take(24)?.ifBlank { null }
                ?: "음성 메모"
            saveNote(title = title, content = body)
        }

        "add_calendar_event" -> addCalendarEvent(
            title = args["title"]?.jsonPrimitive?.contentOrNull ?: "새 일정",
            startIso = (args["start"] ?: args["datetime_iso"])?.jsonPrimitive?.contentOrNull,
            endIso = args["end"]?.jsonPrimitive?.contentOrNull,
            location = args["location"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            notes = args["notes"]?.jsonPrimitive?.contentOrNull.orEmpty()
        )

        "trigger_ha_webhook" -> triggerHomeAssistant(
            event = (args["name"] ?: args["event"])?.jsonPrimitive?.contentOrNull ?: "default",
            payloadJson = args["payload"]?.toString() ?: "{}"
        )

        else -> buildJsonObject {
            put("ok", JsonPrimitive(false))
            put("error", JsonPrimitive("Unknown tool: $name"))
        }
    }

    private suspend fun runWebSearch(query: String): JsonObject {
        val res = webSearchBridge.search(query, prefs.apiKey)
        return if (res.ok) {
            buildJsonObject {
                put("ok", JsonPrimitive(true))
                put("provider", JsonPrimitive(res.provider))
                put("summary", JsonPrimitive(res.summary))
                if (res.sources.isNotEmpty()) {
                    put("sources", JsonArray(res.sources.map { JsonPrimitive(it) }))
                }
            }
        } else {
            buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive(res.error ?: "웹 검색 실패"))
            }
        }
    }

    private fun startNavigation(destination: String, mode: String, provider: String): JsonObject {
        if (destination.isBlank()) {
            return buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive("목적지가 비어 있습니다."))
            }
        }
        val encoded = URLEncoder.encode(destination, "UTF-8")
        val appCtx = context.applicationContext
        val googleMode = when (mode.lowercase()) {
            "driving" -> "d"
            "cycling" -> "b"
            else -> "w"
        }
        val naverRoute = when (mode.lowercase()) {
            "driving" -> "car"
            "transit" -> "public"
            "cycling" -> "bicycle"
            else -> "walk"
        }

        val intents = if (provider.equals("google", ignoreCase = true)) {
            listOf(
                Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$encoded&mode=$googleMode")),
                Intent(Intent.ACTION_VIEW, Uri.parse("https://maps.google.com/?q=$encoded"))
            )
        } else {
            listOf(
                Intent(Intent.ACTION_VIEW, Uri.parse("nmap://route/$naverRoute?dname=$encoded&appname=io.hyeok.openlens")),
                Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$encoded&mode=$googleMode")),
                Intent(Intent.ACTION_VIEW, Uri.parse("https://map.naver.com/v5/search/$encoded"))
            )
        }

        for (intent in intents) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val resolved = intent.resolveActivity(appCtx.packageManager) != null
            if (resolved) {
                appCtx.startActivity(intent)
                return buildJsonObject {
                    put("ok", JsonPrimitive(true))
                    put("message", JsonPrimitive("'$destination' 길안내($mode)를 실행했습니다."))
                }
            }
        }
        return buildJsonObject {
            put("ok", JsonPrimitive(false))
            put("error", JsonPrimitive("설치된 지도 앱을 찾지 못했습니다."))
        }
    }

    private fun saveNote(title: String, content: String): JsonObject {
        timelineDb.insert(
            TimelineEntry(
                timestampMs = System.currentTimeMillis(),
                mode = "note",
                userText = title,
                assistantText = content,
                toolBadges = listOf("메모 저장")
            )
        )
        return buildJsonObject {
            put("ok", JsonPrimitive(true))
            put("message", JsonPrimitive("'$title' 메모를 저장했습니다."))
        }
    }

    private fun addCalendarEvent(
        title: String,
        startIso: String?,
        endIso: String?,
        location: String,
        notes: String,
    ): JsonObject {
        val startMs = runCatching {
            if (startIso.isNullOrBlank()) System.currentTimeMillis() + 3_600_000L
            else java.time.OffsetDateTime.parse(startIso).toInstant().toEpochMilli()
        }.recoverCatching {
            Instant.parse(startIso).toEpochMilli()
        }.getOrDefault(System.currentTimeMillis() + 3_600_000L)

        val endMs = runCatching {
            if (endIso.isNullOrBlank()) startMs + 3_600_000L
            else java.time.OffsetDateTime.parse(endIso).toInstant().toEpochMilli()
        }.recoverCatching {
            Instant.parse(endIso).toEpochMilli()
        }.getOrDefault(startMs + 3_600_000L)

        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title)
            if (location.isNotBlank()) putExtra(CalendarContract.Events.EVENT_LOCATION, location)
            if (notes.isNotBlank()) putExtra(CalendarContract.Events.DESCRIPTION, notes)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (intent.resolveActivity(context.packageManager) != null) {
            context.startActivity(intent)
            buildJsonObject {
                put("ok", JsonPrimitive(true))
                put("message", JsonPrimitive("'$title' 일정 등록 화면을 열었습니다."))
            }
        } else {
            buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive("캘린더 앱을 찾지 못했습니다."))
            }
        }
    }

    private suspend fun triggerHomeAssistant(event: String, payloadJson: String): JsonObject =
        withContext(Dispatchers.IO) {
            val url = prefs.haWebhookUrl.trim()
            if (url.isEmpty()) {
                return@withContext buildJsonObject {
                    put("ok", JsonPrimitive(false))
                    put("error", JsonPrimitive("Home Assistant 웹훅 URL이 설정되지 않았습니다."))
                }
            }
            val body = """{"event":"$event","payload":$payloadJson}"""
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            val reqBuilder = Request.Builder().url(url).post(body)
            val token = prefs.haWebhookToken.trim()
            if (token.isNotEmpty()) {
                reqBuilder.header("Authorization", "Bearer $token")
            }
            runCatching {
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    buildJsonObject {
                        put("ok", JsonPrimitive(resp.isSuccessful))
                        put("status", JsonPrimitive(resp.code))
                    }
                }
            }.getOrElse { e ->
                buildJsonObject {
                    put("ok", JsonPrimitive(false))
                    put("error", JsonPrimitive(e.message ?: "HA 호출 실패"))
                }
            }
        }
}
