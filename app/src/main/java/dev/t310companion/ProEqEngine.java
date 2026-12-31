package dev.t310companion;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.DynamicsProcessing;
import android.os.Build;
import android.util.Log;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Poweramp-style phone-side 10-band parametric/graphic DSP equalizer using Android's native
 * {@link DynamicsProcessing} API (Android 9+ / API 28). Zero external dependencies, 100% offline.
 */
final class ProEqEngine {
    private static final String TAG = "T310ProEq";

    static final int BAND_COUNT = 10;
    static final String[] BAND_LABELS = {"31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"};
    static final float[] BAND_CUTOFFS = {
        44f, 88f, 177f, 355f, 710f, 1420f, 2840f, 5680f, 11360f, 20000f
    };
    static final float MIN_GAIN_DB = -12f;
    static final float MAX_GAIN_DB = 12f;
    static final float MIN_PREAMP_DB = -12f;
    static final float MAX_PREAMP_DB = 6f;

    static final class Preset {
        final String id;
        final String name;
        final String tag;
        final String desc;
        final float preampDb;
        final float[] gains;

        Preset(String id, String name, String tag, String desc, float preampDb, float[] gains) {
            this.id = id;
            this.name = name;
            this.tag = tag;
            this.desc = desc;
            this.preampDb = preampDb;
            this.gains = gains;
        }
    }

    static final Preset[] PRESETS = {
        new Preset(
                "t310_fix",
                "T310 Fix",
                "Recommended",
                "Cuts 250 Hz mud and lifts vocal presence & air for cleaner, fuller sound on T310.",
                -3.0f,
                new float[] {2.5f, 1.5f, -1.0f, -2.5f, 0.0f, 1.0f, 2.0f, 3.0f, 1.5f, 2.5f}),
        new Preset(
                "poweramp_techno",
                "Poweramp Techno",
                "Community",
                "Reddit favorite for punchy kick impact, sub-bass rumble, and crisp hi-hats.",
                -5.5f,
                new float[] {5.5f, 4.0f, 1.5f, -1.5f, -1.0f, 0.0f, 1.5f, 3.5f, 4.0f, 3.5f}),
        new Preset(
                "clean_bass",
                "Clean Sub-Bass",
                "Bass",
                "Deep physical sub-bass extension with 250 Hz cut tight so vocals stay clear.",
                -6.0f,
                new float[] {6.0f, 4.5f, 1.0f, -2.0f, -0.5f, 0.5f, 1.5f, 2.0f, 1.5f, 1.5f}),
        new Preset(
                "vocal_clarity",
                "Vocal Clarity",
                "Vocals",
                "Brings singers, acoustic strings, and movie dialogue right to the front.",
                -3.5f,
                new float[] {-1.0f, -0.5f, -1.0f, -1.5f, 1.0f, 2.5f, 3.5f, 2.5f, 0.5f, -1.0f}),
        new Preset(
                "rock_live",
                "Rock / Live",
                "Detail",
                "Adds kick-drum punch, guitar bite, and lively cymbals without ear fatigue.",
                -3.5f,
                new float[] {3.5f, 2.5f, 0.5f, -1.5f, -0.5f, 0.5f, 2.5f, 3.5f, 2.5f, 1.5f}),
        new Preset(
                "harman",
                "Harman-Inspired",
                "Balanced",
                "Smooth sub-bass shelf, natural midrange, and gently lifted treble sparkle.",
                -3.5f,
                new float[] {3.5f, 2.5f, 0.5f, -1.0f, 0.0f, 0.5f, 2.0f, 2.5f, 1.0f, 1.5f}),
        new Preset(
                "late_night",
                "Late-Night Smooth",
                "Warm",
                "Warm, relaxed curve that softens sharp treble for long, comfortable sessions.",
                -2.5f,
                new float[] {2.5f, 1.5f, 0.5f, 0.0f, 0.5f, 0.5f, 0.0f, -1.5f, -2.5f, -3.5f}),
        new Preset(
                "flat",
                "Flat",
                "Neutral",
                "Zero boost across all 10 bands — pure untouched signal path.",
                0.0f,
                new float[] {0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f})
    };

