package com.bargames.venuebox.client

import com.bargames.venuebox.protocol.BoxMsg
import org.json.JSONArray
import org.json.JSONObject

// Bars the box asks this screen to draw over its page: live captions (box 0.40.0) and
// announcements aimed at chosen screens (box 0.47.0). Both are the box's own page scripts
// (captionScript in apps/broker/src/captions.ts, announcementScript in
// apps/broker/src/tvAnnouncement.ts), run in the WebView. Self-contained, and safe to run
// again and again: drawing the same state twice changes nothing. Never log the text.

/** The caption bar comes down this long after the last caption message. */
const val CAPTION_FADE_MS = 8000L

const val CAPTION_EVENT = "bargames:caption"
const val CAPTION_PLACE_ATTR = "data-bargames-captions"
const val CAPTION_BOTTOM_VAR = "--bargames-caption-bottom"
const val ANNOUNCEMENT_ELEMENT = "bargames-tv-announcement"
const val ANNOUNCEMENT_BACKGROUND = "#101528"
const val ANNOUNCEMENT_TEXT = "#f4f6ff"

/** JSON safe to put in a script: no `<` (a `</script>` can't end anything) and no line separators. */
private fun jsData(json: String) = json.replace("<", "\\u003c").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")

/** The frame a page gets as the "bargames:caption" event's detail: { lines, partial?, clear?, at, style? }. */
fun captionFrame(c: BoxMsg.Caption?, at: Long): JSONObject = JSONObject().apply {
    if (c == null || c.empty) {
        put("lines", JSONArray())
        put("clear", true)
    } else {
        put("lines", JSONArray(c.lines))
        if (!c.partial.isNullOrEmpty()) put("partial", c.partial)
    }
    put("at", at)
    c?.style?.let { s ->
        put("style", JSONObject().apply {
            if (s.caps) put("caps", true)
            if (s.size != null) put("size", s.size)
        })
    }
}

/**
 * The page's caption script for [c] (null: take the bar down): dispatches the event, then draws
 * the bar (the last 2 lines, or the last line and the partial, dimmer) unless the page places
 * captions itself. The box's captionScript.
 */
fun captionScript(c: BoxMsg.Caption?, at: Long): String {
    val ev = JSONObject.quote(CAPTION_EVENT)
    val place = JSONObject.quote(CAPTION_PLACE_ATTR)
    val v = JSONObject.quote(CAPTION_BOTTOM_VAR)
    return """(function(f){var d=document,h=d.documentElement;if(!h)return;
try{window.dispatchEvent(new CustomEvent($ev,{detail:f}))}catch(e){}
var V=$v,el=d.getElementById("bargames-captions");
function gone(){var x=d.getElementById("bargames-captions");if(x)x.remove();h.style.setProperty(V,"0px")}
clearTimeout(window.__bgCapT);
if(h.getAttribute($place)==="place"||f.clear||(!f.lines.length&&!f.partial)){gone();return}
if(!el){el=d.createElement("div");el.id="bargames-captions";el.setAttribute("aria-live","polite");el.setAttribute("role","status");
el.style.cssText="position:fixed;left:0;right:0;bottom:var(--bargames-announcement-bottom,0px);z-index:2147483646;box-sizing:border-box;padding:.3em 4vw .4em;background:rgba(0,0,0,.84);color:#fff;font:600 clamp(22px,3.3vw,72px)/1.25 var(--bargames-font,system-ui,sans-serif);text-align:center;pointer-events:none;text-shadow:0 2px 4px #000;transition:opacity .3s";
(d.body||h).appendChild(el)}
var st=f.style||{},k=st.size==="small"?.75:st.size==="large"?1.4:1;
el.style.fontSize="clamp("+Math.round(22*k)+"px,"+(3.3*k).toFixed(2)+"vw,"+Math.round(72*k)+"px)";
el.style.textTransform=st.caps?"uppercase":"none";
var rows=f.partial?f.lines.slice(-1).concat([f.partial]):f.lines.slice(-2);
el.textContent="";
for(var i=0;i<rows.length;i++){var r=d.createElement("div");r.textContent=rows[i];r.style.cssText="overflow:hidden;text-overflow:ellipsis;white-space:nowrap"+(f.partial&&i===rows.length-1?";opacity:.85":"");el.appendChild(r)}
h.style.setProperty(V,el.offsetHeight+"px");
window.__bgCapT=setTimeout(gone,$CAPTION_FADE_MS);
})(${jsData(captionFrame(c, at).toString())})"""
}

