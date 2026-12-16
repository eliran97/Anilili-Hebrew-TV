package com.anilili.hebrewtv

import android.net.Uri
import android.view.ViewGroup
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.anilili.ui.dialogs.MidnightChoiceRow
import com.anilili.ui.dialogs.MidnightHelper
import com.anilili.ui.dialogs.MidnightSettingRow
import com.anilili.ui.watch.PlayerOptionsSheet
import com.anilili.ui.watch.TvPlayerControls
import com.anilili.ui.watch.opensTvPlayerControls
import com.anilili.playback.SubtitleDelay
import com.anilili.playback.SubtitleDelayRenderersFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.File

private enum class CaptionChoice(val trackId: String?, val language: String?) {
    OFF(null, null), ENGLISH("episode-english", "en"), HEBREW("episode-hebrew", "he"),
}

private enum class CaptionWork { LIBRARY, LOCAL }

@Composable
internal fun TvButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Button(
        onClick = onClick, enabled = enabled, shape = shape,
        modifier = modifier.onFocusChanged { focused = it.isFocused }.border(
            2.dp, if (focused) MaterialTheme.colorScheme.onSurface else Color.Transparent, shape,
        ),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
            contentColor = if (focused) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
        ),
    ) { Text(label) }
}

@OptIn(UnstableApi::class)
@Composable
internal fun EpisodePlayer(
    episode: TvEpisode,
    next: TvEpisode?,
    hasPrevious: Boolean,
    translations: HebrewTranslations,
    automatic: Boolean,
    setAutomatic: (Boolean) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onExit: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val player = remember {
        SubtitleDelay.reset()
        ExoPlayer.Builder(context).setRenderersFactory(SubtitleDelayRenderersFactory(context)).build()
    }
    val subtitleDelay by SubtitleDelay.delayMs.collectAsState()
    var controls by remember { mutableStateOf(true) }
    var captions by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var buffered by remember { mutableLongStateOf(0L) }
    var lastInteraction by remember { mutableLongStateOf(0L) }
    var active by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    var state by remember { mutableStateOf(Player.STATE_IDLE) }
    var playbackError by remember { mutableStateOf<String?>(null) }
    val hasEnglishSource = episode.english != null || isHlsVideo(episode.video)
    var choice by remember { mutableStateOf(if (hasEnglishSource) CaptionChoice.ENGLISH else CaptionChoice.OFF) }
    var pending by remember {
        mutableStateOf(if (hasEnglishSource) {
            if (automatic) CaptionWork.LOCAL else CaptionWork.LIBRARY
        } else null)
    }
    var translationError by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf(Progress("Preparing subtitles…")) }
    var translated by remember { mutableStateOf<HebrewTrack?>(null) }
    val surfaceFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    val playItem = remember(episode, translated) { mediaItem(episode, translated?.file) }

    fun prepare(item: MediaItem, positionMs: Long, play: Boolean) {
        playbackError = null
        player.setMediaItem(item, positionMs.coerceAtLeast(0L))
        player.prepare()
        player.playWhenReady = play
    }

    DisposableEffect(player, lifecycle) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlaybackStateChanged(playbackState: Int) { state = playbackState }
            override fun onTracksChanged(tracks: Tracks) { selectCaptions(player, choice) }
            override fun onPlayerError(error: PlaybackException) {
                playbackError = "Playback failed (" + error.errorCodeName + "). Check your video and subtitle sources."
                controls = true
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                active = false
                player.pause()
            } else if (event == Lifecycle.Event.ON_START) {
                active = true
            }
        }
        lifecycle.addObserver(observer)
        player.addListener(listener)
        onDispose {
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(playItem) {
        val first = player.currentMediaItem == null
        prepare(playItem, if (first) 0L else player.currentPosition, active && (first || player.playWhenReady))
        selectCaptions(player, choice)
    }
    LaunchedEffect(choice) { selectCaptions(player, choice) }
    LaunchedEffect(player, controls, captions) {
        if (!controls || captions) return@LaunchedEffect
        while (true) {
            position = player.currentPosition
            duration = player.duration.takeIf { it != C.TIME_UNSET } ?: 0
            buffered = player.bufferedPosition
            delay(300L)
        }
    }
    LaunchedEffect(controls, captions, playbackError) {
        if (captions) return@LaunchedEffect
        withFrameNanos { }
        if (controls) playFocus.requestFocus() else surfaceFocus.requestFocus()
    }
    LaunchedEffect(controls, captions, playing, lastInteraction, playbackError) {
        if (controls && playing && !captions && playbackError == null) {
            delay(6_000L)
            controls = false
        }
    }
    LaunchedEffect(pending, active) {
        val work = pending ?: return@LaunchedEffect
        if (!active) return@LaunchedEffect
        translationError = null
        progress = Progress("Preparing subtitles…")
        try {
            val callbackScope = this
            val track = translations.get(episode, translateLocally = work == CaptionWork.LOCAL) { update ->
                // Compose mutable state supports atomic snapshots from an IO callback.
                if (callbackScope.coroutineContext[kotlinx.coroutines.Job]?.isActive == true) {
                    androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot { progress = update }
                }
            }
            if (track != null) {
                translated = track
                choice = CaptionChoice.HEBREW
            } else if (work == CaptionWork.LOCAL) {
                translationError = "No supported English subtitle track was available."
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: TranslationProblem) {
            if (work == CaptionWork.LOCAL) translationError = error.message
        } catch (_: Exception) {
            if (work == CaptionWork.LOCAL) {
                translationError = "Could not translate. Check subtitle access, connectivity and available storage."
            }
        }
        pending = null
    }

    LaunchedEffect(next, automatic, active, state, pending) {
        if (!active || next == null || (next.english == null && !isHlsVideo(next.video)) ||
            state != Player.STATE_READY || pending != null) {
            return@LaunchedEffect
        }
        // Give playback first use of CPU and bandwidth after a new episode or buffering.
        delay(1_500L)
        try {
            translations.get(next, translateLocally = automatic)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Opening that episode retries via the foreground path, where errors are actionable.
        }
    }

    fun back() {
        when {
            captions -> captions = false
            controls && playbackError == null -> controls = false
            else -> onExit()
        }
    }
    BackHandler { back() }

    val bottomPadding = with(LocalDensity.current) { if (controls && !captions) 102.dp.roundToPx() else 0 }
    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                if (event.key == Key.Back || event.key == Key.Escape) {
                    back()
                    return@onPreviewKeyEvent true
                }
                if (captions) return@onPreviewKeyEvent false
                when (event.nativeKeyEvent.keyCode) {
                    AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        if (player.playWhenReady) player.pause() else player.play()
                        return@onPreviewKeyEvent true
                    }
                    AndroidKeyEvent.KEYCODE_MEDIA_PAUSE -> {
                        player.pause()
                        return@onPreviewKeyEvent true
                    }
                    AndroidKeyEvent.KEYCODE_MEDIA_PLAY -> {
                        player.play()
                        return@onPreviewKeyEvent true
                    }
                }
                if (opensTvPlayerControls(event.key)) {
                    lastInteraction++
                    if (!controls) {
                        controls = true
                        return@onPreviewKeyEvent true
                    }
                }
                false
            }.pointerInput(controls) {
                if (!controls) detectTapGestures { controls = true }
            },
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = {
                PlayerView(it).apply {
                    useController = false
                    isFocusable = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    subtitleView?.setApplyEmbeddedStyles(true)
                    this.player = player
                }
            },
            update = { view -> view.subtitleView?.setPadding(0, 0, 0, bottomPadding) },
            onRelease = { it.player = null },
        )
        if (!controls && !captions) {
            Box(Modifier.fillMaxSize().focusRequester(surfaceFocus).focusable())
        }
        if (controls && !captions) {
            TvPlayerControls(
                episodeTitle = episode.title,
                positionMs = position, durationMs = duration, bufferedPositionMs = buffered,
                isPlaying = playing, hasPrevious = hasPrevious, hasNext = next != null,
                playPauseFocusRequester = playFocus, onPrevious = onPrevious, onNext = onNext,
                onRewind = { player.seekBack() }, onForward = { player.seekForward() },
                onPlayPause = {
                    if (playbackError != null) prepare(playItem, player.currentPosition, true)
                    else if (player.playWhenReady) player.pause()
                    else {
                        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
                        player.play()
                    }
                },
                onSeek = { player.seekTo(it) }, onCaptions = { captions = true },
                onInteract = { lastInteraction++ },
            )
        }
        if (!captions) {
            val notice = playbackError
                ?: translationError?.let { "Hebrew captions: " + it }
                ?: if (pending != null && active) progress.message else null
            if (notice != null) {
                Text(
                    notice,
                    Modifier.align(Alignment.TopEnd).padding(28.dp)
                        .background(Color.Black.copy(alpha = .82f)).padding(12.dp),
                    color = Color.White,
                )
            }
        }
        if (captions) {
            PlayerOptionsSheet(
                title = "Captions", paneTitle = "Captions", closeDescription = "Close captions",
                onDismiss = { captions = false }, fullscreen = true,
            ) {
                MidnightChoiceRow("Off", choice == CaptionChoice.OFF, onSelect = {
                    pending = null
                    choice = CaptionChoice.OFF
                }, claimInitialFocus = false)
                if (hasEnglishSource) {
                    MidnightChoiceRow("English (original)", choice == CaptionChoice.ENGLISH, onSelect = {
                        pending = null
                        choice = CaptionChoice.ENGLISH
                    }, claimInitialFocus = false)
                    translated?.let { track ->
                        MidnightChoiceRow(track.label, choice == CaptionChoice.HEBREW, onSelect = {
                            choice = CaptionChoice.HEBREW
                        }, claimInitialFocus = false)
                    }
                    Spacer(Modifier.height(10.dp))
                    MidnightSettingRow(
                        title = if (pending != null) "Cancel translation" else "Translate to Hebrew",
                        description = if (pending != null) progress.message else "Subtitle library or on-device OPUS-MT",
                        onClick = {
                            if (pending != null) {
                                pending = null
                                translationError = null
                            } else pending = CaptionWork.LOCAL
                        },
                    )
                    if (pending != null) {
                        if (progress.total > 0) {
                            LinearProgressIndicator(
                                progress = { progress.done.toFloat() / progress.total },
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                            )
                        } else LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                    }
                    translationError?.let { MidnightHelper(it) }
                    MidnightSettingRow(
                        title = if (automatic) "Automatic Hebrew on" else "Automatic Hebrew off",
                        description = "Translate queued episodes on-device, including the next episode while this one plays",
                        onClick = { setAutomatic(!automatic) },
                    )
                    MidnightSettingRow("Show captions 0.25 s earlier", onClick = { SubtitleDelay.nudge(-250L) })
                    MidnightSettingRow("Show captions 0.25 s later", onClick = { SubtitleDelay.nudge(250L) })
                    MidnightSettingRow("Reset caption delay", description = subtitleDelay.toString() + " ms",
                        onClick = { SubtitleDelay.reset() })
                } else MidnightHelper("Add an English subtitle file or link when queuing this episode.")
            }
        }
    }
}

private fun mediaItem(episode: TvEpisode, hebrew: File?): MediaItem =
    MediaItem.Builder().setMediaId(episode.id).setUri(episode.video).setSubtitleConfigurations(buildList {
        episode.english?.let { source ->
            add(MediaItem.SubtitleConfiguration.Builder(source)
                .setId("episode-english").setLabel("English (original)").setLanguage("en")
                .setMimeType(episode.subtitleFormat.mime).build())
        }
        hebrew?.let {
            add(MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(it))
                .setId("episode-hebrew").setLabel("Hebrew").setLanguage("he")
                .setMimeType(SubtitleFormat.VTT.mime).build())
        }
    }).build()

private fun selectCaptions(player: Player, choice: CaptionChoice) {
    val params = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, choice == CaptionChoice.OFF)
        .setPreferredTextLanguage(choice.language)
    if (choice.trackId != null) {
        val group = player.currentTracks.groups.firstOrNull {
            it.type == C.TRACK_TYPE_TEXT && it.getTrackFormat(0).id == choice.trackId && it.isTrackSupported(0)
        }
        if (group != null) params.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
    }
    val selected = params.build()
    if (selected != player.trackSelectionParameters) player.trackSelectionParameters = selected
}
