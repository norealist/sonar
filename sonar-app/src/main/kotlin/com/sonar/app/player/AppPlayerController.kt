package com.sonar.app.player

import android.content.Context
import android.net.Uri
import com.sonar.app.data.AppError
import com.sonar.app.data.AppSettings
import com.sonar.app.data.RepeatMode
import com.sonar.app.data.SleepTimerState
import com.sonar.app.data.SubControlMode
import com.sonar.app.data.Track
import com.sonar.app.data.SettingsRepository
import com.sonar.core.PlayerState
import com.sonar.core.SonarError
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PlaybackProgress(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
)

data class PlayerUiState(
    val queue: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val selectedTrack: Track? = null,
    val coreState: PlayerState = PlayerState.IDLE,
    val outputDescription: String = "16-bit PCM",
    val outputBitDepth: Int? = 16,
    val audioSessionId: Int = 0,
    val error: AppError? = null,
    val isFavorite: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val shuffle: Boolean = false,
    val subControlMode: SubControlMode = SubControlMode.SHUFFLE,
    val isSeeking: Boolean = false,
    val sleepTimer: SleepTimerState = SleepTimerState(),
    val activeSheet: com.sonar.app.data.Sheet? = null,
) {
    val isPlaying: Boolean
        get() = coreState == PlayerState.PLAYING || coreState == PlayerState.BUFFERING
}

