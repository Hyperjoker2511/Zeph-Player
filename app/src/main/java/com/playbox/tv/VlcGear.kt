package com.playbox.tv

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.libvlc.MediaPlayer

// ---------- Patch 7 (LibVLC gear sheet) ----------
// Same four tabs as the Media3 gear, but with the features only
// LibVLC can do: subtitle delay, audio delay, volume to 200%, VLC
// equalizer presets, deinterlace, brightness / contrast /
// saturation and chapters. Playback / bookmarks / sleep / A–B are
// the same as the Media3 gear.
//
// 2.1.2: rebuilt as the same single vertical list of M3 ListItem
// rows as the Media3 gear (see PlayerGear.kt) — no tabs, D-pad
// Up/Down + OK, Back steps sub-list -> settings list -> panel
// closed, and every close lands focus on the Play button. The
// Audio row opens every audio track in the file as M3 radio rows
// (LibVLC names the tracks, so multi-language files show their
// languages); selecting one switches audio immediately.

@Composable
internal fun VlcGearSheet(
    item: VideoItem,
    positionMs: Long,
    speed: Float,
    onSpeed: (Float) -> Unit,
    loopMode: Int,
    onLoop: (Int) -> Unit,
    shuffleOn: Boolean,
    onShuffle: (Boolean) -> Unit,
    abA: Long?,
    ab: Pair<Long, Long>?,
    onSetA: () -> Unit,
    onSetB: () -> Unit,
    onClearAB: () -> Unit,
    sleepMin: Int,
    onSleep: (Int) -> Unit,
    sleepRemainingMin: Int,
    onStepFrame: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onStatus: (String) -> Unit,
    audioTracks: List<MediaPlayer.TrackDescription>,
    selectedAudioId: Int,
    onAudioTrack: (Int) -> Unit,
    spuTracks: List<MediaPlayer.TrackDescription>,
    selectedSpuId: Int,
    onSpuTrack: (Int) -> Unit,
    audioDelayMs: Long,
    onAudioDelay: (Long) -> Unit,
    spuDelayMs: Long,
    onSpuDelay: (Long) -> Unit,
    volumePct: Int,
    onVolume: (Int) -> Unit,
    eqPreset: Int,
    onEqPreset: (Int) -> Unit,
    aspectMode: AspectMode,
    onAspect: (AspectMode) -> Unit,
    rotation: Int,
    onRotation: (Int) -> Unit,
    deinterlaceOn: Boolean,
    onDeinterlace: (Boolean) -> Unit,
    deinterlaceMode: String,
    onDeinterlaceMode: (String) -> Unit,
    brightness: Float,
    onBrightness: (Float) -> Unit,
    contrast: Float,
    onContrast: (Float) -> Unit,
    saturation: Float,
    onSaturation: (Float) -> Unit,
    chapters: List<MediaPlayer.Chapter>,
    onChapter: (Int) -> Unit,
    onSwitchEngine: () -> Unit,
    // 2.1.4: the per-file decoder pin (null = Global, follows
    // Settings) and its change callback, so the mode can be changed
    // from inside the player — before this, no UI could change it.
    hwDecMode: String?,
    onHwDecMode: (String?) -> Unit,
    onEnterPip: () -> Unit,
    onLock: () -> Unit,
    onSavePlaylist: () -> Unit,
    playAsAudio: Boolean,
    onPlayAsAudio: (Boolean) -> Unit,
    videoInfo: List<Pair<String, String>>,
    onClose: () -> Unit,
    onFileDeleted: () -> Unit,
    focusRequester: FocusRequester
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // 2.1.9: the file's actions (favourite / playlist / share /
    // delete) live here now that the Details page is gone — the
    // top rows of this panel, easy to see while watching.
    var isFav by remember { mutableStateOf(LibraryStores.isFavourite(context, item.path)) }
    var playlistNames by remember { mutableStateOf(LibraryStores.playlistNames(context)) }
    var confirmDelete by remember { mutableStateOf(false) }
    // 2.1.9: Delete in flight — the row stays live while the first
    // delete runs on IO, so a quick second confirm would delete an
    // already-gone file and wrongly report failure. Ignore the row
    // until the first delete settles.
    var deleteRunning by remember { mutableStateOf(false) }
    // Patch 7: Delete — only for files on the device (local path
    // or content://). Network files (SMB/FTP) cannot be deleted
    // from here, so they get no Delete row at all.
    val canDelete = item.path.startsWith("/") || item.path.startsWith("content://")
    // 2.1.0 (audit N26): the platform delete-consent flow. When a
    // delete needs the user's approval (a MediaStore file this app
    // doesn't own, Android 11+), deleteVideoFile returns the
    // consent sender; this launcher shows the system approval and,
    // on OK, the file is gone — clear its library entries and
    // close the player. On refusal, say so plainly.
    val deleteConsentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            forgetDeletedItem(context, item)
            onFileDeleted()
        } else {
            deleteRunning = false
            onStatus("Couldn't delete this file")
        }
    }
    // D8: Share — the file itself when MediaStore knows it (a
    // content:// URI, never a raw file://), else the name + path
    // as text. No FileProvider exists in the app.
    fun shareItem() {
        scope.launch(Dispatchers.IO) {
            val uri = mediaStoreUriFor(context, item)
            withContext(Dispatchers.Main) {
                val intent = if (uri != null) {
                    Intent(Intent.ACTION_SEND).apply {
                        type = if (item.isVideo) "video/*" else "audio/*"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                } else {
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, "${item.name}\n${item.path}")
                    }
                }
                context.startActivity(Intent.createChooser(intent, "Share ${item.name}"))
            }
        }
    }

    // 2.1.4: the effective decoder mode for the summary row and the
    // Global radio sub — the per-file pin when one exists, else the
    // Settings default.
    val effectiveHwDec = hwDecMode ?: hwDecPref(context)
    val hwDecLabel = when (effectiveHwDec) {
        "full" -> "Full"
        "decode" -> "Decode"
        else -> "Off"
    }
    // null = the main list; otherwise the open sub-list.
    var section by remember { mutableStateOf<String?>(null) }
    // M14 (2.0.1): Close is reachable via Up from the first row.
    val closeFocus = remember { FocusRequester() }
    var marks by remember { mutableStateOf(bookmarks(context, item.path)) }

    // 2.1.2: Back inside a sub-list goes back to the main list.
    // This handler registers after the screen's BackHandler, so it
    // wins while a sub-list is open; on the main list it is disabled
    // and the screen's handler closes the panel.
    BackHandler(enabled = section != null) { section = null }

    // 2.1.2: focus the first row of whichever list is showing, so
    // focus is never lost when a sub-list opens or closes.
    LaunchedEffect(section) {
        delay(120)
        runCatching { focusRequester.requestFocus() }
    }

    val audioSummary = audioTracks.firstOrNull { it.id == selectedAudioId }?.name?.trim()?.takeIf { it.isNotBlank() }
        ?: if (audioTracks.isEmpty()) "No audio tracks" else "${audioTracks.size} tracks"
    val subSummary = if (selectedSpuId < 0) "Off"
        else spuTracks.firstOrNull { it.id == selectedSpuId }?.name?.trim()?.takeIf { it.isNotBlank() } ?: "On"
    val speedSummary = if (speed == 1f) "Normal" else "${speed}×"
    val resizeSummary = aspectLabel(aspectMode) + if (rotation != 0) " · ${rotation}°" else ""
    val sleepSummary = if (sleepMin == 0) "Off" else "$sleepMin min · $sleepRemainingMin min left"
    val loopSummary = when (loopMode) { 1 -> "One"; 2 -> "All"; else -> "Off" }
    val abSummary = when {
        ab != null -> "Repeating ${TimeFormatter.format(ab.first)} – ${TimeFormatter.format(ab.second)}"
        abA != null -> "A set at ${TimeFormatter.format(abA)} — now set B"
        else -> "Loop one part of the video"
    }
    val sectionTitle = when (section) {
        "audio" -> "Audio track"
        "subtitles" -> "Subtitles"
        "speed" -> "Playback speed"
        "decoder" -> "Decoder"
        "resize" -> "Resize mode"
        "sleep" -> "Sleep timer"
        "loop" -> "Loop"
        "ab" -> "A–B repeat"
        "jump" -> "Jump to time"
        "bookmarks" -> "Bookmarks"
        "playlists" -> "Add to playlist"
        "picture" -> "Picture"
        "chapters" -> "Chapters"
        "info" -> "Video information"
        else -> "Player settings · LibVLC"
    }
    // The first row of the shown list: Up goes to Close, and it is
    // the row focus lands on when the list opens.
    val firstRow = Modifier.focusRequester(focusRequester)
        .focusProperties { up = closeFocus }

    Column(
        modifier = Modifier.width(440.dp).fillMaxHeight()
            .background(
                MaterialTheme.colorScheme.surfaceContainer,
                RoundedCornerShape(topStart = 32.dp, bottomStart = 32.dp)
            )
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(topStart = 32.dp, bottomStart = 32.dp))
            .padding(24.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(sectionTitle, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurface)
            M3GearButton("Close", modifier = Modifier.focusRequester(closeFocus)) { onClose() }
        }
        Spacer(modifier = Modifier.height(16.dp))
        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (section != null) {
                item {
                    M3SettingsRow("‹ Back", "Back to settings", modifier = firstRow, showChevron = false) { section = null }
                }
            }
            when (section) {
                null -> {
                    item {
                        M3SettingsRow(if (isFav) "Favourite" else "Add to favourites", if (isFav) "Saved in Favourites" else "Save in Favourites", modifier = firstRow, showChevron = false) {
                            isFav = LibraryStores.toggleFavourite(context, item.path)
                            onStatus(if (isFav) "Added to favourites" else "Removed from favourites")
                        }
                    }
                    item {
                        M3SettingsRow("Add to playlist", "Save to a playlist") { section = "playlists" }
                    }
                    item {
                        M3SettingsRow("Share", "Send this file to another app", showChevron = false) { shareItem() }
                    }
                    if (canDelete) {
                        item {
                            M3SettingsRow("Delete", "Delete this file from your device", showChevron = false) { if (!deleteRunning) confirmDelete = true }
                        }
                    }
                    item {
                        M3SettingsRow("Audio track", audioSummary) { section = "audio" }
                    }
                    item {
                        M3SettingsRow("Subtitles", subSummary) { section = "subtitles" }
                    }
                    item {
                        M3SettingsRow("Playback speed", speedSummary) { section = "speed" }
                    }
                    item {
                        M3SettingsRow("Decoder", "LibVLC · $hwDecLabel") { section = "decoder" }
                    }
                    item {
                        M3SettingsRow("Resize mode", resizeSummary) { section = "resize" }
                    }
                    item {
                        M3SettingsRow("Sleep timer", sleepSummary) { section = "sleep" }
                    }
                    item {
                        M3SettingsRow("Loop", loopSummary) { section = "loop" }
                    }
                    item {
                        M3SettingsRow("Shuffle", if (shuffleOn) "On" else "Off", showChevron = false) {
                            onShuffle(!shuffleOn)
                            onStatus(if (!shuffleOn) "Shuffle on" else "Shuffle off")
                        }
                    }
                    item {
                        M3SettingsRow("A–B repeat", abSummary) { section = "ab" }
                    }
                    item {
                        M3SettingsRow("Jump to time", "Back or forward 1 or 5 minutes") { section = "jump" }
                    }
                    item {
                        M3SettingsRow("Frame by frame", "Steps 1/30 of a second", showChevron = false) { onStepFrame() }
                    }
                    item {
                        M3SettingsRow("Bookmarks", if (marks.isEmpty()) "None saved" else "${marks.size} saved") { section = "bookmarks" }
                    }
                    item {
                        M3SettingsRow("Picture in picture", "Small window while you browse", showChevron = false) { onEnterPip() }
                    }
                    item {
                        M3SettingsRow("Lock player", "Locks the controls", showChevron = false) { onLock() }
                    }
                    item {
                        M3SettingsRow("Save playlist", "Saves this queue to the Library", showChevron = false) { onSavePlaylist() }
                    }
                    item {
                        M3SettingsRow("Play as audio", if (playAsAudio) "On" else "Off", showChevron = false) {
                            onPlayAsAudio(!playAsAudio)
                            onStatus(if (!playAsAudio) "Playing as audio" else "Video back on")
                        }
                    }
                    item {
                        M3SettingsRow("Picture", "Deinterlace, brightness, contrast, saturation") { section = "picture" }
                    }
                    item {
                        M3SettingsRow("Chapters", if (chapters.isEmpty()) "No chapters" else "${chapters.size} chapters") { section = "chapters" }
                    }
                    item {
                        M3SettingsRow("Video information", "Resolution, codecs, tracks") { section = "info" }
                    }
                }
                "audio" -> {
                    item {
                        M3GearSection("Track") {
                            if (audioTracks.isEmpty()) {
                                Text("No audio tracks found.", fontSize = 18.sp, color = Muted)
                            } else {
                                audioTracks.forEachIndexed { i, track ->
                                    M3PlayerSheetRadioRow(
                                        option = M3PlayerSheetOption(
                                            track.id.toString(),
                                            track.name?.trim().orEmpty().ifBlank { "Track ${i + 1}" },
                                            "",
                                            track.id == selectedAudioId
                                        ),
                                        onClick = { onAudioTrack(track.id) }
                                    )
                                }
                            }
                        }
                    }
                    item {
                        M3GearSection("Volume") {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                M3GearButton("−10%") { onVolume((volumePct - 10).coerceAtLeast(0)) }
                                Text("$volumePct%", fontSize = 20.sp, color = White, modifier = Modifier.width(80.dp))
                                M3GearButton("+10%") { onVolume((volumePct + 10).coerceAtMost(200)) }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text("100% is the file's own level. Up to 200% for quiet files.", fontSize = 16.sp, color = Muted)
                        }
                    }
                    item {
                        M3GearSection("Equalizer") {
                            val presets = (0 until MediaPlayer.Equalizer.getPresetCount())
                                .map { it to MediaPlayer.Equalizer.getPresetName(it) }
                            M3PlayerSheetRadioRow(
                                option = M3PlayerSheetOption("eqflat", "Flat", "", eqPreset < 0),
                                onClick = { onEqPreset(-1) }
                            )
                            presets.forEach { (idx, name) ->
                                M3PlayerSheetRadioRow(
                                    option = M3PlayerSheetOption("eq$idx", name, "", eqPreset == idx),
                                    onClick = { onEqPreset(idx) }
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text("VLC's own equalizer — presets only on this engine.", fontSize = 16.sp, color = Muted)
                        }
                    }
                    item {
                        M3GearSection("Audio delay") {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                M3GearButton("−50 ms") { onAudioDelay((audioDelayMs - 50).coerceAtLeast(-500)) }
                                Text("${audioDelayMs} ms", fontSize = 20.sp, color = White, modifier = Modifier.width(110.dp))
                                M3GearButton("+50 ms") { onAudioDelay((audioDelayMs + 50).coerceAtMost(500)) }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text("Positive moves the sound later, negative moves it earlier. −500 to +500 ms.", fontSize = 16.sp, color = Muted)
                        }
                    }
                }
                "subtitles" -> {
                    item {
                        M3GearSection("Track") {
                            M3PlayerSheetRadioRow(
                                option = M3PlayerSheetOption("off", "Off", "", selectedSpuId < 0),
                                onClick = { onSpuTrack(-1) }
                            )
                            spuTracks.forEach { track ->
                                M3PlayerSheetRadioRow(
                                    option = M3PlayerSheetOption(
                                        track.id.toString(),
                                        track.name?.trim().orEmpty().ifBlank { "Track" },
                                        "",
                                        track.id == selectedSpuId
                                    ),
                                    onClick = { onSpuTrack(track.id) }
                                )
                            }
                            if (spuTracks.isEmpty()) Text("No subtitles in this file. VLC also finds a subtitle file sitting next to the video, by itself.", fontSize = 18.sp, color = Muted)
                        }
                    }
                    item {
                        M3GearSection("Subtitle delay") {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                M3GearButton("−50 ms") { onSpuDelay((spuDelayMs - 50).coerceAtLeast(-500)) }
                                Text("${spuDelayMs} ms", fontSize = 20.sp, color = White, modifier = Modifier.width(110.dp))
                                M3GearButton("+50 ms") { onSpuDelay((spuDelayMs + 50).coerceAtMost(500)) }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text("Positive moves the subtitles later, negative moves them earlier. −500 to +500 ms.", fontSize = 16.sp, color = Muted)
                        }
                    }
                    item {
                        Text("Size, colour and background follow Settings → Subtitles, and apply the next time a video starts.", fontSize = 16.sp, color = Muted)
                    }
                }
                "speed" -> {
                    item {
                        M3GearSection("Speed") {
                            listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 4f).forEach { s ->
                                M3PlayerSheetRadioRow(
                                    option = M3PlayerSheetOption("speed$s", if (s == 1f) "Normal" else "${s}×", "", speed == s),
                                    onClick = { onSpeed(s) }
                                )
                            }
                        }
                    }
                }
                "decoder" -> {
                    item {
                        M3GearSection("Engine") {
                            M3GearButton("Switch to Media3") { onSwitchEngine() }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text("Media3 is the lighter engine — use it when this file plays fine on it.", fontSize = 16.sp, color = Muted)
                        }
                    }
                    item {
                        M3GearSection("Decoding for this file") {
                            listOf(
                                null to ("Global" to "Follows Settings — $hwDecLabel"),
                                "full" to ("Full" to "The VLC app's default — fastest"),
                                "decode" to ("Decode" to "Hardware, direct rendering off"),
                                "off" to ("Off" to "Software decoding — slowest")
                            ).forEach { (mode, labels) ->
                                val (label, sub) = labels
                                M3PlayerSheetRadioRow(
                                    option = M3PlayerSheetOption("hwdec$mode", label, sub, hwDecMode == mode),
                                    onClick = { onHwDecMode(mode) }
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text("Changing the decoder restarts this file in the new mode, at the saved position.", fontSize = 16.sp, color = Muted)
                        }
                    }
                }
                "resize" -> {
                    item {
                        M3GearSection("Aspect") {
                            listOf(AspectMode.FIT to "Fit", AspectMode.FILL to "Fill", AspectMode.ZOOM to "Zoom").forEach { (mode, label) ->
                                M3PlayerSheetRadioRow(
                                    option = M3PlayerSheetOption("aspect$label", label, "", aspectMode == mode),
                                    onClick = { onAspect(mode) }
                                )
                            }
                        }
                    }
                    item {
                        M3GearSection("Rotation") {
                            listOf(0, 90, 180, 270).forEach { deg ->
                                M3PlayerSheetRadioRow(
                                    option = M3PlayerSheetOption("rot$deg", "$deg°", "", rotation == deg),
                                    onClick = { onRotation(deg) }
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text("The video restarts at the same position when you rotate it.", fontSize = 16.sp, color = Muted)
                        }
                    }
                }
                "sleep" -> {
                    item {
                        M3GearSection("Sleep timer") {
                            listOf(0, 15, 30, 60, 90).forEach { mins ->
                                M3PlayerSheetRadioRow(
                                    option = M3PlayerSheetOption("sleep$mins", if (mins == 0) "Off" else "$mins min", "", sleepMin == mins),
                                    onClick = { onSleep(mins) }
                                )
                            }
                            if (sleepMin > 0) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Text("Playback stops in $sleepRemainingMin min", fontSize = 18.sp, color = Periwinkle)
                            }
                        }
                    }
                }
                "loop" -> {
                    item {
                        M3GearSection("Loop") {
                            listOf("Off" to 0, "One" to 1, "All" to 2).forEach { (label, mode) ->
                                M3PlayerSheetRadioRow(
                                    option = M3PlayerSheetOption("loop$label", label, "", loopMode == mode),
                                    onClick = { onLoop(mode) }
                                )
                            }
                        }
                    }
                }
                "ab" -> {
                    item {
                        M3GearSection("A–B repeat") {
                            Text(abSummary, fontSize = 18.sp, color = Muted)
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                M3GearButton("Set A") { onSetA() }
                                M3GearButton("Set B") { onSetB() }
                                M3GearButton("Clear") { onClearAB() }
                            }
                        }
                    }
                }
                "jump" -> {
                    item {
                        M3GearSection("Jump to time") {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                M3GearButton("−5 min") { onSeekTo(positionMs - 5 * 60_000L) }
                                M3GearButton("−1 min") { onSeekTo(positionMs - 60_000L) }
                                M3GearButton("+1 min") { onSeekTo(positionMs + 60_000L) }
                                M3GearButton("+5 min") { onSeekTo(positionMs + 5 * 60_000L) }
                            }
                        }
                    }
                }
                "bookmarks" -> {
                    item {
                        M3GearSection("Bookmarks") {
                            M3GearButton("Save bookmark at ${TimeFormatter.format(positionMs)}") {
                                addBookmark(context, item.path, positionMs)
                                marks = bookmarks(context, item.path)
                                onStatus("Bookmark saved at ${TimeFormatter.format(positionMs)}")
                            }
                            if (marks.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(8.dp))
                                marks.forEach { ms ->
                                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        M3GearButton(TimeFormatter.format(ms)) { onSeekTo(ms) }
                                        M3GearButton("✕ ${TimeFormatter.format(ms)}") {
                                            removeBookmark(context, item.path, ms)
                                            marks = bookmarks(context, item.path)
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(8.dp))
                                }
                            }
                        }
                    }
                }
                "picture" -> {
                    item {
                        M3GearSection("Deinterlace") {
                            M3PlayerSheetRadioRow(
                                option = M3PlayerSheetOption("deintoff", "Off", "", !deinterlaceOn),
                                onClick = { onDeinterlace(false) }
                            )
                            listOf("bob" to "Bob", "yadif" to "Yadif").forEach { (mode, label) ->
                                M3PlayerSheetRadioRow(
                                    option = M3PlayerSheetOption("deint$mode", label, "", deinterlaceOn && deinterlaceMode == mode),
                                    onClick = {
                                        onDeinterlaceMode(mode)
                                        onDeinterlace(true)
                                    }
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text("For old interlaced video (DVD rips, TV recordings). Bob is smoother, Yadif is sharper. The video restarts at the same position.", fontSize = 16.sp, color = Muted)
                        }
                    }
                    item {
                        M3GearSection("Brightness") {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                M3GearButton("−") { onBrightness((brightness - 0.1f).coerceAtLeast(0.5f)) }
                                Text(String.format("%.1f", brightness), fontSize = 20.sp, color = White, modifier = Modifier.width(60.dp))
                                M3GearButton("+") { onBrightness((brightness + 0.1f).coerceAtMost(2f)) }
                            }
                        }
                    }
                    item {
                        M3GearSection("Contrast") {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                M3GearButton("−") { onContrast((contrast - 0.1f).coerceAtLeast(0.5f)) }
                                Text(String.format("%.1f", contrast), fontSize = 20.sp, color = White, modifier = Modifier.width(60.dp))
                                M3GearButton("+") { onContrast((contrast + 0.1f).coerceAtMost(2f)) }
                            }
                        }
                    }
                    item {
                        M3GearSection("Saturation") {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                M3GearButton("−") { onSaturation((saturation - 0.1f).coerceAtLeast(0f)) }
                                Text(String.format("%.1f", saturation), fontSize = 20.sp, color = White, modifier = Modifier.width(60.dp))
                                M3GearButton("+") { onSaturation((saturation + 0.1f).coerceAtMost(3f)) }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text("1.0 is the file as it is. Changing any of these rebuilds the player — the video restarts at the same position.", fontSize = 16.sp, color = Muted)
                        }
                    }
                }
                "chapters" -> {
                    item {
                        M3GearSection("Chapters") {
                            if (chapters.isEmpty()) {
                                Text("No chapters in this file.", fontSize = 18.sp, color = Muted)
                            } else {
                                chapters.forEachIndexed { i, chapter ->
                                    val label = chapter.name?.takeIf { it.isNotBlank() } ?: "Chapter ${i + 1}"
                                    M3SettingsRow(label, TimeFormatter.format(chapter.timeOffset), showChevron = false) { onChapter(i) }
                                }
                            }
                        }
                    }
                }
                "playlists" -> {
                    playlistNames.forEach { name ->
                        item {
                            M3SettingsRow(name, "Add to this playlist", showChevron = false) {
                                LibraryStores.addToPlaylist(context, name, item.path)
                                onStatus("Added to $name")
                            }
                        }
                    }
                    item {
                        M3SettingsRow("New playlist", "Create a playlist with this video", showChevron = false) {
                            val name = LibraryStores.nextPlaylistName(context)
                            LibraryStores.addToPlaylist(context, name, item.path)
                            playlistNames = LibraryStores.playlistNames(context)
                            onStatus("Added to $name")
                        }
                    }
                }
                "info" -> {
                    item {
                        M3GearSection("Video information") {
                            videoInfo.forEach { (label, value) ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text(label, fontSize = 18.sp, color = Muted, modifier = Modifier.width(170.dp))
                                    Text(value, fontSize = 18.sp, color = White, modifier = Modifier.weight(1f))
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                            }
                        }
                    }
                }
            }
        }
    }
    // 2.1.9: Delete — confirm first, then delete on IO and close
    // the player when the file is gone.
    if (confirmDelete) {
        ZephDialog(
            title = "Delete this file?",
            text = "\"${item.name}\" will be deleted from your device. This can't be undone.",
            confirmText = "Delete",
            onConfirm = {
                confirmDelete = false
                deleteRunning = true
                scope.launch(Dispatchers.IO) {
                    val outcome = deleteVideoFile(context, item)
                    withContext(Dispatchers.Main) {
                        when (outcome) {
                            DeleteOutcome.Deleted -> onFileDeleted()
                            DeleteOutcome.Failed -> { deleteRunning = false; onStatus("Couldn't delete this file") }
                            is DeleteOutcome.NeedsConsent -> runCatching {
                                deleteConsentLauncher.launch(
                                    IntentSenderRequest.Builder(outcome.intentSender).build()
                                )
                            }.onFailure { deleteRunning = false; onStatus("Couldn't delete this file") }
                        }
                    }
                }
            },
            dismissText = "Keep",
            onDismiss = { confirmDelete = false }
        )
    }
}
