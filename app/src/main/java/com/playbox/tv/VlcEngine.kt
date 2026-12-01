package com.playbox.tv

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.SurfaceView
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import java.io.File
import kotlin.math.roundToInt

// ---------- Patch 7 (LibVLC engine) ----------
// The second engine, for the files Media3 cannot play and for the
// features Media3 has no API for: audio delay, subtitle delay,
// deinterlace, brightness / contrast / saturation, volume above 100%
// and chapters. Patch 1.3.0: LibVLC is now the DEFAULT player — this
// is a VLC-inspired app, so the full VLC video settings must be there
// for every video, not hidden behind an engine switch. Media3 stays
// available through the gear's "Switch to Media3".

/** The engine door (2.0.0 rebuild): Auto / Media3 / VLC, Auto
 * first. Auto means "let Zeph decide" — the routing in engineFor
 * (HDR / unsupported / network protocols go to VLC, everything
 * else to Media3). An explicit MEDIA3 or VLC forces that engine.
 * The default-engine setting is Auto out of the box. */
enum class PlayerEngine { AUTO, MEDIA3, VLC }

// ---------- 1.4.6 Patch D (HDR) ----------
// HDR (HDR10 / HLG / Dolby Vision) files look washed out on
// Media3 — it does no tone mapping. LibVLC tone-maps them, so
// HDR files route to VLC. Detection reads the video track's
// color transfer from the file header (MediaExtractor, no
// decoding): ST2084 (PQ, HDR10 / Dolby Vision) or HLG. The
// result is cached per path, so a file is scanned once. Only
// local files are scanned — URLs and network shares return false
// (no blocking I/O at play time), and any failure returns false
// so playback never breaks because detection did.

/** Pure: true when a MediaFormat color-transfer value means HDR.
 * ST2084 (PQ) is HDR10 / Dolby Vision; HLG is Hybrid Log-Gamma.
 * The values are MediaFormat.COLOR_TRANSFER_ST2084 (7) and
 * COLOR_TRANSFER_HLG (18), written as plain ints so this stays a
 * pure function with no Android dependency. (unit-tested) */
internal fun isHdrTransfer(transfer: Int): Boolean =
    transfer == 7 /* COLOR_TRANSFER_ST2084 */ ||
        transfer == 18 /* COLOR_TRANSFER_HLG */

internal object HdrDetect {
    private val cache = mutableMapOf<String, Boolean>()

    fun isHdr(path: String): Boolean {
        cache[path]?.let { return it }
        val result = detectHdr(path)
        cache[path] = result
        return result
    }

    private fun detectHdr(path: String): Boolean {
        // Only local files — a URL or network share would block on
        // I/O, and MediaExtractor cannot open smb:// or nfs://.
        if (path.contains("://")) return false
        return try {
            val extractor = android.media.MediaExtractor()
            extractor.setDataSource(path)
            var hdr = false
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(android.media.MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/")) continue
                if (format.containsKey(android.media.MediaFormat.KEY_COLOR_TRANSFER)) {
                    val transfer = format.getInteger(android.media.MediaFormat.KEY_COLOR_TRANSFER)
                    if (isHdrTransfer(transfer)) { hdr = true; break }
                }
                // Some HDR files carry static metadata without the
                // transfer tag — treat its presence as HDR too.
                if (format.containsKey(android.media.MediaFormat.KEY_HDR_STATIC_INFO)) {
                    hdr = true; break
                }
            }
            extractor.release()
            hdr
        } catch (_: Exception) {
            false
        }
    }
}

// ---------- 2.0.5 (crash fix) ----------
// 2.0.4 routed 10-bit HEVC (Main 10) files to VLC to fix the
// Media3 seek snap-back. That routing ran BEFORE the user's
// default-engine setting, so a file named "10Bit" went to VLC
// even when the user set Media3 — and Zeph's LibVLC (3.7.8)
// crashes on open for this file on the Jio box, so the movie
// crashed on both engines. The standalone VLC app plays the
// same file, so this is Zeph's LibVLC setup, not the file.
// Removed: 10-bit files now follow the normal rules (default
// engine, Media3 out of the box) and play on Media3 again, as
// in 2.0.3. VLC stays one tap away for files that need it.
// The Media3 seek snap-back on 10-bit is still open — it needs
// a fix that does not force VLC.