/** What the announcement script draws: null when there's nothing to draw at [now]. */
fun announcementData(a: BoxMsg.Announcement?, now: Long): JSONObject? {
    if (a == null || !a.live(now)) return null
    return JSONObject().apply {
        put("text", a.text)
        put("bottom", a.bottom)
        put("until", a.until ?: 0L)
        put("bg", a.background ?: ANNOUNCEMENT_BACKGROUND)
        put("fg", a.textColor ?: ANNOUNCEMENT_TEXT)
    }
}

/**
 * The page's announcement script for [a] (null, cleared or past `until`: take it down). A bar
 * across the top (or the bottom) of the page; a bottom one sets --bargames-announcement-bottom
 * so the caption bar sits above it. The box's announcementScript.
 */
fun announcementScript(a: BoxMsg.Announcement?, now: Long): String {
    val id = JSONObject.quote(ANNOUNCEMENT_ELEMENT)
    val data = announcementData(a, now)?.toString() ?: "null"
    return """(function(a){var d=document,h=d.documentElement,el=d.getElementById($id);
function off(){var e=d.getElementById($id);if(e)e.remove();if(h&&h.dataset.bgTvAnn){h.style.removeProperty("--bargames-announcement-bottom");delete h.dataset.bgTvAnn}}
if(!a||(a.until&&a.until<=Date.now())){off();return}
if(!d.body)return;
if(!el){el=d.createElement("div");el.id=$id;el.setAttribute("role","status");d.body.appendChild(el)}
if(el.textContent!==a.text)el.textContent=a.text;
el.style.cssText="position:fixed;left:0;right:0;"+(a.bottom?"bottom:0;":"top:0;")+"z-index:2147483647;box-sizing:border-box;padding:.45em 4vw;margin:0;background:"+a.bg+";color:"+a.fg+";font:700 clamp(20px,2.6vw,60px)/1.25 var(--bargames-font,system-ui,sans-serif);text-align:center;box-shadow:0 2px 14px rgba(0,0,0,.45);pointer-events:none";
if(a.bottom){h.style.setProperty("--bargames-announcement-bottom",el.offsetHeight+"px");h.dataset.bgTvAnn="1"}else if(h.dataset.bgTvAnn){h.style.removeProperty("--bargames-announcement-bottom");delete h.dataset.bgTvAnn}
clearTimeout(window.__bgTvAnnT);if(a.until)window.__bgTvAnnT=setTimeout(off,Math.max(0,a.until-Date.now()));
})(${jsData(data)})"""
}

// ---------------------------------------------------------------- over a video (box 0.48.0)

/** Where the announcement shows. The page copy is always drawn; it's under a playing video. */
enum class AnnouncementPlace {
    /** Nothing to show. */
    NONE,
    /** In the page (the page script's bar). */
    PAGE,
    /** A native bar above the video player (the page copy stays underneath, ready for when it ends). */
    OVER_VIDEO,
}

fun announcementPlace(a: BoxMsg.Announcement?, now: Long, videoOpen: Boolean): AnnouncementPlace = when {
    a == null || !a.live(now) -> AnnouncementPlace.NONE
    videoOpen -> AnnouncementPlace.OVER_VIDEO
    else -> AnnouncementPlace.PAGE
}

/** A CSS `#rgb`, `#rgba`, `#rrggbb` or `#rrggbbaa` colour as Android's ARGB int; null if it isn't one. */
fun cssColor(hex: String?): Int? {
    if (hex == null || !hex.startsWith("#")) return null
    var h = hex.substring(1)
    if (h.length == 3 || h.length == 4) h = h.map { "$it$it" }.joinToString("")
    if (h.length != 6 && h.length != 8) return null
    val v = h.toLongOrNull(16) ?: return null
    return if (h.length == 6) (0xFF000000L or v).toInt() else ((v and 0xFF) shl 24 or (v shr 8)).toInt()
}

/** The native bar's size, matching the page's (1920 CSS px wide): text clamp(20px, 2.6vw, 60px), padding .45em 4vw. */
data class BarMetrics(val textPx: Float, val padV: Int, val padH: Int)

fun announcementBarMetrics(widthPx: Int): BarMetrics {
    val css = widthPx / 1920f
    val text = (widthPx * 0.026f).coerceIn(20f * css, 60f * css)
    return BarMetrics(text, Math.round(text * 0.45f), Math.round(widthPx * 0.04f))
}
