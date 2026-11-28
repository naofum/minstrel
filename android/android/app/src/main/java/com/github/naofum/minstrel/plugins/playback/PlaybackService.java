package com.github.naofum.minstrel.plugins.playback;

import android.content.Intent;

import androidx.annotation.Nullable;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;

/**
 * Foreground MediaSessionService that owns the players used for playback.
 *
 * Minstrel never plays two tracks at the same time (see docs/media-session-service-spec.md):
 * the EPUB Media Overlays renderer pre-creates one JS Media object per audio
 * file, but only one is ever the "active" track. We therefore keep a single
 * ExoPlayer here and swap its MediaItem when the active track changes.
 *
 * Text-only EPUB chapters are read aloud by a {@link TtsPlayer}. The MediaSession
 * holds one of the two players at a time ({@link #useExoPlayer()} /
 * {@link #useTtsPlayer()}), so the notification, the lock screen and media
 * buttons control whichever is in use.
 *
 * The Capacitor MediaPlugin talks to the ExoPlayer through a MediaController and
 * bridges player callbacks back to JS using the legacy status contract; the
 * TtsPlugin drives the TtsPlayer directly (same process).
 */
@androidx.media3.common.util.UnstableApi
public class PlaybackService extends MediaSessionService {

    private static PlaybackService instance = null;

    private MediaSession mediaSession;
    private ExoPlayer player;
    private TtsPlayer ttsPlayer;

    /** The running service, or null (it is created when a MediaController connects). */
    @Nullable
    public static PlaybackService getInstance() {
        return instance;
    }

    /** True unless the TtsPlayer is in the session. Main thread. */
    public static boolean isExoPlayerActive() {
        PlaybackService s = instance;
        return (s == null) || (s.mediaSession == null) || (s.mediaSession.getPlayer() == s.player);
    }

    @Override
    public void onCreate() {
        super.onCreate();

        player = new ExoPlayer.Builder(this)
                .setAudioAttributes(
                        new AudioAttributes.Builder()
                                .setUsage(C.USAGE_MEDIA)
                                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                                .build(),
                        /* handleAudioFocus= */ true)
                .setHandleAudioBecomingNoisy(true)
                .build();
        ttsPlayer = new TtsPlayer(this);

        mediaSession = new MediaSession.Builder(this, player).build();
        instance = this;
    }

    /** Put the ExoPlayer into the session (pausing the TtsPlayer). Main thread. */
    public void useExoPlayer() {
        if ((mediaSession != null) && (mediaSession.getPlayer() != player)) {
            ttsPlayer.pauseSilently();
            mediaSession.setPlayer(player);
        }
    }

    /** Put the TtsPlayer into the session (pausing the ExoPlayer) and return it. Main thread. */
    public TtsPlayer useTtsPlayer() {
        if ((mediaSession != null) && (mediaSession.getPlayer() != ttsPlayer)) {
            player.pause();
            mediaSession.setPlayer(ttsPlayer);
        }
        return ttsPlayer;
    }

    public TtsPlayer getTtsPlayer() {
        return ttsPlayer;
    }

    @Nullable
    @Override
    public MediaSession onGetSession(MediaSession.ControllerInfo controllerInfo) {
        return mediaSession;
    }

    /**
     * When the user removes the app from the recent-apps list while nothing is
     * playing (or the player is paused/ended), release the service. If audio is
     * actively playing we keep the service alive so playback continues.
     */
    @Override
    public void onTaskRemoved(@Nullable Intent rootIntent) {
        Player p = mediaSession != null ? mediaSession.getPlayer() : null;
        if (p == null
                || !p.getPlayWhenReady()
                || p.getMediaItemCount() == 0
                || p.getPlaybackState() == Player.STATE_ENDED
                || p.getPlaybackState() == Player.STATE_IDLE) {
            stopSelf();
        }
    }

    @Override
    public void onDestroy() {
        instance = null;
        if (mediaSession != null) {
            mediaSession.release();
            mediaSession = null;
        }
        if (player != null) {
            player.release();
            player = null;
        }
        if (ttsPlayer != null) {
            ttsPlayer.release();
            ttsPlayer = null;
        }
        super.onDestroy();
    }
}