/** Which engine plays this item.
 *  1. An explicit override (the gear's "Switch engine", or the
 *     per-file choice on the Details page) wins.
 *  2. FTP/SFTP files always go to VLC — Media3 has no data source
 *     for them (SMB is the exception: the service routes smb://
 *     through jcifs, so SMB follows the normal rules).
 *  3. Formats Media3 cannot play (VideoFilter's likely-unsupported
 *     set) go to VLC.
 *  4. Everything else follows the user's default-engine setting,
 *     which is Media3 out of the box.
 *  1.4.0 (crash fix): the default used to be VLC (Patch 1.3.0) —
 *  and the play crashes the owner hit on his phone began in that
 *  era: a native libvlc death on open, which no Kotlin guard can
 *  catch. Media3 is the default again, as in Batch 1; VLC stays
 *  one tap away for the files and features that need it.
 *  Crash guard (Patch 1.3.2): when the last VLC open killed the
 *  process (vlcAvailable = false) and there is no explicit
 *  override, force Media3 — a VLC crash must never brick playback
 *  twice in a row.
 *  1.4.6 Patch D: HDR files go to VLC — Media3 does no tone
 *  mapping, so HDR10 / HLG / Dolby Vision look washed out on it.
 *  LibVLC tone-maps. The hdr flag comes from HdrDetect (the
 *  file's color transfer); an explicit override still wins, and
 *  the crash guard still forces Media3 when VLC is unavailable.
 *  (unit-tested) */
internal fun engineFor(
    item: VideoItem,
    override: PlayerEngine?,
    vlcAvailable: Boolean = true,
    defaultEngine: PlayerEngine = PlayerEngine.AUTO,
    hdr: Boolean = false
): PlayerEngine {
    // Auto is not an engine — it means "no explicit choice", so it
    // never wins as an override and never forces Media3 in the
    // crash guard.
    if (!vlcAvailable && (override == null || override == PlayerEngine.AUTO)) return PlayerEngine.MEDIA3
    if (override != null && override != PlayerEngine.AUTO) return override
    val path = item.path.lowercase()
    if (path.startsWith("ftp://") || path.startsWith("sftp://")) return PlayerEngine.VLC
    // 1.4.3 Patch A: RTSP / RTMP streams only play on LibVLC —
    // Media3 has no data source for them.
    if (path.startsWith("rtsp://") || path.startsWith("rtmp://")) return PlayerEngine.VLC
    // 1.4.5 Patch C: NFS shares only play on LibVLC — Media3 has
    // no NFS data source. libvlc has NFS built in.
    if (path.startsWith("nfs://")) return PlayerEngine.VLC
    if (item.likelyUnsupported) return PlayerEngine.VLC
    // 1.4.6 Patch D: HDR goes to VLC for tone mapping.
    if (hdr) return PlayerEngine.VLC
    // Auto resolves to Media3 here — the rules above already sent
    // everything VLC-only to VLC.
    return if (defaultEngine == PlayerEngine.AUTO) PlayerEngine.MEDIA3 else defaultEngine
}

/** The user's default engine (Settings → Playback → Player).
 * Stored as a plain string so a bad value can never crash a read.
 * Auto is the default (the design's engine door is Auto first). */
internal fun defaultEnginePref(context: Context): PlayerEngine =
    when (context.getSharedPreferences("playbox_settings", Context.MODE_PRIVATE)
        .getString("default_engine", "auto")) {
        "vlc" -> PlayerEngine.VLC
        "media3" -> PlayerEngine.MEDIA3
        else -> PlayerEngine.AUTO
    }

internal fun saveDefaultEnginePref(context: Context, engine: PlayerEngine) {
    context.getSharedPreferences("playbox_settings", Context.MODE_PRIVATE).edit()
        .putString(
            "default_engine",
            when (engine) {
                PlayerEngine.VLC -> "vlc"
                PlayerEngine.MEDIA3 -> "media3"
                PlayerEngine.AUTO -> "auto"
            }
        ).apply()
}

