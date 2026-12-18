package com.reelbox

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.reelbox.source.Http
import kotlinx.coroutines.delay

private data class QualityOption(val label: String, val group: Tracks.Group?, val trackIndex: Int)

private fun Context.findActivity(): Activity? {
    var c = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

@Composable
fun PlayerScreen(
    url: String,
    initialPositionMs: Long = 0L,
    onProgress: (Long, Long) -> Unit = { _, _ -> },
    onError: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val activity = remember(ctx) { ctx.findActivity() }
    var fullscreen by remember { mutableStateOf(false) }
    var showQualityDialog by remember { mutableStateOf(false) }
    var selectedQuality by remember { mutableStateOf("自动") }

    val player = remember(url) {
        ExoPlayer.Builder(ctx)
            .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(Http.client).setUserAgent(Http.UA)))
            .build()
            .apply {
                addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) = onError(error.errorCodeName)
                })
                setMediaItem(MediaItem.fromUri(url))
                if (initialPositionMs > 0L) seekTo(initialPositionMs)
                prepare()
                playWhenReady = true
            }
    }

    LaunchedEffect(fullscreen, activity) {
        val act = activity ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(act.window, act.window.decorView)
        if (fullscreen) {
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    LaunchedEffect(player) {
        while (true) {
            delay(3000)
            val dur = player.duration.takeIf { it > 0 } ?: 0L
            if (dur > 0L) onProgress(player.currentPosition, dur)
        }
    }

    DisposableEffect(player) {
        onDispose {
            val dur = player.duration.takeIf { it > 0 } ?: 0L
            if (dur > 0L) onProgress(player.currentPosition, dur)
            player.release()
            activity?.let { act ->
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                WindowCompat.getInsetsController(act.window, act.window.decorView).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    Box(modifier) {
        AndroidView(factory = { PlayerView(it).also { v -> v.player = player } }, modifier = Modifier.fillMaxSize())
        Row(
            Modifier.align(Alignment.TopEnd).padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilledTonalButton(onClick = { showQualityDialog = true }) { Text(selectedQuality) }
            FilledTonalButton(onClick = { fullscreen = !fullscreen }) { Text(if (fullscreen) "退出全屏" else "全屏") }
        }
    }

    if (showQualityDialog) {
        val options = remember(showQualityDialog) {
            buildList {
                add(QualityOption("自动", null, -1))
                for (g in player.currentTracks.groups) {
                    if (g.type != C.TRACK_TYPE_VIDEO) continue
                    for (i in 0 until g.length) {
                        val f = g.getTrackFormat(i)
                        val label = if (f.height > 0) "${f.height}p" else "轨道 ${i + 1}"
                        add(QualityOption(label, g, i))
                    }
                }
            }
        }
        AlertDialog(
            onDismissRequest = { showQualityDialog = false },
            title = { Text("选择画质") },
            text = {
                Column {
                    options.forEach { opt ->
                        TextButton(onClick = {
                            selectedQuality = opt.label
                            val builder = player.trackSelectionParameters.buildUpon()
                            if (opt.group == null) {
                                builder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                            } else {
                                builder.setOverrideForType(TrackSelectionOverride(opt.group.mediaTrackGroup, opt.trackIndex))
                            }
                            player.trackSelectionParameters = builder.build()
                            showQualityDialog = false
                        }) {
                            Text(if (selectedQuality == opt.label) "● ${opt.label}" else opt.label)
                        }
                    }
                }
            },
            confirmButton = { TextButton({ showQualityDialog = false }) { Text("关闭") } },
        )
    }
}
