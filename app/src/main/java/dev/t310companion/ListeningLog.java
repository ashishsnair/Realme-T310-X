package dev.t310companion;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Local-only usage, session, and battery history logger for realme Buds T310.
 *
 * <p>No data leaves the device. Listening time is estimated from active A2DP playback while
 * connected to the earbuds; drain rates are estimated from observed battery drops between valid
 * earbud readings.
 */
final class ListeningLog {
    private static final int KEEP_DAYS = 180;
    private static final int KEEP_SESSIONS = 120;
    private static final int KEEP_BATTERY_SAMPLES = 240;
    private static final long MIN_SAMPLE_GAP_MS = 120_000L; // 2 min between battery points
    private static final float SAVE_EVERY_SEC = 60f;
    private static final float MAX_STEP_DROP = 6f;

    interface Store {
        String load();

        void save(String json);
    }

    private final Store store;
    /** Date "yyyy-MM-dd" -> [ancSec, transparencySec, normalSec] */
    private final TreeMap<String, float[]> days = new TreeMap<>();
    /** Recent connection sessions: {start, end, mode?} */
    private final List<JSONObject> sessions = new ArrayList<>();
    /** Recent battery samples: {t, l, r, c, cl, cr, cb} */
    private final List<JSONObject> batteryHistory = new ArrayList<>();
    /** Aggregate drain accumulator: [totalSec, totalPctDrop] */
    private float drainSec;
    private float drainDrop;

    private long activeSessionStart;
    private long lastConnectedAt;
    private long lastDisconnectedAt;
    private long lastSampleAt;
    private Integer lastSampleL;
    private Integer lastSampleR;
    private float lastDrainLevel = -1f;
    private boolean lastDrainAnc;
    private float unsavedSec;

    ListeningLog(Store store) {
        this.store = store;
        load();
    }