/** HW decoding mode — Zeph's VLC decoding setting, the same
 * lever the VLC app has (Full / Decode / Off). 2.1.3 redefines
 * the modes from the VLC comparison and changes the default
 * back to "full":
 * - "full": the official VLC app's DEFAULT (AUTOMATIC) — no
 *   forced options; libvlc probes avcodec with hwaccel. This
 *   is the setup that plays Avengers on the box. DEFAULT.
 * - "decode": HW decode with the standalone mediacodec_ndk
 *   module, direct rendering OFF. The step-down rung below
 *   Full — hardware speed, frames take the safe path.
 * - "off": software decoding (VLC app's SW). Slowest, but proves
 *   the cause and still seeks like VLC — seeking was never the
 *   decoder's job. The fallback if "decode" still crashes.
 * The Home chip's selected state is hwDec != "off" — it is a
 * decoder setting, NOT the engine (VLC hardware-decodes too).
 * The segmented control that changes it lands in Patch 8's
 * Settings rebuild. */
internal fun hwDecPref(context: Context): String =
    context.getSharedPreferences("playbox_settings", Context.MODE_PRIVATE)
        .getString("hw_dec", "full") ?: "full"

internal fun saveHwDecPref(context: Context, mode: String) {
    context.getSharedPreferences("playbox_settings", Context.MODE_PRIVATE).edit()
        .putString("hw_dec", mode).apply()
}

// ---------- 1.4.0: per-file engine choice (Details page) ----------
// Stored like the track choices: the file keeps its player, so a
// file that only plays right on VLC never has to be re-chosen.

private const val ENGINE_PREFS = "playbox_engine_choice"

internal fun chosenEngine(context: Context, path: String): PlayerEngine? =
    when (context.getSharedPreferences(ENGINE_PREFS, Context.MODE_PRIVATE).getString(path, null)) {
        "vlc" -> PlayerEngine.VLC
        "media3" -> PlayerEngine.MEDIA3
        else -> null
    }

internal fun chooseEngine(context: Context, path: String, engine: PlayerEngine?) {
    val edit = context.getSharedPreferences(ENGINE_PREFS, Context.MODE_PRIVATE).edit()
    when (engine) {
        null, PlayerEngine.AUTO -> edit.remove(path)
        PlayerEngine.VLC -> edit.putString(path, "vlc")
        PlayerEngine.MEDIA3 -> edit.putString(path, "media3")
    }
    edit.apply()
}

// ---------- Patch 1.3.2 (crash guard) ----------
// A one-bit marker in its own prefs file. It is set the moment a VLC
// player starts and cleared the moment VLC reports Playing. If the
// process dies in between (a native libvlc crash), the marker is
// still set on the next cold start — MainActivity reads it and forces
// Media3. The marker is a plain boolean, so the read is cheap and
// the logic is the same on 4KB and 16KB devices.

private const val VLC_GUARD_PREFS = "playbox_vlc_guard"
private const val VLC_ATTEMPT_KEY = "vlc_attempt"
private const val VLC_ATTEMPT_PATH_KEY = "vlc_attempt_path"
private const val VLC_ATTEMPT_MODE_KEY = "vlc_attempt_mode"
private const val VLC_ATTEMPT_FULL_PATH_KEY = "vlc_attempt_full_path"

// ---------- 2.0.10: per-file decoding mode (review C2) ----------
// A file that died on VLC in a hardware mode (Decode/Full) is
// remembered, so the next time it is opened on VLC it uses Off
// (software) automatically — the mode that has no MediaCodec to
// crash on. The user can change the global mode in Settings;
// the per-file Off only wins for the file that proved it needs
// it. Stored like the per-file engine choice.
private const val HWDEC_PREFS = "playbox_hwdec_choice"

internal fun chosenHwDec(context: Context, path: String): String? =
    context.getSharedPreferences(HWDEC_PREFS, Context.MODE_PRIVATE).getString(path, null)

internal fun chooseHwDec(context: Context, path: String, mode: String?) {
    val edit = context.getSharedPreferences(HWDEC_PREFS, Context.MODE_PRIVATE).edit()
    if (mode == null) edit.remove(path) else edit.putString(path, mode)
    edit.apply()
}

