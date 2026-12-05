package com.playbox.tv

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---------- Patch 7 (LibVLC engine) ----------
// The second engine, for the files Media3 cannot play and for the
// features Media3 has no API for: audio delay, subtitle delay,
// deinterlace, brightness / contrast / saturation, volume above 100%
// and chapters. Patch 1.3.0: LibVLC is now the DEFAULT player — this
// is a VLC-inspired app, so the full VLC video settings must be there
// for every video, not hidden behind an engine switch. Media3 stays
// available through the gear's "Switch to Media3".

// ---------- 2.1.11 (persistent VLC init diagnostics) ----------
// CrashLog is a playback breadcrumb: beginAttempt() deliberately
// wipes its trail when a play starts, so it can never show whether
// the app-start preload loaded the libraries. This record is the
// persistent counterpart, in its own prefs file, written with
// commit() BEFORE each native call — so a native death leaves the
// last completed stage intact. The crash gate reads it (see
// MainActivity + CrashNoteScreen). A native death cannot be caught,
// so a RUNNING record with no error IS the evidence: the process
// died inside the named stage, on the named thread.
internal data class VlcInitSnapshot(
    val runId: String,
    val status: String,
    val stage: String,
    val thread: String,
    val threadId: Long,
    val engineCreated: Boolean,
    val error: String?,
    val updatedAt: Long
)

internal object VlcInitDiagnostics {
    private const val PREFS = "vlc_init_diagnostics"
    private const val RUN_ID = "run_id"
    private const val STATUS = "status"
    private const val STAGE = "stage"
    private const val THREAD = "thread"
    private const val THREAD_ID = "thread_id"
    private const val ENGINE_CREATED = "engine_created"
    private const val ERROR = "error"
    private const val UPDATED_AT = "updated_at"
    private const val PREVIOUS_PREFIX = "previous_"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun threadName(): String = Thread.currentThread().name
    private fun threadId(): Long = Thread.currentThread().id

    /** Start a new init run. The current record is first copied to
     * the previous_ keys, so a new preload cannot overwrite the
     * evidence of the run that crashed (MainActivity starts a new
     * preload before the crash gate reads the record). */
    @Synchronized
    fun begin(context: Context) {
        val p = prefs(context)
        val cur = p.getString(RUN_ID, null)
        val edit = p.edit()
        if (cur != null) {
            edit.putString(PREVIOUS_PREFIX + RUN_ID, cur)
            edit.putString(PREVIOUS_PREFIX + STATUS, p.getString(STATUS, ""))
            edit.putString(PREVIOUS_PREFIX + STAGE, p.getString(STAGE, ""))
            edit.putString(PREVIOUS_PREFIX + THREAD, p.getString(THREAD, ""))
            edit.putLong(PREVIOUS_PREFIX + THREAD_ID, p.getLong(THREAD_ID, 0L))
            edit.putBoolean(PREVIOUS_PREFIX + ENGINE_CREATED, p.getBoolean(ENGINE_CREATED, false))
            edit.putString(PREVIOUS_PREFIX + ERROR, p.getString(ERROR, null))
            edit.putLong(PREVIOUS_PREFIX + UPDATED_AT, p.getLong(UPDATED_AT, 0L))
        }
        edit.putString(RUN_ID, UUID.randomUUID().toString())
            .putString(STATUS, "RUNNING")
            .putString(STAGE, "started")
            .putString(THREAD, threadName())
            .putLong(THREAD_ID, threadId())
            .putBoolean(ENGINE_CREATED, false)
            .remove(ERROR)
            .putLong(UPDATED_AT, System.currentTimeMillis())
            .commit()
    }

    /** Record a stage, and re-assert RUNNING — so a native death
     * during a later, non-default configuration does not leave a
     * stale READY/FAILED status on the record. */
    @Synchronized
    fun step(context: Context, stage: String) {
        prefs(context).edit()
            .putString(STATUS, "RUNNING")
            .putString(STAGE, stage)
            .putString(THREAD, threadName())
            .putLong(THREAD_ID, threadId())
            .putLong(UPDATED_AT, System.currentTimeMillis())
            .commit()
    }

    @Synchronized
    fun engineCreated(context: Context) {
        prefs(context).edit()
            .putBoolean(ENGINE_CREATED, true)
            .putString(STAGE, "LibVLC construction completed")
            .putString(THREAD, threadName())
            .putLong(THREAD_ID, threadId())
            .putLong(UPDATED_AT, System.currentTimeMillis())
            .commit()
    }

