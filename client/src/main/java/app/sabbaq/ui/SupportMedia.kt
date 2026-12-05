package app.sabbaq.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import app.sabbaq.R
import app.sabbaq.payments.ReceiptImage
import app.sabbaq.support.SupportAttachment
import app.sabbaq.support.SupportConversation
import app.sabbaq.support.SupportFiles
import app.sabbaq.support.SupportRepository
import java.io.File
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Message words with their web links underlined and tappable (opened by the system browser); with [trusted] (the support
 * team's messages, audit 31-14) Sabbaq's own pages and phone numbers too: a page opens inside Sabbaq, a number opens the
 * dialler with it typed, never a call.
 */
@Composable
internal fun LinkifiedText(text: String, style: TextStyle, modifier: Modifier = Modifier, trusted: Boolean = false) {
    val links = remember(text, trusted) { SupportConversation.links(text, trusted) }
    val color = LocalContentColor.current
    val annotated = remember(text, color) {
        if (links.isEmpty()) AnnotatedString(text) else buildAnnotatedString {
            var at = 0
            links.forEach { range ->
                append(text.substring(at, range.first))
                withLink(LinkAnnotation.Url(text.substring(range), TextLinkStyles(SpanStyle(color = color, textDecoration = TextDecoration.Underline)))) {
                    append(text.substring(range))
                }
                at = range.last + 1
            }
            append(text.substring(at))
        }
    }
    // The platform handler throws when no app opens the link (no browser): a tap must never crash Sabbaq.
    val context = androidx.compose.ui.platform.LocalContext.current
    val safe = remember(context) {
        object : androidx.compose.ui.platform.UriHandler {
            override fun openUri(uri: String) {
                SupportConversation.inAppPage(uri)?.let { InAppLinks.open(it); return }
                val action = if (uri.startsWith("tel:")) android.content.Intent.ACTION_DIAL else android.content.Intent.ACTION_VIEW
                runCatching {
                    context.startActivity(android.content.Intent(action, android.net.Uri.parse(uri))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalUriHandler provides safe) {
        Text(annotated, style = style, modifier = modifier)
    }
}

/** A photo in a message: a thumbnail that opens full screen; [localFile] is a not yet sent photo. */
@Composable
internal fun SupportImage(path: String?, localFile: String?, modifier: Modifier = Modifier) {
    var file by remember(path, localFile) { mutableStateOf(localFile?.let(::File)?.takeIf { it.isFile } ?: path?.let(SupportFiles::cached)) }
    var failed by remember(path, localFile) { mutableStateOf(false) }
    var attempt by remember(path, localFile) { mutableStateOf(0) }
    var thumb by remember(path, localFile) { mutableStateOf<ImageBitmap?>(null) }
    var open by remember { mutableStateOf(false) }
    LaunchedEffect(path, localFile, attempt) {
        if (file == null && path != null) {
            file = SupportFiles.fetch(path)
            failed = file == null
        }
        file?.let { f -> thumb = withContext(Dispatchers.IO) { decodeScaled(f, 640) }; failed = thumb == null }
    }
    val cd = stringResource(R.string.sup_photo_cd)
    Box(
        modifier.size(220.dp, 180.dp).clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.08f))
            .clickable(role = Role.Image) { if (thumb != null) open = true else if (failed) { failed = false; attempt++ } }
            .semantics { contentDescription = cd },
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = thumb
        when {
            bitmap != null -> Image(bitmap, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            failed -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Outlined.BrokenImage, contentDescription = null)
                Text(stringResource(R.string.sup_media_retry), style = MaterialTheme.typography.labelSmall)
            }
            else -> CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
        }
    }
    if (open) file?.let { f ->
        Dialog(onDismissRequest = { open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            var full by remember { mutableStateOf<ImageBitmap?>(null) }
            var fullFailed by remember { mutableStateOf(false) }
            var fullAttempt by remember { mutableStateOf(0) }
            LaunchedEffect(f, fullAttempt) {
                fullFailed = false
                // The cache may have dropped the file since the thumbnail (audit 19 M-05): it is fetched again.
                val source = if (f.isFile) f else path?.let { SupportFiles.fetch(it) }?.also { file = it }
                full = source?.let { withContext(Dispatchers.IO) { decodeScaled(it, 1600) } }
                fullFailed = full == null
            }
            Box(Modifier.fillMaxSize().background(Color.Black).clickable { open = false }, contentAlignment = Alignment.Center) {
                val shown = full
                when {
                    shown != null -> Image(shown, contentDescription = cd, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                    fullFailed -> androidx.compose.material3.TextButton(onClick = { fullAttempt++ }) {
                        Text(stringResource(R.string.sup_media_retry), color = Color.White)
                    }
                    else -> CircularProgressIndicator(color = Color.White)
                }
                IconButton(onClick = { open = false }, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.sup_close_photo), tint = Color.White)
                }
            }
        }
    }
}

private fun decodeScaled(file: File, maxSide: Int): ImageBitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
    BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
}.getOrNull()

/** One voice note plays at a time across the screen; starting another stops the first. */
object SupportVoicePlayback {
    data class Now(val key: String, val playing: Boolean, val positionMs: Int, val durationMs: Int, val speed: Float = 1f)

    private var player: MediaPlayer? = null
    private val _now = MutableStateFlow<Now?>(null)
    val now = _now.asStateFlow()

    private var focus: android.media.AudioFocusRequest? = null
    private var audio: android.media.AudioManager? = null
    private val speech = android.media.AudioAttributes.Builder()
        .setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build()

    /** Plays with the phone's audio focus; a call or another app taking it pauses the note. */
    fun toggle(context: android.content.Context, key: String, file: File) {
        audio = audio ?: context.applicationContext.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager
        toggle(key, file)
    }

    private fun takeFocus(): Boolean {
        val manager = audio ?: return true
        if (android.os.Build.VERSION.SDK_INT < 26) return true
        val request = focus ?: android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(speech)
            .setOnAudioFocusChangeListener { change ->
                if (change == android.media.AudioManager.AUDIOFOCUS_LOSS) stop()
                else if (change < 0) player?.let { p -> runCatching { if (p.isPlaying) p.pause() }; _now.value = _now.value?.copy(playing = false) }
            }.build().also { focus = it }
        return runCatching { manager.requestAudioFocus(request) }.getOrDefault(android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED) !=
            android.media.AudioManager.AUDIOFOCUS_REQUEST_FAILED
    }

    private fun dropFocus() {
        val request = focus ?: return
        if (android.os.Build.VERSION.SDK_INT >= 26) runCatching { audio?.abandonAudioFocusRequest(request) }
    }

    fun toggle(key: String, file: File) {
        val current = _now.value
        val active = player
        if (current?.key == key && active != null) {
            // A player in its error state throws on any call (audit 04 3.10): it is stopped, never a crash.
            val playing = runCatching { if (active.isPlaying) active.pause() else if (takeFocus()) active.start(); active.isPlaying }.getOrNull()
                ?: return stop()
            _now.value = current.copy(playing = playing)
            return
        }
        stop()
        val media = MediaPlayer()
        // Prepared off the main thread (audit 04 3.10: prepare() read the file and set up the decoder on it), and started
        // when ready, only if it is still the one asked for.
        val queued = runCatching {
            media.setAudioAttributes(speech)
            media.setDataSource(file.path)
            media.setOnCompletionListener { if (player === media) stop() }
            media.setOnErrorListener { _, _, _ -> if (player === media) stop(); true }
            media.setOnPreparedListener { ready ->
                if (player !== ready) return@setOnPreparedListener
                if (!takeFocus() || runCatching { ready.start() }.isFailure) { stop(); return@setOnPreparedListener }
                _now.value = Now(key, true, 0, runCatching { ready.duration }.getOrDefault(0).coerceAtLeast(0))
            }
            player = media
            _now.value = Now(key, false, 0, 0)
            media.prepareAsync()
        }.isSuccess
        if (!queued) { if (player === media) player = null; runCatching { media.release() }; _now.value = null }
    }

    /** Moves the playing note to [ms] (the slider, audit 31-14). */
    fun seek(key: String, ms: Int) {
        val current = _now.value?.takeIf { it.key == key } ?: return
        val active = player ?: return
        if (runCatching { active.seekTo(ms.coerceIn(0, current.durationMs.coerceAtLeast(0))) }.isSuccess) _now.value = current.copy(positionMs = ms)
    }

    /** 1× or 1.5× (audit 31-14); kept for the note playing now. */
    fun setSpeed(key: String, speed: Float) {
        val current = _now.value?.takeIf { it.key == key } ?: return
        val active = player ?: return
        val playing = runCatching { active.isPlaying }.getOrDefault(false)
        // Setting the speed starts a paused player on some versions: paused again when it was.
        if (runCatching { active.playbackParams = active.playbackParams.setSpeed(speed); if (!playing) active.pause() }.isSuccess) {
            _now.value = current.copy(speed = speed, playing = playing)
        }
    }

    /** Called every few hundred milliseconds by the visible player to move its progress. */
    fun tick() {
        val active = player ?: return
        val current = _now.value ?: return
        _now.value = current.copy(positionMs = runCatching { active.currentPosition }.getOrDefault(current.positionMs),
            playing = runCatching { active.isPlaying }.getOrDefault(false))
    }

    fun stop() {
        player?.let { runCatching { it.stop() }; runCatching { it.release() } }
        player = null
        _now.value = null
        dropFocus()
    }
}

/** A voice note: play or pause, progress and length; downloaded on the first tap. */
@Composable
internal fun SupportVoice(path: String?, localFile: String?, durationMs: Int?, modifier: Modifier = Modifier) {
    val key = path ?: localFile ?: return
    val now by SupportVoicePlayback.now.collectAsState()
    val mine = now?.takeIf { it.key == key }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var loading by remember(key) { mutableStateOf(false) }
    var failed by remember(key) { mutableStateOf(false) }
    LaunchedEffect(mine?.playing) {
        while (mine?.playing == true) { SupportVoicePlayback.tick(); delay(250) }
    }
    val total = (mine?.durationMs?.takeIf { it > 0 } ?: durationMs ?: 0)
    val label = if (mine != null) "${voiceClock(mine.positionMs)} / ${voiceClock(total)}" else voiceClock(total)
    val playCd = stringResource(if (mine?.playing == true) R.string.sup_voice_pause else R.string.sup_voice_play)
    Row(modifier.widthIn(min = 200.dp).padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IconButton(onClick = {
            if (loading) return@IconButton
            scope.launch {
                failed = false
                // The spinner ends whatever the download does (audit 04 5.9).
                val file = try {
                    localFile?.let(::File)?.takeIf { it.isFile } ?: path?.let { loading = true; SupportFiles.fetch(it) }
                } finally {
                    loading = false
                }
                if (file == null) failed = true else SupportVoicePlayback.toggle(context, key, file)
            }
        }, modifier = Modifier.size(48.dp).semantics { contentDescription = playCd }) {
            if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
            else Icon(if (mine?.playing == true) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, contentDescription = null)
        }
        Column(Modifier.weight(1f)) {
            // Dragged to any point of the note (audit 31-14); a note not loaded yet shows its length only.
            androidx.compose.material3.Slider(
                value = if (mine != null && total > 0) (mine.positionMs.toFloat() / total).coerceIn(0f, 1f) else 0f,
                onValueChange = { f -> if (mine != null && total > 0) SupportVoicePlayback.seek(key, (f * total).toInt()) },
                enabled = mine != null && total > 0,
                colors = androidx.compose.material3.SliderDefaults.colors(thumbColor = LocalContentColor.current,
                    activeTrackColor = LocalContentColor.current, inactiveTrackColor = LocalContentColor.current.copy(alpha = 0.25f)),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (failed) stringResource(R.string.sup_media_retry) else "🎤 $label", style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.weight(1f))
                if (mine != null) androidx.compose.material3.TextButton(onClick = { SupportVoicePlayback.setSpeed(key, if (mine.speed > 1f) 1f else 1.5f) },
                    modifier = Modifier.heightIn(min = 48.dp)) { Text(if (mine.speed > 1f) "1.5×" else "1×", style = MaterialTheme.typography.labelMedium) }
            }
        }
    }
}

