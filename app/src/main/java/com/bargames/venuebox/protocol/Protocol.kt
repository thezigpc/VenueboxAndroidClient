// Venuebox client protocol v1, mirrored from the box:
// https://github.com/thezigpc/venueplay/blob/main/apps/broker/src/venuebox/protocol.ts
// (the source of truth; docs/NATIVE-CLIENTS.md). Don't change shapes here without changing
// them there first.
//
// HTTP (pairing), on http://<box LAN address>:7210:
//   POST /pair/start   { name, platform, model?, appVersion?, screens: Screen[] }
//                      → { pairingId, code, expiresAt, pollMs }
//   GET  /pair/status?id=<pairingId>
//                      → { status: "pending" } | { status: "approved", deviceId, token, wsPath }
//                        (the token is handed out once) | 404 { status: "expired" }
//   GET  /health       → { ok, box, protocol }
// WebSocket /client: JSON messages; the client's first message is "hello".

package com.bargames.venuebox.protocol

import org.json.JSONArray
import org.json.JSONObject

const val CLIENT_PROTOCOL = 1
const val DEFAULT_PORT = 7210

/** WebSocket close codes the box uses. */
object Close {
    const val BAD_TOKEN = 4401
    const val REVOKED = 4403
    const val PROTOCOL = 4400
    const val REPLACED = 4409
}

/** One display. Android reports exactly one. id: 1-64 chars of [\w.:-]. */
data class Screen(
    val id: String,
    val name: String,
    val w: Int,
    val h: Int,
    val hz: Int? = null,
    /** Box 0.36.0: the device has a touchscreen (staff still switch Touch on for the screen). */
    val touch: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("w", w)
        put("h", h)
        if (hz != null && hz > 0) put("hz", hz)
        if (touch) put("touch", true)
    }
}

/**
 * Box 0.36.0: the screen cookie, set in the web view for [url] (the page's origin) before the
 * page loads. It tells the venue's apps this is one of the box's screens. [value] is never
 * logged (toString leaves it out).
 */
class ScreenCookie(
    val url: String,
    val name: String,
    val value: String,
    val path: String,
    val httpOnly: Boolean,
    val secure: Boolean,
    val sameSite: String,
    /** Unix seconds. */
    val expires: Long,
) {
    /** For CookieManager.setCookie(url, …): "name=value; Path=/; Expires=…; HttpOnly; Secure; SameSite=Lax". */
    fun header(): String = buildString {
        append(name).append('=').append(value)
        append("; Path=").append(path.ifEmpty { "/" })
        if (expires > 0) {
            append("; Expires=").append(
                java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(
                    java.time.Instant.ofEpochSecond(expires).atZone(java.time.ZoneOffset.UTC),
                ),
            )
        }
        if (httpOnly) append("; HttpOnly")
        if (secure) append("; Secure")
        append("; SameSite=").append(sameSite.ifEmpty { "Lax" })
    }

    override fun toString() = "ScreenCookie(url=$url, name=$name, value=<hidden>, expires=$expires)"

    companion object {
        /** Null unless it has an http(s) url, a name and a value. */
        fun parse(o: JSONObject?): ScreenCookie? {
            o ?: return null
            val url = o.optString("url", "")
            val name = o.optString("name", "")
            val value = o.optString("value", "")
            if (!(url.startsWith("http://", true) || url.startsWith("https://", true)) || name.isEmpty() || value.isEmpty()) return null
            if (!name.matches(Regex("^[!#$%&'*+.^_`|~0-9A-Za-z-]+$")) || value.any { it == ';' || it == '\n' || it == '\r' }) return null
            return ScreenCookie(
                url, name, value, o.optString("path", "/"), o.optBoolean("httpOnly", true),
                o.optBoolean("secure", false), o.optString("sameSite", "Lax"), o.optLong("expires", 0),
            )
        }
    }
}

data class DeviceInfo(val name: String, val platform: String, val model: String?, val appVersion: String?)

