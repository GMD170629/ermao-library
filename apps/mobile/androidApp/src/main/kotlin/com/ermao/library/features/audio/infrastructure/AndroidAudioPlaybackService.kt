package com.ermao.library.features.audio.infrastructure

import com.ermao.library.features.audio.PlaybackOutput
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.ermao.library.MainActivity
import com.ermao.library.R
import com.ermao.library.ErmaoLibraryApplication

/**
 * The sole process-wide Media3 player owner. UI surfaces only connect through MediaController.
 * Media3 owns audio focus, noisy-route handling, notification lifecycle and system transport
 * controls; KMP owns the application playback contract and progress synchronization.
 */
@UnstableApi
class AndroidAudioPlaybackService : MediaSessionService() {
    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null

    private var releaseSpeechOwner: (() -> Unit)? = null
    private var preparing: Player.Listener? = null
    private val output = object : PlaybackOutput {
        override val speaking get() = releaseSpeechOwner != null

        override fun selectSpeech(player: Player, activity: PendingIntent, onRelease: () -> Unit) {
            val session = checkNotNull(mediaSession)
            cancelAudioPreparation()
            val previous = releaseSpeechOwner
            session.player.pause()
            if (previous == null) {
                session.player.stop()
                session.player.clearMediaItems()
            }
            session.setPlayer(player)
            session.setSessionActivity(activity)
            releaseSpeechOwner = onRelease
            previous?.invoke()
        }

        override fun releaseSpeech(player: Player) {
            val session = mediaSession ?: return
            if (session.player !== player) return
            releaseSpeechOwner = null
            session.setPlayer(checkNotNull(this@AndroidAudioPlaybackService.player))
            session.setSessionActivity(mainActivityPendingIntent())
        }

        // Prepare silently while Readium still owns transport. A bad source leaves it intact.
        override fun prepareAudio(items: List<MediaItem>, index: Int, position: Long, play: Boolean, failed: () -> Unit) {
            val audio = checkNotNull(player)
            cancelAudioPreparation()
            audio.playWhenReady = false
            audio.setMediaItems(items, index, position)
            audio.setPlaybackSpeed(1f)
            val listener = object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (preparing !== this || playbackState != Player.STATE_READY) return
                    audio.removeListener(this)
                    preparing = null
                    releaseSpeechOwner?.invoke()
                    if (play) audio.play()
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (preparing !== this) return
                    cancelAudioPreparation()
                    failed()
                }
            }
            preparing = listener
            audio.addListener(listener)
            audio.prepare()
        }

        override fun cancelAudioPreparation() {
            val listener = preparing ?: return
            preparing = null
            player?.removeListener(listener)
            player?.stop()
            player?.clearMediaItems()
        }
    }

    override fun onCreate() {
        super.onCreate()
        val app = applicationContext as ErmaoLibraryApplication
        val dataSourceFactory = LocalOrAuthenticatedAudioDataSourceFactory(
            context = this,
            provider = app.audioTransportProvider,
        )
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()
        // ADTS is unseekable by default. Use Media3's bounded average-frame estimate
        // for AAC resume; keep other extractors and the authenticated transport unchanged.
        val extractorsFactory = DefaultExtractorsFactory()
            .setAdtsExtractorFlags(AdtsExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING)
        val exoPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory))
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also {
                // Media3's public audio-focus implementation handles transient loss and route
                // changes without a second app-owned focus state machine.
                it.setAudioAttributes(audioAttributes, true)
                it.repeatMode = Player.REPEAT_MODE_OFF
            }
        player = exoPlayer
        mediaSession = MediaSession.Builder(this, exoPlayer)
            .setSessionActivity(mainActivityPendingIntent())
            .build()
        app.audioPlaybackRuntime.output = output
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setChannelName(R.string.audio_notification_channel_name)
                .build(),
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        // A service-backed player is intentionally retained while playing. The system media
        // controls remain authoritative; app-owned Stop is the only action that clears a queue.
        if (mediaSession?.player?.isPlaying != true) stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        output.cancelAudioPreparation()
        (application as ErmaoLibraryApplication).audioPlaybackRuntime.output = null
        releaseSpeechOwner?.invoke()
        mediaSession?.release()
        mediaSession = null
        player?.release()
        player = null
        super.onDestroy()
    }

    private fun mainActivityPendingIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        NOTIFICATION_REQUEST_CODE,
        Intent(this, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_AUDIO_PLAYER
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private companion object {
        const val NOTIFICATION_REQUEST_CODE = 70_415
    }
}
