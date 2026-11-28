package com.github.naofum.minstrel.plugins.playback;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.common.SimpleBasePlayer;

import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A media3 {@link Player} that reads a list of sentences aloud with the Android
 * {@link TextToSpeech} engine.
 *
 * {@link PlaybackService} puts it into the MediaSession instead of the ExoPlayer
 * while a text-only EPUB chapter is read aloud, so the notification, the lock
 * screen and Bluetooth / headset buttons control it like an audiobook:
 * play/pause, next/previous sentence, seek on the progress bar.
 *
 * The chapter is exposed as one media item whose duration is estimated from the
 * number of characters. All methods must be called on the main thread.
 */
@androidx.media3.common.util.UnstableApi
public final class TtsPlayer extends SimpleBasePlayer {

    private static final String TAG = "TtsPlayer";

    /** Progress of the reading, reported to the Capacitor TtsPlugin. */
    public interface Listener {
        /** A sentence started (id as given in setQueue). */
        void onSentenceStart(String id);
        /** Playing / paused, also when changed from the notification or by audio focus. */
        void onPlayingChanged(boolean playing, String currentId);
        /** The last sentence has been read. */
        void onEnded(String lastId);
        /** The engine has no voice for the requested language. */
        void onLanguageNotSupported(String lang);
        /** The engine cannot be used at all. */
        void onFatalError(String message);
    }

    /** A sentence: id (opaque to this class) and text. */
    public static final class Sentence {
        final String id;
        final String text;
        public Sentence(String id, String text) {
            this.id   = id;
            this.text = (text == null) ? "" : text;
        }
    }

    private static final Commands COMMANDS = new Commands.Builder()
            .addAll(COMMAND_PLAY_PAUSE,
                    COMMAND_PREPARE,
                    COMMAND_STOP,
                    COMMAND_SEEK_TO_NEXT,
                    COMMAND_SEEK_TO_PREVIOUS,
                    COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                    COMMAND_GET_CURRENT_MEDIA_ITEM,
                    COMMAND_GET_TIMELINE,
                    COMMAND_GET_METADATA,
                    COMMAND_RELEASE)
            .build();

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioManager audioManager;

    private TextToSpeech tts = null;
    private boolean engineReady = false;
    private boolean engineFailed = false;
    private Runnable afterEngineReady = null;

    private Listener listener = null;

    private List<Sentence> sentences = new ArrayList<Sentence>();
    private long[] beginMs = new long[0];
    private long totalMs = 0;
    private int index = 0;
    private String lang = "";
    private float rate = 1.0f;
    private float volume = 1.0f;
    private MediaMetadata metadata = MediaMetadata.EMPTY;

    private boolean playWhenReady = false;
    private int playbackState = STATE_IDLE;
    // queue generation: callbacks of an older queue are ignored
    private int token = 0;
    // when the current sentence started, for the position estimate
    private long sentenceStartRealtime = 0;

    // audio focus and "becoming noisy"
    private boolean hasFocus = false;
    private boolean resumeOnFocusGain = false;
    private Object focusRequest = null;
    private boolean noisyRegistered = false;

