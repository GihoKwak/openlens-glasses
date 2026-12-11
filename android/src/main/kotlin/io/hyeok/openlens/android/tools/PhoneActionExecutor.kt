package io.hyeok.openlens.android.tools

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.view.KeyEvent
import io.hyeok.openlens.android.data.SecurePreferences
import io.hyeok.openlens.android.data.TimelineDatabase
import io.hyeok.openlens.android.data.TimelineEntry
import io.hyeok.openlens.android.service.SessionStateHolder
import io.hyeok.openlens.core.realtime.FreeWebSearchBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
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

        "set_timer" -> setTimer(
            seconds = args["seconds"]?.jsonPrimitive?.intOrNull ?: 0,
            label = args["label"]?.jsonPrimitive?.contentOrNull.orEmpty()
        )

        "set_alarm" -> setAlarm(
            hour = args["hour"]?.jsonPrimitive?.intOrNull ?: -1,
            minute = args["minute"]?.jsonPrimitive?.intOrNull ?: -1,
            label = args["label"]?.jsonPrimitive?.contentOrNull.orEmpty()
        )

        "control_media" -> controlMedia(
            action = args["action"]?.jsonPrimitive?.contentOrNull.orEmpty()
        )

        "adjust_volume" -> adjustVolume(
            action = args["action"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            percent = args["percent"]?.jsonPrimitive?.intOrNull
        )

        "toggle_flashlight" -> toggleFlashlight(
            enabled = args["enabled"]?.jsonPrimitive?.booleanOrNull ?: true
        )

        "open_app" -> openApp(
            appName = args["appName"]?.jsonPrimitive?.contentOrNull.orEmpty()
        )

        "make_call" -> makeCall(
            phoneNumber = args["phoneNumber"]?.jsonPrimitive?.contentOrNull.orEmpty()
        )

        "send_sms" -> sendSms(
            phoneNumber = args["phoneNumber"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            message = args["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
        )

        "get_device_status" -> getDeviceStatus()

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

    private fun setTimer(seconds: Int, label: String): JsonObject {
        if (seconds <= 0) {
            return buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive("타이머 시간은 1초 이상이어야 합니다."))
            }
        }
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.applicationContext.startActivity(intent)
            buildJsonObject {
                put("ok", JsonPrimitive(true))
                put("message", JsonPrimitive("${seconds}초 타이머를 시작했습니다."))
            }
        }.getOrElse { e ->
            buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive("타이머 실행 실패: ${e.message}"))
            }
        }
    }

    private fun setAlarm(hour: Int, minute: Int, label: String): JsonObject {
        if (hour !in 0..23 || minute !in 0..59) {
            return buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive("올바른 시각(0-23시, 0-59분)이 필요합니다."))
            }
        }
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.applicationContext.startActivity(intent)
            val formatted = "%02d:%02d".format(hour, minute)
            buildJsonObject {
                put("ok", JsonPrimitive(true))
                put("message", JsonPrimitive("$formatted 알람을 설정했습니다."))
            }
        }.getOrElse { e ->
            buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive("알람 설정 실패: ${e.message}"))
            }
        }
    }

    private fun controlMedia(action: String): JsonObject {
        val keyCode = when (action.lowercase()) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "toggle" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous", "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> return buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive("지원하지 않는 미디어 동작: $action"))
            }
        }
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive("AudioManager를 사용할 수 없습니다."))
            }
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        return buildJsonObject {
            put("ok", JsonPrimitive(true))
            put("message", JsonPrimitive("미디어 제어($action)를 실행했습니다."))
        }
    }

    private fun adjustVolume(action: String, percent: Int?): JsonObject {
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive("AudioManager를 사용할 수 없습니다."))
            }
        val stream = AudioManager.STREAM_MUSIC
        val max = am.getStreamMaxVolume(stream).coerceAtLeast(1)
        when (action.lowercase()) {
            "up" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            "down" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            "mute" -> am.setStreamVolume(stream, 0, AudioManager.FLAG_SHOW_UI)
            "set" -> {
                val pct = (percent ?: 50).coerceIn(0, 100)
                val target = (max * pct / 100f).toInt().coerceIn(0, max)
                am.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
            }
            else -> return buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive("지원하지 않는 볼륨 동작: $action"))
            }
        }
        val nowPct = am.getStreamVolume(stream) * 100 / max
        return buildJsonObject {
            put("ok", JsonPrimitive(true))
            put("volumePercent", JsonPrimitive(nowPct))
            put("message", JsonPrimitive("미디어 볼륨을 조절했습니다 (현재 약 ${nowPct}%)."))
        }
    }

    private fun toggleFlashlight(enabled: Boolean): JsonObject {
        val cm = context.applicationContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive("카메라 서비스를 사용할 수 없습니다."))
            }
        return runCatching {
            val backCameraId = cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val isBack = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                hasFlash && isBack
            } ?: cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive("손전등을 지원하는 카메라가 없습니다."))
            }
            cm.setTorchMode(backCameraId, enabled)
            buildJsonObject {
                put("ok", JsonPrimitive(true))
                put("message", JsonPrimitive(if (enabled) "손전등을 켰습니다." else "손전등을 껐습니다."))
            }
        }.getOrElse { e ->
            buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive("손전등 제어 실패: ${e.message}"))
            }
        }
    }

    private fun openApp(appName: String): JsonObject {
        val q = appName.trim().lowercase()
        if (q.isEmpty()) {
            return buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive("앱 이름이 비어 있습니다."))
            }
        }
        val pm = context.applicationContext.packageManager
        val knownPackages = listOf(
            listOf("youtube", "유튜브") to "com.google.android.youtube",
            listOf("youtube music", "유튜브 뮤직") to "com.google.android.apps.youtube.music",
            listOf("spotify", "스포티파이") to "com.spotify.music",
            listOf("kakaotalk", "카카오톡", "카톡") to "com.kakao.talk",
            listOf("naver map", "네이버 지도", "네이버지도") to "com.nhn.android.nmap",
            listOf("naver", "네이버") to "com.nhn.android.search",
            listOf("kakao map", "카카오맵") to "net.daum.android.map",
            listOf("google maps", "구글 지도", "구글맵") to "com.google.android.apps.maps",
            listOf("instagram", "인스타", "인스타그램") to "com.instagram.android",
            listOf("notes", "삼성 노트", "삼성노트", "노트") to "com.samsung.android.app.notes",
            listOf("gallery", "갤러리") to "com.sec.android.gallery3d",
            listOf("settings", "설정") to "com.android.settings",
            listOf("chrome", "크롬") to "com.android.chrome",
            listOf("camera", "카메라") to "com.sec.android.app.camera",
        )
        val matchedPkg = knownPackages.firstOrNull { (keys, _) ->
            keys.any { k -> q == k || q.contains(k) }
        }?.second

        val launchIntent = matchedPkg?.let { pm.getLaunchIntentForPackage(it) }
            ?: run {
                val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val resolved = pm.queryIntentActivities(main, 0).firstOrNull { info ->
                    info.loadLabel(pm).toString().lowercase().contains(q)
                }
                resolved?.activityInfo?.packageName?.let { pm.getLaunchIntentForPackage(it) }
            }

        return if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.applicationContext.startActivity(launchIntent)
            buildJsonObject {
                put("ok", JsonPrimitive(true))
                put("message", JsonPrimitive("'$appName' 앱을 열었습니다."))
            }
        } else {
            buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive("'$appName' 앱을 찾지 못했습니다."))
            }
        }
    }

    private fun makeCall(phoneNumber: String): JsonObject {
        val cleaned = phoneNumber.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        if (cleaned.isBlank()) {
            return buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive("전화번호가 비어 있습니다."))
            }
        }
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$cleaned")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.applicationContext.startActivity(intent)
            buildJsonObject {
                put("ok", JsonPrimitive(true))
                put("message", JsonPrimitive("$cleaned 전화 걸기 화면을 열었습니다."))
            }
        }.getOrElse { e ->
            buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive("전화 화면 실행 실패: ${e.message}"))
            }
        }
    }

    private fun sendSms(phoneNumber: String, message: String): JsonObject {
        val cleaned = phoneNumber.filter { it.isDigit() || it == '+' }
        if (cleaned.isBlank()) {
            return buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive("수신자 전화번호가 비어 있습니다."))
            }
        }
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$cleaned")).apply {
            putExtra("sms_body", message)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.applicationContext.startActivity(intent)
            buildJsonObject {
                put("ok", JsonPrimitive(true))
                put("message", JsonPrimitive("$cleaned 문자 작성 화면을 열었습니다."))
            }
        }.getOrElse { e ->
            buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive("문자 화면 실행 실패: ${e.message}"))
            }
        }
    }

    private fun getDeviceStatus(): JsonObject {
        val appCtx = context.applicationContext
        val bm = appCtx.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val phoneBattery = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val phoneCharging = bm?.isCharging ?: false
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val volPct = if (am != null) {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max
        } else {
            -1
        }
        val glassesState = SessionStateHolder.state.value
        return buildJsonObject {
            put("ok", JsonPrimitive(true))
            put("phoneBatteryPercent", JsonPrimitive(phoneBattery))
            put("phoneCharging", JsonPrimitive(phoneCharging))
            put("glassesBatteryPercent", JsonPrimitive(glassesState.batteryPercent ?: -1))
            put("glassesCharging", JsonPrimitive(glassesState.isCharging))
            put("mediaVolumePercent", JsonPrimitive(volPct))
        }
    }
}