internal fun voiceClock(ms: Int): String {
    val seconds = (ms.coerceAtLeast(0) + 500) / 1000
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

/** The two reactions under a message, the reader's own first; tapping opens the picker. */
@Composable
fun ReactionPills(mine: String?, theirs: String?, onClick: (() -> Unit)?, modifier: Modifier = Modifier) {
    val shown = listOfNotNull(mine, theirs)
    if (shown.isEmpty()) return
    val cd = stringResource(R.string.sup_reactions_cd, shown.joinToString(" "))
    Surface(
        shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, shadowElevation = 1.dp,
        modifier = modifier.semantics { contentDescription = cd }.let { if (onClick != null) it.clickable(onClick = onClick) else it },
    ) {
        Text(shown.joinToString(" "), modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
    }
}

/** The emoji row a long press opens, plus «remove» when the reader has reacted. */
@Composable
fun ReactionMenu(expanded: Boolean, current: String?, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            SupportConversation.REACTIONS.forEach { emoji ->
                val selected = emoji == current
                Box(
                    Modifier.size(48.dp).clip(CircleShape)
                        .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f) else Color.Transparent)
                        .clickable(role = Role.Button) { onPick(emoji); onDismiss() },
                    contentAlignment = Alignment.Center,
                ) { Text(emoji, style = MaterialTheme.typography.titleLarge) }
            }
        }
        if (current != null) {
            DropdownMenuItem(text = { Text(stringResource(R.string.sup_reaction_remove)) },
                onClick = { onPick(current); onDismiss() })
        }
    }
}