/** 2.1.4: when the user deliberately switches a file TO VLC, a stale
 * "off" pin left by the old (pre-2.1.3) crash recovery must not keep
 * the file in software mode — the pin was the recovery's, not a
 * choice, and there was no UI to remove it. Only clears an "off"
 * pin; a "decode" pin (a real step-down) is left alone. Call only
 * from a genuine user switch to VLC, never from an open. */
internal fun clearStaleOffPinOnVlcSwitch(context: Context, path: String) {
    if (chosenHwDec(context, path) == "off") chooseHwDec(context, path, null)
}

/** 2.1.4 (one-time): the pre-2.1.3 crash recovery pinned a dead file
 * to engine Media3 AND hwDec "off", and there was no UI to remove
 * that pin — so a file could never reach the fixed VLC Full mode
 * again, and switching its engine to VLC still played it in
 * software mode. This migration clears the "off" pin on every file
 * whose engine pin is Media3 (the old recovery's signature), so the
 * global mode (now "full") applies when the file next plays on VLC.
 * It runs once (flag in playbox_settings) so pins the 2.1.3 ladder
 * sets later are never touched. The engine pin is left alone — the
 * file stays on Media3 until the user switches it. */
internal fun migrateStaleHwDecPins(context: Context) {
    val prefs = context.getSharedPreferences("playbox_settings", Context.MODE_PRIVATE)
    if (prefs.getBoolean("hwdec_pins_migrated_214", false)) return
    val hwdec = context.getSharedPreferences(HWDEC_PREFS, Context.MODE_PRIVATE)
    val engine = context.getSharedPreferences(ENGINE_PREFS, Context.MODE_PRIVATE)
    val edit = hwdec.edit()
    var changed = false
    hwdec.all.forEach { (path, mode) ->
        if (mode == "off" && engine.getString(path, null) == "media3") {
            edit.remove(path)
            changed = true
        }
    }
    if (changed) edit.apply()
    prefs.edit().putBoolean("hwdec_pins_migrated_214", true).apply()
}

/** The VLC player is starting — record the attempt.
 * 1.4.0: commit(), not apply(). The marker's whole job is to
 * survive the process dying; apply() only queues the disk write,
 * and a native death in the next frame can take the queued write
 * with it — the guard then never fires and the crash loops. The
 * marker is written once per play, so the synchronous cost is
 * nothing. MainActivity also marks BEFORE the engine is created
 * (the 1.3.2 marker was only written in a later setup step, so a
 * death during creation left no marker at all).
 * 2.0.9 (review C1): also record WHAT was playing — the file
 * name and the decoding mode — so a VLC death names its suspect
 * instead of just "VLC crashed." The name (not the full path)
 * keeps the crash note readable.
 * 2.0.10: also store the FULL path, so the crash gate can pin
 * the dead file to Media3 and to Off decoding — the name alone
 * cannot identify the file to pin. */
internal fun markVlcAttempt(context: Context, path: String? = null, mode: String? = null) {
    context.getSharedPreferences(VLC_GUARD_PREFS, Context.MODE_PRIVATE)
        .edit().putBoolean(VLC_ATTEMPT_KEY, true)
        .putString(VLC_ATTEMPT_PATH_KEY, path?.substringAfterLast('/'))
        .putString(VLC_ATTEMPT_MODE_KEY, mode)
        .putString(VLC_ATTEMPT_FULL_PATH_KEY, path).commit()
}

/** VLC reported Playing — the attempt survived, clear the marker. */
internal fun clearVlcAttempt(context: Context) {
    context.getSharedPreferences(VLC_GUARD_PREFS, Context.MODE_PRIVATE)
        .edit().putBoolean(VLC_ATTEMPT_KEY, false).commit()
}

/** True when a previous VLC attempt never reached Playing — the
 * process died while VLC was starting. */
internal fun hasStaleVlcAttempt(context: Context): Boolean =
    context.getSharedPreferences(VLC_GUARD_PREFS, Context.MODE_PRIVATE)
        .getBoolean(VLC_ATTEMPT_KEY, false)

/** 2.0.9 (review C1): the file name + decoding mode recorded by
 * the last VLC attempt — the suspect when the guard fires.
 * Returns (fileName, mode), either of which may be null. */
