package com.github.naofum.minstrel.plugins;

import android.content.ComponentName;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.github.naofum.minstrel.plugins.playback.PlaybackService;
import com.github.naofum.minstrel.plugins.playback.TtsPlayer;
import com.google.common.util.concurrent.ListenableFuture;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Text-to-speech read aloud for EPUBs without Media Overlays.
 *
 * The reading is done by the {@link TtsPlayer} of {@link PlaybackService}, which
 * this plugin puts into the MediaSession: the notification, the lock screen and
 * media buttons control it, and the foreground service keeps it reading in
 * background. JS sends the remaining sentences of a chapter ({@link #speak});
 * progress is reported with "tts" events:
 *   {type: "start", id}            a sentence started
 *   {type: "state", playing, id}   playing / paused (also from the notification)
 *   {type: "ended", id}            the last sentence has been read
 *   {type: "language", lang}       no voice for the language
 *   {type: "fatal", message}       the engine cannot be used
 */
@androidx.media3.common.util.UnstableApi
@CapacitorPlugin(name = "Tts")
public class TtsPlugin extends Plugin {

    private static final String TAG = "TtsPlugin";

    private final Handler main = new Handler(Looper.getMainLooper());
    // the controller keeps the PlaybackService bound (and so created)
    private ListenableFuture<MediaController> controllerFuture = null;
    private boolean connected = false;
    private final List<Runnable> pending = new ArrayList<Runnable>();

    private final TtsPlayer.Listener listener = new TtsPlayer.Listener() {
        @Override
        public void onSentenceStart(String id) {
            JSObject ev = event("start");
            ev.put("id", id);
            notifyListeners("tts", ev);
        }

        @Override
        public void onPlayingChanged(boolean playing, String currentId) {
            JSObject ev = event("state");
            ev.put("playing", playing);
            ev.put("id", currentId);
            notifyListeners("tts", ev);
        }

        @Override
        public void onEnded(String lastId) {
            JSObject ev = event("ended");
            ev.put("id", lastId);
            notifyListeners("tts", ev);
        }

        @Override
        public void onLanguageNotSupported(String lang) {
            JSObject ev = event("language");
            ev.put("lang", lang);
            notifyListeners("tts", ev);
        }

        @Override
        public void onFatalError(String message) {
            JSObject ev = event("fatal");
            ev.put("message", message);
            notifyListeners("tts", ev);
        }
    };

    private static JSObject event(String type) {
        JSObject ev = new JSObject();
        ev.put("type", type);
        return ev;
    }

    @Override
    public void load() {
        SessionToken token = new SessionToken(getContext(), new ComponentName(getContext(), PlaybackService.class));
        controllerFuture = new MediaController.Builder(getContext(), token).buildAsync();
        controllerFuture.addListener(() -> {
            try {
                controllerFuture.get();
                connected = true;
                List<Runnable> run = new ArrayList<Runnable>(pending);
                pending.clear();
                for (Runnable r : run) {
                    r.run();
                }
            } catch (Exception e) {
                Log.w(TAG, "cannot connect to the playback service", e);
            }
        }, main::post);
    }

    // run on the main thread once the PlaybackService exists
    private void withPlayer(PluginCall call, PlayerAction action) {
        Runnable r = () -> {
            PlaybackService service = PlaybackService.getInstance();
            if (service == null) {
                call.reject("playback service not available");
                return;
            }
            try {
                action.run(service);
            } catch (Exception e) {
                Log.w(TAG, "TTS call failed", e);
                call.reject(e.getMessage());
            }
        };
        main.post(() -> {
            if (connected) {
                r.run();
            } else {
                pending.add(r);
            }
        });
    }

    private interface PlayerAction {
        void run(PlaybackService service) throws Exception;
    }

    /** {available}: the playback service is reachable (the engine is checked when speaking). */
    @PluginMethod
    public void check(final PluginCall call) {
        withPlayer(call, service -> {
            JSObject ret = new JSObject();
            ret.put("available", true);
            call.resolve(ret);
        });
    }

    /**
     * Read the given sentences, from the first one.
     * Parameters: utterances [{id, text}], lang, rate, volume, title, artist, charsPerSecond.
     */
    @PluginMethod
    public void speak(final PluginCall call) {
        final JSArray utterances = call.getArray("utterances", new JSArray());
        final String lang   = call.getString("lang", "");
        final float  rate   = (float) (double) call.getDouble("rate", 1.0);
        final float  volume = (float) (double) call.getDouble("volume", 1.0);
        final String title  = call.getString("title", "");
        final String artist = call.getString("artist", "");
        final float  cps    = (float) (double) call.getDouble("charsPerSecond", 10.0);
        withPlayer(call, service -> {
            List<TtsPlayer.Sentence> list = new ArrayList<TtsPlayer.Sentence>();
            for (int i = 0; i < utterances.length(); i++) {
                JSONObject u = utterances.getJSONObject(i);
                list.add(new TtsPlayer.Sentence(u.optString("id", ""), u.optString("text", "")));
            }
            TtsPlayer player = service.useTtsPlayer();
            player.setListener(listener);
            player.speak(list, lang, rate, volume, title, artist, cps);
            call.resolve();
        });
    }

    /** Pause (the sentences are kept: the notification can resume). */
    @PluginMethod
    public void pause(final PluginCall call) {
        withPlayer(call, service -> {
            if (!PlaybackService.isExoPlayerActive()) {
                service.getTtsPlayer().pause();
            }
            call.resolve();
        });
    }

    /** Stop reading and forget the sentences. */
    @PluginMethod
    public void stop(final PluginCall call) {
        withPlayer(call, service -> {
            service.getTtsPlayer().clear();
            call.resolve();
        });
    }

    @Override
    protected void handleOnDestroy() {
        if (controllerFuture != null) {
            MediaController.releaseFuture(controllerFuture);
            controllerFuture = null;
        }
        super.handleOnDestroy();
    }
}