/**
 * Box 0.28.0, hello's `video`: what this device's player plays, lower-case Jellyfin names
 * (containers mp4 mkv mov webm ts hls; video h264 hevc av1 vp9; audio aac mp3 ac3 eac3 dts
 * truehd opus flac). Apps choose direct play or a transcode from it, so it must be accurate.
 */
data class VideoCaps(
    val containers: List<String>,
    val video: List<String>,
    val audio: List<String>,
    val maxHeight: Int?,
    val seek: Boolean,
    val passthrough: List<String> = emptyList(),
    /** Box 0.28.1: picture ranges shown correctly end to end: sdr hdr10 hdr10plus hlg dovi. */
    val ranges: List<String> = emptyList(),
    /** Box 0.29.0: it takes play's `tracks` and the "audio" / "subtitle" ops. */
    val tracks: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("containers", JSONArray(containers))
        put("video", JSONArray(video))
        put("audio", JSONArray(audio))
        if (maxHeight != null) put("maxHeight", maxHeight)
        put("seek", seek)
        if (passthrough.isNotEmpty()) put("passthrough", JSONArray(passthrough))
        if (ranges.isNotEmpty()) put("ranges", JSONArray(ranges))
        if (tracks) put("tracks", true)
    }
}

/**
 * Box 0.29.0: an audio track or subtitle of the video. [index]: inside the stream, 0-based
 * among tracks of its kind in container order. [url]: a subtitle side file (it carries the
 * media server's key: toString leaves it out). Neither: not in this stream.
 */
class Track(
    val id: String,
    val label: String,
    val language: String? = null,
    val index: Int? = null,
    val url: String? = null,
    /** vtt | srt | ass, for a [url] subtitle. */
    val format: String? = null,
    val forced: Boolean = false,
    val default: Boolean = false,
) {
    /** The player can switch to it without the app restarting the stream. */
    val inStream get() = index != null || url != null

    override fun toString() = "Track(id=$id, label=$label, index=$index, url=${if (url == null) "none" else "<hidden>"})"

    companion object {
        fun parse(o: JSONObject?): Track? {
            o ?: return null
            val id = o.optString("id", "")
            if (id.isEmpty()) return null
            return Track(
                id,
                o.optString("label", id),
                o.optStringOrNull("language"),
                if (o.has("index") && !o.isNull("index")) o.optInt("index", -1).takeIf { it >= 0 } else null,
                o.optStringOrNull("url"),
                o.optStringOrNull("format")?.lowercase(),
                o.optBoolean("forced", false),
                o.optBoolean("default", false),
            )
        }
    }
}

/**
 * Box 0.29.0: play's `tracks`. [subtitleId] null with [subtitleGiven]: start with subtitles
 * off; not given: the player's own default.
 */
class Tracks(
    val audio: List<Track>,
    val subtitles: List<Track>,
    val audioId: String? = null,
    val subtitleId: String? = null,
    val subtitleGiven: Boolean = false,
) {
    override fun toString() = "Tracks(audio=$audio, subtitles=$subtitles, audioId=$audioId, subtitleId=$subtitleId)"

    companion object {
        fun parse(o: JSONObject?): Tracks? {
            o ?: return null
            fun list(key: String) = o.optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull { Track.parse(a.optJSONObject(it)) } }.orEmpty()
            return Tracks(list("audio"), list("subtitles"), o.optStringOrNull("audioId"), o.optStringOrNull("subtitleId"), o.has("subtitleId"))
        }
    }
}

/** Which tracks are on, for video-reply / video-state (subtitle null: off). */
data class TracksOn(val audio: String?, val subtitle: String?)

/** Box 0.29.0 video-remote: asked on the device for something only the app can do. */
sealed interface RemoteAsk {
    data object Next : RemoteAsk
    data object Previous : RemoteAsk
    data class Audio(val id: String) : RemoteAsk
    data class Subtitle(val id: String?) : RemoteAsk
}

