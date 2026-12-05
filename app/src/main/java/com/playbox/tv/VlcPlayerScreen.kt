package com.playbox.tv

import android.content.Context
import android.net.Uri
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.MediaPlayer

// ---------- Patch 7 (LibVLC player screen) ----------
// The same one-panel player as PlayerScreen, but driven by the
// LibVLC engine: the files Media3 cannot play, FTP/SFTP streams,
// and the engine features (delays, deinterlace, adjust, volume
// above 100%, chapters, VLC equalizer). VLC draws subtitles on the
// video surface itself, so there is no Compose cue overlay here.

private const val VLC_PREFS = "playbox_vlc"

@Composable
internal fun VlcPlayerScreen(
    item: VideoItem,
    queue: List<VideoItem>,
    fromStart: Boolean = false,
    startSpeed: Float? = null,
    onExit: () -> Unit,
    onPlayNext: (VideoItem) -> Unit,
    onEnterPip: () -> Unit,
    // 2.1.12: VLC is the only video engine — there is no Media3
    // player to switch to or fall back to any more, so the engine
    // switch, the engine door and the engine-failed callback are
    // gone. A LibVLC that cannot start shows the error state at
    // the bottom of this screen instead.
    onSeeAllUpNext: () -> Unit = {},
    // 2.0.0 (fix pass): reports the playing state up to
    // MainActivity, so the Audio screen's EqBars show the real
    // paused state (the design's .paused.eq-bar).
    onPlayingChange: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val settings = remember { context.getSharedPreferences("playbox_settings", Context.MODE_PRIVATE) }
    val vlcPrefs = remember { context.getSharedPreferences(VLC_PREFS, Context.MODE_PRIVATE) }
    val skipSec = settings.getInt("skip_seconds", 10)
    val skipMs = skipSec * 1_000L
    var showControls by remember { mutableStateOf(true) }
    var isPlaying by remember { mutableStateOf(false) }
    var positionMs by remember { mutableStateOf(0L) }
    var durationMs by remember { mutableStateOf(0L) }
    // 2.0.4 (seek fix): same settle window as PlayerScreen — after a
    // seek the player may take a moment to move, and the 500ms poll
    // overwriting positionMs from the not-yet-moved player is what
    // made the time snap back instantly.
    var seekSettleUntilMs by remember { mutableStateOf(0L) }
    // 2.0.9 (review A3): seek coalescing — see PlayerScreen; the
    // same five-press pile-up crashed VLC on 3-hour files.
    val seekScope = rememberCoroutineScope()
    var pendingSeekTarget by remember { mutableStateOf<Long?>(null) }
    var pendingSeekJob by remember { mutableStateOf<Job?>(null) }
    // 2.1.0 (audit N2, minimal): the seek-stall watch — the target
    // of the last seek this screen actually issued (seekBy fire,
    // scrub, or a pending-resume application) and when it was
    // issued. The poll checks it: playback running and ~4s later
    // the player is still not within 2s of the target means the
    // jump silently failed (the file cannot seek — e.g. an MKV
    // with no seek index). The poll then says so once, in plain
    // words, instead of leaving the UI pretending forever.
    var seekWatchTarget by remember { mutableStateOf<Long?>(null) }
    var seekWatchSinceMs by remember { mutableStateOf(0L) }
    // 2.1.16 (M1): whether the armed watch is a fast-seek.
    // A fast-seek lands on the keyframe BEFORE the target and
    // plays forward in real time, so the stall check must not
    // alarm just because the player is still seconds from the
    // target 4s after the seek.
    var seekWatchFast by remember { mutableStateOf(false) }
    var speed by remember { mutableStateOf(startSpeed ?: settings.getFloat("default_speed", 1f)) }
    var status by remember { mutableStateOf("") }
    var panel by remember { mutableStateOf<String?>(null) }
    // Patch 7: the design's side sheet (audio / subs / speed /
    // aspect / engine / info) — separate from the gear panel.
    var sheet by remember { mutableStateOf<String?>(null) }
    // Patch 7: the seek-flash circle — (forward, timestamp),
    // cleared after the 700ms seek-pop.
    var seekFlash by remember { mutableStateOf<Pair<Boolean, Long>?>(null) }
    LaunchedEffect(seekFlash) {
        if (seekFlash != null) { delay(700); seekFlash = null }
    }
    var ended by remember { mutableStateOf(false) }
    var subsOn by remember { mutableStateOf(settings.getBoolean("subtitles_on", true)) }
    var interactionTick by remember { mutableStateOf(0) }
    var pendingSeekMs by remember(item) { mutableStateOf(0L) }
    // 2.1.4 (:start-time resume): the resume target for the FIRST
    // play of this item, baked into the media before playback
    // starts — the official VLC app's resume. Set only on a fresh
    // open (see the setup effect); engine rebuilds for the same
    // item keep it 0, so the player continues where it was.
    var resumeStartMs by remember(item) { mutableStateOf(0L) }
    // 2.0.9 (review A4): retry count for the pending resume seek
    // — a setTime issued before the input is ready must not be
    // lost. The poll re-issues it (up to 3 times) until the player
    // is actually near the target.
    var pendingSeekTries by remember { mutableStateOf(0) }
    var lastSavedMs by remember { mutableStateOf(0L) }
    var tracksVersion by remember { mutableStateOf(0) }
    var aspectMode by remember { mutableStateOf(AspectMode.FIT) }
    // 2.1.6 (B5): the binding's VLCVideoLayout (video +
    // subtitle SurfaceViews) replaces the raw SurfaceView.
    var videoLayoutRef by remember { mutableStateOf<VLCVideoLayout?>(null) }
    // Patch 1.3.1: the surface is only ready once the holder says so
    // — attaching VLC before that is a native crash (the 1.3.0 bug).
    var surfaceReady by remember { mutableStateOf(false) }
    // 2.1.0 (audit N9): did this screen ever reach VLC's Playing
    // event? The dispose effect below reads it to tell an orderly
    // back-out (marker must be cleared) from a native death
    // (process gone, dispose never runs, marker must survive).
    var vlcReachedPlaying by remember { mutableStateOf(false) }
    // 2.1.0 (crash breadcrumb): ESSelected fires once per stream —
    // the trail records only the first selection per setup, so a
    // mid-play track switch doesn't rewrite the open's story.
    var vlcTracksStepDone by remember { mutableStateOf(false) }
    // 2.1.0 (motion batch, audit MOT-20): is libVLC still opening
    // or re-buffering? Drives the centred loading indicator in
    // the layout below — this player had none, so a slow open
    // sat on a black surface with nothing to say it was working.
    var buffering by remember(item) { mutableStateOf(true) }
    // Patch 1.3.1: player lock + play-as-audio + the switchable UI.
    var locked by remember { mutableStateOf(false) }
    var playAsAudio by remember { mutableStateOf(false) }
    var vlcResolution by remember(item) { mutableStateOf("") }
    // 2.1.0 (audit N27): the file's frame rate (metadata probe
    // below) — the frame-rate match keys off it.
    var videoFps by remember(item) { mutableStateOf(0f) }
    val afrOn = remember { isAfrOn(context) }
    var trackChoiceApplied by remember(item) { mutableStateOf(false) }
    // Patch 1.3.0: the seek bar's focus lives in the shared dock now.
    // Patch 7: VLC settings. Brightness / contrast / saturation live
    // in the LibVLC options, so changing one recreates the engine
    // (restartNonce); deinterlace and rotation are media options, so
    // changing one just re-plays the file.
    var brightness by remember { mutableStateOf(vlcPrefs.getFloat("brightness", 1f)) }
    var contrast by remember { mutableStateOf(vlcPrefs.getFloat("contrast", 1f)) }
    var saturation by remember { mutableStateOf(vlcPrefs.getFloat("saturation", 1f)) }
    var deinterlaceOn by remember { mutableStateOf(vlcPrefs.getBoolean("deinterlace_on", false)) }
    var deinterlaceMode by remember { mutableStateOf(vlcPrefs.getString("deinterlace_mode", "bob") ?: "bob") }
    var rotation by remember { mutableStateOf(0) }
    var audioDelayMs by remember { mutableStateOf(vlcPrefs.getLong("audio_delay_ms", 0L)) }
    var spuDelayMs by remember { mutableStateOf(vlcPrefs.getLong("spu_delay_ms", 0L)) }
    var volumePct by remember { mutableStateOf(vlcPrefs.getInt("volume_pct", 100)) }
    var eqPreset by remember { mutableStateOf(vlcPrefs.getInt("eq_preset", -1)) }
    // 1.9.1 (P3): the HUD's stream info — resolution + codec
    // names, probed from the file (the same probe Details uses).
    var videoMeta by remember(item) { mutableStateOf<VideoMeta?>(null) }
    // 1.9.1 (Se7): the Settings brightness applies to the activity
    // window while a video plays, and restores on exit.
    val activity = context as? android.app.Activity
    DisposableEffect(activity) {
        setWindowBrightness(activity, brightnessPct(context))
        onDispose {
            setWindowBrightness(activity, -1)
            // 2.1.0 (audit N27): leave the display at the system
            // default refresh rate, not the last video's.
            clearFrameRateMatch(activity)
        }
    }
    // 2.1.6 (B11): the AFR effect moved below the play effect
    // (it needs the engine, declared later in this file).
    var loopMode by remember { mutableStateOf(settings.getInt("loop_mode", 0)) }
    var shuffleOn by remember { mutableStateOf(settings.getBoolean("shuffle_on", false)) }
    var abA by remember { mutableStateOf<Long?>(null) }
    var ab by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var sleepMin by remember { mutableStateOf(0) }
    var sleepUntilMs by remember { mutableStateOf(0L) }
    var restartNonce by remember { mutableStateOf(0) }
    var audioTracks by remember { mutableStateOf<List<MediaPlayer.TrackDescription>>(emptyList()) }
    var spuTracks by remember { mutableStateOf<List<MediaPlayer.TrackDescription>>(emptyList()) }
    var chapters by remember { mutableStateOf<List<MediaPlayer.Chapter>>(emptyList()) }

    val rootFocus = remember { FocusRequester() }
    val playPauseFocus = remember { FocusRequester() }
    val seekFocus = remember { FocusRequester() }
    val panelFocus = remember { FocusRequester() }
    val endedFocus = remember { FocusRequester() }
    // M11 (2.0.2): the gear button in the dock — focus returns here
    // when the gear sheet closes.
    val gearFocus = remember { FocusRequester() }
    // M12 (2.0.1): the lock overlay's unlock button is a focus
    // target (see PlayerScreen for the same fix).
    val lockedFocus = remember { FocusRequester() }
    LaunchedEffect(showControls, panel, sheet, ended, locked) {
        runCatching {
            // 2.1.1 (nav pass, E1): the transport's AnimatedVisibility
            // enter is 400 ms — the Play/Gear Fab is not laid out yet
            // when showControls flips true, so an immediate request is
            // a silent no-op and focus stays on the invisible root.
            // Wait for the dock to be placed before requesting.
            if (showControls && panel == null && sheet == null && !ended && !locked) delay(120)
            when {
                locked -> lockedFocus.requestFocus()
                ended -> endedFocus.requestFocus()
                panel != null || sheet != null -> panelFocus.requestFocus()
                // 2.1.2: EVERY close lands focus on the Play button
                // (same fix as PlayerScreen — focus was stranded on
                // the gear button after Back).
                showControls -> playPauseFocus.requestFocus()
                else -> rootFocus.requestFocus()
            }
        }
    }

    val view = LocalView.current
    LaunchedEffect(isPlaying) { view.keepScreenOn = isPlaying; onPlayingChange(isPlaying) }
    DisposableEffect(Unit) { onDispose { view.keepScreenOn = false } }

    // 2.1.0 (audit N9): an orderly exit before the first Playing
    // event — the user backed out of a slow VLC open — must clear
    // the attempt marker. If it survives, the next cold start
    // shows a false "stopped last time" gate and force-routes to
    // Media3 for a crash that never happened. A REAL native death
    // kills the process, so this dispose never runs and the
    // marker correctly survives — only an orderly dispose clears.
    DisposableEffect(Unit) {
        onDispose {
            if (!vlcReachedPlaying) clearVlcAttempt(context)
        }
    }

    // The engine. The event handler runs on the main thread already
    // (VlcEngine posts it there), so it may touch Compose state. The
    // handler is held in a rememberUpdatedState so the engine — which
    // only rebuilds when restartNonce changes — always calls the
    // latest one, with the current item, queue and loop mode.
    var engineRef by remember { mutableStateOf<VlcEngine?>(null) }
    // Patch 1.3.2: play only once the surface is attached — the
    // setup effect below sets this instead of playing directly.
    var pendingPlay by remember(item) { mutableStateOf(false) }
    val latestOnEvent = rememberUpdatedState<(Int) -> Unit> { eventType ->
        when (eventType) {
            // 2.1.0 (crash breadcrumb): the VLC open path, stage by
            // stage. libvlc exposes no separate events for the
            // demuxer starting or the audio output opening — Opening
            // is the input-open + demuxer-start stage, ESSelected is
            // track selection, and Playing (below) is the last
            // observable stage. If the process dies mid-open, the
            // last step in the trail names the dying stage.
            MediaPlayer.Event.Opening -> {
                // 2.1.0 (motion batch, MOT-20): a (re)open starts
                // a load — the indicator shows until Playing.
                buffering = true
                CrashLog.step(context, "vlc: input opened")
            }
            MediaPlayer.Event.Buffering -> {
                // 2.1.0 (motion batch, MOT-20): libVLC is waiting
                // on data mid-playback (a stalled seek, a slow
                // share) — show the indicator until Playing.
                buffering = true
            }
            MediaPlayer.Event.ESSelected -> {
                if (!vlcTracksStepDone) {
                    vlcTracksStepDone = true
                    CrashLog.step(context, "vlc: tracks selected")
                }
            }
            MediaPlayer.Event.Playing -> {
                isPlaying = true
                // 2.1.0 (motion batch, MOT-20): playback is
                // rendering — the loading indicator's job is done.
                buffering = false
                vlcReachedPlaying = true
                // Patch 1.3.2 (crash guard): VLC is really playing —
                // the attempt survived, so clear the marker.
                clearVlcAttempt(context)
                CrashLog.step(context, "vlc: playing")
                tracksVersion++
                if (pendingSeekMs > 0L) {
                    runCatching { engineRef?.player?.setTime(pendingSeekMs) }
                    // 2.1.0: the stall watch starts when the resume
                    // jump is actually applied (see the poll).
                    seekWatchTarget = pendingSeekMs
                    seekWatchFast = false
                    seekWatchSinceMs = System.currentTimeMillis()
                    pendingSeekMs = 0L
                }
            }
            MediaPlayer.Event.Paused, MediaPlayer.Event.Stopped -> {
                isPlaying = false
                // 2.1.0 (motion batch, MOT-20): paused/stopped is
                // a settled state, not a load — no spinner.
                buffering = false
            }
            MediaPlayer.Event.EndReached -> {
                buffering = false
                when (loopMode) {
                    1 -> {
                        runCatching { engineRef?.player?.setTime(0L); engineRef?.player?.play() }
                    }
                    2 -> {
                        val qi = queue.indexOf(item)
                        val next = if (qi >= 0) queue.getOrNull(qi + 1) else null
                        if (next != null) onPlayNext(next) else ended = true
                    }
                    else -> ended = true
                }
            }
            MediaPlayer.Event.EncounteredError -> {
                // 2.1.0 (motion batch, MOT-20): an error is not
                // buffering — no spinner over the error path.
                buffering = false
                status = "LibVLC can't play this file"
                showControls = true
                // 2.1.12: VLC is the only video engine — a file
                // LibVLC cannot play stays on this screen with
                // the message above. There is no other engine
                // to hand it to any more.
            }
        }
    }
    // Patch 1.3.1: the engine can fail to start (LibVLC throws in its
    // constructor) — a throw here used to crash the app mid-composition
    // (the 1.3.0 bug). A failed creation is now a null engine.
    // 2.1.12: there is no Media3 fallback any more — the error
    // state at the bottom of this screen shows instead. All engine
    // effects are unconditional hooks with a null guard inside, so
    // the hook order never changes whether the engine exists or not.
    // 1.4.2 (guard-hole fix, from 1.3.3): mark the attempt BEFORE
    // constructing the engine. LibVLC() is a native call — a crash
    // there kills the process before any effect runs, so the setup
    // effect's mark never fired and the guard never engaged (the
    // 1.4.0 hole: the user still crashed on every Play). Marking here
    // covers construction, attach and play, and engine recreations
    // (brightness / contrast / saturation). It is a plain boolean
    // write, idempotent, so marking on every recreation is safe.
    // 2.1.16: the decoder is AUTOMATIC — there is no mode any
    // more, so hwDecMode is always "full" (the official VLC
    // app's default, copied from the current VLCOptions.kt).
    // No per-file pin, no Settings row, no gear section — the
    // engine is built once and reused for every file, which is
    // also what makes the open fast.
    val hwDecMode = "full"
    // 2.1.11: the engine is NO LONGER built synchronously in a
    // remember on the main thread — that is where the native load
    // died (2.1.7/2.1.8/2.1.9/2.1.10: "vlc: libs loading" present,
    // "vlc: engine built" absent). LibVLC is built at app start on
    // the preload thread (LibVlcCache.warm) or acquired here on IO
    // for a non-default configuration, and this screen only builds
    // the thin VlcEngine wrapper (MediaPlayer) once the LibVLC is
    // ready. While it loads, the screen shows "Preparing VLC"
    // instead of falling back to Media3. The old main-thread
    // pre-load loop (System.loadLibrary per lib) is gone: the
    // preload already loaded the libraries, and re-loading them
    // on the main thread was itself a crash.
    // 2.1.11: the engine state lives in a State holder; `engine`
    // is a local val snapshot of it for this composition. A
    // delegated `var engine by remember` cannot be smart-cast
    // (Kotlin: smart cast is impossible on a delegated property),
    // and this file smart-casts `engine` in a dozen places after
    // null checks. The snapshot is refreshed on every recomposition
    // (a state change triggers one), so it always holds the
    // current engine. The async effect below writes to
    // engineState.value, never to `engine` itself.
    val engineState = remember(item) { mutableStateOf<VlcEngine?>(null) }
    val engine = engineState.value
    var engineLoading by remember(item) { mutableStateOf(true) }
    LaunchedEffect(item.path, restartNonce, hwDecMode) {
        // A fresh attempt for this file/mode: drop the old engine
        // (its release runs in the DisposableEffect below) and load.
        engineState.value = null
        engineLoading = true
        // 2.0.9 (review C1): name the suspect — the file and the
        // mode ("full", always, now the decoder is automatic) go
        // into the guard marker with the attempt.
        markVlcAttempt(context, item.path, hwDecMode)
        // 2.1.11: if the preload was disabled by crash protection,
        // do not construct VLC at all — the error state below
        // shows instead of crashing again.
        if (isPreloadDisabled(context)) {
            engineLoading = false
            return@LaunchedEffect
        }
        val options = libVlcOptions(context) + adjustOptions(brightness, contrast, saturation)
        // 2.1.0 (review C2, finished): hwDecMode is recorded
        // for the crash-attempt marker only — it no longer goes
        // into the engine or decides play()'s ":codec:" choice;
        // the automatic decoder's options are fixed in
        // libVlcOptions() and play() adds no :codec:.
        val libVlc: LibVLC? = runCatching {
            withContext(Dispatchers.IO) { LibVlcCache.acquire(context, options) }
        }.getOrNull()
        if (libVlc == null) {
            engineLoading = false
            return@LaunchedEffect
        }
        // MediaPlayer construction stays on the main thread for
        // now (experimental isolation): if this dies, the
        // diagnostics name "MediaPlayer construction started",
        // not LibVLC.
        val built = runCatching {
            VlcEngine(context, libVlc) { eventType ->
                latestOnEvent.value(eventType)
            }
        }.getOrNull()
        if (built != null) {
            CrashLog.step(context, "vlc: engine built")
        }
        engineState.value = built
        engineLoading = false
    }
    LaunchedEffect(engine) { engineRef = engine }
    DisposableEffect(engine) {
        if (engine == null) {
            onDispose { }
        } else {
            onDispose {
                runCatching { engine.detach() }
                engine.release()
                if (engineRef == engine) engineRef = null
            }
        }
    }

    // 1.9.1 (Se6): when "Remember volume" is on, the per-video
    // level is restored on open (and applied to the live engine
    // too, in case it already exists). The engine-setup effect
    // below also applies volumePct, so either order works.
    LaunchedEffect(item.path) {
        if (rememberVolume(context)) {
            storedVolumeFor(context, item.path)?.let { v ->
                volumePct = (v * 100).toInt().coerceIn(0, 100)
                runCatching { engine?.player?.setVolume(clampVlcVolume(volumePct)) }
            }
        }
        // 2.1.6 (B2): no file probe at open — the video track
        // (resolution, frame rate, codecs) comes from the player
        // after Playing, in the tracks effect below.
    }

    // Attach the engine to the video layout once the layout exists.
    // (1.3.0 attached as soon as the SurfaceView existed, before its
    // surface was created — a classic libvlc native crash. The
    // 2.1.6 VideoHelper path is the official one: attachViews
    // handles surface creation timing internally.)
    DisposableEffect(engine, videoLayoutRef, surfaceReady) {
        val layout = videoLayoutRef
        if (engine == null || layout == null || !surfaceReady) {
            onDispose { }
        } else {
            runCatching { engine.attach(layout) }
            // 2.1.0 (crash breadcrumb): the video surface stage of
            // the open — a death between play-called and here is a
            // surface death, not a demuxer death.
            CrashLog.step(context, "vlc: surface attached")
            onDispose { runCatching { engine.detach() } }
        }
    }

    // Read the track lists and chapters when they arrive.
    LaunchedEffect(tracksVersion) {
        val p = engine?.player ?: return@LaunchedEffect
        runCatching {
            audioTracks = p.audioTracks?.toList() ?: emptyList()
            spuTracks = p.spuTracks?.toList() ?: emptyList()
            val titles = p.titles
            chapters = if (titles != null && titles.isNotEmpty()) {
                p.getChapters(0)?.toList() ?: emptyList()
            } else emptyList()
        }
        // 2.1.6 (B2): resolution, frame rate and codec names come
        // from the player's video track — after Playing, the
        // official way. No file probe at open anymore.
        runCatching {
            val vt = p.getCurrentVideoTrack()
            if (vt != null) {
                if (vt.width > 0 && vt.height > 0) vlcResolution = "${vt.width}×${vt.height}"
                if (vt.frameRateDen > 0) {
                    videoFps = vt.frameRateNum.toFloat() / vt.frameRateDen.toFloat()
                }
            }
            val media = p.media
            if (media != null) {
                try {
                    var vCodec = ""
                    var aCodec = ""
                    for (i in 0 until media.trackCount) {
                        val t = media.getTrack(i) ?: continue
                        when (t.type) {
                            IMedia.Track.Type.Video -> if (vCodec.isEmpty()) vCodec = t.codec ?: ""
                            IMedia.Track.Type.Audio -> if (aCodec.isEmpty()) aCodec = t.codec ?: ""
                        }
                    }
                    if (vCodec.isNotEmpty() || aCodec.isNotEmpty()) {
                        videoMeta = VideoMeta(vlcResolution, vCodec, aCodec)
                    }
                } finally {
                    runCatching { media.release() }
                }
            }
        }
        // Apply the audio/subtitle choice made on the Details page,
        // once per file. Ordinals count within their own kind.
        if (!trackChoiceApplied) {
            runCatching {
                chosenAudioTrack(context, item.path)?.let { ordinal ->
                    val list = audioTracks
                    if (ordinal in list.indices) p.setAudioTrack(list[ordinal].id)
                }
                when (val sub = chosenSubtitleTrack(context, item.path)) {
                    // 2.1.6 (B7): no saved choice and subtitles
                    // off — disable them now that tracks exist,
                    // instead of the old pre-play setSpuTrack(-1).
                    null -> if (!subsOn) p.setSpuTrack(-1)
                    -1 -> p.setSpuTrack(-1)
                    else -> {
                        val list = spuTracks
                        if (sub in list.indices) p.setSpuTrack(list[sub].id)
                    }
                }
            }
            trackChoiceApplied = true
        }
    }

    // M4 (2.0.1): only re-arm auto-play for a new item or when
    // it was actually playing. The old code set pendingPlay = true
    // on every engine/item change, so a paused video restarted
    // by itself whenever the engine was recreated. A reconnect
    // for the same paused item now stays paused; a reconnect
    // while it was playing resumes (isPlaying is still true).
    val lastVlcSetupKey = remember { mutableStateOf<String?>(null) }
    // Player setup — runs when the engine (re)starts or the file
    // changes. Deinterlace / rotation changes re-play through
    // replayAt() below, which bumps restartNonce only for adjust.
    // Patch 1.3.2: this effect sets the player up but does NOT play —
    // play waits for the surface (the gated effect below). 1.4.2: the
    // attempt is marked in the remember block above (before
    // construction), not here — a native crash in LibVLC() never
    // reaches this effect. Here, a null engine means a Kotlin
    // construction failure that was caught, not a native crash, so
    // clear the marker before falling back — the next open may retry
    // VLC instead of being forced to Media3 forever.
    LaunchedEffect(engine, item, engineLoading) {
        // 2.1.11: still loading the engine — do not fall back yet.
        // The old code treated any null engine as a failure; a
        // loading engine is merely not ready.
        if (engineLoading) return@LaunchedEffect
        ended = false; positionMs = 0L; durationMs = 0L; status = ""; panel = null; pendingSeekMs = 0L
        vlcTracksStepDone = false
        val e = engine
        if (e == null) {
            // 2.1.12: the engine could not start — there is no
            // Media3 fallback any more. Clear the attempt marker
            // and return; the error state below shows instead.
            clearVlcAttempt(context)
            return@LaunchedEffect
        }
        // 2.1.6 (B4): the setup calls (rate / volume / delays /
        // equalizer / subtitle track) moved into VlcEngine.play(),
        // applied after the media is set — never on a fresh player
        // with no media. This effect only resolves the resume
        // target and arms auto-play. The step below proves the
        // engine was constructed: if the next crash trail stops
        // here, the death is inside LibVLC() itself.
        CrashLog.step(context, "vlc: engine created")
        runCatching {
            if (fromStart) {
                clearResumePosition(context, item.path)
            } else {
                val saved = savedResumePosition(context, item.path)
                if (item.durationMs > 0L) {
                    val resumeAt = if (shouldResumeAt(saved, item.durationMs, isResumeOn(context))) saved else 0L
                    if (resumeAt > 0) {
                        pendingSeekMs = resumeAt
                        pendingSeekTries = 0
                        status = "Resumed at ${TimeFormatter.format(resumeAt)}"
                    }
                } else if (ResumeStore.hasSavedPosition(saved)) {
                    pendingSeekMs = saved
                    pendingSeekTries = 0
                }
            }
            // M4: arm auto-play only for a new item (or a new
            // from-start intent) or when it was playing. A
            // reconnect for the same paused item stays paused.
            val vlcSetupKey = "${item.path}|$fromStart"
            // 2.1.4 (:start-time resume): on a FRESH open of this item,
            // the resume target rides into play() as :start-time, so the
            // first frame IS the resume point. On an engine rebuild for
            // the same item (brightness / decoder change), the player
            // continues where it was — re-applying the saved position
            // would jump it back. The post-play pendingSeekMs retry
            // stays as the fallback.
            val isNewSetup = lastVlcSetupKey.value != vlcSetupKey
            resumeStartMs = if (isNewSetup) pendingSeekMs else 0L
            pendingPlay = isPlaying || isNewSetup
            lastVlcSetupKey.value = vlcSetupKey
        }
    }

    // Patch 1.3.2: play only once the surface is attached. Starting
    // playback before the surface exists is a native crash on some
    // devices — the 1.3.0 bug survived the 1.3.1 attach fix because
    // play itself was never gated on the surface.
    LaunchedEffect(engine, surfaceReady, pendingPlay) {
        val e = engine
        if (e != null && surfaceReady && pendingPlay) {
            // 2.1.6 (B4): the saved setup rides into play() and
            // is applied after the media is set.
            runCatching {
                e.play(
                    item.path, deinterlaceOn, deinterlaceMode, rotation,
                    startAtMs = resumeStartMs, rate = speed,
                    volumePct = volumePct, audioDelayMs = audioDelayMs,
                    spuDelayMs = spuDelayMs, eqPreset = eqPreset
                )
            }
            // Consume the start time — a later re-play (deinterlace /
            // rotation) must not jump back to the resume point.
            resumeStartMs = 0L
            CrashLog.step(context, "vlc: play called for ${item.name}")
            pendingPlay = false
        }
    }

    // 2.1.6 (B11): auto frame-rate matching, the official way —
    // the rate comes from the video track AFTER Playing (see the
    // tracks effect), never from a pre-play probe, and the match
    // uses surface.setFrameRate on API 30+ (see matchFrameRate).
    // Restored on exit by the DisposableEffect above.
    LaunchedEffect(videoFps) {
        // Rate unknown (yet, or a new file whose track hasn't
        // arrived): drop any previous file's match rather than
        // leaving its display mode in force.
        if (afrOn) {
            if (videoFps > 0f) {
                matchFrameRate(
                    activity, findVideoSurface(videoLayoutRef),
                    videoFps, item.durationMs
                ) {
                    // A display-mode switch can pause playback;
                    // official resumes 2s after the switch.
                    if (isPlaying) runCatching { engineRef?.player?.play() }
                }
            } else clearFrameRateMatch(activity)
        }
    }

    // Aspect: VLC's scale type + the 1.25x zoom scale.
    LaunchedEffect(aspectMode) {
        runCatching {
            engine?.player?.setVideoScale(vlcScaleType(aspectMode))
            engine?.player?.setScale(vlcZoomScale(aspectMode))
        }
    }

    // 2.1.6 (B2): the probe round that lived here is gone —
    // resolution and frame rate come from the player's video
    // track after Playing (tracks effect above). No file is
    // read at open anymore.

    LaunchedEffect(status) {
        if (status.isNotBlank()) { delay(4000); status = "" }
    }

    DisposableEffect(item) {
        onDispose { runCatching { engine?.player?.let { p -> saveResumePosition(context, item.path, p.time, p.length) } } }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, engine) {
        val observer = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_STOP) {
                // 2.0.1 (C5): pause audio too, not just video. A
                // VLC audio file kept playing after Home/Back with
                // no MediaSession, no notification and no stop path
                // — the user had no way to stop it. (Media3 audio
                // keeps playing by design; VLC audio has no
                // stop UI at all, so it must pause here.)
                runCatching { engine?.player?.pause() }
                runCatching { engine?.player?.let { p -> saveResumePosition(context, item.path, p.time, p.length) } }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(isPlaying) {
        if (!isPlaying && positionMs > 5_000L) {
            runCatching { saveResumePosition(context, item.path, positionMs, durationMs) }
        }
    }

    // The 500ms poll — position, length, throttled resume save, A–B
    // repeat, the sleep timer, and the pending-seek fallback (VLC
    // sometimes reports its length a beat after Playing).
    LaunchedEffect(isPlaying, engine) {
        while (true) {
            val p = engine?.player ?: return@LaunchedEffect
            try {
                val t = p.time
                val len = p.length
                // 2.0.4 (seek fix): during the settle window after a
                // seek, keep the optimistic target unless the player
                // has caught up to it.
                val now = System.currentTimeMillis()
                if (t >= 0 && (now >= seekSettleUntilMs || kotlin.math.abs(t - positionMs) < 2000L)) {
                    positionMs = t
                    if (now >= seekSettleUntilMs) seekSettleUntilMs = 0L
                }
                if (len > 0) durationMs = len
                isPlaying = p.isPlaying
                // 2.1.0 (audit N2, minimal): the seek-stall check.
                // The target was reached — drop the watch. Playback
                // is running and ~4s after the seek the player is
                // still nowhere near it — the jump failed silently:
                // say so once, and clear the pending/settle state
                // so nothing keeps pretending the position moved.
                val watch = seekWatchTarget
                if (watch != null && t >= 0) {
                    if (kotlin.math.abs(t - watch) < 2000L) {
                        seekWatchTarget = null
                        seekWatchFast = false
                    } else if (seekWatchFast && isPlaying && t <= watch && watch - t < 30000L) {
                        // 2.1.16 (M1): a fast-seek lands on the
                        // keyframe BEFORE the target and plays
                        // forward in real time — the player is on
                        // its way to the target, not stalled. This
                        // file's keyframes are 10–30s apart, so
                        // at the 4s check the player is still
                        // seconds from the target. Clear the watch
                        // without alarming; a real stall (not
                        // playing, or nowhere near the target)
                        // still alarms below.
                        seekWatchTarget = null
                        seekWatchFast = false
                    } else if (isPlaying && now - seekWatchSinceMs > 4000L) {
                        status = "Couldn't jump there — this file may not support skipping"
                        seekWatchTarget = null
                        seekWatchFast = false
                        pendingSeekTarget = null
                        seekSettleUntilMs = 0L
                        if (pendingSeekMs == watch) { pendingSeekMs = 0L; pendingSeekTries = 0 }
                    }
                }
                if (pendingSeekMs > 0L && isPlaying) {
                    // 2.0.9 (review A4): apply the pending resume
                    // seek once playing, REGARDLESS of len — setTime
                    // does not need the length, and libvlc's length
                    // may never arrive for some large files. Retry
                    // up to 3 times (a seek issued before the input
                    // is ready must not be lost); stop early once
                    // the player is actually near the target.
                    if (kotlin.math.abs(t - pendingSeekMs) < 2000L) {
                        pendingSeekMs = 0L; pendingSeekTries = 0
                    } else if (pendingSeekTries < 3) {
                        runCatching { p.setTime(pendingSeekMs) }
                        pendingSeekTries++
                        // 2.1.0: a resume jump applied here (not via
                        // the Playing event) arms the stall watch too.
                        if (seekWatchTarget != pendingSeekMs) {
                            seekWatchTarget = pendingSeekMs
                            seekWatchFast = false
                            seekWatchSinceMs = now
                        }
                    } else {
                        pendingSeekMs = 0L; pendingSeekTries = 0
                    }
                }
                if (isPlaying && t > 5_000L && t - lastSavedMs >= 10_000L) {
                    saveResumePosition(context, item.path, t, durationMs)
                    lastSavedMs = t
                }
                val a = ab
                if (a != null && t >= a.second) { p.setTime(a.first); positionMs = a.first }
                if (sleepUntilMs > 0 && System.currentTimeMillis() >= sleepUntilMs) {
                    p.pause(); sleepUntilMs = 0; sleepMin = 0; status = "Sleep timer stopped playback"
                }
            } catch (_: Exception) { }
            delay(500)
        }
    }
    // Patch 7: the design's auto-hide is 4.2s, and an open side
    // sheet keeps the controls up too.
    LaunchedEffect(showControls, panel, sheet, ended, interactionTick) {
        if (showControls && panel == null && sheet == null && !ended) { delay(4200); showControls = false }
    }

    val queueIndex = queue.indexOf(item)
    val nextItem = if (queueIndex >= 0) queue.getOrNull(queueIndex + 1) else null

    val infoRows = videoInfoRows(item, formatSize(item.sizeBytes), vlcResolution, audioTracks.size, spuTracks.size)

    BackHandler {
        when {
            // Patch 1.3.1: Back unlocks first, like VLC's lock.
            locked -> locked = false
            sheet != null -> sheet = null
            panel != null -> panel = null
            ended -> onExit()
            !showControls -> { showControls = true; interactionTick++ }
            else -> onExit()
        }
    }

    fun pokeControls() { showControls = true; interactionTick++ }
    fun seekBy(delta: Long) {
        // 2.1.4: do not fire a seek the input cannot honour — the
        // official VLC app checks its seekable flag before seeking,
        // and a setTime issued before the input is seekable vanishes
        // silently. Say so once instead of pretending the jump
        // happened; the user can press again once it is ready.
        val seekPlayer = engine?.player
        if (seekPlayer != null && runCatching { !seekPlayer.isSeekable }.getOrDefault(false)) {
            status = "Not ready to skip yet — try again in a moment"
            pokeControls()
            return
        }
        // 2.1.3 (VLC comparison): the seek fires IMMEDIATELY.
        // The official VLC app seeks at once on every skip; Zeph
        // waited 400ms of quiet before issuing setTime, and that
        // wait was the lag the owner felt on every ±10s skip. The
        // job still coalesces rapid presses to the latest target
        // (the previous job is cancelled), and the settle windows
        // below still guard the poll.
        // 2.1.16 (copy official VLC): fast-seek. The two-arg
        // setTime(time, fast) is the same call official VLC's
        // PlaybackService uses (player.setTime(time, shouldFast),
        // with an "always fast seek" setting of its own). fast
        // jumps to the nearest keyframe and plays from there at
        // once, instead of decoding forward through the
        // catch-up frames — that decode-forward is what made
        // 2.1.14's skip lag, stick and go washed out. The
        // landing is on the keyframe (a few seconds before the
        // exact target), the way official VLC's fast-seek lands.
        // Resume/start-time seeks below stay precise (the
        // single-arg setTime) — only user skips use fast-seek.
        val base = pendingSeekTarget ?: positionMs
        val target = SeekHelper.clampSeek(base, delta, durationMs)
        pendingSeekTarget = target
        positionMs = target
        seekSettleUntilMs = System.currentTimeMillis() + 1400L
        pendingSeekJob?.cancel()
        pendingSeekJob = seekScope.launch {
            // 2.1.16 (N1): setTime returns the time it actually
            // seeked to (the keyframe for a fast-seek) — use it
            // for positionMs, so the progress bar doesn't jump
            // back from the optimistic target when the poll
            // corrects it. Only trust a landing within 30s
            // before the target; anything else falls back to
            // the target.
            val landed = runCatching { engine?.player?.setTime(target, true) }.getOrNull()
            if (landed != null && landed >= 0L && landed <= target && target - landed <= 30000L) {
                positionMs = landed
            }
            // 2.1.0: the seek is really issued now — watch it.
            seekWatchTarget = target
            seekWatchFast = true
            seekWatchSinceMs = System.currentTimeMillis()
            pendingSeekTarget = null
            // 2.0.4 (seek fix): give the player a second to actually move
            // before the poll is allowed to overwrite the target again.
            seekSettleUntilMs = System.currentTimeMillis() + 1000L
        }
        pokeControls()
        // Patch 7: a real skip pops the design's seek-flash circle.
        if (kotlin.math.abs(delta) >= 1000L) {
            seekFlash = (delta > 0) to System.currentTimeMillis()
        }
    }
    // Patch 7: the design's A–B loop pill cycles A → B → clear,
    // with toasts (the gear sheet keeps its Set A / Set B / Clear
    // buttons on the same state).
    fun cycleAB() {
        when {
            abA == null -> {
                abA = positionMs; ab = null
                status = "A–B loop: A set at ${TimeFormatter.format(positionMs)}"
            }
            ab == null -> {
                val a = abA!!
                if (positionMs - a < 2000) {
                    status = "Pick a point at least 2 s after A"
                    pokeControls()
                    return
                }
                ab = a to positionMs
                status = "Looping ${TimeFormatter.format(a)} → ${TimeFormatter.format(positionMs)}"
            }
            else -> {
                abA = null; ab = null
                status = "A–B loop cleared"
            }
        }
        pokeControls()
    }
    // Patch 7: the design's transport prev / next. Prev restarts
    // the video if more than 5s in, else plays the previous video.
    fun playPrev() {
        // The VLC screen has no previous item (no queue) — Prev
        // just restarts the video from the start.
        runCatching { engine?.player?.setTime(0) }
        positionMs = 0
        pokeControls()
    }
    fun playNext() {
        if (nextItem != null) onPlayNext(nextItem)
        pokeControls()
    }
    fun cycleSpeed() {
        val next = when (speed) { 1f -> 1.5f; 1.5f -> 2f; 2f -> 0.5f; else -> 1f }
        speed = next
        runCatching { engine?.player?.setRate(next) }
        pokeControls()
    }
    // 1.9.1 (P10): the Volume chip cycles 100 → 50 → off → 100,
    // driving the VLC player volume (0–200 internally) and
    // persisting the session level + the per-video level.
    fun cycleVolume() {
        volumePct = when (volumePct) { 100 -> 50; 50 -> 0; else -> 100 }
        vlcPrefs.edit().putInt("volume_pct", volumePct).apply()
        if (rememberVolume(context)) saveVolumeFor(context, item.path, volumePct / 100f)
        runCatching { engine?.player?.setVolume(clampVlcVolume(volumePct)) }
        status = if (volumePct == 0) "Volume off" else "Volume $volumePct%"
        pokeControls()
    }
    fun cycleAudioTrack() {
        pokeControls()
        val list = audioTracks
        if (list.isEmpty()) { status = "No audio tracks found"; return }
        if (list.size <= 1) { status = "Only 1 audio track"; return }
        val current = engine?.player?.audioTrack
        val curIndex = list.indexOfFirst { it.id == current }.coerceAtLeast(0)
        val next = list[(curIndex + 1) % list.size]
        runCatching { engine?.player?.setAudioTrack(next.id) }
        status = "Audio track ${curIndex + 2} of ${list.size}"
    }
    fun replayAt(pos: Long) {
        // Deinterlace / rotation changed: re-play the same file at the
        // saved position. Speed, volume and delays survive on the player.
        pendingSeekMs = pos
        pendingSeekTries = 0
        trackChoiceApplied = false
        // 2.1.6 (B4): the setup rides into play() explicitly —
        // the new params default to 1.0/100/0, which would reset
        // the user's speed and volume on every re-play.
        runCatching {
            engine?.play(
                item.path, deinterlaceOn, deinterlaceMode, rotation,
                rate = speed, volumePct = volumePct,
                audioDelayMs = audioDelayMs, spuDelayMs = spuDelayMs,
                eqPreset = eqPreset
            )
        }
    }
    fun recreateEngine() {
        // Brightness / contrast / saturation changed: they live in the
        // LibVLC options, so the engine itself must be rebuilt.
        pendingSeekMs = positionMs
        pendingSeekTries = 0
        restartNonce++
    }

    // 1.9.1 (P10): the chips name the track — "Audio · English",
    // "Subtitles · English" / "Subtitles · Off" — not "Audio 1/2".
    val audioLabel = run {
        val cur = audioTracks.firstOrNull { it.id == engine?.player?.audioTrack }
        val name = cur?.name?.trim().orEmpty()
        if (name.isNotBlank()) "Audio · $name" else "Audio"
    }
    val subLabel = when {
        !subsOn -> "Subtitles · Off"
        (engine?.player?.spuTrack ?: -1) < 0 -> "Subtitles · Off"
        else -> {
            val cur = spuTracks.firstOrNull { it.id == engine?.player?.spuTrack }
            val name = cur?.name?.trim().orEmpty()
            if (name.isNotBlank()) "Subtitles · " + name.substringBefore(" ").take(12) else "Subtitles"
        }
    }

    // The VLC surface is sized by VLC itself (best-fit / fill) — the
    // aspect modes above do the work, so no manual sizing is needed
    // here the way PlayerScreen does it.

    // Patch 1.3.1: when the engine failed to start, the error
    // state at the bottom of this screen shows instead — the
    // player UI below only exists when the engine exists
    // (smart-cast inside the branch).
    val prevItem = if (queueIndex >= 0) queue.getOrNull(queueIndex - 1) else null
    if (engine != null) {
    Box(
        modifier = Modifier.fillMaxSize().background(Color.Black)
            .focusRequester(rootFocus)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                // Locked: no seeking or toggling from the remote.
                if (locked) return@onPreviewKeyEvent false
                interactionTick++
                val uiVisible = showControls || panel != null || sheet != null || ended
                when (event.key) {
                    Key.MediaFastForward -> { seekBy(skipMs); true }
                    Key.MediaRewind -> { seekBy(-skipMs); true }
                    Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> {
                        if (engine.player.isPlaying) engine.player.pause() else engine.player.play()
                        pokeControls(); true
                    }
                    Key.DirectionLeft, Key.DirectionRight ->
                        if (uiVisible) false
                        else { seekBy(if (event.key == Key.DirectionLeft) -skipMs else skipMs); true }
                    Key.DirectionUp, Key.DirectionDown, Key.DirectionCenter, Key.Enter ->
                        if (uiVisible) false
                        else { pokeControls(); true }
                    else -> false
                }
            }
    ) {
        AndroidView(
            factory = { ctx ->
                // 2.1.6 (B5): the binding's VLCVideoLayout — video
                // + subtitle SurfaceViews managed by VideoHelper.
                // The layout existing is enough to attach: the
                // helper handles surface creation timing, the way
                // the official app relies on it.
                VLCVideoLayout(ctx).also { layout ->
                    videoLayoutRef = layout
                    surfaceReady = true
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // Patch 1.3.1: Play as audio — the video stays attached (so the
        // audio keeps playing) under a black audio card.
        if (playAsAudio) {
            Box(
                Modifier.fillMaxSize().background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("♪", fontSize = 72.sp, color = Primary)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        item.name, fontSize = 24.sp, color = Color.White,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 48.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "${TimeFormatter.format(positionMs)} / ${TimeFormatter.format(durationMs)}",
                        fontSize = 18.sp, color = Muted
                    )
                }
            }
        }

        // Tap to show / hide the controls — same transparent overlay as
        // PlayerScreen, above the SurfaceView. Locked: taps do nothing.
        Box(
            modifier = Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(onTap = {
                        if (!locked) { showControls = !showControls; interactionTick++ }
                    })
                }
        )

        // Patch 7: the design's VideoPlayer layout — full-bleed video,
        // top bar + centre transport + bottom bar + side sheets, with
        // the top/bottom scrims behind the controls. (VLC renders
        // subtitles natively, so there is no Compose cue overlay here
        // the way the Media3 player has one.)
        val controlsVisible = showControls && panel == null && sheet == null && !ended && !locked
        if (controlsVisible) {
            Box(
                Modifier.align(Alignment.TopCenter).fillMaxWidth().height(144.dp)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.8f), Color.Transparent)
                        )
                    )
            )
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(256.dp)
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.55f),
                                Color.Black.copy(alpha = 0.9f)
                            )
                        )
                    )
            )
        }
        M3PlayerHud(
            title = item.name,
            meta = videoMeta?.let { "${it.resolution} · ${it.videoCodec} · ${it.audioCodec}" }
                ?: if (vlcResolution.isNotBlank()) "$vlcResolution  •  ${containerOf(item)}" else containerOf(item),
            resBadge = videoMeta?.resolution?.substringBefore(" ") ?: vlcResolution,
            codecBadge = videoMeta?.videoCodec ?: "",
            // 2.1.14: the decoder is automatic and hardware
            // decoding is the default, so the HW badge always
            // shows. (libvlc can fall back to software, but for
            // this box/file HW decode is what runs.)
            showHwBadge = true,
            visible = controlsVisible,
            modifier = Modifier.align(Alignment.TopCenter)
                .padding(start = 24.dp, end = 24.dp, top = 20.dp),
            onBack = onExit,
            status = status
        )
        M3VideoPlayerTransport(
            isPlaying = isPlaying,
            ended = ended,
            onPrev = ::playPrev,
            onSeekBack = { seekBy(-skipMs) },
            onPlayPause = {
                if (ended) {
                    runCatching { engine.player.setTime(0) }
                    positionMs = 0; ended = false
                    runCatching { engine.player.play() }
                } else if (engine.player.isPlaying) engine.player.pause() else engine.player.play()
            },
            onSeekForward = { seekBy(skipMs) },
            onNext = ::playNext,
            playFocus = playPauseFocus,
            // M10 (2.0.2): Down from play goes to the seek slider.
            seekFocus = seekFocus,
            visible = controlsVisible,
            modifier = Modifier.align(Alignment.Center)
        )
        M3PlayerDock(
            positionMs = positionMs,
            durationMs = durationMs,
            bufferedFraction = 0f,
            speed = speed,
            skipSec = skipSec,
            audioLabel = audioLabel,
            subLabel = subLabel,
            aspectLabel = aspectLabel(aspectMode),
            abLabel = when {
                abA == null -> "A–B loop"
                ab == null -> "Set B"
                else -> "Clear loop"
            },
            abBadge = when {
                abA == null -> ""
                ab == null -> "A"
                else -> "A–B"
            },
            abActive = abA != null,
            // 2.1.12: video is always VLC — the dock's engine label
            // is fixed, and the engine button below is a no-op.
            engineLabel = "VLC",
            onSeekTo = { ms ->
                val t = SeekHelper.clampSeek(positionMs, ms - positionMs, durationMs)
                // 2.1.16: fast-seek, as in seekBy — the seek bar
                // drag jumps to the keyframe and plays at once.
                // setTime returns the landing time (N1) — use it
                // for positionMs when it is a plausible keyframe.
                val landed = runCatching { engine.player.setTime(t, true) }.getOrNull()
                positionMs = if (landed != null && landed >= 0L && landed <= t && t - landed <= 30000L) landed else t
                // 2.1.0 (audit N1): arm the settle window like
                // seekBy does — a scrub seek that doesn't is
                // overwritten by the 500ms poll with the
                // not-yet-moved position ("bar moved, then backed").
                seekSettleUntilMs = System.currentTimeMillis() + 1000L
                // 2.1.0: watch the scrub seek for the stall check.
                seekWatchTarget = t
                seekWatchFast = true
                seekWatchSinceMs = System.currentTimeMillis()
                pokeControls()
            },
            onSeekBy = ::seekBy,
            onAudio = { sheet = "audio" },
            onSubtitles = { sheet = "subs" },
            onSpeed = { sheet = "speed" },
            onAspect = { sheet = "aspect" },
            onAB = ::cycleAB,
            onEngine = { /* 2.1.12: no engine to switch to */ },
            onInfo = { sheet = "info" },
            onPip = onEnterPip,
            onGear = { panel = "gear" },
            seekFocus = seekFocus,
            // M10 (2.0.2): Up from seek goes to play/pause.
            playPauseFocus = playPauseFocus,
            // M11 (2.0.2): focus returns here when the gear sheet closes.
            gearFocus = gearFocus,
            visible = controlsVisible,
            modifier = Modifier.align(Alignment.BottomCenter)
                // 2.0.2 (gridlines fix 6): dock 24dp from the screen
                // edge, matching the top bar (was 32dp).
                .padding(start = 24.dp, end = 24.dp, bottom = 20.dp)
        )
        // The seek-flash circles (700ms seek-pop).
        seekFlash?.let { (forward, _) ->
            M3SeekFlash(
                forward = forward, skipSec = skipSec, visible = true,
                modifier = Modifier.align(if (forward) Alignment.CenterEnd else Alignment.CenterStart)
                    .padding(horizontal = 80.dp)
            )
        }
        // The paused badge — paused AND the controls hidden.
        M3PausedBadge(
            visible = !isPlaying && !showControls && !ended && !locked,
            modifier = Modifier.align(Alignment.Center)
        )

        // 2.1.0 (motion batch, audit MOT-20): the loading
        // indicator — centred, the app's existing ZephLoading,
        // shown while libVLC opens or buffers and gone the
        // moment Playing fires (see the event handler).
        // 2.1.14: only while the video is NOT actually playing.
        // VLC keeps sending Buffering events while it works
        // through a heavy file even after Playing, so the old
        // condition left the spinner up over a playing video —
        // the VLC app shows no loading icon while playing.
        if (buffering && !isPlaying && !ended) {
            ZephLoading(modifier = Modifier.align(Alignment.Center))
        }

        // The design's side sheets (Audio / Subs / Speed / Aspect /
        // Engine / Info), sliding in from the right.
        // 2.1.0 (motion batch, audit MOT-16): same fix as
        // PlayerScreen — the last sheet kind stays composed while
        // the sheet plays its exit slide.
        var lastSheet by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(sheet) { if (sheet != null) lastSheet = sheet }
        val shownSheet = sheet ?: lastSheet
        if (shownSheet != null) {
            M3PlayerSheet(
                title = when (shownSheet) {
                    "audio" -> "Audio track"
                    "subs" -> "Subtitles"
                    "speed" -> "Playback speed"
                    "aspect" -> "Aspect ratio"
                    else -> "Media information"
                },
                onClose = { sheet = null },
                focusRequester = panelFocus,
                visible = sheet != null
            ) {
                when (shownSheet) {
                    "audio" -> {
                        if (audioTracks.isEmpty()) {
                            Text("No audio tracks in this file.", fontSize = 20.sp, color = Muted)
                        }
                        val selectedAudio = engine.player.audioTrack
                        audioTracks.forEachIndexed { i, track ->
                            M3PlayerSheetRadioRow(
                                option = M3PlayerSheetOption(
                                    track.id.toString(),
                                    track.name?.trim().orEmpty().ifBlank { "Track ${i + 1}" },
                                    "",
                                    track.id == selectedAudio
                                ),
                                onClick = {
                                    runCatching { engine.player.setAudioTrack(track.id) }
                                    status = "Audio track changed"
                                    sheet = null
                                },
                                focusRequester = if (i == 0) panelFocus else null
                            )
                        }
                    }
                    "subs" -> {
                        val selectedSpu = if (subsOn) engine.player.spuTrack else -1
                        M3PlayerSheetRadioRow(
                            option = M3PlayerSheetOption("off", "Off", "", selectedSpu < 0),
                            onClick = {
                                subsOn = false
                                runCatching { engine.player.setSpuTrack(-1) }
                                settings.edit().putBoolean("subtitles_on", false).apply()
                                status = "Subtitles off"
                                sheet = null
                            },
                            focusRequester = panelFocus
                        )
                        spuTracks.forEach { track ->
                            M3PlayerSheetRadioRow(
                                option = M3PlayerSheetOption(
                                    track.id.toString(),
                                    track.name?.trim().orEmpty().ifBlank { "Track" },
                                    "",
                                    track.id == selectedSpu
                                ),
                                onClick = {
                                    subsOn = true
                                    runCatching { engine.player.setSpuTrack(track.id) }
                                    settings.edit().putBoolean("subtitles_on", true).apply()
                                    status = "Subtitles: ${track.name?.trim().orEmpty()}"
                                    sheet = null
                                }
                            )
                        }
                        M3PlayerSheetRadioRow(
                            option = M3PlayerSheetOption(
                                "load", "Load from file…",
                                "Put an .srt, .ass or .vtt beside the video", false
                            ),
                            onClick = {
                                status = "Subtitles are found automatically next to the video"
                                sheet = null
                            }
                        )
                    }
                    "speed" -> {
                        listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).forEachIndexed { i, s ->
                            M3PlayerSheetRadioRow(
                                option = M3PlayerSheetOption(
                                    s.toString(),
                                    if (s == 1f) "Normal" else "${"%.2f".format(java.util.Locale.US, s).trimEnd('0').trimEnd('.')}×",
                                    "",
                                    speed == s
                                ),
                                onClick = {
                                    speed = s
                                    runCatching { engine.player.setRate(s) }
                                    status = if (s == 1f) "Speed normal" else "Speed ${s}×"
                                    sheet = null
                                },
                                focusRequester = if (i == 0) panelFocus else null
                            )
                        }
                    }
                    "aspect" -> {
                        AspectMode.values().forEachIndexed { i, mode ->
                            M3PlayerSheetRadioRow(
                                option = M3PlayerSheetOption(
                                    mode.name, aspectLabel(mode),
                                    when (mode) {
                                        AspectMode.FIT -> "Keep original proportions"
                                        AspectMode.FILL -> "Crop to remove black bars"
                                        AspectMode.ZOOM -> "Crop and zoom in 1.25×"
                                        AspectMode.STRETCH -> "Distort to fill the display"
                                        AspectMode.RATIO_16_9 -> "Widescreen"
                                        AspectMode.RATIO_4_3 -> "Classic"
                                    },
                                    aspectMode == mode
                                ),
                                onClick = { aspectMode = mode; sheet = null },
                                focusRequester = if (i == 0) panelFocus else null
                            )
                        }
                    }
                    "info" -> {
                        infoRows.forEach { (label, value) ->
                            M3PlayerSheetInfoRow(
                                icon = when (label) {
                                    "Video" -> Icons.Filled.Movie
                                    "Audio" -> Icons.Filled.GraphicEq
                                    "File" -> Icons.Filled.Storage
                                    else -> Icons.Filled.Info
                                },
                                overline = label,
                                headline = value
                            )
                        }
                    }
                }
            }
        }

        if (panel == "gear") {
            Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                VlcGearSheet(
                    item = item,
                    positionMs = positionMs,
                    speed = speed,
                    onSpeed = { s -> speed = s; runCatching { engine.player.setRate(s) }; pokeControls() },
                    loopMode = loopMode,
                    onLoop = { mode -> loopMode = mode; settings.edit().putInt("loop_mode", mode).apply(); pokeControls() },
                    shuffleOn = shuffleOn,
                    onShuffle = { on -> shuffleOn = on; settings.edit().putBoolean("shuffle_on", on).apply(); pokeControls() },
                    abA = abA,
                    ab = ab,
                    onSetA = { abA = positionMs; ab = null; status = "A set at ${TimeFormatter.format(positionMs)}"; pokeControls() },
                    onSetB = {
                        val a = abA
                        if (a == null) status = "Set A first"
                        else if (positionMs <= a) status = "B must be after A"
                        else { ab = a to positionMs; status = "A–B repeat on" }
                        pokeControls()
                    },
                    onClearAB = { abA = null; ab = null; pokeControls() },
                    sleepMin = sleepMin,
                    onSleep = { mins ->
                        sleepMin = mins
                        sleepUntilMs = if (mins == 0) 0L else System.currentTimeMillis() + mins * 60_000L
                        status = if (mins == 0) "Sleep timer off" else "Sleep timer: $mins min"
                        pokeControls()
                    },
                    sleepRemainingMin = if (sleepUntilMs > 0) ((sleepUntilMs - System.currentTimeMillis()) / 60_000L).toInt().coerceAtLeast(0) else 0,
                    onStepFrame = {
                        if (!engine.player.isPlaying) seekBy(33) else status = "Pause first, then step"
                        pokeControls()
                    },
                    onSeekTo = { ms ->
                        val t = SeekHelper.clampSeek(positionMs, ms - positionMs, durationMs)
                        // 2.1.16: fast-seek, as in seekBy — the seek bar
                        // drag jumps to the keyframe and plays at once.
                        // setTime returns the landing time (N1) — use it
                        // for positionMs when it is a plausible keyframe.
                        val landed = runCatching { engine.player.setTime(t, true) }.getOrNull()
                        positionMs = if (landed != null && landed >= 0L && landed <= t && t - landed <= 30000L) landed else t
                        // 2.1.0 (audit N1): settle window, as in the
                        // dock's onSeekTo above.
                        seekSettleUntilMs = System.currentTimeMillis() + 1000L
                        // 2.1.0: watch the scrub seek for the stall check.
                        seekWatchTarget = t
                        seekWatchFast = true
                        seekWatchSinceMs = System.currentTimeMillis()
                        pokeControls()
                    },
                    onStatus = { status = it },
                    audioTracks = audioTracks,
                    selectedAudioId = engine.player.audioTrack,
                    onAudioTrack = { id ->
                        runCatching { engine.player.setAudioTrack(id) }
                        status = "Audio track changed"; pokeControls()
                    },
                    spuTracks = spuTracks,
                    selectedSpuId = if (subsOn) engine.player.spuTrack else -1,
                    onSpuTrack = { id ->
                        if (id < 0) { subsOn = false; runCatching { engine.player.setSpuTrack(-1) } }
                        else { subsOn = true; runCatching { engine.player.setSpuTrack(id) } }
                        settings.edit().putBoolean("subtitles_on", subsOn).apply()
                        pokeControls()
                    },
                    audioDelayMs = audioDelayMs,
                    onAudioDelay = { ms ->
                        audioDelayMs = ms
                        vlcPrefs.edit().putLong("audio_delay_ms", ms).apply()
                        runCatching { engine.player.setAudioDelay(vlcDelayUs(ms)) }
                        pokeControls()
                    },
                    spuDelayMs = spuDelayMs,
                    onSpuDelay = { ms ->
                        spuDelayMs = ms
                        vlcPrefs.edit().putLong("spu_delay_ms", ms).apply()
                        runCatching { engine.player.setSpuDelay(vlcDelayUs(ms)) }
                        pokeControls()
                    },
                    volumePct = volumePct,
                    onVolume = { pct ->
                        volumePct = pct
                        vlcPrefs.edit().putInt("volume_pct", pct).apply()
                        runCatching { engine.player.setVolume(clampVlcVolume(pct)) }
                        pokeControls()
                    },
                    eqPreset = eqPreset,
                    onEqPreset = { preset ->
                        eqPreset = preset
                        vlcPrefs.edit().putInt("eq_preset", preset).apply()
                        runCatching {
                            engine.player.setEqualizer(
                                if (preset < 0) MediaPlayer.Equalizer.create()
                                else MediaPlayer.Equalizer.createFromPreset(preset)
                            )
                        }
                        pokeControls()
                    },
                    aspectMode = aspectMode,
                    onAspect = { aspectMode = it; pokeControls() },
                    rotation = rotation,
                    onRotation = { deg ->
                        rotation = deg
                        replayAt(positionMs)
                        status = if (deg == 0) "Rotation off" else "Rotated $deg°"
                        pokeControls()
                    },
                    deinterlaceOn = deinterlaceOn,
                    onDeinterlace = { on ->
                        deinterlaceOn = on
                        vlcPrefs.edit().putBoolean("deinterlace_on", on).apply()
                        replayAt(positionMs)
                        pokeControls()
                    },
                    deinterlaceMode = deinterlaceMode,
                    onDeinterlaceMode = { mode ->
                        deinterlaceMode = mode
                        vlcPrefs.edit().putString("deinterlace_mode", mode).apply()
                        if (deinterlaceOn) replayAt(positionMs)
                        pokeControls()
                    },
                    brightness = brightness,
                    onBrightness = { v ->
                        brightness = v
                        vlcPrefs.edit().putFloat("brightness", v).apply()
                        recreateEngine()
                    },
                    contrast = contrast,
                    onContrast = { v ->
                        contrast = v
                        vlcPrefs.edit().putFloat("contrast", v).apply()
                        recreateEngine()
                    },
                    saturation = saturation,
                    onSaturation = { v ->
                        saturation = v
                        vlcPrefs.edit().putFloat("saturation", v).apply()
                        recreateEngine()
                    },
                    chapters = chapters,
                    onChapter = { index ->
                        runCatching { engine.player.setChapter(index) }
                        pokeControls()
                    },
                    // 2.1.14: the per-file decoder mode is gone
                    // with the automatic decoder — no hwDecMode
                    // or onHwDecMode params any more.
                    onEnterPip = onEnterPip,
                    // Patch 1.3.1: Lock, Save Playlist, Play as audio,
                    // Video information.
                    onLock = { locked = true; panel = null },
                    onSavePlaylist = {
                        val name = LibraryStores.nextPlaylistName(context)
                        queue.forEach { LibraryStores.addToPlaylist(context, name, it.path) }
                        status = "Saved ${queue.size} videos to $name"
                        pokeControls()
                    },
                    playAsAudio = playAsAudio,
                    onPlayAsAudio = { playAsAudio = it; pokeControls() },
                    videoInfo = infoRows,
                    onClose = { panel = null },
                    onFileDeleted = onExit,
                    focusRequester = panelFocus
                )
            }
        }

        // Patch 1.3.1: locked — only the unlock button is on screen.
        // Patch 7: M3 (no glass) — the lock overlay is rebuilt on a
        // plain surface, so GlassButton is gone.
        // M12 (2.0.1): the button is the focus target when locked
        // (lockedFocus), so OK unlocks it. Back also unlocks.
        if (locked) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                ZephButton(
                    "🔒 Locked — press OK to unlock",
                    onClick = { locked = false },
                    modifier = Modifier.focusRequester(lockedFocus)
                )
            }
        }

        if (ended) {
            Column(
                modifier = Modifier.align(Alignment.Center)
                    .background(
                        MaterialTheme.colorScheme.surfaceContainerHigh,
                        RoundedCornerShape(32.dp)
                    )
                    .border(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant,
                        RoundedCornerShape(32.dp)
                    )
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(if (nextItem != null) "Up next" else "You finished", fontSize = 22.sp, color = Primary)
                Spacer(modifier = Modifier.height(8.dp))
                Text(nextItem?.name ?: item.name, fontSize = 28.sp, color = White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(modifier = Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (nextItem != null) TvButton("Play now", Modifier.focusRequester(endedFocus)) { onPlayNext(nextItem) }
                    else TvButton("Back", Modifier.focusRequester(endedFocus)) { onExit() }
                    if (nextItem != null) TvButton("Back") { onExit() }
                }
            }
        }
    }
    } else {
        // 2.1.12: the engine is not ready. While it is still
        // loading, say so. Once loading is done and the engine
        // is still null, LibVLC could not start — there is no
        // Media3 fallback any more, so say so plainly and offer
        // a way back instead of hanging on a switching screen.
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            if (engineLoading) {
                Text("Preparing VLC…", color = Color.White, fontSize = 20.sp)
            } else {
                val errorFocus = remember { FocusRequester() }
                LaunchedEffect(Unit) { runCatching { errorFocus.requestFocus() } }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("VLC could not start", color = Color.White, fontSize = 24.sp)
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        "The player library did not start for this file.",
                        color = Muted, fontSize = 18.sp
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    TvButton("Back to library", Modifier.focusRequester(errorFocus)) { onExit() }
                }
            }
        }
    }
}

// 2.1.6 (B11): the video SurfaceView inside a VLCVideoLayout,
// for surface.setFrameRate. Depth-first, the video surface is
// inflated before the subtitle one, so the first SurfaceView
// found is the video surface. Returns null when the layout is
// gone; a not-yet-created surface is a harmless no-op for
// setFrameRate.
private fun findVideoSurface(layout: VLCVideoLayout?): Surface? {
    if (layout == null) return null
    fun walk(v: View): SurfaceView? {
        if (v is SurfaceView) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                walk(v.getChildAt(i))?.let { return it }
            }
        }
        return null
    }
    return walk(layout)?.holder?.surface
}