    private void load() {
        String raw = store.load();
        if (raw == null || raw.isEmpty()) return;
        try {
            JSONObject obj = new JSONObject(raw);
            lastConnectedAt = obj.optLong("lastConnectedAt", 0);
            lastDisconnectedAt = obj.optLong("lastDisconnectedAt", 0);
            drainSec = (float) obj.optDouble("drainSec", 0);
            drainDrop = (float) obj.optDouble("drainDrop", 0);

            JSONObject dObj = obj.optJSONObject("days");
            if (dObj != null) {
                java.util.Iterator<String> it = dObj.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    JSONArray arr = dObj.optJSONArray(k);
                    if (arr != null && arr.length() == 3) {
                        days.put(k, new float[] {
                            (float) arr.optDouble(0, 0),
                            (float) arr.optDouble(1, 0),
                            (float) arr.optDouble(2, 0)
                        });
                    }
                }
            }
            JSONArray sArr = obj.optJSONArray("sessions");
            if (sArr != null) {
                for (int i = 0; i < sArr.length(); i++) {
                    JSONObject s = sArr.optJSONObject(i);
                    if (s != null) sessions.add(s);
                }
            }
            JSONArray bArr = obj.optJSONArray("batteryHistory");
            if (bArr != null) {
                for (int i = 0; i < bArr.length(); i++) {
                    JSONObject b = bArr.optJSONObject(i);
                    if (b != null) batteryHistory.add(b);
                }
            }
        } catch (JSONException ignored) {
            // Corrupt local store: start fresh rather than crashing
        }
    }

    synchronized void save() {
        unsavedSec = 0f;
        while (days.size() > KEEP_DAYS) days.pollFirstEntry();
        while (sessions.size() > KEEP_SESSIONS) sessions.remove(0);
        while (batteryHistory.size() > KEEP_BATTERY_SAMPLES) batteryHistory.remove(0);

        try {
            JSONObject obj = new JSONObject();
            obj.put("lastConnectedAt", lastConnectedAt);
            obj.put("lastDisconnectedAt", lastDisconnectedAt);
            obj.put("drainSec", drainSec);
            obj.put("drainDrop", drainDrop);

            JSONObject dObj = new JSONObject();
            for (Map.Entry<String, float[]> e : days.entrySet()) {
                float[] v = e.getValue();
                dObj.put(e.getKey(), new JSONArray().put(v[0]).put(v[1]).put(v[2]));
            }
            obj.put("days", dObj);

            JSONArray sArr = new JSONArray();
            for (JSONObject s : sessions) sArr.put(s);
            obj.put("sessions", sArr);

            JSONArray bArr = new JSONArray();
            for (JSONObject b : batteryHistory) bArr.put(b);
            obj.put("batteryHistory", bArr);

            store.save(obj.toString());
        } catch (JSONException ignored) {
            // ignore
        }
    }

    synchronized void onConnected(long now) {
        lastConnectedAt = now;
        activeSessionStart = now;
        lastDrainLevel = -1f;
        save();
    }

    synchronized void onDisconnected(long now) {
        lastDisconnectedAt = now;
        if (activeSessionStart > 0 && now > activeSessionStart) {
            try {
                sessions.add(new JSONObject()
                        .put("start", activeSessionStart)
                        .put("end", now));
            } catch (JSONException ignored) {}
        }
        activeSessionStart = 0;
        lastDrainLevel = -1f;
        save();
    }

    synchronized boolean addListening(float seconds, String mode, Battery bat) {
        if (seconds <= 0) return false;
        String date = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date());
        float[] row = days.get(date);
        if (row == null) {
            row = new float[3];
            days.put(date, row);
        }
        boolean isAnc = mode != null && mode.startsWith("ANC");
        int bucket = isAnc ? 0 : ("TRANSPARENCY".equals(mode) ? 1 : 2);
        row[bucket] += seconds;

        // Track estimated battery consumption only during active playback while discharging
        if (bat != null && !bat.chargingLeft && !bat.chargingRight
                && (bat.left != null || bat.right != null)) {
            float lvl = (bat.left != null && bat.right != null)
                    ? (bat.left + bat.right) / 2f
                    : (bat.left != null ? bat.left : bat.right);
            if (lastDrainLevel >= 0 && lastDrainAnc == isAnc) {
                float drop = lastDrainLevel - lvl;
                if (drop >= 0 && drop <= MAX_STEP_DROP) {
                    drainSec += seconds;
                    drainDrop += drop;
                }
            }
            lastDrainLevel = lvl;
            lastDrainAnc = isAnc;
        } else {
            lastDrainLevel = -1f;
        }

        unsavedSec += seconds;
        if (unsavedSec >= SAVE_EVERY_SEC) {
            save();
            return true;
        }
        return false;
    }

    synchronized void recordBattery(Battery bat) {
        if (bat == null || !bat.hasAny()) return;
        long now = System.currentTimeMillis();
        boolean changed = !equalsInt(bat.left, lastSampleL) || !equalsInt(bat.right, lastSampleR);
        if (!changed && now - lastSampleAt < MIN_SAMPLE_GAP_MS) return;
        lastSampleAt = now;
        lastSampleL = bat.left;
        lastSampleR = bat.right;
        try {
            JSONObject sample = new JSONObject()
                    .put("t", now)
                    .put("l", bat.left == null ? JSONObject.NULL : bat.left)
                    .put("r", bat.right == null ? JSONObject.NULL : bat.right)
                    .put("c", bat.box == null ? JSONObject.NULL : bat.box)
                    .put("cl", bat.chargingLeft)
                    .put("cr", bat.chargingRight)
                    .put("cb", bat.chargingBox);
            batteryHistory.add(sample);
            save();
        } catch (JSONException ignored) {}
    }

    synchronized void clearAll() {
        days.clear();
        sessions.clear();
        batteryHistory.clear();
        drainSec = 0f;
        drainDrop = 0f;
        lastDrainLevel = -1f;
        save();
    }

    private static boolean equalsInt(Integer a, Integer b) {
        return a == null ? b == null : a.equals(b);
    }

    synchronized JSONObject toJson() throws JSONException {
        float totalSec = 0f;
        JSONArray dayList = new JSONArray();
        for (Map.Entry<String, float[]> e : days.entrySet()) {
            float[] v = e.getValue();
            float sum = v[0] + v[1] + v[2];
            totalSec += sum;
            dayList.put(new JSONObject()
                    .put("date", e.getKey())
                    .put("ancMin", Math.round(v[0] / 6f) / 10.0)
                    .put("transMin", Math.round(v[1] / 6f) / 10.0)
                    .put("normalMin", Math.round(v[2] / 6f) / 10.0)
                    .put("totalMin", Math.round(sum / 6f) / 10.0));
        }

        // Only report estimated drain %/hr once at least 5% drop over 15 min has been observed
        Object drainPerHour = JSONObject.NULL;
        Object estHoursPerCharge = JSONObject.NULL;
        if (drainDrop >= 5f && drainSec >= 900f) {
            float rate = drainDrop / (drainSec / 3600f);
            drainPerHour = Math.round(rate * 10f) / 10.0;
            estHoursPerCharge = Math.round((100f / rate) * 10f) / 10.0;
        }

        JSONArray sArr = new JSONArray();
        int sStart = Math.max(0, sessions.size() - 20);
        for (int i = sessions.size() - 1; i >= sStart; i--) sArr.put(sessions.get(i));

        JSONArray bArr = new JSONArray();
        int bStart = Math.max(0, batteryHistory.size() - 48);
        for (int i = bStart; i < batteryHistory.size(); i++) bArr.put(batteryHistory.get(i));

        return new JSONObject()
                .put("totalMinutes", Math.round(totalSec / 6f) / 10.0)
                .put("sessionCount", sessions.size())
                .put("activeSessionStart", activeSessionStart > 0 ? activeSessionStart : JSONObject.NULL)
                .put("lastConnectedAt", lastConnectedAt > 0 ? lastConnectedAt : JSONObject.NULL)
                .put("lastDisconnectedAt", lastDisconnectedAt > 0 ? lastDisconnectedAt : JSONObject.NULL)
                .put("estimatedDrainPctPerHour", drainPerHour)
                .put("estimatedHoursPerCharge", estHoursPerCharge)
                .put("days", dayList)
                .put("sessions", sArr)
                .put("batteryHistory", bArr);
    }
}
