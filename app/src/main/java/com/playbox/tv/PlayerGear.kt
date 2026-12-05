package com.playbox.tv

import android.content.Context
import androidx.compose.ui.graphics.Color

// 2.1.12: this file used to hold the Media3 video player's gear
// sheet (GearSheet) and its audio-effects holder (AudioFx) — both
// are gone with the Media3 video player. What remains are the
// shared helpers the VLC gear still uses: subtitle style,
// bookmarks, time parsing, rotated video size.

/** "90" / "1:30" / "1:02:30" -> milliseconds. (unit-tested) */
internal fun parseTimeToMs(text: String): Long? {
    val parts = text.trim().split(":")
    if (parts.isEmpty() || parts.size > 3) return null
    val nums = parts.map { it.toDoubleOrNull() ?: return null }
    var total = 0.0
    for (n in nums) total = total * 60 + n
    if (total < 0) return null
    return (total * 1000).toLong()
}

/** Swap the video's width/height when it is rotated 90° or 270°.
 * (unit-tested) */
internal fun rotatedVideoSize(videoW: Int, videoH: Int, rotation: Int): Pair<Int, Int> =
    if (rotation == 90 || rotation == 270) videoH to videoW else videoW to videoH

// ---------- Subtitle style (applied to the cue overlay) ----------

internal data class SubStyle(val sizeSp: Float, val color: Color, val background: Color?)

private const val SUB_STYLE_PREFS = "playbox_sub_style"

internal fun subStyle(context: Context): SubStyle {
    val prefs = context.getSharedPreferences(SUB_STYLE_PREFS, Context.MODE_PRIVATE)
    val size = prefs.getFloat("size_sp", 24f)
    val color = when (prefs.getString("color", "white")) {
        "yellow" -> Color.Yellow
        "cyan" -> Color.Cyan
        "green" -> Color.Green
        else -> Color.White
    }
    val bg = if (prefs.getString("background", "black") == "black") Color(0x99000000) else null
    return SubStyle(size, color, bg)
}

private fun setSubStyle(context: Context, key: String, value: Any) {
    val prefs = context.getSharedPreferences(SUB_STYLE_PREFS, Context.MODE_PRIVATE)
    val edit = prefs.edit()
    when (value) {
        is Float -> edit.putFloat(key, value)
        is String -> edit.putString(key, value)
    }
    edit.apply()
}

// ---------- Bookmarks (one file's saved positions) ----------

private const val BOOKMARK_PREFS = "playbox_bookmarks"

internal fun bookmarks(context: Context, path: String): List<Long> {
    val raw = context.getSharedPreferences(BOOKMARK_PREFS, Context.MODE_PRIVATE)
        .getStringSet(path, emptySet()) ?: emptySet()
    return raw.mapNotNull { it.toLongOrNull() }.sorted()
}

internal fun addBookmark(context: Context, path: String, ms: Long) {
    val prefs = context.getSharedPreferences(BOOKMARK_PREFS, Context.MODE_PRIVATE)
    val set = prefs.getStringSet(path, emptySet())?.toMutableSet() ?: mutableSetOf()
    set.add(ms.toString())
    prefs.edit().putStringSet(path, set).apply()
}

internal fun removeBookmark(context: Context, path: String, ms: Long) {
    val prefs = context.getSharedPreferences(BOOKMARK_PREFS, Context.MODE_PRIVATE)
    val set = prefs.getStringSet(path, emptySet())?.toMutableSet() ?: mutableSetOf()
    set.remove(ms.toString())
    prefs.edit().putStringSet(path, set).apply()
}

// 2.1.12: GearSheet (the Media3 video player’s settings panel)
// is gone with the Media3 video player. This file now holds
// only the shared helpers the VLC gear still uses (bookmarks,
// subtitle style, time parsing, rotated video size).