    /** A Java-visible failure only. A native death cannot run this
     * — that is why step() is persisted before each native call. */
    @Synchronized
    fun failed(context: Context, error: Throwable) {
        prefs(context).edit()
            .putString(STATUS, "FAILED")
            .putString(STAGE, "Java exception")
            .putString(ERROR, "${error.javaClass.name}: ${error.message}")
            .putString(THREAD, threadName())
            .putLong(THREAD_ID, threadId())
            .putLong(UPDATED_AT, System.currentTimeMillis())
            .commit()
    }

    @Synchronized
    fun ready(context: Context) {
        prefs(context).edit()
            .putString(STATUS, "READY")
            .putString(STAGE, "VLC runtime ready")
            .putString(THREAD, threadName())
            .putLong(THREAD_ID, threadId())
            .putLong(UPDATED_AT, System.currentTimeMillis())
            .commit()
    }

    /** Read the current record, or the previous run's record when
     * previous is true. Null when no run has ever been recorded. */
    fun snapshot(context: Context, previous: Boolean = false): VlcInitSnapshot? {
        val p = prefs(context)
        val prefix = if (previous) PREVIOUS_PREFIX else ""
        val runId = p.getString(prefix + RUN_ID, null) ?: return null
        return VlcInitSnapshot(
            runId = runId,
            status = p.getString(prefix + STATUS, "") ?: "",
            stage = p.getString(prefix + STAGE, "") ?: "",
            thread = p.getString(prefix + THREAD, "") ?: "",
            threadId = p.getLong(prefix + THREAD_ID, 0L),
            engineCreated = p.getBoolean(prefix + ENGINE_CREATED, false),
            error = p.getString(prefix + ERROR, null),
            updatedAt = p.getLong(prefix + UPDATED_AT, 0L)
        )
    }
}

/** The engine choice: Auto / Media3 / VLC. Auto means "let Zeph
 * decide" — the routing in engineFor (HDR / unsupported / network
 * protocols go to VLC, everything else to Media3). An explicit
 * MEDIA3 or VLC forces that engine.
 * 2.1.12: this now only routes AUDIO — video is forced to VLC in
 * MainActivity, and the engine door / default-engine setting are
 * gone. Audio defaults to Auto (Media3) unless it needs VLC. */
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
// 2.1.10 (preload test): the app-start preload's own markers,
 // separate from the per-play attempt above. The attempt flag is
 // set when the preload starts and cleared when it finishes; a
 // native death mid-load leaves it set. The crashed flag is set
 // the first time a stale attempt is seen, so the crash gate can
 // show the preload death once (Continue clears it). The
 // disabled flag is set at the same moment and is never cleared
 // in this build, so a preload crash can never loop the app on
 // open. Three flags because one flag cannot be both "show the
 // gate once" and "never run the preload again".
private const val PRELOAD_ATTEMPT_KEY = "preload_attempt"
private const val PRELOAD_CRASHED_KEY = "preload_crashed"
private const val PRELOAD_DISABLED_KEY = "preload_disabled"