internal fun lastVlcAttempt(context: Context): Pair<String?, String?> {
    val prefs = context.getSharedPreferences(VLC_GUARD_PREFS, Context.MODE_PRIVATE)
    return prefs.getString(VLC_ATTEMPT_PATH_KEY, null) to
        prefs.getString(VLC_ATTEMPT_MODE_KEY, null)
}

/** 2.0.10: the FULL path of the last VLC attempt — the file the
 * crash gate pins to Media3 and to Off decoding. Null when no
 * attempt was recorded. */
internal fun lastVlcAttemptPath(context: Context): String? =
    context.getSharedPreferences(VLC_GUARD_PREFS, Context.MODE_PRIVATE)
        .getString(VLC_ATTEMPT_FULL_PATH_KEY, null)

/** Aspect modes map to VLC's scale types. Zoom is best-fit at 1.25x —
 * VLC has no crop-zoom of its own. Stretch fills (distorts);
 * 16:9 / 4:3 use VLC's own ratio scale types. (unit-tested) */
internal fun vlcScaleType(mode: AspectMode): MediaPlayer.ScaleType = when (mode) {
    AspectMode.FIT -> MediaPlayer.ScaleType.SURFACE_BEST_FIT
    AspectMode.FILL -> MediaPlayer.ScaleType.SURFACE_FILL
    AspectMode.ZOOM -> MediaPlayer.ScaleType.SURFACE_BEST_FIT
    AspectMode.STRETCH -> MediaPlayer.ScaleType.SURFACE_FILL
    AspectMode.RATIO_16_9 -> MediaPlayer.ScaleType.SURFACE_16_9
    AspectMode.RATIO_4_3 -> MediaPlayer.ScaleType.SURFACE_4_3
}

/** The extra scale for Zoom (1.25x); 1x for the other modes.
 * (unit-tested) */
internal fun vlcZoomScale(mode: AspectMode): Float = if (mode == AspectMode.ZOOM) 1.25f else 1f

/** Delays are milliseconds in the UI, microseconds in libvlc. */
internal fun vlcDelayUs(delayMs: Long): Long = delayMs * 1000L
internal fun vlcDelayMs(delayUs: Long): Long = delayUs / 1000L

/** VLC volume is 0–200 (100 = the file's own level). (unit-tested) */
internal fun clampVlcVolume(volume: Int): Int = volume.coerceIn(0, 200)

/** LibVLC options for the adjust filter (brightness / contrast /
 * saturation). Only when a value is off its default, so the filter
 * costs nothing when it is not used. (unit-tested) */
internal fun adjustOptions(brightness: Float, contrast: Float, saturation: Float): List<String> {
    if (brightness == 1f && contrast == 1f && saturation == 1f) return emptyList()
    return listOf(
        "--video-filter=adjust",
        "--brightness=$brightness",
        "--contrast=$contrast",
        "--saturation=$saturation"
    )
}

/** LibVLC global options from the HW decoding setting. 2.0.6 —
 * the hwDec pref was stored and shown as a Home chip but NEVER
 * passed to LibVLC, so VLC ran on whatever libvlc chose by
 * default. 2.0.8 makes it a real three-mode setting (see
 * hwDecPref): "full" is the official VLC app's default (no
 * forced options — libvlc probes avcodec with hwaccel),
 * "decode" is HW with the standalone mediacodec_ndk module and
 * direct rendering OFF, "off" is software. Combined with the
 * ":codec=" media option in play(), this is the VLC fix for the
 * 10-bit crash — VLC working IS the goal, not routing to Media3.
 * "--no-mediacodec-dr": direct rendering (frames straight to the
 * surface) is the likeliest crash point — the Amlogic 10-bit
 * decoder hands back formats the surface pipeline chokes on, and
 * Media3 survives the same chip because ExoPlayer's MediaCodec
 * path is more defensive. HW still decodes; frames just stop
 * going straight to the surface.
 * 2.1.0 (review C2, finished): the mode is a PARAMETER, not a
 * fresh read of the global pref — a file with a per-file pin
 * (chosenHwDec) must build its LibVLC with the PINNED mode's
 * options. The default keeps the old behaviour for callers
 * that have no per-file mode. */
