package com.lenid.zoh.carplay

import android.content.Context
import android.view.KeyEvent
import com.lenid.zoh.App
import com.lenid.zoh.aap.MediaCenterBridge
import com.lenid.zoh.aap.decodeAlbumArt
import com.lenid.zoh.modules.ModuleFunction
import com.lenid.zoh.utils.Settings
import com.shilapi.xcertplay.airplay.CarPlayMediaButton
import com.shilapi.xcertplay.media.CarPlayNowPlaying
import com.shilapi.xcertplay.orchestration.CarPlayController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Publishes direct CarPlay playback and routes commands to the session that owns the widget. */
internal class CarPlayMediaWidget(
    private val context: Context,
    private val scope: CoroutineScope,
    private val isCurrentSession: (CarPlayController) -> Boolean,
) {
    private var widget: MediaCenterBridge? = null
    private var displayedTrack: CarPlayNowPlaying? = null
    private var artworkJob: Job? = null
    private var displayedArtwork: ByteArray? = null

    fun update(owner: CarPlayController?) {
        if (owner == null || App.provide(context).settings.mediaWidgetTarget != Settings.MEDIA_WIDGET_DIRECT) {
            widget?.stop()
            widget = null
            displayedTrack = null
            displayedArtwork = null
            artworkJob?.cancel()
            return
        }
        if (widget == null) {
            if (!MediaCenterBridge.isAvailable(context)) return
            widget = MediaCenterBridge(context, MediaCenterBridge.SOURCE_TYPE_CARPLAY) { key ->
                val code = ModuleFunction.MEDIA_BUTTON.evaluate(key)
                val button = when (code) {
                    0 -> return@MediaCenterBridge
                    1 -> CarPlayMediaButton.PLAY
                    2 -> CarPlayMediaButton.PAUSE
                    3 -> CarPlayMediaButton.NEXT
                    4 -> CarPlayMediaButton.PREVIOUS
                    else -> when (key) {
                        KeyEvent.KEYCODE_MEDIA_PLAY -> CarPlayMediaButton.PLAY
                        KeyEvent.KEYCODE_MEDIA_PAUSE -> CarPlayMediaButton.PAUSE
                        KeyEvent.KEYCODE_MEDIA_NEXT -> CarPlayMediaButton.NEXT
                        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> CarPlayMediaButton.PREVIOUS
                        else -> return@MediaCenterBridge
                    }
                }
                if (isCurrentSession(owner)) owner.sendMediaButton(button)
            }.also { it.start() }
        }
        val media = owner.nowPlayingSnapshot()
        val track = media.copy(playing = false, elapsedMillis = null)
        val artwork = owner.matchingArtworkSnapshot(media.artworkTransferId)?.bytes
        if (track != displayedTrack || artwork !== displayedArtwork) {
            displayedTrack = track
            displayedArtwork = artwork
            artworkJob?.cancel()
            val target = widget ?: return
            target.track(track.title.orEmpty(), track.artist.orEmpty(), track.album.orEmpty(),
                track.durationMillis ?: 0L, null, null)
            if (artwork != null) artworkJob = scope.launch {
                val cover = withContext(Dispatchers.Default) { decodeAlbumArt(artwork) }
                if (cover != null && widget === target && displayedArtwork === artwork) {
                    target.track(track.title.orEmpty(), track.artist.orEmpty(), track.album.orEmpty(),
                        track.durationMillis ?: 0L, cover, artwork.contentHashCode())
                }
            }
        }
        widget?.playState(media.playing, media.elapsedMillis ?: 0L)
    }
}
