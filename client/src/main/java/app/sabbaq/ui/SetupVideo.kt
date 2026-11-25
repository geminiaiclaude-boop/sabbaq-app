package app.sabbaq.ui

import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import android.media.MediaPlayer
import android.net.Uri
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.sabbaq.BuildConfig
import app.sabbaq.LocaleManager
import app.sabbaq.R

/**
 * The setup video in «لنجهّز سبّاق معًا» for a driver who would rather watch than read (owner,
 * 2026-11-03): the whole setup in about a minute and a half, in the app's language. It streams
 * from Sabbaq's public `media` bucket (migration 0025; 720p, about 6–7 MB, `faststart` so it plays while it loads); a
 * failed load says so and offers another try instead of a blank screen.
 */
object SetupVideo {
    fun url(arabic: Boolean): String =
        BuildConfig.SUPABASE_URL.trimEnd('/') + "/storage/v1/object/public/media/guides/setup-guide-" + (if (arabic) "ar" else "en") + ".mp4"
}

@Composable
internal fun SetupVideoCard(modifier: Modifier = Modifier) {
    // Kept across a rotation: turning the phone to watch the video closed it (audit A5-25).
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    SabbaqCard(style = SabbaqCardStyle.Muted, title = stringResource(R.string.sv_title), subtitle = stringResource(R.string.sv_sub), modifier = modifier.testTag("setup-video")) {
        SabbaqButton(stringResource(R.string.sv_watch), onClick = { open = true }, style = SabbaqButtonStyle.Secondary,
            icon = Icons.Outlined.PlayCircle, modifier = Modifier.testTag("setup-video-watch"))
    }
    if (open) SetupVideoPlayer(SetupVideo.url(LocaleManager.isArabic())) { open = false }
}

@Composable
private fun SetupVideoPlayer(url: String, onClose: () -> Unit) {
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    // Paused with the app and resumed where it was (audit 04 4.8: the sound went on in the background, or the video came
    // back black or from the start).
    var player by remember { mutableStateOf<VideoView?>(null) }
    var position by remember { mutableIntStateOf(0) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) {
        player?.let { v -> runCatching { position = v.currentPosition; v.pause() } }
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_START) {
        player?.let { v -> if (position > 0) runCatching { v.seekTo(position); v.start() } }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // The close button clear of the status and gesture bars (audit A5-07).
        Box(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding().navigationBarsPadding().testTag("setup-video-player")) {
            if (!failed) {
                AndroidView(
                    factory = { ctx ->
                        VideoView(ctx).apply {
                            keepScreenOn = true
                            setMediaController(MediaController(ctx).also { it.setAnchorView(this) })
                            setOnPreparedListener { mp: MediaPlayer -> loading = false; mp.start() }
                            setOnErrorListener { _, _, _ -> loading = false; failed = true; true }
                            setOnCompletionListener { keepScreenOn = false }
                        }.also { player = it }
                    },
                    update = { view ->
                        // A new attempt reloads the same address.
                        if (view.tag != attempt) { view.tag = attempt; view.setVideoURI(Uri.parse(url)) }
                    },
                    onRelease = { if (player === it) player = null; it.stopPlayback() },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (loading && !failed) {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Color.White)
                    Text(stringResource(R.string.sv_loading), color = Color.White, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 12.dp))
                }
            }
            if (failed) {
                Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.sv_failed), color = Color.White, style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { failed = false; loading = true; attempt++ }, modifier = Modifier.testTag("setup-video-retry")) {
                        Text(stringResource(R.string.sv_retry), color = Color.White)
                    }
                }
            }
            TextButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).testTag("setup-video-close")) {
                Text(stringResource(R.string.sv_close), color = Color.White)
            }
        }
    }
}