    interface Listener {
        void onProEqChanged();
    }

    private final Context context;
    private final SharedPreferences prefs;
    private final Listener listener;

    private boolean enabled;
    private boolean globalMode;
    private boolean limiterEnabled;
    private boolean onlyWhenT310;
    private boolean autoFlattenBuds;
    private boolean t310Connected;
    private String activePresetId;
    private float preampDb;
    private final float[] gains = new float[BAND_COUNT];
    private String lastError;

    private final Set<Integer> knownSessions = new HashSet<>();
    private final Map<Integer, DynamicsProcessing> effects = new HashMap<>();
    private boolean receiverRegistered;

    private final BroadcastReceiver sessionReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            if (intent == null) return;
            String action = intent.getAction();
            int sid = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, -1);
            if (sid <= 0) return;
            if (AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION.equals(action)) {
                knownSessions.add(sid);
                if (shouldProcess() && !globalMode) {
                    attachSession(sid);
                    notifyChanged();
                }
            } else if (AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION.equals(action)) {
                knownSessions.remove(sid);
                detachSession(sid);
                notifyChanged();
            }
        }
    };

    ProEqEngine(Context context, SharedPreferences prefs, Listener listener) {
        this.context = context.getApplicationContext();
        this.prefs = prefs;
        this.listener = listener;
        load();
        registerSessionReceiver();
        reconcile();
    }

    private void load() {
        enabled = prefs.getBoolean("proeq_enabled", false);
        globalMode = prefs.getBoolean("proeq_global", true);
        limiterEnabled = prefs.getBoolean("proeq_limiter", true);
        onlyWhenT310 = prefs.getBoolean("proeq_only_t310", true);
        autoFlattenBuds = prefs.getBoolean("proeq_auto_flatten", true);
        activePresetId = prefs.getString("proeq_preset", "t310_fix");
        preampDb = clamp(prefs.getFloat("proeq_preamp", -3.0f), MIN_PREAMP_DB, MAX_PREAMP_DB);

        String saved = prefs.getString("proeq_gains", null);
        boolean loaded = false;
        if (saved != null && !saved.isEmpty()) {
            try {
                JSONArray arr = new JSONArray(saved);
                if (arr.length() == BAND_COUNT) {
                    for (int i = 0; i < BAND_COUNT; i++) {
                        gains[i] = clamp((float) arr.getDouble(i), MIN_GAIN_DB, MAX_GAIN_DB);
                    }
                    loaded = true;
                }
            } catch (JSONException ignored) {}
        }
        if (!loaded) {
            Preset def = PRESETS[0];
            System.arraycopy(def.gains, 0, gains, 0, BAND_COUNT);
            preampDb = def.preampDb;
        }
    }

    private void save() {
        JSONArray arr = new JSONArray();
        for (float g : gains) {
            try {
                arr.put(roundHalf(g));
            } catch (JSONException ignored) {}
        }
        prefs.edit()
                .putBoolean("proeq_enabled", enabled)
                .putBoolean("proeq_global", globalMode)
                .putBoolean("proeq_limiter", limiterEnabled)
                .putBoolean("proeq_only_t310", onlyWhenT310)
                .putBoolean("proeq_auto_flatten", autoFlattenBuds)
                .putString("proeq_preset", activePresetId)
                .putFloat("proeq_preamp", preampDb)
                .putString("proeq_gains", arr.toString())
                .apply();
    }

    private void registerSessionReceiver() {
        if (receiverRegistered) return;
        IntentFilter filter = new IntentFilter();
        filter.addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION);
        filter.addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(sessionReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            context.registerReceiver(sessionReceiver, filter);
        }
        receiverRegistered = true;
    }

    // --- State queries ---

    boolean isEnabled() {
        return enabled;
    }

    boolean isActive() {
        return shouldProcess() && !effects.isEmpty();
    }

    boolean isAutoFlattenBuds() {
        return autoFlattenBuds;
    }

    boolean shouldFlattenBudsNow() {
        return enabled && autoFlattenBuds && shouldProcess();
    }

    String activePresetName() {
        if ("custom".equals(activePresetId)) return "Custom";
        for (Preset p : PRESETS) {
            if (p.id.equals(activePresetId)) return p.name;
        }
        return "Custom";
    }

    private boolean shouldProcess() {
        return enabled && (!onlyWhenT310 || t310Connected);
    }

    // --- Mutations ---

    void setT310Connected(boolean connected) {
        if (this.t310Connected == connected) return;
        this.t310Connected = connected;
        reconcile();
        notifyChanged();
    }

    void setEnabled(boolean on) {
        enabled = on;
        lastError = null;
        save();
        reconcile();
        notifyChanged();
    }

    void setOption(String key, boolean val) {
        switch (key) {
            case "global":
                globalMode = val;
                releaseAll();
                break;
            case "limiter":
                limiterEnabled = val;
                break;
            case "only_t310":
                onlyWhenT310 = val;
                break;
            case "auto_flatten":
                autoFlattenBuds = val;
                break;
            default:
                return;
        }
        lastError = null;
        save();
        reconcile();
        notifyChanged();
    }

    boolean applyPreset(String id) {
        for (Preset p : PRESETS) {
            if (p.id.equals(id)) {
                activePresetId = p.id;
                preampDb = p.preampDb;
                System.arraycopy(p.gains, 0, gains, 0, BAND_COUNT);
                lastError = null;
                save();
                pushParamsToActive();
                notifyChanged();
                return true;
            }
        }
        return false;
    }

    void setBandGain(int index, float db) {
        if (index < 0 || index >= BAND_COUNT) return;
        gains[index] = clamp(roundHalf(db), MIN_GAIN_DB, MAX_GAIN_DB);
        activePresetId = "custom";
        lastError = null;
        save();
        pushParamsToActive();
        notifyChanged();
    }

    void setPreamp(float db) {
        preampDb = clamp(roundHalf(db), MIN_PREAMP_DB, MAX_PREAMP_DB);
        lastError = null;
        save();
        pushParamsToActive();
        notifyChanged();
    }

    void autoPreamp() {
        float maxBoost = 0f;
        for (float g : gains) {
            if (g > maxBoost) maxBoost = g;
        }
        preampDb = clamp(roundHalf(-maxBoost), MIN_PREAMP_DB, 0f);
        save();
        pushParamsToActive();
        notifyChanged();
    }

    // --- DynamicsProcessing lifecycle ---

    private void reconcile() {
        if (!shouldProcess()) {
            releaseAll();
            return;
        }
        if (globalMode) {
            for (Integer sid : new HashSet<>(effects.keySet())) {
                if (sid != 0) detachSession(sid);
            }
            if (!effects.containsKey(0)) {
                attachSession(0);
            } else {
                pushParamsToActive();
            }
        } else {
            detachSession(0);
            for (Integer sid : knownSessions) {
                if (!effects.containsKey(sid)) attachSession(sid);
            }
            pushParamsToActive();
        }
    }

    private void attachSession(int sessionId) {
        if (effects.containsKey(sessionId)) return;
        try {
            DynamicsProcessing.Config cfg = buildConfig();
            DynamicsProcessing dp = new DynamicsProcessing(0, sessionId, cfg);
            applyParams(dp);
            dp.setEnabled(true);
            effects.put(sessionId, dp);
            lastError = null;
            Log.i(TAG, "Attached DynamicsProcessing to session " + sessionId);
        } catch (RuntimeException e) {
            lastError = sessionId == 0
                    ? "Global DSP blocked on this ROM — switch off Global mode to process media apps."
                    : "Audio session " + sessionId + " refused DSP.";
            Log.w(TAG, "Failed to attach session " + sessionId + ": " + e.getMessage());
        }
    }

    private void detachSession(int sessionId) {
        DynamicsProcessing dp = effects.remove(sessionId);
        if (dp != null) {
            try {
                dp.setEnabled(false);
                dp.release();
            } catch (RuntimeException ignored) {}
        }
    }

    private void releaseAll() {
        for (Integer sid : new HashSet<>(effects.keySet())) {
            detachSession(sid);
        }
    }

    private DynamicsProcessing.Config buildConfig() {
        return new DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                2,
                true,
                BAND_COUNT,
                false,
                0,
                false,
                0,
                true)
                .build();
    }

    private void applyParams(DynamicsProcessing dp) {
        dp.setInputGainAllChannelsTo(preampDb);

        DynamicsProcessing.Eq eq = new DynamicsProcessing.Eq(true, true, BAND_COUNT);
        for (int i = 0; i < BAND_COUNT; i++) {
            eq.setBand(i, new DynamicsProcessing.EqBand(true, BAND_CUTOFFS[i], gains[i]));
        }
        dp.setPreEqAllChannelsTo(eq);

        DynamicsProcessing.Limiter lim = new DynamicsProcessing.Limiter(
                true,
                limiterEnabled,
                0,
                2.0f,   // attack ms
                60.0f,  // release ms
                10.0f,  // ratio
                -1.0f,  // threshold dB
                0.0f);  // postGain dB
        dp.setLimiterAllChannelsTo(lim);
    }

    private void pushParamsToActive() {
        for (Map.Entry<Integer, DynamicsProcessing> e : new HashMap<>(effects).entrySet()) {
            try {
                applyParams(e.getValue());
                e.getValue().setEnabled(true);
            } catch (RuntimeException ex) {
                Log.w(TAG, "Lost DSP session " + e.getKey() + ": " + ex.getMessage());
                detachSession(e.getKey());
            }
        }
    }

    private void notifyChanged() {
        if (listener != null) listener.onProEqChanged();
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    private static float roundHalf(float v) {
        return Math.round(v * 2f) / 2f;
    }

    // --- Snapshot for WebView UI ---

    JSONObject snapshot() {
        try {
            JSONObject o = new JSONObject();
            o.put("enabled", enabled);
            o.put("active", isActive());
            o.put("waitingForBuds", enabled && onlyWhenT310 && !t310Connected);
            o.put("globalMode", globalMode);
            o.put("limiter", limiterEnabled);
            o.put("onlyT310", onlyWhenT310);
            o.put("autoFlatten", autoFlattenBuds);
            o.put("activeSessions", effects.size());
            o.put("presetId", activePresetId);
            o.put("presetName", activePresetName());
            o.put("preampDb", preampDb);
            o.put("error", lastError == null ? JSONObject.NULL : lastError);

            String statusText;
            if (!enabled) {
                statusText = "Off";
            } else if (onlyWhenT310 && !t310Connected) {
                statusText = "Waiting for T310";
            } else if (!effects.isEmpty()) {
                statusText = globalMode ? "Active · Global DSP" : "Active · " + effects.size() + " session(s)";
            } else if (lastError != null) {
                statusText = "Unavailable";
            } else {
                statusText = "Waiting for audio";
            }
            o.put("statusText", statusText);

            JSONArray gArr = new JSONArray();
            for (float g : gains) gArr.put(g);
            o.put("gains", gArr);

            JSONArray lArr = new JSONArray();
            for (String l : BAND_LABELS) lArr.put(l);
            o.put("labels", lArr);

            JSONArray pArr = new JSONArray();
            for (Preset p : PRESETS) {
                JSONArray pg = new JSONArray();
                for (float g : p.gains) pg.put(g);
                pArr.put(new JSONObject()
                        .put("id", p.id)
                        .put("name", p.name)
                        .put("tag", p.tag)
                        .put("desc", p.desc)
                        .put("preampDb", p.preampDb)
                        .put("gains", pg));
            }
            o.put("presets", pArr);

            // Also compute peak hint for UI
            float peak = 0f;
            for (float g : gains) {
                if (g > peak) peak = g;
            }
            o.put("headroomOk", (peak + preampDb) <= 0.5f);
            o.put("peakLabel", String.format(Locale.ROOT, "%+.1f dB", peak + preampDb));
            return o;
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }
}