/** Box 0.29.0: remote keys a client may take as "key" messages. */
val CLIENT_KEYS = listOf("Up", "Down", "Left", "Right", "Select", "Back", "Home", "Play", "Rev", "Fwd", "VolumeUp", "VolumeDown", "VolumeMute")

/** video-reply / video-state `state`. */
object VideoState {
    const val LOADING = "loading"
    const val PLAYING = "playing"
    const val PAUSED = "paused"
    const val STOPPED = "stopped"
    const val ERROR = "error"
}

// ---------------------------------------------------------------- client → box

object ClientMsg {
    fun hello(
        token: String,
        device: DeviceInfo,
        screens: List<Screen>,
        video: VideoCaps? = null,
        keys: List<String> = emptyList(),
        /** Box 0.40.0: draws live captions ("caption"). */
        captions: Boolean = false,
        /** Box 0.47.0: draws announcements aimed at this screen ("announcement"). */
        announcements: Boolean = false,
        /** Box 0.48.0: draws them above its video player too (only with [announcements]). */
        announcementsOverVideo: Boolean = false,
    ): String = JSONObject().apply {
        put("type", "hello")
        put("v", CLIENT_PROTOCOL)
        put("token", token)
        putDevice(device)
        put("screens", screensJson(screens))
        put("deliveries", JSONArray().put("native-url"))
        if (video != null) put("video", video.toJson())
        val k = CLIENT_KEYS.filter { it in keys }
        if (k.isNotEmpty()) put("keys", JSONArray(k))
        if (captions) put("captions", true)
        if (announcements) put("announcements", true)
        if (announcements && announcementsOverVideo) put("announcementsOverVideo", true)
    }.toString()

    /** Asked on the device for something only the app can do (next episode, a track not in this stream). */
    fun videoRemote(screen: String, action: RemoteAsk): String = JSONObject().apply {
        put("type", "video-remote")
        put("screen", screen)
        put(
            "action",
            when (action) {
                RemoteAsk.Next -> "next"
                RemoteAsk.Previous -> "previous"
                is RemoteAsk.Audio -> JSONObject().put("audio", action.id)
                is RemoteAsk.Subtitle -> JSONObject().put("subtitle", action.id ?: JSONObject.NULL)
            },
        )
    }.toString()

    private fun JSONObject.putTracks(on: TracksOn?) {
        on ?: return
        if (on.audio != null) put("audio", on.audio)
        put("subtitle", on.subtitle ?: JSONObject.NULL)
    }

    /**
     * The answer to every "video" op (same requestId). reason: "unsupported" | "not-allowed" |
     * "error". [message] must never contain the link. state/position/duration: for "status".
     */
    fun videoReply(
        requestId: String,
        ok: Boolean,
        reason: String? = null,
        message: String? = null,
        state: String? = null,
        position: Double? = null,
        duration: Double? = null,
        tracks: TracksOn? = null,
    ): String = JSONObject().apply {
        put("type", "video-reply")
        put("requestId", requestId)
        put("ok", ok)
        if (reason != null) put("reason", reason)
        if (!message.isNullOrEmpty()) put("message", message)
        if (state != null) put("state", state)
        putSeconds("position", position)
        putSeconds("duration", duration)
        putTracks(tracks)
    }.toString()

    /** The player changed by itself (started, buffering, ended, failed, the TV's remote). */
    fun videoState(
        screen: String,
        state: String,
        position: Double? = null,
        duration: Double? = null,
        message: String? = null,
        tracks: TracksOn? = null,
    ): String =
        JSONObject().apply {
            put("type", "video-state")
            put("screen", screen)
            put("state", state)
            putSeconds("position", position)
            putSeconds("duration", duration)
            if (!message.isNullOrEmpty()) put("message", message)
            putTracks(tracks)
        }.toString()

    private fun JSONObject.putSeconds(key: String, v: Double?) {
        if (v != null && v.isFinite() && v >= 0) put(key, Math.round(v * 10) / 10.0)
    }