internal fun libVlcOptions(context: Context, mode: String = hwDecPref(context)): List<String> {
    val options = when (mode) {
        // 2.1.3 (VLC comparison): Full is the official VLC app's
        // DEFAULT (AUTOMATIC) — no forced HW options at all. The
        // official app sets no --avcodec-hw, no --mediacodec-dr
        // and no :codec: in its default mode; libvlc probes
        // avcodec (capability 70) with avcodec-hw "any" (FFmpeg's
        // mediacodec hwaccel). Zeph's old Full forced the
        // standalone mediacodec_ndk module first and turned
        // direct rendering on — the path that dies natively on
        // this box's 10-bit HEVC. Full now lets libvlc choose,
        // exactly like the app that plays the file.
        "full" -> emptyList()
        "off" -> listOf("--avcodec-hw=none")
        else -> listOf("--avcodec-hw=mediacodec", "--no-mediacodec-dr")
    }.toMutableList()
    // 2.1.0 (audit N28): audio passthrough. "--spdif" is libvlc's
    // core audio option (libvlc-module.c: add_bool "spdif",
    // "Force S/PDIF support") — with it, the audio output keeps
    // an encoded Dolby / DTS stream encoded and hands it to the
    // device output for the receiver to decode, instead of
    // decoding and downmixing it in the player. Read from the
    // Settings pref at engine construction, like the decoding
    // mode above. Scope, stated plainly: this switch controls
    // the VLC engine. Media3 has no equivalent app-level lever
    // in media3 1.11 — its DefaultAudioSink passes an encoded
    // stream through whenever the connected TV / receiver
    // reports support and decodes otherwise, regardless of this
    // switch (the one override, DefaultAudioSink's static
    // capabilities, is deprecated and ignored for a
    // context-built sink), so there is nothing honest to wire
    // on that side.
    if (isPassthroughOn(context)) options += "--spdif"
    // 2.1.0 (audit N29): replay gain. "audio-replay-gain-mode"
    // is libvlc's core audio option (libvlc-module.c:
    // add_string "audio-replay-gain-mode", values none / track /
    // album) — in track mode the audio output applies each
    // file's stored ReplayGain tag gain, so a loud rip and a
    // quiet rip play at a matched loudness. Read from the
    // Settings pref at engine construction. Scope, stated
    // plainly: VLC only — Media3 (media3 1.11) has no
    // replay-gain facility at all, so there is no consumer to
    // wire on that side; the switch does not affect it.
    if (isReplayGainOn(context)) options += "--audio-replay-gain-mode=track"
    return options
}

/** Subtitle style as LibVLC media options, from the same
 * playbox_sub_style prefs the Settings screen and the Media3
 * player read — so the Subtitle Size / Colour / Background buttons
 * work on VLC too. VLC draws subtitles itself on the video surface,
 * so without these the Settings buttons did nothing on VLC (the
 * engine for HDR files, for files Media3 cannot play, and for any
 * file the user switched to VLC). The freetype options are the ones
 * the official VLC Android app uses (VLCOptions): rel-fontsize
 * (default 16), color as a DECIMAL integer (hex does not work),
 * background-opacity 128 for a black box, 0 for none. They are
 * media options (":" prefix), so they are read fresh on every
 * play() — a style changed in Settings applies the next time a
 * video starts. */
internal fun subtitleStyleOptions(context: Context): List<String> {
    val style = subStyle(context)
    // rel-fontsize: M (24sp) stays the default 16; S/L/XL scale
    // proportionally (18→12, 32→21, 40→27).
    val relSize = (style.sizeSp / 24f * 16f).roundToInt().coerceIn(8, 32)
    val color = when (style.color) {
        androidx.compose.ui.graphics.Color.Yellow -> 16776960 // 0xFFFF00
        androidx.compose.ui.graphics.Color.Cyan -> 65535 // 0x00FFFF
        androidx.compose.ui.graphics.Color.Green -> 65280 // 0x00FF00
        else -> 16777215 // 0xFFFFFF white
    }
    val bgOpacity = if (style.background != null) 128 else 0
    return listOf(
        ":freetype-rel-fontsize=$relSize",
        ":freetype-color=$color",
        ":freetype-background-opacity=$bgOpacity",
        ":freetype-background-color=0"
    )
}

