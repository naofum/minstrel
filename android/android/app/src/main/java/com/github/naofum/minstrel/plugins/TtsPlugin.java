package com.github.naofum.minstrel.plugins;

import android.media.AudioAttributes;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Text-to-speech read aloud for EPUBs without Media Overlays.
 *
 * JS sends the remaining sentences of a chapter at once ({@link #speak}); they
 * are queued in the Android TTS engine, so reading continues sentence after
 * sentence even when the WebView is throttled in background. Progress is
 * reported with "tts" events: {type: start|done|error, id}.
 *
 * A sentence longer than the engine limit is spoken in parts: the parts before
 * the last one get the id "<id>#<k>", the last one the plain id, so that "done"
 * with the plain id always means "the sentence is finished".
 */
@CapacitorPlugin(name = "Tts")
public class TtsPlugin extends Plugin {

    private static final String TAG = "TtsPlugin";

    private TextToSpeech tts = null;
    private boolean ready = false;
    private boolean failed = false;
    // calls waiting for the engine to be initialized
    private final List<Runnable>   pending      = new ArrayList<Runnable>();
    private final List<PluginCall> pendingCalls = new ArrayList<PluginCall>();

    @Override
    public void load() {
        // the engine is bound lazily, on the first speak() / check()
    }

    private synchronized void whenReady(Runnable r, PluginCall call) {
        if (failed) {
            call.reject("text-to-speech engine not available");
            return;
        }
        if (ready) {
            r.run();
            return;
        }
        pending.add(r);
        pendingCalls.add(call);
        if (tts == null) {
            tts = new TextToSpeech(getContext(), status -> onEngineInit(status));
        }
    }

    private synchronized void onEngineInit(int status) {
        if (status != TextToSpeech.SUCCESS) {
            Log.w(TAG, "TTS init failed: " + status);
            failed = true;
            for (PluginCall c : pendingCalls) {
                c.reject("text-to-speech engine not available");
            }
            pending.clear();
            pendingCalls.clear();
            return;
        }
        ready = true;
        tts.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build());
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(String utteranceId) {
                notifyEvent("start", utteranceId);
            }

            @Override
            public void onDone(String utteranceId) {
                notifyEvent("done", utteranceId);
            }

            @Override
            public void onError(String utteranceId) {
                notifyEvent("error", utteranceId);
            }

            @Override
            public void onError(String utteranceId, int errorCode) {
                notifyEvent("error", utteranceId);
            }

            @Override
            public void onStop(String utteranceId, boolean interrupted) {
                // stopped by stop() / a new speak(): JS knows already
            }
        });
        List<Runnable> run = new ArrayList<Runnable>(pending);
        pending.clear();
        pendingCalls.clear();
        for (Runnable r : run) {
            r.run();
        }
    }

    private void notifyEvent(String type, String id) {
        JSObject ev = new JSObject();
        ev.put("type", type);
        ev.put("id", id);
        notifyListeners("tts", ev);
    }

    /** Whether an engine is installed and initialized: {available}. */
    @PluginMethod
    public void check(final PluginCall call) {
        whenReady(() -> {
            JSObject ret = new JSObject();
            ret.put("available", true);
            call.resolve(ret);
        }, call);
    }

    /**
     * Replace the queue with the given sentences.
     * Parameters: utterances [{id, text}], lang (BCP 47), rate (1.0 = normal), volume (0..1).
     * Resolves with {languageSupported}.
     */
    @PluginMethod
    public void speak(final PluginCall call) {
        final JSArray utterances = call.getArray("utterances", new JSArray());
        final String lang   = call.getString("lang", "");
        final float  rate   = (float) (double) call.getDouble("rate", 1.0);
        final float  volume = (float) (double) call.getDouble("volume", 1.0);
        whenReady(() -> {
            try {
                tts.stop();
                boolean languageSupported = true;
                if ((lang != null) && (!lang.isEmpty())) {
                    int r = tts.setLanguage(Locale.forLanguageTag(lang));
                    languageSupported = (r != TextToSpeech.LANG_MISSING_DATA) && (r != TextToSpeech.LANG_NOT_SUPPORTED);
                }
                tts.setSpeechRate(Math.max(0.1f, rate));
                Bundle params = new Bundle();
                params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, Math.max(0f, Math.min(1f, volume)));
                int max = Math.max(100, TextToSpeech.getMaxSpeechInputLength() - 10);
                for (int i = 0; i < utterances.length(); i++) {
                    JSONObject u = utterances.getJSONObject(i);
                    String id   = u.optString("id", "");
                    String text = u.optString("text", "");
                    List<String> parts = split(text, max);
                    for (int k = 0; k < parts.size(); k++) {
                        String partId = (k == parts.size() - 1) ? id : (id + "#" + k);
                        tts.speak(parts.get(k), TextToSpeech.QUEUE_ADD, params, partId);
                    }
                }
                JSObject ret = new JSObject();
                ret.put("languageSupported", languageSupported);
                call.resolve(ret);
            } catch (Exception e) {
                Log.w(TAG, "speak failed", e);
                call.reject("speak failed: " + e.getMessage());
            }
        }, call);
    }

    /** Stop speaking and clear the queue. */
    @PluginMethod
    public void stop(final PluginCall call) {
        synchronized (this) {
            // a speak() still waiting for the engine is superseded by stop()
            for (PluginCall c : pendingCalls) {
                c.resolve();
            }
            pending.clear();
            pendingCalls.clear();
            if ((tts != null) && ready) {
                tts.stop();
            }
        }
        call.resolve();
    }

    private static List<String> split(String text, int max) {
        List<String> parts = new ArrayList<String>();
        String s = (text == null) ? "" : text;
        while (s.length() > max) {
            // cut at the last space / comma before the limit, if any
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

    @Override
    protected void handleOnDestroy() {
        synchronized (this) {
            if (tts != null) {
                tts.stop();
                tts.shutdown();
                tts = null;
            }
            ready = false;
            pending.clear();
            pendingCalls.clear();
        }
        super.handleOnDestroy();
    }
}