    fun screens(screens: List<Screen>): String =
        JSONObject().put("type", "screens").put("screens", screensJson(screens)).toString()

    /** status: "playing" | "loading" | "error" | "off"; showing is the URL, "" when off. */
    fun state(screen: String, showing: String, status: String, detail: String? = null): String = JSONObject().apply {
        put("type", "state")
        put("screen", screen)
        put("showing", showing)
        put("status", status)
        if (!detail.isNullOrEmpty()) put("detail", detail)
    }.toString()

    fun preview(requestId: String, screen: String, jpeg: String?, error: String?): String = JSONObject().apply {
        put("type", "preview")
        put("requestId", requestId)
        put("screen", screen)
        if (jpeg != null) put("jpeg", jpeg)
        if (error != null) put("error", error)
    }.toString()

    /** Body of POST /pair/start. */
    fun pairStart(device: DeviceInfo, screens: List<Screen>): String =
        JSONObject().apply { putDevice(device); put("screens", screensJson(screens)) }.toString()

    private fun JSONObject.putDevice(d: DeviceInfo) {
        put("name", d.name)
        put("platform", d.platform)
        if (d.model != null) put("model", d.model)
        if (d.appVersion != null) put("appVersion", d.appVersion)
    }

    private fun screensJson(screens: List<Screen>) = JSONArray().apply { screens.forEach { put(it.toJson()) } }
}

// ---------------------------------------------------------------- box → client

/** Box 0.42.0: the venue's caption style. [size]: "small", "medium" or "large" (null: medium). */
data class CaptionStyle(val caps: Boolean = false, val size: String? = null) {
    companion object {
        fun parse(o: JSONObject?): CaptionStyle? {
            if (o == null) return null
            val size = o.optStringOrNull("size")?.takeIf { it in setOf("small", "medium", "large") }
            return CaptionStyle(o.optBoolean("caps", false), size)
        }
    }
}

private val HEX_COLOR = Regex("^#[0-9a-fA-F]{3,8}$")

/** A `#` hex colour (as the box's own script accepts), or null. */
fun hexColor(s: String?): String? = s?.takeIf { HEX_COLOR.matches(it) }

/**
 * When an announcement ends (epoch ms), or null for "until cleared". Box 0.47.1's `remaining`
 * (seconds left when sent, >= 0; 0 = take it down) wins over `until`, which needs this
 * device's clock to be right.
 */
fun announcementEnd(o: JSONObject, now: Long): Long? {
    val r = o.opt("remaining")
    if (r is Number) {
        val s = r.toDouble()
        if (!s.isNaN() && s >= 0) return now + Math.round(minOf(s, 1e9) * 1000)
    }
    return isoMillis(o.optStringOrNull("until"))
}

/** An ISO time ("2026-12-03T21:00:00.000Z", or with an offset) as epoch ms; null when it isn't one. */
fun isoMillis(s: String?): Long? {
    if (s.isNullOrBlank()) return null
    return try {
        java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli()
    } catch (_: Exception) {
        try {
            java.time.Instant.parse(s).toEpochMilli()
        } catch (_: Exception) {
            null
        }
    }
}

