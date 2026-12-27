package com.neutrino.photos.tv

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.neutrino.photos.core.model.MediaItem
import com.neutrino.photos.core.service.Video
import com.neutrino.photos.core.service.VideoStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** One video, or the clip of one Live Photo, from the press of OK until it ends or is stopped. */
@OptIn(UnstableApi::class)
@Stable
class Playback(context: Context, private val graph: TvGraph, val item: MediaItem) {
    private val pressedAt = SystemClock.elapsedRealtime()
    private var video: Video? = null

    /** The picture is up, so what stood in for it can go. */
    var showing by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set
    var waiting by mutableStateOf(true)
        private set
    var ended by mutableStateOf(false)
        private set
    var failure by mutableStateOf<String?>(null)
        private set
    /** Of a video that has to be downloaded whole first. */
    var downloaded by mutableStateOf<Float?>(null)
        private set
    var aspect by mutableFloatStateOf(16f / 9f)
        private set
    /** When the remote last did something to it: the time shows for a while after. */
    var touchedAt by mutableLongStateOf(0L)
        private set

    val player: ExoPlayer = ExoPlayer.Builder(context, DefaultRenderersFactory(context).setEnableDecoderFallback(true))
        // The default buffer is 130 MB of a heap that is 192 MB on a TV.
        .setLoadControl(DefaultLoadControl.Builder().setTargetBufferBytes(BUFFER_BYTES).setPrioritizeTimeOverSizeThresholds(false).build())
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setSeekBackIncrementMs(SKIP_MILLIS).setSeekForwardIncrementMs(SKIP_MILLIS)
        .build()

    init {
        player.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (!showing) Log.i(TvGraph.LOG_TAG, "video started after ${SystemClock.elapsedRealtime() - pressedAt} ms, ${if (video is Video.Streamed) "streamed" else "stored"}")
                showing = true
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlaybackStateChanged(state: Int) {
                waiting = state == Player.STATE_BUFFERING || state == Player.STATE_IDLE
                if (state == Player.STATE_ENDED) ended = true
            }
            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width == 0 || size.height == 0) return
                aspect = size.width * size.pixelWidthHeightRatio / size.height
                Log.i(TvGraph.LOG_TAG, "video is ${size.width}x${size.height} ${player.videoFormat?.sampleMimeType} ${player.videoFormat?.codecs}")
            }
            override fun onPlayerError(error: PlaybackException) {
                Log.i(TvGraph.LOG_TAG, "video failed: ${error.errorCodeName} ${error.cause?.javaClass?.simpleName}")
                failure = when (error.errorCode) {
                    in 2000..2999 -> "The video stopped arriving. Check the connection and try again."
                    in 3000..4999 -> "This TV can’t play this kind of video."
                    else -> "This video can’t be played."
                }
            }
        })
    }

    suspend fun start() {
        try {
            val video = graph.playable(item) { downloaded = it }.also { video = it }
            downloaded = null
            val source = when (video) {
                is Video.Stored -> FileDataSource.Factory() to Uri.fromFile(video.file)
                is Video.Streamed -> DataSource.Factory { StreamSource(video.stream) } to Uri.parse("neutrino:${item.fileId}")
            }
            player.setMediaSource(ProgressiveMediaSource.Factory(source.first).createMediaSource(androidx.media3.common.MediaItem.fromUri(source.second)))
            player.playWhenReady = true
            player.prepare()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            downloaded = null
            failure = e.message ?: "This video can’t be opened."
        }
    }

    fun toggle() { touch(); if (player.playWhenReady) player.pause() else player.play() }
    fun back() { touch(); player.seekBack() }
    fun forward() { touch(); player.seekForward() }
    private fun touch() { touchedAt = SystemClock.elapsedRealtime() }

    fun release() {
        player.release()
        (video as? Video.Streamed)?.stream?.close()
    }

    private companion object {
        const val BUFFER_BYTES = 40 * 1024 * 1024
        const val SKIP_MILLIS = 10_000L
    }
}

/** Hands the player the decrypted bytes of a [VideoStream]. */
@OptIn(UnstableApi::class)
private class StreamSource(private val stream: VideoStream) : BaseDataSource(/* isNetwork = */ true) {
    private var reader: VideoStream.Reader? = null
    private var uri: Uri? = null
    private var left = 0L

    override fun open(spec: DataSpec): Long {
        transferInitializing(spec)
        if (spec.position > stream.length) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        uri = spec.uri
        left = if (spec.length == C.LENGTH_UNSET.toLong()) stream.length - spec.position else minOf(spec.length, stream.length - spec.position)
        reader = stream.reader(spec.position)
        transferStarted(spec)
        return left
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        val n = reader!!.read(buffer, offset, minOf(length.toLong(), left).toInt())
        if (n < 0) return C.RESULT_END_OF_INPUT
        left -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        reader?.let {
            reader = null
            it.close()
            transferEnded()
        }
    }
}

/** The moving picture, black around it. It goes underneath the still, which hides it until it shows. */
@Composable
fun VideoStage(playback: Playback, modifier: Modifier = Modifier) {
    val view = LocalView.current
    LaunchedEffect(playback) { playback.start() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { playback.player.pause() }
    DisposableEffect(playback) { onDispose { playback.release() } }
    DisposableEffect(playback.playing) {
        view.keepScreenOn = playback.playing
        onDispose { view.keepScreenOn = false }
    }
    Box(modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        AndroidView({ SurfaceView(it).also(playback.player::setVideoSurfaceView) }, Modifier.aspectRatio(playback.aspect))
    }
}

/** Where the video is, while it is paused or was just skipped through. */
@Composable
fun VideoTime(playback: Playback, modifier: Modifier = Modifier) {
    var position by remember(playback) { mutableLongStateOf(0L) }
    var visible by remember(playback) { mutableStateOf(false) }
    LaunchedEffect(playback) {
        while (true) {
            position = playback.player.currentPosition
            visible = playback.showing && (!playback.player.playWhenReady || playback.touchedAt.let { it != 0L && SystemClock.elapsedRealtime() - it < TIME_MILLIS })
            delay(200)
        }
    }
    if (!visible) return
    val duration = playback.player.duration.coerceAtLeast(0)
    Row(
        modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 48.dp, vertical = 27.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (playback.player.playWhenReady) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (playback.player.playWhenReady) "Playing" else "Paused", Modifier.size(32.dp), tint = Color.White)
        Text(clock(position), color = Color.White, fontSize = 18.sp)
        Box(Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.3f))) {
            if (duration > 0) Box(Modifier.fillMaxHeight().fillMaxWidth((position.toFloat() / duration).coerceIn(0f, 1f)).background(Color.White))
        }
        Text(clock(duration), color = Color.White, fontSize = 18.sp)
    }
}

private const val TIME_MILLIS = 3_000L

private fun clock(millis: Long): String {
    val s = millis / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