// 2.1.3 (VLC comparison): one LibVLC per app session, like the
// official app's VLCInstance singleton. Before this, every play /
// restart / mode change built a brand-new LibVLC from scratch
// (native module loading + config parsing) — the biggest reason
// Zeph felt slow to start next to the official app, which creates
// its LibVLC once. The cache is keyed by the full options list; a
// different options list (mode or brightness change) creates a
// separate instance, and the old one is released when nothing
// holds it. MediaPlayer stays per-engine (cheap); only the
// LibVLC is shared.
private object LibVlcCache {
    private var cached: Pair<List<String>, LibVLC>? = null
    private var refs = 0

    @Synchronized
    fun acquire(context: Context, options: List<String>): LibVLC {
        val current = cached
        if (current != null && current.first == options) {
            refs++
            return current.second
        }
        if (refs == 0) {
            current?.second?.let { runCatching { it.release() } }
        }
        val created = LibVLC(context.applicationContext, options)
        cached = options to created
        refs = 1
        return created
    }

    @Synchronized
    fun release(lib: LibVLC) {
        val current = cached
        if (current != null && current.second === lib) {
            refs = (refs - 1).coerceAtLeast(0)
            // Keep the instance cached for the next engine with
            // the same options — that is the whole point.
        } else {
            runCatching { lib.release() }
        }
    }
}

/** A thin wrapper around one LibVLC + MediaPlayer pair. The events
 * arrive on VLC's own thread, so they are posted to the main thread
 * before the callback runs — Compose state must only change there. */