// 2.1.12 (one-time): VLC is the only video engine now, so a stale
// preload-disabled flag from the 2.1.10 crash would block EVERY
// video play — the player skips VLC whenever the preload is off,
// and there is no Media3 video player left to fall back to. Clear
// the disabled / crashed / attempt flags once (flag in
// playbox_settings), so the preload runs fresh on the first 2.1.12
// open and VLC is actually attempted. If the preload crashes again
// in 2.1.12, the flags are set again by the normal crash path —
// this reset never re-arms a preload that died in THIS version.
private fun resetPreloadDisabledOnce(context: Context) {
    val prefs = context.getSharedPreferences("playbox_settings", Context.MODE_PRIVATE)
    if (prefs.getBoolean("preload_reset_2112", false)) return
    context.getSharedPreferences(VLC_GUARD_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putBoolean(PRELOAD_DISABLED_KEY, false)
        .putBoolean(PRELOAD_CRASHED_KEY, false)
        .putBoolean(PRELOAD_ATTEMPT_KEY, false)
        .commit()
    // 2.1.12: the default-engine setting is gone (video is VLC-only),
    // but a stale "vlc" value would still route AUDIO to VLC through
    // engineFor — reset it to Auto so music stays on Media3.
    prefs.edit().putString("default_engine", "auto").apply()
    prefs.edit().putBoolean("preload_reset_2112", true).apply()
}

// 2.1.11: the preload runs once per process. onCreate can run
// again in the same process (activity recreation) — without this
// guard a second thread would warm a second LibVLC.
@Volatile
private var preloadStarted = false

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

/** 2.1.10 (preload test): true when a previous app-start
 * preload never finished — the process died while the VLC
 * libraries were loading. Read only by preloadVlcLibraries
 * itself, to detect the crash; the gate reads
 * hasPreloadCrashed below, never this — this flag is set
 * again by every launch's own preload, so the gate would
 * show on every launch if it read it. */
internal fun hasStalePreloadAttempt(context: Context): Boolean =
    context.getSharedPreferences(VLC_GUARD_PREFS, Context.MODE_PRIVATE)
        .getBoolean(PRELOAD_ATTEMPT_KEY, false)

/** 2.1.10: true when a preload crash was detected at the
 * start of this launch — the gate's trigger. Set only in
 * preloadVlcLibraries when it finds a stale attempt, and
 * cleared by the gate's Continue. */
internal fun hasPreloadCrashed(context: Context): Boolean =
    context.getSharedPreferences(VLC_GUARD_PREFS, Context.MODE_PRIVATE)
        .getBoolean(PRELOAD_CRASHED_KEY, false)

/** 2.1.10: true once a preload crash has disabled the
 * preload for good in this build, so the app can still open. */
internal fun isPreloadDisabled(context: Context): Boolean =
    context.getSharedPreferences(VLC_GUARD_PREFS, Context.MODE_PRIVATE)
        .getBoolean(PRELOAD_DISABLED_KEY, false)

/** 2.1.10: clear the preload attempt marker — called from
 * the crash gate's Continue, so the gate shows the preload
 * death once and never again. The disabled flag above is
 * left set, so clearing the marker never re-arms a preload
 * that already killed the process once. */
internal fun clearPreloadAttempt(context: Context) {
    context.getSharedPreferences(VLC_GUARD_PREFS, Context.MODE_PRIVATE)
        .edit().putBoolean(PRELOAD_ATTEMPT_KEY, false).commit()
}

/** 2.1.10: clear the preload-crashed flag — called from
 * the crash gate's Continue, with clearPreloadAttempt. */
internal fun clearPreloadCrashed(context: Context) {
    context.getSharedPreferences(VLC_GUARD_PREFS, Context.MODE_PRIVATE)
        .edit().putBoolean(PRELOAD_CRASHED_KEY, false).commit()
}

/** 2.1.10 (preload test): load the VLC native libraries at
 * app start, on a background thread, the way the standalone
 * Load Test app does it — early, before the media service,
 * the DLNA receiver or the library scan have run. Zeph is
 * the only loader that waits until the user taps Play (main
 * thread, late) and dies on the first load; every early
 * loader works. Returns at once; the load runs on a thread
 * named vlc-preload. The attempt marker is set here, on the
 * calling thread, BEFORE the thread starts, so a death at
 * any point after this leaves the marker set. If the process
 * dies mid-load, the next launch disables the preload (no
 * crash loop on open) and the trail names the step that
 * died. If all four load, the player screen's own pre-load
 * is a no-op and VLC should open. A Java failure is
 * recorded and the marker cleared, so the next launch
 * retries — only a native death leaves the marker set.
 * Steps append to the trail (never beginAttempt): the trail
 * may still hold a play crash the gate hasn't shown yet,
 * and the play attempt drops the trail when it starts. */
/** The LibVLC options the app-start preload warms: the global
 * decoding mode plus the current picture adjustments (the same
 * "playbox_vlc" prefs the player screen reads). A file with a
 * per-file mode or different adjustments gets its own instance
 * on IO when the player screen asks for it. */
internal fun defaultVlcOptions(context: Context): List<String> {
    val p = context.applicationContext.getSharedPreferences("playbox_vlc", Context.MODE_PRIVATE)
    return libVlcOptions(context) + adjustOptions(
        p.getFloat("brightness", 1f),
        p.getFloat("contrast", 1f),
        p.getFloat("saturation", 1f)
    )
}

/** 2.1.11: construct the default LibVLC at app start, on a
 * background thread, the way the standalone Load Test app does
 * it — early, before the media service, the DLNA receiver or
 * the library scan have run. The player screen reuses that
 * instance instead of building its own on the main thread.
 * Every stage is recorded in VlcInitDiagnostics (persistent,
 * commit() before each native call) as well as the CrashLog
 * trail, so a native death leaves the last completed stage.
 * Returns at once; the load runs on a thread named vlc-preload.
 * The attempt marker is set here, on the calling thread, BEFORE
 * the thread starts, so a death at any point after this leaves
 * the marker set. If the process dies mid-load, the next launch
 * disables the preload (no crash loop on open) and the gate
 * names the stage that died. If the default LibVLC is built,
 * the player screen's own load is a cache hit.
 * A Java failure is recorded (VlcInitDiagnostics.failed) and
 * the preload is disabled, so a library that will not load or
 * a LibVLC that will not construct does not retry on every
 * launch. Only a native death leaves the marker set. */
internal fun preloadVlcLibraries(context: Context) {
    val app = context.applicationContext
    // 2.1.12: clear a stale disabled flag from an older crash
    // (2.1.10) once, before the check below — otherwise VLC is
    // never attempted and, with no Media3 video player left,
    // nothing can play at all.
    resetPreloadDisabledOnce(app)
    if (isPreloadDisabled(app)) return
    if (hasStalePreloadAttempt(app)) {
        // The last preload died mid-load. Record the crash
        // (so the gate can show it once), disable the preload
        // (no crash loop), and leave the attempt marker set
        // until Continue clears it. The VlcInitDiagnostics
        // record is NOT touched here — it is the evidence of
        // the run that died, and overwriting it would destroy
        // the stage it died on.
        app.getSharedPreferences(VLC_GUARD_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(PRELOAD_CRASHED_KEY, true)
            .putBoolean(PRELOAD_DISABLED_KEY, true)
            .commit()
        CrashLog.step(app, "preload: skipped (last attempt crashed)")
        return
    }
    if (preloadStarted) return
    preloadStarted = true
    app.getSharedPreferences(VLC_GUARD_PREFS, Context.MODE_PRIVATE)
        .edit().putBoolean(PRELOAD_ATTEMPT_KEY, true).commit()
    Thread({
        runCatching {
            VlcInitDiagnostics.begin(app)
            VlcInitDiagnostics.step(app, "preload started")
            CrashLog.step(app, "preload: starting")
            // The Load Test loads the Compose graphics library
            // first, then the three VLC libraries, in this
            // order — mirror it exactly.
            // 2.1.13: remember which libraries failed. LibVLC
            // construction needs all four (above all vlcjni,
            // whose JNI methods are the LibVLC binding) — in
            // 2.1.12 vlcjni failed with JNI_ERR and the preload
            // went ahead and constructed LibVLC anyway, which
            // killed the process natively. A failed library
            // must stop the preload here, so the failure is
            // recorded and Play shows the error screen instead
            // of the app dying on open.
            val failedLibs = mutableListOf<String>()
            for (lib in listOf("androidx.graphics.path", "c++_shared", "vlc", "vlcjni")) {
                VlcInitDiagnostics.step(app, "load $lib")
                runCatching { System.loadLibrary(lib) }
                    .onSuccess {
                        VlcInitDiagnostics.step(app, "loaded $lib")
                        CrashLog.step(app, "preload: loaded $lib")
                    }
                    .onFailure { e ->
                        failedLibs += lib
                        VlcInitDiagnostics.step(app, "load failed $lib")
                        CrashLog.step(app, "preload: load failed $lib: ${(e.message ?: e.toString()).take(200)}")
                    }
            }
            if (failedLibs.isNotEmpty()) {
                throw IllegalStateException("VLC library failed to load: ${failedLibs.joinToString()}")
            }
            // 2.1.11: construct the default LibVLC here, on this
            // thread. A native death inside it leaves the
            // RUNNING record at "LibVLC construction started";
            // a Java failure is caught below.
            LibVlcCache.warm(app, defaultVlcOptions(app))
            VlcInitDiagnostics.ready(app)
            CrashLog.step(app, "preload: done")
            clearPreloadAttempt(app)
        }.onFailure { e ->
            // A Java failure in the preload (a library that will
            // not load, a LibVLC that will not construct). Record
            // it, disable automatic VLC init so it does not retry
            // on every launch, and clear the marker — only a
            // native death leaves the marker set.
            // 2.1.13: also set the crashed flag, so the crash
            // gate shows once on the next launch with the
            // diagnostics evidence. Without it, a library-load
            // failure is invisible at open — the user only finds
            // out by pressing Play. The gate's Continue already
            // clears this flag, so it shows exactly once.
            VlcInitDiagnostics.failed(app, e)
            app.getSharedPreferences(VLC_GUARD_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(PRELOAD_CRASHED_KEY, true)
                .putBoolean(PRELOAD_DISABLED_KEY, true)
                .commit()
            CrashLog.step(app, "preload: failed: ${(e.message ?: e.toString()).take(200)}")
            clearPreloadAttempt(app)
        }
    }, "vlc-preload").start()
}

// 2.1.12: moved here from PlayerScreen.kt (deleted with the
// Media3 video player) — AspectMode and its helpers are shared
// by the VLC player, the VLC gear and the unit tests, so they
// live with vlcScaleType/vlcZoomScale now, not in a deleted file.
/** Aspect cycles Fit / Fill / Zoom / Stretch / 16:9 / 4:3 — the
 * design's five modes plus Zeph's Zoom (1.25× crop), kept. */
internal enum class AspectMode { FIT, FILL, ZOOM, STRETCH, RATIO_16_9, RATIO_4_3 }

internal fun nextAspect(mode: AspectMode): AspectMode = when (mode) {
    AspectMode.FIT -> AspectMode.FILL
    AspectMode.FILL -> AspectMode.ZOOM
    AspectMode.ZOOM -> AspectMode.STRETCH
    AspectMode.STRETCH -> AspectMode.RATIO_16_9
    AspectMode.RATIO_16_9 -> AspectMode.RATIO_4_3
    AspectMode.RATIO_4_3 -> AspectMode.FIT
}

/** The pill label for an aspect mode (the design's Aspect sheet). */
internal fun aspectLabel(mode: AspectMode): String = when (mode) {
    AspectMode.FIT -> "Best fit"
    AspectMode.FILL -> "Fill screen"
    AspectMode.ZOOM -> "Zoom 1.25×"
    AspectMode.STRETCH -> "Stretch"
    AspectMode.RATIO_16_9 -> "16:9"
    AspectMode.RATIO_4_3 -> "4:3"
}

/** Fit a video into a box of boxW×boxH (letterbox). */
private fun fitIntoBox(videoW: Int, videoH: Int, boxW: Int, boxH: Int): Pair<Int, Int> {
    val s = minOf(boxW.toFloat() / videoW, boxH.toFloat() / videoH)
    return (videoW * s).toInt() to (videoH * s).toInt()
}

/** The SurfaceView size for a video of videoW×videoH on a
 * screenW×screenH screen, in each aspect mode. (unit-tested) */
internal fun aspectSize(videoW: Int, videoH: Int, screenW: Int, screenH: Int, mode: AspectMode): Pair<Int, Int> {
    if (videoW <= 0 || videoH <= 0 || screenW <= 0 || screenH <= 0) return screenW to screenH
    return when (mode) {
        AspectMode.FIT -> fitIntoBox(videoW, videoH, screenW, screenH)
        AspectMode.FILL -> {
            val scale = maxOf(screenW.toFloat() / videoW, screenH.toFloat() / videoH)
            (videoW * scale).toInt() to (videoH * scale).toInt()
        }
        AspectMode.ZOOM -> {
            val scale = maxOf(screenW.toFloat() / videoW, screenH.toFloat() / videoH) * 1.25f
            (videoW * scale).toInt() to (videoH * scale).toInt()
        }
        // Stretch distorts the video to fill the display.
        AspectMode.STRETCH -> screenW to screenH
        // 16:9 / 4:3: fit the video into the largest box of that
        // ratio that fits the screen.
        AspectMode.RATIO_16_9 -> {
            val boxH = (screenW * 9f / 16f).toInt()
            if (boxH <= screenH) fitIntoBox(videoW, videoH, screenW, boxH)
            else fitIntoBox(videoW, videoH, (screenH * 16f / 9f).toInt(), screenH)
        }
        AspectMode.RATIO_4_3 -> {
            val boxH = (screenW * 3f / 4f).toInt()
            if (boxH <= screenH) fitIntoBox(videoW, videoH, screenW, boxH)
            else fitIntoBox(videoW, videoH, (screenH * 4f / 3f).toInt(), screenH)
        }
    }
}

/** "-12:34  ·  1:42:07" for the panel's time row. (unit-tested) */
internal fun remainingLabel(durationMs: Long, positionMs: Long): String =
    if (durationMs > 0) "-${TimeFormatter.format(durationMs - positionMs)}  ·  ${TimeFormatter.format(durationMs)}" else ""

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
    // 2.1.6 (B1): the official VLC 3.7.1 app's default option
    // list (VLCOptions.kt:162-242), built the same way — the
    // values below are the defaults official passes on a TV.
    // Zeph's old Full passed an EMPTY list; empty is a legal
    // input, but it is the only differing input to the call
    // that dies on this box, so Full now passes official's
    // list and the mode layer goes on top of it.
    val options = mutableListOf(
        "--audio-time-stretch",
        // Official computes the deblocking value from the
        // machine (VLCOptions.getDeblocking): 1 for an ARM box
        // with 4+ cores over 1.2 GHz, which is this box.
        "--avcodec-skiploopfilter", "1",
        "--avcodec-skip-frame", "0",
        "--avcodec-skip-idct", "0",
        "--subsdec-encoding", "",
        "--stats",
        "--audio-resampler", "soxr",
        "--audiotrack-session-id=${audioSessionId(context)}",
    )
    // Subtitle style as GLOBAL LibVLC options (official:
    // VLCOptions freetype-*), from Zeph's own style prefs —
    // the per-play :freetype-* media options are gone (B3).
    options += subtitleStyleGlobalOptions(context)
    options += "--freetype-opacity=255"
    options += "--freetype-shadow-color=0"
    options += "--freetype-shadow-opacity=128"
    options += "--freetype-outline-thickness=4"
    options += "--freetype-outline-color=0"
    options += "--freetype-outline-opacity=255"
    options += "--keystore"
    options += "file_crypt,none"
    options += "--keystore-file"
    options += File(context.getDir("keystore", Context.MODE_PRIVATE), "file").absolutePath
    options += "-vv"
    options += "--no-sout-chromecast-audio-passthrough"
    options += "--sout-chromecast-conversion-quality=2"
    options += "--sout-keep"
    options += "--smb-force-v1"
    options += "--preferred-resolution=-1"
    // 2.1.3 (VLC comparison): the decoding-mode layer, on top
    // of official's defaults. "full" adds nothing — official's
    // AUTOMATIC forces nothing either; libvlc probes avcodec
    // with avcodec-hw "any" (FFmpeg's mediacodec hwaccel).
    // "decode" keeps the forced mediacodec_ndk list as the
    // step-down rung, and "off" forces software avcodec.
    when (mode) {
        "off" -> options += "--avcodec-hw=none"
        "decode" -> {
            options += "--avcodec-hw=mediacodec"
            options += "--no-mediacodec-dr"
        }
    }
    // 2.1.6 (B6): passthrough is NO LONGER a LibVLC option.
    // Official sets it on the player
    // (player.setAudioDigitalOutputEnabled, see VlcEngine's
    // init below) instead of passing "--spdif" at construction.
    // Scope, stated plainly: this switch controls the VLC
    // engine. Media3 has no equivalent app-level lever in
    // media3 1.11 — its DefaultAudioSink passes an encoded
    // stream through whenever the connected TV / receiver
    // reports support and decodes otherwise, regardless of
    // this switch, so there is nothing honest to wire there.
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

/** 2.1.6 (B1/B3): the subtitle style as GLOBAL LibVLC options
 * (official VLCOptions freetype-*), from the same style prefs
 * subtitleStyleOptions reads. The per-play :freetype-* media
 * options are deleted (see play()) — official sets these once
 * at construction, never per play. */
internal fun subtitleStyleGlobalOptions(context: Context): List<String> {
    val style = subStyle(context)
    val relSize = (style.sizeSp / 24f * 16f).roundToInt().coerceIn(8, 32)
    val color = when (style.color) {
        androidx.compose.ui.graphics.Color.Yellow -> 16776960 // 0xFFFF00
        androidx.compose.ui.graphics.Color.Cyan -> 65535 // 0x00FFFF
        androidx.compose.ui.graphics.Color.Green -> 65280 // 0x00FF00
        else -> 16777215 // 0xFFFFFF white
    }
    val bgOpacity = if (style.background != null) 128 else 0
    return listOf(
        "--freetype-rel-fontsize=$relSize",
        "--freetype-color=$color",
        "--freetype-background-opacity=$bgOpacity",
        "--freetype-background-color=0"
    )
}

/** 2.1.6 (B1): the audiotrack session id official passes as
 * --audiotrack-session-id (VLCOptions.kt) — generated once per
 * process, like official's audiotrackSessionId lazy var. */
private var cachedAudioSessionId = 0
internal fun audioSessionId(context: Context): Int {
    if (cachedAudioSessionId == 0) {
        cachedAudioSessionId = runCatching {
            (context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
                .generateAudioSessionId()
        }.getOrNull() ?: 0
    }
    return cachedAudioSessionId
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
// 2.1.3 (VLC comparison): one LibVLC per app session, like the
// official app's VLCInstance singleton. Before this, every play /
// restart / mode change built a brand-new LibVLC from scratch
// (native module loading + config parsing) — the biggest reason
// Zeph felt slow to start next to the official app, which creates
// its LibVLC once.
// 2.1.11: multi-entry, reference-counted. The single-entry cache
// could only hold ONE options list, but the options genuinely vary
// (libVlcOptions is mode-dependent; adjustOptions is
// picture-dependent), so a per-file mode or a brightness change
// evicted the shared instance. Each entry keeps its own ref count;
// the app-start (warm) entry is never released by a player screen.
// Internal (not private): the player screen acquires from it.
internal object LibVlcCache {
    private data class Entry(
        val options: List<String>,
        val instance: LibVLC,
        var refs: Int = 0,
        val warm: Boolean = false
    )

    private val entries = mutableListOf<Entry>()

    /** The app-start instance for the default options. Created once
     * on the preload thread; never released by a player screen, so
     * leaving the video screen does not destroy it. */
    @Synchronized
    fun warm(context: Context, options: List<String>): LibVLC {
        val existing = entries.firstOrNull { it.options == options }
        if (existing != null) return existing.instance
        VlcInitDiagnostics.step(context, "LibVLC construction started")
        val created = LibVLC(context.applicationContext, options.toMutableList())
        entries += Entry(options, created, refs = 0, warm = true)
        VlcInitDiagnostics.engineCreated(context)
        return created
    }

    @Synchronized
    fun acquire(context: Context, options: List<String>): LibVLC {
        val existing = entries.firstOrNull { it.options == options }
        if (existing != null) {
            existing.refs++
            VlcInitDiagnostics.step(context, "LibVLC cache hit")
            return existing.instance
        }
        // 2.1.6 (B0): LibVLC's constructor MUTATES the list it is
        // given (LibVLC.java: it appends --aout and
        // --android-display-chroma/RV16). The cache key IS that
        // list, so passing it straight in poisoned the key — the
        // stored list never equalled a freshly built one, the cache
        // missed on every open, and every play paid a cold
        // libvlc_new. Pass a copy; the key stays clean and the
        // cache actually hits.
        VlcInitDiagnostics.step(context, "LibVLC construction started")
        val created = LibVLC(context.applicationContext, options.toMutableList())
        entries += Entry(options, created, refs = 1, warm = false)
        VlcInitDiagnostics.engineCreated(context)
        return created
    }

    @Synchronized
    fun release(lib: LibVLC) {
        val entry = entries.firstOrNull { it.instance === lib } ?: run {
            runCatching { lib.release() }
            return
        }
        entry.refs = (entry.refs - 1).coerceAtLeast(0)
        // The warm entry is never released — it belongs to the app
        // session, not to any one player screen.
        if (entry.warm) return
        if (entry.refs == 0) {
            entries.remove(entry)
            runCatching { lib.release() }
        }
    }
}

/** A thin wrapper around one LibVLC + MediaPlayer pair. The events
 * arrive on VLC's own thread, so they are posted to the main thread
 * before the callback runs — Compose state must only change there. */
internal class VlcEngine(
    private val context: Context,
    // 2.1.11: LibVLC is INJECTED, not built here. It is constructed
    // at app start on the preload thread (LibVlcCache.warm) or
    // acquired on IO by the player screen (LibVlcCache.acquire)
    // — never on the main thread in a Compose remember, which is
    // where the native load died. MediaPlayer is still built here,
    // on the calling thread, and its construction is recorded
    // separately, so a LibVLC success and a MediaPlayer failure
    // are not confused with each other.
    private val libVlc: LibVLC,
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
    val player: MediaPlayer = run {
        VlcInitDiagnostics.step(context, "MediaPlayer construction started")
        MediaPlayer(libVlc).apply {
            setEventListener { event -> mainHandler.post { onEvent(event.type) } }
        }.also {
            VlcInitDiagnostics.step(context, "MediaPlayer construction completed")
        }
    }
    // 2.1.6 (B4/B10): play() assigns the media on IO, so the
    // engine owns a scope for it; cancelled in release().
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var playJob: Job? = null

    init {
        // 2.1.6 (B6): passthrough the official way — on the
        // player, not a LibVLC option. Re-applied in play()
        // too: the binding resets the audio output on stop().
        runCatching { player.setAudioDigitalOutputEnabled(isPassthroughOn(context)) }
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
            // 2.1.6 (B6): content-type only, like official's
            // VLCAudioFocusHelper — no setUsage.
            .setAudioAttributes(
                AudioAttributes.Builder()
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

    // 2.1.6 (B5): attach the official way — the binding's
    // VLCVideoLayout (video + subtitle SurfaceViews) via
    // MediaPlayer.attachViews, which builds a VideoHelper:
    // it inflates both surfaces, resizes them on layout
    // changes and enables the video track. The old raw
    // IVLCVout path attached the video surface only, with no
    // subtitle surface and no layout listener — and it left
    // setVideoScale a silent no-op (mVideoHelper == null).
    fun attach(videoLayout: VLCVideoLayout) {
        player.attachViews(videoLayout, null, true, false)
    }

    fun detach() {
        runCatching { player.detachViews() }
    }

    /** Play a file path or a URL (http/https/ftp/sftp/smb/nfs/content).
     * Deinterlace and rotation are media options, so they apply from
     * the first frame. Changing either needs a re-play, not a restart.
     * 2.1.6 (B3/B4): the official VLC startPlayback sequence
     * (PlayerController.startPlayback): the media is assigned on
     * IO, the title display is disabled, then play. The saved
     * setup (rate / volume / delays) is applied after the media
     * is set — never on a fresh player with no media, the way
     * the old setup effect did. The subtitle style is global
     * now (B1), so no :freetype-* options here. */
    fun play(path: String, deinterlace: Boolean, deinterlaceMode: String, rotation: Int, startAtMs: Long = 0L,
             rate: Float = 1f, volumePct: Int = 100, audioDelayMs: Long = 0L, spuDelayMs: Long = 0L, eqPreset: Int = -1) {
        playJob?.cancel()
        playJob = scope.launch {
            runCatching {
                val uri = when {
                    path.startsWith("http://") || path.startsWith("https://") ||
                        path.startsWith("ftp://") || path.startsWith("sftp://") ||
                        path.startsWith("smb://") || path.startsWith("nfs://") ||
                        path.startsWith("content://") -> Uri.parse(path)
                    else -> Uri.fromFile(File(path))
                }
                val media = Media(libVlc, uri)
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
                // 2.1.6 (B3/B9): :start-time ALWAYS, even 0 —
                // official's PlaylistManager adds it on every play,
                // so the first frame IS the resume point.
                media.addOption(":start-time=${startAtMs / 1000L}")
                media.addOption(":no-sout-chromecast-video")
                if (deinterlace) {
                    media.addOption(":deinterlace=1")
                    media.addOption(":deinterlace-mode=$deinterlaceMode")
                }
                if (rotation != 0) {
                    // 2.1.0 (audit N37): the gear passes DEGREES
                    // (0 / 90 / 180 / 270), but libVLC's
                    // transform-type is an ENUM — 0 = 0°, 1 = 90°,
                    // 2 = 180°, 3 = 270°. Map degrees to the enum
                    // here, and only add the filter when the mapped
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
                withContext(Dispatchers.IO) {
                    player.media = media
                    // 2.1.6 (B8): the equalizer goes on after the
                    // media is set, on IO, only when enabled —
                    // official's PlayerController does the same.
                    if (eqPreset >= 0) {
                        player.setEqualizer(MediaPlayer.Equalizer.createFromPreset(eqPreset))
                    }
                    media.release()
                }
                // Setup on a player that HAS media now (see the
                // class note above) — rate, volume and delays.
                player.setRate(rate)
                player.setVolume(clampVlcVolume(volumePct))
                player.setAudioDelay(vlcDelayUs(audioDelayMs))
                player.setSpuDelay(vlcDelayUs(spuDelayMs))
                // 2.1.6 (B6): re-apply passthrough before play —
                // the binding resets the audio output on stop().
                player.setAudioDigitalOutputEnabled(isPassthroughOn(context))
                CrashLog.step(context, "vlc: engine created, setup done")
                player.setVideoTitleDisplay(MediaPlayer.Position.Disable, 0)
                // M5: request audio focus before starting, so other
                // apps duck/pause instead of playing over VLC.
                requestAudioFocus()
                player.play()
            }
        }
    }

    fun release() {
        abandonAudioFocus()
        playJob?.cancel()
        // 2.1.6 (B10): null the listener before anything is torn
        // down, then stop; the player itself is released on IO,
        // like official's PlayerController.release().
        runCatching { player.setEventListener(null) }
        runCatching { player.stop() }
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { player.release() }
            LibVlcCache.release(libVlc)
        }
        scope.cancel()
    }
}
