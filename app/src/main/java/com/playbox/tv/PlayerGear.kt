package com.playbox.tv

import android.content.Context
import android.content.Intent
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---------- Patch 5 (Qwen player gear) ----------
// The gear sheet: Playback / Subtitles / Audio / Video, expanding from
// the same bottom panel. Everything here is real and works on Media3.
// What Media3 cannot do is said plainly in the sheet, not faked:
// subtitle delay, audio delay, volume above 100%, brightness /
// contrast / saturation, deinterlace and filters all need LibVLC
// (Patch 7). Chapters also need the LibVLC engine.

/** The audio effects, attached to the player's audio session. Created
 * in PlayerScreen (they must outlive the sheet) and handed here. */
internal class AudioFx(val eq: Equalizer?, val loud: LoudnessEnhancer?)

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

// ---------- 2.1.2: the settings panel is one vertical list ----------
// The old panel was a row of tabs (Playback / Subtitles / Audio /
// Video / Info) over pill buttons — two-dimensional navigation that
// was hard to drive with a remote, and the pills are not M3. The
// 2.1.2 panel is a single vertical list of proper M3 ListItem rows
// (M3SettingsRow): D-pad Up/Down moves through it, OK opens a row.
// A row that has options opens a sub-list in the same panel; Back
// steps sub-list -> settings list -> panel closed, and every close
// lands focus on the Play button (the screen's focus effect does
// that — this sheet never keeps focus for itself). Audio is the
// first row and opens the file's audio tracks as M3 radio rows with
// language + channel + codec — the cycle button is gone, because on
// multi-audio files it only ever looked at the first track group
// and reported "Only 1 audio track".