class AppPlayerController(
    context: Context,
    private val settings: SettingsRepository,
    gatewayFactory: (Context) -> PlayerGateway = ::CorePlayerGateway,
) {
    private val appContext = context.applicationContext
    private val gateway = gatewayFactory(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(PlayerUiState())
    private val mutableProgress = MutableStateFlow(PlaybackProgress())
    private val mutableAdvanceForward = MutableStateFlow(true)
    private var pollingJob: Job
    private var sleepJob: Job? = null
    private var wasPlayingBeforeSeek = false
    private var lastObservedState = PlayerState.IDLE
    private var originalQueue: List<Track> = emptyList()
    private var shuffledQueue: List<Track> = emptyList()
    private val released = AtomicBoolean(false)
    val isReleased: Boolean
        get() = released.get()

    val state: StateFlow<PlayerUiState> = mutableState.asStateFlow()
    val progress: StateFlow<PlaybackProgress> = mutableProgress.asStateFlow()
    val lastAdvanceForward: StateFlow<Boolean> = mutableAdvanceForward.asStateFlow()

    init {
        PlayerControllerHolder.setInstance(this)
        pollingJob = scope.launch { pollCore() }
        applySettings(settings.current)
    }

    fun setQueue(tracks: List<Track>, selectedId: String? = state.value.selectedTrack?.id) {
        originalQueue = tracks
        val targetId = state.value.selectedTrack?.id ?: selectedId
        val resolvedTrack = tracks.firstOrNull { it.id == targetId }
            ?: state.value.selectedTrack
            ?: tracks.firstOrNull()

        if (state.value.shuffle) {
            val existingIds = shuffledQueue.map { it.id }.toSet()
            val newIds = tracks.map { it.id }.toSet()
            if (existingIds != newIds || shuffledQueue.isEmpty()) {
                val rest = tracks.filterNot { it.id == resolvedTrack?.id }.shuffled()
                shuffledQueue = if (resolvedTrack != null) listOf(resolvedTrack) + rest else tracks.shuffled()
            }
            val finalIndex = if (resolvedTrack != null) shuffledQueue.indexOfFirst { it.id == resolvedTrack.id } else -1
            mutableState.value = mutableState.value.copy(
                queue = shuffledQueue,
                currentIndex = finalIndex,
                selectedTrack = resolvedTrack,
            )
        } else {
            val finalIndex = if (resolvedTrack != null) tracks.indexOfFirst { it.id == resolvedTrack.id } else -1
            mutableState.value = mutableState.value.copy(
                queue = tracks,
                currentIndex = finalIndex,
                selectedTrack = resolvedTrack,
            )
        }
    }

    fun selectTrack(track: Track, autoplay: Boolean = true) {
        if (originalQueue.none { it.id == track.id }) {
            originalQueue = originalQueue + track
        }
        val targetQueue = if (state.value.shuffle) {
            if (shuffledQueue.none { it.id == track.id }) {
                val rest = originalQueue.filterNot { it.id == track.id }.shuffled()
                shuffledQueue = listOf(track) + rest
            }
            shuffledQueue
        } else {
            originalQueue
        }
        val prevIndex = state.value.currentIndex
        val index = targetQueue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        mutableAdvanceForward.value = prevIndex < 0 || index >= prevIndex
        mutableState.value = state.value.copy(
            queue = targetQueue,
            selectedTrack = track,
            currentIndex = index,
            error = null,
        )
        settings.update { it.copy(selectedTrackId = track.id, selectedIndex = index) }
        if (autoplay) MediaPlaybackService.start(appContext)
        scope.launch { openSelected(autoplay) }
    }

    fun togglePlayPause() {
        scope.launch {
            val current = state.value
            val result = when (current.coreState) {
                PlayerState.PLAYING, PlayerState.BUFFERING -> withContext(Dispatchers.IO) { gateway.pause() }
                PlayerState.PAUSED -> {
                    MediaPlaybackService.start(appContext)
                    withContext(Dispatchers.IO) { gateway.resume() }
                }
                else -> {
                    MediaPlaybackService.start(appContext)
                    if (gateway.streamInfo == null) openSelected(false) else SonarError.OK
                    withContext(Dispatchers.IO) { gateway.play() }
                }
            }
            publishResult(result)
        }
    }

    fun stop() {
        scope.launch {
            val result = withContext(Dispatchers.IO) { gateway.stop() }
            publishResult(result)
        }
    }

    fun seekTo(positionMs: Long) {
        mutableProgress.value = mutableProgress.value.copy(positionMs = positionMs)
        scope.launch {
            val result = withContext(Dispatchers.IO) { gateway.seekTo(positionMs) }
            publishResult(result)
            if (wasPlayingBeforeSeek) {
                val resumed = withContext(Dispatchers.IO) { gateway.resume() }
                publishResult(resumed)
                wasPlayingBeforeSeek = false
            }
            mutableState.value = state.value.copy(isSeeking = false)
        }
    }

    fun setSeeking(active: Boolean) {
        val alreadySeeking = state.value.isSeeking
        if (active) {
            if (alreadySeeking) return
            wasPlayingBeforeSeek = state.value.isPlaying
            mutableState.value = state.value.copy(isSeeking = true)
            if (wasPlayingBeforeSeek) {
                scope.launch(Dispatchers.IO) { gateway.pause() }
            }
        } else {
            mutableState.value = state.value.copy(isSeeking = false)
        }
    }

    fun next() {
        scope.launch { advance(forward = true, automatic = false) }
    }

    fun previous() {
        scope.launch {
            if (mutableProgress.value.positionMs > 3_000L) {
                seekTo(0L)
            } else {
                advance(forward = false, automatic = false)
            }
        }
    }

    fun cycleRepeat() {
        val nextMode = when (state.value.repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        mutableState.value = state.value.copy(repeatMode = nextMode)
        settings.update { it.copy(repeatMode = nextMode) }
    }

    fun tapSubControl() {
        if (state.value.subControlMode == SubControlMode.SHUFFLE) toggleShuffle() else cycleRepeat()
    }

    fun toggleSubControlMode() {
        val mode = if (state.value.subControlMode == SubControlMode.SHUFFLE) {
            SubControlMode.REPEAT
        } else {
            SubControlMode.SHUFFLE
        }
        settings.update { it.copy(subControlMode = mode) }
        mutableState.value = state.value.copy(subControlMode = mode)
    }

    fun toggleShuffle() {
        val enabled = !state.value.shuffle
        val currentTrack = state.value.selectedTrack
        if (enabled) {
            val rest = originalQueue.filterNot { it.id == currentTrack?.id }.shuffled()
            shuffledQueue = if (currentTrack != null) listOf(currentTrack) + rest else originalQueue.shuffled()
            val newIndex = if (currentTrack != null) 0 else -1
            mutableState.value = state.value.copy(
                shuffle = true,
                queue = shuffledQueue,
                currentIndex = newIndex,
            )
        } else {
            val newIndex = if (currentTrack != null) originalQueue.indexOfFirst { it.id == currentTrack.id } else -1
            mutableState.value = state.value.copy(
                shuffle = false,
                queue = originalQueue,
                currentIndex = newIndex,
            )
        }
        settings.update { it.copy(shuffle = enabled) }
    }

    fun setVolume(volume: Float) {
        val safe = volume.coerceIn(0f, 1f)
        settings.update { it.copy(volume = safe) }
        scope.launch(Dispatchers.IO) { gateway.setVolume(safe) }
    }

    fun setHighResolution(enabled: Boolean) {
        val previous = settings.current.highResolutionOutput
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                gateway.setHighResolutionOutputEnabled(enabled)
            }
            settings.update { it.copy(highResolutionOutput = if (result.isOk) enabled else previous) }
            publishResult(result)
        }
    }

    fun setSheet(sheet: com.sonar.app.data.Sheet?) {
        mutableState.value = state.value.copy(activeSheet = sheet)
    }

    fun setFavorite(value: Boolean) {
        mutableState.value = state.value.copy(isFavorite = value)
    }

    fun setSleepTimer(minutes: Int) {
        val expires = System.currentTimeMillis() + minutes.coerceIn(1, 600) * 60_000L
        mutableState.value = state.value.copy(sleepTimer = SleepTimerState(expires))
        sleepJob?.cancel()
        sleepJob = scope.launch {
            while (isActive && state.value.sleepTimer.remainingMs() > 0L) delay(1_000L)
            if (isActive) {
                withContext(Dispatchers.IO) { gateway.pause() }
                mutableState.value = state.value.copy(sleepTimer = SleepTimerState())
            }
        }
    }

    fun cancelSleepTimer() {
        sleepJob?.cancel()
        sleepJob = null
        mutableState.value = state.value.copy(sleepTimer = SleepTimerState())
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        PlayerControllerHolder.clear(this)
        pollingJob.cancel()
        sleepJob?.cancel()
        gateway.release()
        scope.cancel()
    }

    private suspend fun openSelected(autoplay: Boolean): SonarError {
        val track = state.value.selectedTrack ?: return publishResult(SonarError.ERR_FILE_NOT_FOUND)
        mutableProgress.value = PlaybackProgress(0L, track.durationMs)
        val opened = withContext(Dispatchers.IO) { gateway.open(Uri.parse(track.uri)) }
        publishResult(opened)
        if (!opened.isOk || !autoplay) return opened
        withContext(Dispatchers.Main.immediate) {
            val info = gateway.streamInfo
            if (info != null && state.value.selectedTrack?.id == track.id) {
                mutableState.value = state.value.copy(
                    selectedTrack = state.value.selectedTrack?.copy(
                        durationMs = info.durationMs,
                        codec = info.codec,
                        sampleRate = info.sampleRate,
                        sourceBitDepth = info.sourceBitDepth,
                    ),
                )
                mutableProgress.value = mutableProgress.value.copy(durationMs = info.durationMs)
            }
        }
        val played = withContext(Dispatchers.IO) { gateway.play() }
        publishResult(played)
        if (played.isOk) {
            withContext(Dispatchers.Main.immediate) {
                mutableProgress.value = mutableProgress.value.copy(positionMs = 0L)
                mutableState.value = state.value.copy(coreState = PlayerState.PLAYING)
            }
        }
        return played
    }

    private suspend fun advance(forward: Boolean, automatic: Boolean) {
        val current = state.value
        if (current.queue.isEmpty()) return
        if (automatic && current.repeatMode == RepeatMode.ONE) {
            openSelected(autoplay = true)
            return
        }
        val nextIndex = if (forward) current.currentIndex + 1 else current.currentIndex - 1
        val resolved = when {
            nextIndex in current.queue.indices -> nextIndex
            automatic && current.repeatMode == RepeatMode.ALL -> if (forward) 0 else current.queue.lastIndex
            !automatic -> if (forward) 0 else current.queue.lastIndex
            else -> null
        }
        if (resolved == null) {
            if (automatic) mutableState.value = state.value.copy(coreState = PlayerState.COMPLETED)
            return
        }
        val track = current.queue[resolved]
        mutableAdvanceForward.value = forward
        mutableState.value = state.value.copy(currentIndex = resolved, selectedTrack = track)
        settings.update { it.copy(selectedTrackId = track.id, selectedIndex = resolved) }
        openSelected(autoplay = true)
    }

    private suspend fun pollCore() {
        while (currentCoroutineContext().isActive && !released.get()) {
            val snapshot = withContext(Dispatchers.IO) {
                CorePollSnapshot(
                    coreState = gateway.state,
                    positionMs = gateway.positionMs,
                    durationMs = gateway.streamInfo?.durationMs,
                    outputDescription = gateway.outputDescription,
                    outputBitDepth = gateway.outputBitDepth,
                    audioSessionId = gateway.audioSessionId,
                    error = gateway.error?.let { AppError(it.code, it.message) },
                )
            }

            val currentState = state.value
            val resolvedDuration = snapshot.durationMs ?: currentState.selectedTrack?.durationMs ?: 0L
            val nextPosition = if (currentState.isSeeking) mutableProgress.value.positionMs else snapshot.positionMs
            val currentProgress = mutableProgress.value
            if (currentProgress.positionMs != nextPosition || currentProgress.durationMs != resolvedDuration) {
                mutableProgress.value = PlaybackProgress(nextPosition, resolvedDuration)
            }

            if (currentState.coreState != snapshot.coreState ||
                currentState.outputDescription != snapshot.outputDescription ||
                currentState.outputBitDepth != snapshot.outputBitDepth ||
                currentState.audioSessionId != snapshot.audioSessionId ||
                currentState.error != snapshot.error
            ) {
                mutableState.value = currentState.copy(
                    coreState = snapshot.coreState,
                    outputDescription = snapshot.outputDescription,
                    outputBitDepth = snapshot.outputBitDepth,
                    audioSessionId = snapshot.audioSessionId,
                    error = snapshot.error,
                )
            }

            if (snapshot.coreState == PlayerState.COMPLETED && lastObservedState != PlayerState.COMPLETED) {
                advance(forward = true, automatic = true)
            }
            lastObservedState = snapshot.coreState
            val intervalMs = if (snapshot.coreState == PlayerState.PLAYING || snapshot.coreState == PlayerState.BUFFERING) {
                175L
            } else {
                650L
            }
            delay(intervalMs)
        }
    }

    private data class CorePollSnapshot(
        val coreState: PlayerState,
        val positionMs: Long,
        val durationMs: Long?,
        val outputDescription: String,
        val outputBitDepth: Int?,
        val audioSessionId: Int,
        val error: AppError?,
    )

    private fun publishResult(error: SonarError): SonarError {
        if (!error.isOk) mutableState.value = state.value.copy(error = AppError(error.code, error.message))
        else if (state.value.error != null) mutableState.value = state.value.copy(error = null)
        return error
    }

    private fun applySettings(settings: AppSettings) {
        mutableState.value = state.value.copy(
            selectedTrack = null,
            currentIndex = settings.selectedIndex,
            subControlMode = settings.subControlMode,
            repeatMode = settings.repeatMode,
            shuffle = settings.shuffle,
        )
        scope.launch(Dispatchers.IO) {
            gateway.setVolume(settings.volume)
            gateway.setHighResolutionOutputEnabled(settings.highResolutionOutput)
        }
    }
}
