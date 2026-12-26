package com.lenid.zoh.dongle

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import org.json.JSONObject

/** Maps the dongle's media packets and transport controls to the Android media session. */
internal class DongleMediaSession(context: Context, private val main: Handler, command: (Int) -> Unit) {
    private val session = MediaSession(context, "Dongle")
    // The dongle sends partial updates (often just MediaSongPlayTime), so merge them into what we have.
    private val metadata = MediaMetadata.Builder()

    init {
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() { command(DongleProtocol.CMD_PLAY) }
            override fun onPause() { command(DongleProtocol.CMD_PAUSE) }
            override fun onSkipToNext() { command(DongleProtocol.CMD_NEXT) }
            override fun onSkipToPrevious() { command(DongleProtocol.CMD_PREV) }
            override fun onStop() { command(DongleProtocol.CMD_PAUSE) }
        })
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
            .setState(PlaybackState.STATE_PLAYING, 0, 1f).build())
        session.isActive = true
    }

    fun onPacket(p: ByteArray) {
        if (p.size < 5) return
        when (DongleVideo.le(p, 0)) {
            1 -> {
                val j = try { JSONObject(String(p, 4, p.size - 4).trimEnd('\u0000')) } catch (_: Exception) { return }
                if (!j.has("MediaSongName") && !j.has("MediaArtistName") && !j.has("MediaAlbumName")) return
                main.post {
                    j.optString("MediaSongName").let { metadata.putString(MediaMetadata.METADATA_KEY_TITLE, it) }
                    j.optString("MediaArtistName").let { metadata.putString(MediaMetadata.METADATA_KEY_ARTIST, it) }
                    j.optString("MediaAlbumName").let { metadata.putString(MediaMetadata.METADATA_KEY_ALBUM, it) }
                    if (j.has("MediaSongDuration")) metadata.putLong(MediaMetadata.METADATA_KEY_DURATION, j.optLong("MediaSongDuration"))
                    session.setMetadata(metadata.build())
                }
            }
            2 -> {
                val art = BitmapFactory.decodeByteArray(p, 4, p.size - 4) ?: return
                main.post {
                    metadata.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
                    session.setMetadata(metadata.build())
                }
            }
        }
    }

    fun release() = session.release()
}