@Composable
internal fun GearSheet(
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
    subOptions: List<SubOption>,
    selectedSubId: String?,
    onSubOption: (SubOption) -> Unit,
    // 2.1.2: the full audio list (every track in the file), not a
    // cycle button. The Audio row opens this list as radio rows.
    audioOptions: List<AudioOption>,
    selectedAudioId: String?,
    onAudioOption: (AudioOption) -> Unit,
    volumePct: Int,
    onVolume: (Int) -> Unit,
    audioFx: AudioFx?,
    eqEnabled: Boolean,
    onEqEnabled: (Boolean) -> Unit,
    loudnessPct: Int,
    onLoudness: (Int) -> Unit,
    aspectMode: AspectMode,
    onAspect: (AspectMode) -> Unit,
    rotation: Int,
    onRotation: (Int) -> Unit,
    onSwitchEngine: (() -> Unit)? = null,
    onEnterPip: (() -> Unit)? = null,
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

    // null = the main list; otherwise the open sub-list.
    var section by remember { mutableStateOf<String?>(null) }
    // M14 (2.0.1): Close is reachable via Up from the first row.
    val closeFocus = remember { FocusRequester() }
    var marks by remember { mutableStateOf(bookmarks(context, item.path)) }
    var subSize by remember { mutableStateOf(subStyle(context).sizeSp) }
    var subColor by remember { mutableStateOf(context.getSharedPreferences(SUB_STYLE_PREFS, Context.MODE_PRIVATE).getString("color", "white") ?: "white") }
    var subBg by remember { mutableStateOf(context.getSharedPreferences(SUB_STYLE_PREFS, Context.MODE_PRIVATE).getString("background", "black") ?: "black") }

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

    val audioSummary = audioOptions.firstOrNull { it.id == selectedAudioId }?.label
        ?: if (audioOptions.isEmpty()) "No audio tracks" else "${audioOptions.size} tracks"
    val subSummary = subOptions.firstOrNull { it.id == selectedSubId }?.label ?: "Off"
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
        "info" -> "Video information"
        else -> "Player settings"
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
                        M3SettingsRow("Decoder", "Media3 · Switch to LibVLC") { section = "decoder" }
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
                        M3SettingsRow("Picture in picture", "Small window while you browse", showChevron = false) { onEnterPip?.invoke() }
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
                        M3SettingsRow("Video information", "Resolution, codecs, tracks") { section = "info" }
                    }
                }
                "audio" -> {
                    item {
                        M3GearSection("Track") {
                            if (audioOptions.isEmpty()) {
                                Text("No audio tracks in this file.", fontSize = 18.sp, color = Muted)
                            }
                            audioOptions.forEach { opt ->
                                M3PlayerSheetRadioRow(
                                    option = M3PlayerSheetOption(opt.id, opt.label, opt.sub, opt.id == selectedAudioId),
                                    onClick = { onAudioOption(opt) }
                                )
                            }
                        }
                    }
                    item {
                        M3GearSection("Volume") {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                M3GearButton("−") { onVolume((volumePct - 10).coerceAtLeast(0)) }
                                Text(if (volumePct == 0) "Off" else "$volumePct%", fontSize = 20.sp, color = White, modifier = Modifier.width(70.dp))
                                M3GearButton("+") { onVolume((volumePct + 10).coerceAtMost(100)) }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text("The device volume for this video. Remembered per video when \"Remember volume\" is on.", fontSize = 16.sp, color = Muted)
                        }
                    }
                    item {
                        M3GearSection("Equalizer") {
                            val eq = audioFx?.eq
                            if (eq == null) {
                                Text("Equalizer is not available for this playback yet.", fontSize = 18.sp, color = Muted)
                            } else {
                                M3GearButton(if (eqEnabled) "Equalizer: On" else "Equalizer: Off") { onEqEnabled(!eqEnabled) }
                                if (eqEnabled) {
                                    Spacer(modifier = Modifier.height(12.dp))
                                    val presets = (0 until eq.numberOfPresets).map { it.toShort() to eq.getPresetName(it.toShort()) }
                                    M3GearButton("Flat") { (0 until eq.numberOfBands).forEach { eq.setBandLevel(it.toShort(), 0) } }
                                    presets.forEach { (idx, name) ->
                                        M3PlayerSheetRadioRow(
                                            option = M3PlayerSheetOption("eq$idx", name, "", false),
                                            onClick = { runCatching { eq.usePreset(idx) } }
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(12.dp))
                                    val (minLevel, maxLevel) = eq.bandLevelRange.let { it[0].toInt() to it[1].toInt() }
                                    (0 until eq.numberOfBands).forEach { band ->
                                        val freq = eq.getCenterFreq(band.toShort()) / 1000
                                        val freqLabel = if (freq >= 1000) "${freq / 1000}k Hz" else "$freq Hz"
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            Text(freqLabel, fontSize = 18.sp, color = White, modifier = Modifier.width(90.dp))
                                            M3GearButton("−") {
                                                val cur = eq.getBandLevel(band.toShort())
                                                eq.setBandLevel(band.toShort(), (cur - 200).coerceAtLeast(minLevel).toShort())
                                            }
                                            Text(
                                                "${eq.getBandLevel(band.toShort()) / 100} dB",
                                                fontSize = 18.sp, color = Muted, modifier = Modifier.width(80.dp)
                                            )
                                            M3GearButton("+") {
                                                val cur = eq.getBandLevel(band.toShort())
                                                eq.setBandLevel(band.toShort(), (cur + 200).coerceAtMost(maxLevel).toShort())
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(8.dp))
                                    }
                                }
                            }
                        }
                    }
                    item {
                        M3GearSection("Loudness") {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                M3GearButton("−") { onLoudness((loudnessPct - 10).coerceAtLeast(0)) }
                                Text("$loudnessPct%", fontSize = 20.sp, color = White, modifier = Modifier.width(70.dp))
                                M3GearButton("+") { onLoudness((loudnessPct + 10).coerceAtMost(100)) }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text("Boosts quiet audio. 0% is off — this is the night-mode control.", fontSize = 16.sp, color = Muted)
                        }
                    }
                    item {
                        Text("Audio delay and volume above 100% live on the LibVLC engine — switch engines in the Decoder row.", fontSize = 16.sp, color = Muted)
                    }
                }
                "subtitles" -> {
                    item {
                        M3GearSection("Track") {
                            subOptions.forEach { opt ->
                                M3PlayerSheetRadioRow(
                                    option = M3PlayerSheetOption(opt.id, opt.label, "", opt.id == selectedSubId),
                                    onClick = { onSubOption(opt) }
                                )
                            }
                            if (subOptions.size <= 1) Text("No subtitles in this file.", fontSize = 18.sp, color = Muted)
                        }
                    }
                    item {
                        M3GearSection("Size") {
                            listOf("S" to 18f, "M" to 24f, "L" to 32f, "XL" to 40f).forEach { (label, size) ->
                                M3PlayerSheetRadioRow(
                                    option = M3PlayerSheetOption("size$label", label, "", subSize == size),
                                    onClick = {
                                        subSize = size
                                        setSubStyle(context, "size_sp", size)
                                    }
                                )
                            }
                        }
                    }
                    item {
                        M3GearSection("Colour") {
                            listOf("white", "yellow", "cyan", "green").forEach { c ->
                                M3PlayerSheetRadioRow(
                                    option = M3PlayerSheetOption("color$c", c.replaceFirstChar { it.uppercase() }, "", subColor == c),
                                    onClick = {
                                        subColor = c
                                        setSubStyle(context, "color", c)
                                    }
                                )
                            }
                        }
                    }
                    item {
                        M3GearSection("Background") {
                            listOf("black", "none").forEach { b ->
                                M3PlayerSheetRadioRow(
                                    option = M3PlayerSheetOption("bg$b", b.replaceFirstChar { it.uppercase() }, "", subBg == b),
                                    onClick = {
                                        subBg = b
                                        setSubStyle(context, "background", b)
                                    }
                                )
                            }
                        }
                    }
                    item {
                        Text("Subtitle delay lives on the LibVLC engine — switch engines in the Decoder row.", fontSize = 16.sp, color = Muted)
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
                            if (onSwitchEngine != null) {
                                M3GearButton("Switch to LibVLC") { onSwitchEngine() }
                            } else {
                                Text("Engine switching is not available here.", fontSize = 18.sp, color = Muted)
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text("LibVLC plays the formats Media3 cannot, and adds subtitle / audio delay, deinterlace, brightness / contrast / saturation, volume to 200% and chapters.", fontSize = 16.sp, color = Muted)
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
                            Text("Rotates the picture. Check it on the TV — sideways videos vary by file.", fontSize = 16.sp, color = Muted)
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