    public TtsPlayer(Context context) {
        super(Looper.getMainLooper());
        this.context = context.getApplicationContext();
        this.audioManager = (AudioManager) this.context.getSystemService(Context.AUDIO_SERVICE);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    // -------------------------------------------------------------------------
    // API used by the TtsPlugin
    // -------------------------------------------------------------------------

    /**
     * Replace the sentences and start reading them from the first one.
     * charsPerSecond is the reading speed estimate at rate 1.0, used for the
     * duration and position shown in the notification.
     */
    public void speak(List<Sentence> list, String lang, float rate, float volume,
                      String title, String artist, float charsPerSecond) {
        this.sentences = new ArrayList<Sentence>(list);
        this.lang      = (lang == null) ? "" : lang;
        this.rate      = Math.max(0.1f, rate);
        this.volume    = Math.max(0f, Math.min(1f, volume));
        this.index     = 0;
        this.metadata  = new MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .build();
        float cps = (charsPerSecond > 0) ? charsPerSecond : 10f;
        this.beginMs = new long[this.sentences.size()];
        long t = 0;
        for (int i = 0; i < this.sentences.size(); i++) {
            this.beginMs[i] = t;
            t += Math.max(1000L, (long) (this.sentences.get(i).text.length() / cps * 1000f));
        }
        this.totalMs = t;
        this.playbackState = this.sentences.isEmpty() ? STATE_IDLE : STATE_READY;
        setPlaying(!this.sentences.isEmpty());
        invalidateState();
    }

    /** Stop reading and forget the sentences. */
    public void clear() {
        stopEngine();
        setPlaying(false);
        this.sentences = new ArrayList<Sentence>();
        this.beginMs = new long[0];
        this.totalMs = 0;
        this.index = 0;
        this.playbackState = STATE_IDLE;
        invalidateState();
    }

    /** Pause without notifying (the caller switches the session to another player). */
    public void pauseSilently() {
        if (this.playWhenReady) {
            stopEngine();
            this.playWhenReady = false;
            abandonFocus();
            invalidateState();
        }
    }

    // -------------------------------------------------------------------------
    // SimpleBasePlayer
    // -------------------------------------------------------------------------

    @NonNull
    @Override
    protected State getState() {
        State.Builder b = new State.Builder()
                .setAvailableCommands(COMMANDS)
                .setPlayWhenReady(this.playWhenReady, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setPlaybackState(this.playbackState)
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                        .build());
        if (!this.sentences.isEmpty()) {
            MediaItem item = new MediaItem.Builder()
                    .setMediaId("tts")
                    .setMediaMetadata(this.metadata)
                    .build();
            b.setPlaylist(ImmutableList.of(
                    new MediaItemData.Builder("tts")
                            .setMediaItem(item)
                            .setMediaMetadata(this.metadata)
                            .setDurationUs(this.totalMs * 1000L)
                            .setIsSeekable(true)
                            .build()))
             .setCurrentMediaItemIndex(0)
             .setContentPositionMs(this::estimatedPositionMs);
        }
        return b.build();
    }

    @NonNull
    @Override
    protected ListenableFuture<?> handleSetPlayWhenReady(boolean playWhenReady) {
        if (playWhenReady && (this.playbackState == STATE_ENDED)) {
            // play again from the beginning of the chapter
            this.index = 0;
            this.playbackState = STATE_READY;
        }
        setPlaying(playWhenReady);
        return Futures.immediateVoidFuture();
    }

    @NonNull
    @Override
    protected ListenableFuture<?> handlePrepare() {
        return Futures.immediateVoidFuture();
    }

    @NonNull
    @Override
    protected ListenableFuture<?> handleStop() {
        stopEngine();
        this.playWhenReady = false;
        abandonFocus();
        notifyPlaying();
        return Futures.immediateVoidFuture();
    }

    @NonNull
    @Override
    protected ListenableFuture<?> handleSeek(int mediaItemIndex, long positionMs, int seekCommand) {
        if (this.sentences.isEmpty()) {
            return Futures.immediateVoidFuture();
        }
        int target = this.index;
        if ((seekCommand == COMMAND_SEEK_TO_NEXT) || (seekCommand == COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)) {
            target = this.index + 1;
        } else if ((seekCommand == COMMAND_SEEK_TO_PREVIOUS) || (seekCommand == COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)) {
            target = this.index - 1;
        } else if (positionMs != C.TIME_UNSET) {
            target = indexAt(positionMs);
        }
        if (target >= this.sentences.size()) {
            // next after the last sentence: the chapter is finished
            finish();
            return Futures.immediateVoidFuture();
        }
        this.index = Math.max(0, target);
        this.playbackState = STATE_READY;
        if (this.playWhenReady) {
            speakFromIndex();
        } else {
            this.sentenceStartRealtime = 0;
            invalidateState();
            if (this.listener != null) {
                this.listener.onSentenceStart(this.sentences.get(this.index).id);
            }
        }
        return Futures.immediateVoidFuture();
    }

    @NonNull
    @Override
    protected ListenableFuture<?> handleRelease() {
        stopEngine();
        abandonFocus();
        if (this.tts != null) {
            this.tts.shutdown();
            this.tts = null;
        }
        this.engineReady = false;
        return Futures.immediateVoidFuture();
    }

    // -------------------------------------------------------------------------
    // internals
    // -------------------------------------------------------------------------

    private void setPlaying(boolean playing) {
        if (playing) {
            if (this.sentences.isEmpty()) {
                return;
            }
            this.playWhenReady = true;
            requestFocus();
            speakFromIndex();
        } else {
            stopEngine();
            this.playWhenReady = false;
            abandonFocus();
        }
        notifyPlaying();
    }

    private void notifyPlaying() {
        invalidateState();
        if (this.listener != null) {
            String id = ((this.index >= 0) && (this.index < this.sentences.size())) ? this.sentences.get(this.index).id : null;
            this.listener.onPlayingChanged(this.playWhenReady, id);
        }
    }

    private void finish() {
        stopEngine();
        this.playbackState = STATE_ENDED;
        this.playWhenReady = false;
        abandonFocus();
        invalidateState();
        if (this.listener != null) {
            String last = this.sentences.isEmpty() ? null : this.sentences.get(this.sentences.size() - 1).id;
            this.listener.onEnded(last);
        }
    }

    private long estimatedPositionMs() {
        if ((this.index < 0) || (this.index >= this.beginMs.length)) {
            return 0;
        }
        long begin = this.beginMs[this.index];
        long end = (this.index + 1 < this.beginMs.length) ? this.beginMs[this.index + 1] : this.totalMs;
        if (!this.playWhenReady || (this.sentenceStartRealtime == 0)) {
            return begin;
        }
        long elapsed = (long) ((SystemClock.elapsedRealtime() - this.sentenceStartRealtime) * this.rate);
        return Math.min(end, begin + elapsed);
    }

    private int indexAt(long positionMs) {
        int i = 0;
        while ((i + 1 < this.beginMs.length) && (this.beginMs[i + 1] <= positionMs)) {
            i++;
        }
        return i;
    }

    private void ensureEngine(Runnable then) {
        if (this.engineFailed) {
            return;
        }
        if (this.engineReady) {
            then.run();
            return;
        }
        this.afterEngineReady = then;
        if (this.tts == null) {
            this.tts = new TextToSpeech(this.context, status -> main.post(() -> onEngineInit(status)));
        }
    }

    private void onEngineInit(int status) {
        if (status != TextToSpeech.SUCCESS) {
            Log.w(TAG, "TTS init failed: " + status);
            this.engineFailed = true;
            this.playWhenReady = false;
            invalidateState();
            if (this.listener != null) {
                this.listener.onFatalError("text-to-speech engine not available");
            }
            return;
        }
        this.engineReady = true;
        this.tts.setAudioAttributes(new android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                .build());
        this.tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(String utteranceId) {
                main.post(() -> onUtterance(utteranceId, false));
            }

            @Override
            public void onDone(String utteranceId) {
                main.post(() -> onUtterance(utteranceId, true));
            }

            @Override
            public void onError(String utteranceId) {
                // skip a sentence the engine cannot say, as if it was read
                main.post(() -> onUtterance(utteranceId, true));
            }

            @Override
            public void onError(String utteranceId, int errorCode) {
                main.post(() -> onUtterance(utteranceId, true));
            }
        });
        Runnable r = this.afterEngineReady;
        this.afterEngineReady = null;
        if (r != null) {
            r.run();
        }
    }

    // utterance id: "<token>|<sentence index>" or "<token>|<sentence index>#<part>"
    private void onUtterance(String utteranceId, boolean done) {
        if (utteranceId == null) {
            return;
        }
        int bar = utteranceId.indexOf('|');
        if ((bar < 0) || (Integer.parseInt(utteranceId.substring(0, bar)) != this.token)) {
            return;
        }
        String rest = utteranceId.substring(bar + 1);
        boolean isPart = rest.indexOf('#') > -1;
        int i = Integer.parseInt(isPart ? rest.substring(0, rest.indexOf('#')) : rest);
        if ((i < 0) || (i >= this.sentences.size())) {
            return;
        }
        if (!done) {
            if ((i != this.index) || (this.sentenceStartRealtime == 0)) {
                this.index = i;
                this.sentenceStartRealtime = SystemClock.elapsedRealtime();
                invalidateState();
                if (this.listener != null) {
                    this.listener.onSentenceStart(this.sentences.get(i).id);
                }
            }
        } else if ((!isPart) && (i == this.sentences.size() - 1) && this.playWhenReady) {
            finish();
        }
    }

    private void speakFromIndex() {
        final int myToken = ++this.token;
        this.sentenceStartRealtime = 0;
        ensureEngine(() -> {
            if ((myToken != this.token) || !this.playWhenReady) {
                return;
            }
            this.tts.stop();
            if (!this.lang.isEmpty()) {
                int r = this.tts.setLanguage(Locale.forLanguageTag(this.lang));
                if (((r == TextToSpeech.LANG_MISSING_DATA) || (r == TextToSpeech.LANG_NOT_SUPPORTED)) && (this.listener != null)) {
                    this.listener.onLanguageNotSupported(this.lang);
                }
            }
            this.tts.setSpeechRate(this.rate);
            Bundle params = new Bundle();
            params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, this.volume);
            int max = Math.max(100, TextToSpeech.getMaxSpeechInputLength() - 10);
            for (int i = this.index; i < this.sentences.size(); i++) {
                List<String> parts = split(this.sentences.get(i).text, max);
                for (int k = 0; k < parts.size(); k++) {
                    String id = myToken + "|" + i + ((k == parts.size() - 1) ? "" : ("#" + k));
                    this.tts.speak(parts.get(k), TextToSpeech.QUEUE_ADD, params, id);
                }
            }
        });
    }

    private void stopEngine() {
        this.token++;
        this.sentenceStartRealtime = 0;
        if ((this.tts != null) && this.engineReady) {
            this.tts.stop();
        }
    }

    private static List<String> split(String text, int max) {
        List<String> parts = new ArrayList<String>();
        String s = text;
        while (s.length() > max) {
            int cut = max;
            for (int i = max; i > max / 2; i--) {
                char c = s.charAt(i);
                if ((c == ' ') || (c == '\u3001') || (c == ',')) {
                    cut = i + 1;
                    break;
                }
            }
            parts.add(s.substring(0, cut));
            s = s.substring(cut);
        }
        parts.add(s);
        return parts;
    }

    // ---- audio focus ---------------------------------------------------------

    private final AudioManager.OnAudioFocusChangeListener focusListener = change -> main.post(() -> {
        if (change == AudioManager.AUDIOFOCUS_LOSS) {
            this.resumeOnFocusGain = false;
            this.hasFocus = false;
            setPlaying(false);
        } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            this.resumeOnFocusGain = this.playWhenReady;
            if (this.playWhenReady) {
                stopEngine();
                this.playWhenReady = false;
                notifyPlaying();
            }
        } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
            this.hasFocus = true;
            if (this.resumeOnFocusGain) {
                this.resumeOnFocusGain = false;
                setPlaying(true);
            }
        }
        // AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK: keep reading
    });

    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
                // headphones unplugged: pause, as for audiobooks
                setPlaying(false);
            }
        }
    };

    private void requestFocus() {
        if (!this.hasFocus && (this.audioManager != null)) {
            int r;
            if (Build.VERSION.SDK_INT >= 26) {
                AudioFocusRequest req = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(new android.media.AudioAttributes.Builder()
                                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build())
                        .setOnAudioFocusChangeListener(this.focusListener)
                        .build();
                this.focusRequest = req;
                r = this.audioManager.requestAudioFocus(req);
            } else {
                r = this.audioManager.requestAudioFocus(this.focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
            }
            this.hasFocus = (r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        }
        if (!this.noisyRegistered) {
            IntentFilter filter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
            if (Build.VERSION.SDK_INT >= 33) {
                this.context.registerReceiver(this.noisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                this.context.registerReceiver(this.noisyReceiver, filter);
            }
            this.noisyRegistered = true;
        }
    }

    private void abandonFocus() {
        if (this.hasFocus && (this.audioManager != null)) {
            if ((Build.VERSION.SDK_INT >= 26) && (this.focusRequest != null)) {
                this.audioManager.abandonAudioFocusRequest((AudioFocusRequest) this.focusRequest);
            } else {
                this.audioManager.abandonAudioFocus(this.focusListener);
            }
        }
        this.hasFocus = false;
        if (this.noisyRegistered) {
            try {
                this.context.unregisterReceiver(this.noisyReceiver);
            } catch (Exception e) {
                // nop
            }
            this.noisyRegistered = false;
        }
    }
}