/** Wraps Android's recorder: AAC in MP4 at a voice bit rate, so two minutes stay far under 2 MB. */
private class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    var startedAt = 0L
        private set

    fun start(target: File, onMaxReached: () -> Unit): Boolean {
        val media = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        val ok = runCatching {
            media.setAudioSource(MediaRecorder.AudioSource.MIC)
            media.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            media.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            media.setAudioChannels(1)
            media.setAudioSamplingRate(22_050)
            media.setAudioEncodingBitRate(32_000)
            media.setMaxDuration(SupportConversation.MAX_AUDIO_MS - 500)
            media.setOutputFile(target.path)
            media.setOnInfoListener { _, what, _ -> if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) onMaxReached() }
            media.prepare()
            media.start()
        }.isSuccess
        if (!ok) { runCatching { media.release() }; target.delete(); return false }
        recorder = media
        file = target
        startedAt = SystemClock.elapsedRealtime()
        return true
    }

    /** The recording and its length, or null when it failed or is too short to send. */
    fun stop(): SupportAttachment? {
        val media = recorder ?: return null
        val target = file
        val ms = (SystemClock.elapsedRealtime() - startedAt).toInt()
        val ok = runCatching { media.stop() }.isSuccess
        runCatching { media.release() }
        recorder = null
        file = null
        if (!ok || target == null || !target.isFile || target.length() == 0L || target.length() > app.sabbaq.network.SupabaseClient.MAX_SUPPORT_BYTES ||
            !SupportConversation.audioLengthOk(ms.coerceAtMost(SupportConversation.MAX_AUDIO_MS))) {
            target?.delete()
            return null
        }
        return SupportAttachment(target, audio = true, audioMs = ms.coerceAtMost(SupportConversation.MAX_AUDIO_MS))
    }

    fun cancel() {
        val media = recorder ?: return
        runCatching { media.stop() }
        runCatching { media.release() }
        file?.delete()
        recorder = null
        file = null
    }

    val active: Boolean get() = recorder != null
}