sealed interface BoxMsg {
    data class Welcome(val v: Int, val deviceId: String, val name: String, val labels: Map<String, String>) : BoxMsg
    data class Show(
        val screen: String,
        val url: String,
        val kind: String,
        val title: String?,
        /** Box 0.36.0: staff switched Touch on: a kiosk people tap. */
        val touch: Boolean = false,
        /** Box 0.36.0: set before loading [url]. */
        val cookie: ScreenCookie? = null,
    ) : BoxMsg
    /** Box 0.36.0: a fresh screen cookie for what's showing: set it, don't reload. */
    data class Cookie(val screen: String, val cookie: ScreenCookie) : BoxMsg
    data class Off(val screen: String) : BoxMsg
    data class Reload(val screen: String) : BoxMsg
    data class Identify(val screen: String, val label: String?) : BoxMsg
    data class PreviewRequest(val screen: String, val requestId: String) : BoxMsg
    data class Error(val code: String, val message: String) : BoxMsg
    /**
     * Box 0.28.0: play a video link over the page, or control it. op: play | pause | resume |
     * stop | status | seek. [url] and [poster] carry the media server's key: never log, store
     * or report them (toString leaves them out).
     */
    class Video(
        val screen: String,
        val requestId: String,
        val op: String,
        val url: String? = null,
        val title: String? = null,
        val mime: String? = null,
        val poster: String? = null,
        /** Seconds, for play. */
        val startAt: Double? = null,
        /** Seconds, for seek. */
        val position: Double? = null,
        /** Box 0.29.0, for play: the video's audio tracks and subtitles. */
        val tracks: Tracks? = null,
        /** Box 0.29.0, for "audio" / "subtitle": the track id (subtitle null: off). */
        val trackId: String? = null,
    ) : BoxMsg {
        override fun toString() = "Video(screen=$screen, requestId=$requestId, op=$op, title=$title, mime=$mime, " +
            "startAt=$startAt, position=$position, trackId=$trackId, tracks=$tracks, url=${if (url == null) "none" else "<hidden>"})"
    }
    /** Box 0.29.0: a key from the box's remote for this screen (one of [CLIENT_KEYS] it declared). */
    data class Key(val screen: String, val key: String) : BoxMsg
    /**
     * Box 0.40.0: live captions for this screen; each message is the whole state. [clear], or
     * no lines and no partial, takes the bar down. Never log or store the text (toString hides it).
     */
    class Caption(
        val screen: String,
        val lines: List<String>,
        val partial: String? = null,
        val clear: Boolean = false,
        /** Box 0.42.0: the venue's caption style. */
        val style: CaptionStyle? = null,
    ) : BoxMsg {
        /** Nothing to draw: the bar comes down. */
        val empty get() = clear || (lines.isEmpty() && partial.isNullOrEmpty())
        override fun toString() = "Caption(screen=$screen, lines=${lines.size}, partial=${partial != null}, clear=$clear, style=$style)"
    }
    /**
     * Box 0.47.0: an announcement staff aimed at this screen (each message is the whole state),
     * or [clear] to take it down. Never log the text (toString hides it).
     */
    class Announcement(
        val screen: String,
        val text: String? = null,
        val bottom: Boolean = false,
        /** When it comes down by itself (epoch ms); null: until cleared. */
        val until: Long? = null,
        /** `#` hex colours only; null: the default. */
        val background: String? = null,
        val textColor: String? = null,
        val clear: Boolean = false,
    ) : BoxMsg {
        /** Something to draw at [now]: not cleared, has text, not past [until]. */
        fun live(now: Long) = !clear && !text.isNullOrEmpty() && (until == null || until > now)
        override fun toString() = "Announcement(screen=$screen, clear=$clear, bottom=$bottom, until=$until, " +
            "background=$background, textColor=$textColor, text=${if (text == null) "none" else "<hidden>"})"
    }
    /** Anything this version doesn't know (e.g. a future "settings"): ignored. */
    data class Unknown(val type: String) : BoxMsg