internal class VlcEngine(
    private val context: Context,
    options: List<String> = emptyList(),
    // 2.1.0 (review C2, finished): the EFFECTIVE decoding mode
    // for this engine (the per-file pin when one exists, else
    // the global setting), captured at construction. play()
    // reads THIS for its ":codec=" choice — before, play() read
    // the global pref fresh, so a file pinned to Off still
    // opened on MediaCodec whenever the global setting was a
    // hardware mode. Defaults to the global pref so other
    // construction sites keep the old behaviour.
    private val hwDecMode: String = hwDecPref(context),
    private val onEvent: (Int) -> Unit = {}
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val libVlc: LibVLC = LibVlcCache.acquire(context.applicationContext, options)
    val player: MediaPlayer = MediaPlayer(libVlc).apply {
        setEventListener { event -> mainHandler.post { onEvent(event.type) } }
    }

    // M5 (2.0.1): VLC audio focus. Media3 requests focus
    // (PlaybackService handleAudioFocus), but the VLC path had
    // none — another app starting audio played OVER VLC at full
    // volume, and VLC kept playing over other apps. Request
    // focus on play; pause on loss, duck on transient-can-duck,
    // resume/restore on gain. (minSdk 26, so AudioFocusRequest
    // is available.)
    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var wasPlayingBeforeFocusLoss = false
    private var volumeBeforeDuck: Int? = null
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                wasPlayingBeforeFocusLoss = player.isPlaying
                runCatching { player.pause() }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                wasPlayingBeforeFocusLoss = player.isPlaying
                runCatching { player.pause() }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (volumeBeforeDuck == null) {
                    volumeBeforeDuck = runCatching { player.volume }.getOrNull()
                    runCatching {
                        val v = volumeBeforeDuck ?: 100
                        player.volume = (v * 0.2f).roundToInt().coerceIn(0, 100)
                    }
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                volumeBeforeDuck?.let { v ->
                    runCatching { player.volume = v }
                    volumeBeforeDuck = null
                }
                if (wasPlayingBeforeFocusLoss) {
                    wasPlayingBeforeFocusLoss = false
                    runCatching { player.play() }
                }
            }
        }
    }

    private fun requestAudioFocus() {
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            .setOnAudioFocusChangeListener(focusListener, mainHandler)
            .build()
        focusRequest = req
        runCatching { audioManager.requestAudioFocus(req) }
    }

    private fun abandonAudioFocus() {
        focusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        focusRequest = null
        volumeBeforeDuck = null
        wasPlayingBeforeFocusLoss = false
    }

    fun attach(surfaceView: SurfaceView) {
        player.vlcVout.setVideoView(surfaceView)
        player.vlcVout.attachViews()
    }

    fun detach() {
        runCatching { player.vlcVout.detachViews() }
    }

    /** Play a file path or a URL (http/https/ftp/sftp/smb/nfs/content).
     * Deinterlace and rotation are media options, so they apply from
     * the first frame. Changing either needs a re-play, not a restart. */
    fun play(path: String, deinterlace: Boolean, deinterlaceMode: String, rotation: Int, startAtMs: Long = 0L) {
        val uri = when {
            path.startsWith("http://") || path.startsWith("https://") ||
                path.startsWith("ftp://") || path.startsWith("sftp://") ||
                path.startsWith("smb://") || path.startsWith("nfs://") ||
                path.startsWith("content://") -> Uri.parse(path)
            else -> Uri.fromFile(File(path))
        }
        val media = Media(libVlc, uri)
        // 2.1.3 (VLC comparison) — CORRECTION to the 2.0.10 note
        // that was here: the VLC app does NOT put mediacodec_ndk
        // first in its DEFAULT mode. Its default is AUTOMATIC,
        // which forces nothing — libvlc probes avcodec
        // (capability 70) with avcodec-hw "any" (FFmpeg's
        // mediacodec hwaccel). The app reaches mediacodec_ndk
        // only via Media.setHWDecoderEnabled, in its FULL and
        // DECODING modes. So Zeph's Full now adds NO :codec:
        // option (the official default), Decode keeps the forced
        // mediacodec_ndk list as the step-down rung, and Off
        // forces software avcodec.
        // 2.1.0: hwDecMode (the effective mode stored at
        // construction), NOT a fresh hwDecPref read — see the
        // constructor note. A per-file Off pin now really does
        // force the software decoder for this file.
        if (hwDecMode == "off") {
            media.addOption(":codec=avcodec")
        } else if (hwDecMode == "decode") {
            media.addOption(":codec=mediacodec_ndk,mediacodec_jni,mediacodec,avcodec")
        }
        // "full": no :codec: option — libvlc probes, like the
        // official VLC app's default.
        // 2.1.4 (VLC comparison): resume the official VLC way —
        // bake the saved position into the media BEFORE playback
        // starts (:start-time, in seconds), so the first frame IS
        // the resume point. Zeph used to resume with a post-play
        // setTime, retried 3 times — a seek that can be dropped
        // when the input is slow (software mode) or the player is
        // not ready. The post-play pendingSeekMs retry stays as
        // the fallback for a restart that replays without a fresh
        // start time.
        if (startAtMs > 0L) {
            media.addOption(":start-time=${startAtMs / 1000L}")
        }
        if (deinterlace) {
            media.addOption(":deinterlace=1")
            media.addOption(":deinterlace-mode=$deinterlaceMode")
        }
        if (rotation != 0) {
            // 2.1.0 (audit N37): the gear passes DEGREES (0 / 90 /
            // 180 / 270), but libVLC's transform-type is an ENUM —
            // 0 = 0°, 1 = 90°, 2 = 180°, 3 = 270°. Writing the
            // degrees raw set an out-of-range value, so choosing a
            // rotation never actually rotated. Map degrees to the
            // enum here, and only add the filter when the mapped
            // value is a real rotation.
            val transformType = when (rotation) {
                90 -> 1
                180 -> 2
                270 -> 3
                else -> 0
            }
            if (transformType != 0) {
                media.addOption(":video-filter=transform")
                media.addOption(":transform-type=$transformType")
            }
        }
        // Subtitle style (Size / Colour / Background) — read fresh
        // on every play, so a style changed in Settings applies to
        // the next video without recreating the engine.
        subtitleStyleOptions(context).forEach { media.addOption(it) }
        player.media = media
        media.release()
        // M5: request audio focus before starting, so other apps
        // duck/pause instead of playing over VLC.
        requestAudioFocus()
        player.play()
    }

    fun release() {
        abandonAudioFocus()
        runCatching { player.stop() }
        runCatching { player.release() }
        LibVlcCache.release(libVlc)
    }
}