/**
 * The composer both sides use: attach a photo (Android's photo picker, no storage permission),
 * record a voice note (microphone permission asked on the first tap), the text field and send.
 * A staged photo or recording shows above the field and goes with the next send.
 */
@Composable
fun SupportMediaComposer(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    staged: SupportAttachment?,
    onStage: (SupportAttachment?) -> Unit,
    sendEnabled: Boolean,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    inputTag: String = "support-input",
    sendTag: String = "support-send",
    inputModifier: Modifier = Modifier,
    footer: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val recorder = remember { VoiceRecorder(context.applicationContext) }
    var recording by remember { mutableStateOf(false) }
    var elapsed by remember { mutableLongStateOf(0L) }
    var notice by remember { mutableStateOf<String?>(null) }
    var micDenied by remember { mutableStateOf(false) }
    val tooShort = stringResource(R.string.sup_record_short)
    val recordFailed = stringResource(R.string.sup_record_failed)
    val attachFailed = stringResource(R.string.sup_attach_failed)

    fun finishRecording() {
        if (!recorder.active) return
        val voice = recorder.stop()
        recording = false
        if (voice == null) notice = tooShort else { staged?.file?.delete(); onStage(voice) }
    }

    val latestFinish = androidx.compose.runtime.rememberUpdatedState { finishRecording() }
    // The newest attachment and callback when a later event uses them (audit 04 5.9: the picker's answer and the page
    // leaving read the ones of the composition that created them, and an old staged file was left in the cache).
    val latestStaged = androidx.compose.runtime.rememberUpdatedState(staged)
    val latestOnStage = androidx.compose.runtime.rememberUpdatedState(onStage)

    fun startRecording() {
        val target = SupportRepository.newOutboxFile(audio = true)
        if (target == null || !recorder.start(target) { scope.launch { latestFinish.value() } }) { notice = recordFailed; return }
        SupportVoicePlayback.stop()
        notice = null
        micDenied = false
        recording = true
    }

    val micPermission = rememberLauncherOrNull(ActivityResultContracts.RequestPermission()) { granted ->
        micDenied = !granted
        if (granted) startRecording()
    }
    val picker = rememberLauncherOrNull(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherOrNull
        scope.launch {
            val bytes = withContext(Dispatchers.IO) { ReceiptImage.jpeg(context, uri) }
            val photo = bytes?.let { SupportRepository.stageImage(it) }
            if (photo == null) notice = attachFailed else { latestStaged.value?.file?.delete(); notice = null; latestOnStage.value(photo) }
        }
    }
    // Leaving the page, or the app going to the background (where Android silences the microphone),
    // keeps what was recorded instead of losing it.
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) latestFinish.value()
            // The microphone granted in the system settings: the red line goes on return, not never.
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && micDenied &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) micDenied = false
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (recorder.active) recorder.stop()?.let { recorded -> latestStaged.value?.file?.delete(); latestOnStage.value(recorded) }
        }
    }
    LaunchedEffect(recording) {
        while (recording) { elapsed = SystemClock.elapsedRealtime() - recorder.startedAt; delay(200) }
    }

    Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 6.dp, modifier = modifier) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            staged?.let { attachment ->
                Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.weight(1f)) {
                        if (attachment.audio) SupportVoice(null, attachment.file.path, attachment.audioMs)
                        else Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(6.dp)) {
                            SupportImage(null, attachment.file.path, Modifier.size(64.dp))
                            Text(stringResource(R.string.sup_photo_ready), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 10.dp))
                        }
                    }
                    IconButton(onClick = { SupportVoicePlayback.stop(); attachment.file.delete(); onStage(null) }) {
                        Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.sup_attachment_remove))
                    }
                }
            }
            if (recording) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(12.dp).clip(CircleShape).background(MaterialTheme.colorScheme.error))
                    Text(stringResource(R.string.sup_recording, voiceClock(elapsed.toInt()), voiceClock(SupportConversation.MAX_AUDIO_MS)),
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).testTag("support-recording"))
                    TextButton(onClick = { recorder.cancel(); recording = false }) { Text(stringResource(R.string.sup_record_cancel)) }
                    FilledIconButton(onClick = { finishRecording() }, modifier = Modifier.size(52.dp)) {
                        Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = stringResource(R.string.sup_record_done))
                    }
                }
            } else {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(onClick = { picker?.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, enabled = picker != null,
                        modifier = Modifier.size(48.dp).testTag("support-attach")) {
                        Icon(Icons.Outlined.AddPhotoAlternate, contentDescription = stringResource(R.string.sup_attach_photo))
                    }
                    OutlinedTextField(
                        value = value, onValueChange = onValueChange, placeholder = { Text(placeholder) }, maxLines = 5,
                        modifier = Modifier.weight(1f).testTag(inputTag).then(inputModifier),
                    )
                    if (value.isBlank() && staged == null) {
                        FilledIconButton(onClick = {
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startRecording()
                            else micPermission?.launch(Manifest.permission.RECORD_AUDIO)
                        }, enabled = micPermission != null || ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED, modifier = Modifier.size(52.dp).testTag("support-mic")) {
                            Icon(Icons.Outlined.Mic, contentDescription = stringResource(R.string.sup_record_voice))
                        }
                    } else {
                        FilledIconButton(onClick = onSend, enabled = sendEnabled, modifier = Modifier.size(52.dp).testTag(sendTag)) {
                            Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = stringResource(R.string.sup_send_cd))
                        }
                    }
                }
            }
            if (micDenied) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.sup_mic_needed), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }) { Text(stringResource(R.string.sup_open_settings)) }
                }
            }
            notice?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp, start = 4.dp))
            }
            footer()
        }
    }
}

/** Spacing helper so both bubbles lay out a photo, a voice note and words the same way. */
@Composable
fun SupportMessageContent(
    body: String,
    imagePath: String?,
    localImage: String?,
    audioPath: String?,
    localAudio: String?,
    audioMs: Int?,
    fromSupport: Boolean = false,
) {
    Column(Modifier.padding(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (imagePath != null || localImage != null) SupportImage(imagePath, localImage)
        if (audioPath != null || localAudio != null) SupportVoice(audioPath, localAudio, audioMs)
        if (body.isNotBlank()) LinkifiedText(body, MaterialTheme.typography.bodyMedium, Modifier.padding(horizontal = 10.dp, vertical = 6.dp), trusted = fromSupport)
    }
}