    companion object {
        /**
         * Null for anything that isn't a JSON object with a string "type". [now] turns an
         * announcement's `remaining` (box 0.47.1: seconds left when sent) into its end time.
         */
        fun parse(raw: String, now: Long = System.currentTimeMillis()): BoxMsg? {
            val o = try {
                JSONObject(raw)
            } catch (_: Exception) {
                return null
            }
            val type = o.optString("type", "")
            if (type.isEmpty()) return null
            val screen = o.optString("screen", "")
            return when (type) {
                "welcome" -> {
                    val labels = LinkedHashMap<String, String>()
                    val arr = o.optJSONArray("screens") ?: JSONArray()
                    for (i in 0 until arr.length()) {
                        val s = arr.optJSONObject(i) ?: continue
                        val id = s.optString("id", "")
                        if (id.isNotEmpty()) labels[id] = s.optString("label", id)
                    }
                    Welcome(o.optInt("v", CLIENT_PROTOCOL), o.optString("deviceId", ""), o.optString("name", ""), labels)
                }
                // The box sends idle screens as an ordinary show; "idle" is tolerated as the same thing.
                "show", "idle" -> Show(
                    screen, o.optString("url", ""), o.optString("kind", "native-url"), o.optStringOrNull("title"),
                    o.optBoolean("touch", false), ScreenCookie.parse(o.optJSONObject("cookie")),
                )
                "cookie" -> ScreenCookie.parse(o.optJSONObject("cookie"))?.let { Cookie(screen, it) } ?: Unknown(type)
                "off" -> Off(screen)
                "reload" -> Reload(screen)
                "identify" -> Identify(screen, o.optStringOrNull("label"))
                "preview" -> PreviewRequest(screen, o.optString("requestId", ""))
                "error" -> Error(o.optString("code", ""), o.optString("message", ""))
                "video" -> Video(
                    screen,
                    o.optString("requestId", ""),
                    o.optString("op", ""),
                    o.optStringOrNull("url"),
                    o.optStringOrNull("title"),
                    o.optStringOrNull("mime"),
                    o.optStringOrNull("poster"),
                    o.optSecondsOrNull("startAt"),
                    o.optSecondsOrNull("position"),
                    Tracks.parse(o.optJSONObject("tracks")),
                    o.optStringOrNull("id"),
                )
                "key" -> Key(screen, o.optString("key", ""))
                "caption" -> Caption(
                    screen,
                    o.optJSONArray("lines")?.let { a -> (0 until a.length()).mapNotNull { a.opt(it) as? String } } ?: emptyList(),
                    o.optStringOrNull("partial"),
                    o.optBoolean("clear", false),
                    CaptionStyle.parse(o.optJSONObject("style")),
                )
                "announcement" -> {
                    val colors = o.optJSONObject("colors")
                    Announcement(
                        screen,
                        o.optStringOrNull("text"),
                        o.optString("position", "") == "bottom",
                        announcementEnd(o, now),
                        hexColor(colors?.optStringOrNull("background")),
                        hexColor(colors?.optStringOrNull("text")),
                        o.optBoolean("clear", false),
                    )
                }
                else -> Unknown(type)
            }
        }
    }
}

private fun JSONObject.optStringOrNull(key: String): String? =
    if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotEmpty() } else null

private fun JSONObject.optSecondsOrNull(key: String): Double? =
    if (has(key) && !isNull(key)) optDouble(key).takeIf { it.isFinite() && it >= 0 } else null

// ---------------------------------------------------------------- HTTP replies

data class PairStart(val pairingId: String, val code: String, val expiresAt: String, val pollMs: Long) {
    companion object {
        fun parse(o: JSONObject): PairStart? {
            val code = o.optString("code", "")
            val id = o.optString("pairingId", "")
            if (code.isEmpty() || id.isEmpty()) return null
            return PairStart(id, code, o.optString("expiresAt", ""), o.optLong("pollMs", 2000))
        }
    }
}

sealed interface PairStatus {
    data object Pending : PairStatus
    data class Approved(val deviceId: String, val token: String, val wsPath: String) : PairStatus
    data object Expired : PairStatus

    companion object {
        fun parse(httpStatus: Int, o: JSONObject): PairStatus? = when {
            httpStatus == 404 -> Expired
            httpStatus != 200 -> null
            o.optString("status") == "approved" && o.optString("token").isNotEmpty() ->
                Approved(o.optString("deviceId", ""), o.optString("token"), o.optString("wsPath", "/client"))
            o.optString("status") == "expired" -> Expired
            else -> Pending
        }
    }
}
