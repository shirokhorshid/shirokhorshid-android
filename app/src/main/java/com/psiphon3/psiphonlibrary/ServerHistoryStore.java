package com.psiphon3.psiphonlibrary;

import android.content.Context;
import android.text.TextUtils;
import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import net.grandcentrix.tray.TrayPreferences;
import net.grandcentrix.tray.core.OnTrayPreferenceChangeListener;
import net.grandcentrix.tray.core.TrayItem;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * History of the servers this install has connected to, plus the user's per-server
 * preference (pinned / no preference / avoided).
 *
 * Privacy: only the salted 6-character code computed by tunnel-core is stored, together with
 * the coarse region and protocol. Never an IP, server entry tag or diagnostic ID.
 *
 * Storage: a dedicated Tray module ("serverHistory"). Tray is the ContentProvider-backed
 * preference store the app already uses to share settings between the UI process and the
 * tunnel service process, and it delivers change callbacks across processes. It lives in the
 * app's private database; the app has allowBackup="false".
 *
 * {@link #LOCK} only serializes writers within one process, so to limit lost updates between
 * the two processes every server has two keys, each owned mostly by one side:
 * <ul>
 *   <li>{@code u.<code>} usage: region, protocol, lastUsed, unavailable, and the protocols
 *   the server supports (only protocol names). Written by the
 *   tunnel service, which also trims old recent entries. The UI only touches it on explicit
 *   user actions: Remove and Clear history delete it, and Undo of a Remove puts the snapshot
 *   back only if the service hasn't written a live value in the meantime. May be absent for
 *   pinned or avoided servers (region and protocol are then unknown).</li>
 *   <li>{@code s.<code>} preference: state, pinOrder, stateChangedAt. Written only by the UI.
 *   Absent means "no preference".</li>
 * </ul>
 * Clear history replaces the salt; codes reported by a tunnel configured with the old salt
 * are dropped (see {@link #onConnectedServerHash}).
 */
public class ServerHistoryStore {
    public enum State { PINNED, NONE, AVOIDED }

    public static final int MAX_RECENT = 30;
    public static final int MAX_AVOIDED = 50;

    private static final String MODULE = "serverHistory";
    private static final int VERSION = 1;

    private static final String KEY_SALT = "salt";
    private static final String KEY_CURRENT = "current";
    // When the service last built a tunnel-core config (ms). Pin/avoid changes made after
    // this haven't reached the running tunnel yet.
    private static final String KEY_CONFIG_AT = "configAt";
    private static final int SALT_BYTES = 32;
    private static final String PREFIX_USAGE = "u.";
    private static final String PREFIX_STATE = "s.";

    // Crockford base32, 6 characters.
    private static final Pattern CODE_PATTERN = Pattern.compile("^[0-9A-HJKMNP-TV-Z]{6}$");
    private static final Pattern REGION_PATTERN = Pattern.compile("^[A-Z]{2}$");
    private static final Pattern PROTOCOL_PATTERN = Pattern.compile("^[A-Za-z0-9_.+-]{1,64}$");

    private static final Object LOCK = new Object();

    // Snapshot of what the last tunnel config (built in the service process) asked for.
    private static volatile String sentSalt = null;
    private static volatile List<String> sentPreferred = Collections.emptyList();
    private static volatile List<String> sentAvoided = Collections.emptyList();

    public static class Entry {
        public final String code;
        public String region = "";
        public String protocol = "";
        public long lastUsed = 0;
        public boolean unavailable = false;
        /** Tunnel protocols the server supports; null when not known yet. */
        @Nullable
        public List<String> supportedProtocols = null;
        public State state = State.NONE;
        public int pinOrder = 0;
        public long stateChangedAt = 0;
        boolean hasUsage = false;

        Entry(String code) {
            this.code = code;
        }

        public Entry copy() {
            Entry e = new Entry(code);
            e.region = region;
            e.protocol = protocol;
            e.lastUsed = lastUsed;
            e.unavailable = unavailable;
            e.supportedProtocols = supportedProtocols == null ? null : new ArrayList<>(supportedProtocols);
            e.state = state;
            e.pinOrder = pinOrder;
            e.stateChangedAt = stateChangedAt;
            e.hasUsage = hasUsage;
            return e;
        }
    }

    /** The server the running tunnel is connected to, as published by the service. */
    public static class Current {
        public final String code;
        public final String region;
        public final String protocol;
        public final long connectedAt;

        Current(String code, String region, String protocol, long connectedAt) {
            this.code = code;
            this.region = region;
            this.protocol = protocol;
            this.connectedAt = connectedAt;
        }
    }

    private final TrayPreferences prefs;

    public ServerHistoryStore(@NonNull Context context) {
        prefs = new TrayPreferences(context.getApplicationContext(), MODULE, VERSION);
    }

    public static boolean isValidCode(String code) {
        return code != null && CODE_PATTERN.matcher(code).matches();
    }

    /** "K7MQ2X" -> "K7MQ-2X" */
    public static String displayCode(String code) {
        if (code == null || code.length() != 6) {
            return code == null ? "" : code;
        }
        return code.substring(0, 4) + "-" + code.substring(4);
    }

    public void registerListener(OnTrayPreferenceChangeListener listener) {
        prefs.registerOnTrayPreferenceChangeListener(listener);
    }

    public void unregisterListener(OnTrayPreferenceChangeListener listener) {
        prefs.unregisterOnTrayPreferenceChangeListener(listener);
    }

    // ---------------------------------------------------------------------------------------
    // Settings

    private String getOrCreateSalt() {
        synchronized (LOCK) {
            String salt = prefs.getString(KEY_SALT, null);
            if (!isValidSalt(salt)) {
                // tunnel-core refuses to start with a malformed salt: replace it. Codes made
                // with the old salt stop matching, which beats a tunnel that can't start.
                salt = newSalt();
                prefs.put(KEY_SALT, salt);
            }
            return salt;
        }
    }

    private static boolean isValidSalt(String salt) {
        if (TextUtils.isEmpty(salt)) {
            return false;
        }
        try {
            return Base64.decode(salt, Base64.DEFAULT).length == SALT_BYTES;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String newSalt() {
        byte[] bytes = new byte[SALT_BYTES];
        new SecureRandom().nextBytes(bytes);
        return Base64.encodeToString(bytes, Base64.NO_WRAP);
    }

    // ---------------------------------------------------------------------------------------
    // Reading

    /** All known servers, keyed by code. */
    @NonNull
    public Map<String, Entry> loadAll() {
        Map<String, Entry> map = new HashMap<>();
        Collection<TrayItem> items;
        try {
            items = prefs.getAll();
        } catch (RuntimeException e) {
            return map;
        }
        if (items == null) {
            return map;
        }
        for (TrayItem item : items) {
            String key = item.key();
            if (key == null) {
                continue;
            }
            boolean usage = key.startsWith(PREFIX_USAGE);
            boolean state = key.startsWith(PREFIX_STATE);
            if (!usage && !state) {
                continue;
            }
            String code = key.substring(2);
            if (!isValidCode(code)) {
                continue;
            }
            Entry e = map.get(code);
            if (e == null) {
                e = new Entry(code);
                map.put(code, e);
            }
            String value = item.value();
            if (TextUtils.isEmpty(value)) {
                continue;
            }
            try {
                JSONObject o = new JSONObject(value);
                if (usage) {
                    e.hasUsage = true;
                    e.region = o.optString("r", "");
                    e.protocol = o.optString("p", "");
                    e.lastUsed = o.optLong("t", 0);
                    e.unavailable = o.optBoolean("x", false);
                    e.supportedProtocols = readProtocols(o.optJSONArray("sp"));
                } else {
                    String s = o.optString("s", "");
                    e.state = "P".equals(s) ? State.PINNED : "A".equals(s) ? State.AVOIDED : State.NONE;
                    e.pinOrder = o.optInt("o", 0);
                    e.stateChangedAt = o.optLong("t", 0);
                }
            } catch (JSONException ignored) {
            }
        }
        // A NONE entry without usage data has nothing to show.
        List<String> drop = new ArrayList<>();
        for (Entry e : map.values()) {
            if (!e.hasUsage && e.state == State.NONE) {
                drop.add(e.code);
            }
        }
        for (String code : drop) {
            map.remove(code);
        }
        return map;
    }

    @Nullable
    public Entry get(String code) {
        if (!isValidCode(code)) {
            return null;
        }
        return loadAll().get(code);
    }

    /** Pinned entries in pin order. */
    public static List<Entry> pinned(Map<String, Entry> all) {
        List<Entry> list = new ArrayList<>();
        for (Entry e : all.values()) {
            if (e.state == State.PINNED) {
                list.add(e);
            }
        }
        Collections.sort(list, (a, b) -> a.pinOrder != b.pinOrder
                ? Integer.compare(a.pinOrder, b.pinOrder)
                : Long.compare(a.stateChangedAt, b.stateChangedAt));
        return list;
    }

    /** No-preference entries, newest first. */
    public static List<Entry> recent(Map<String, Entry> all) {
        List<Entry> list = new ArrayList<>();
        for (Entry e : all.values()) {
            if (e.state == State.NONE) {
                list.add(e);
            }
        }
        Collections.sort(list, (a, b) -> Long.compare(b.lastUsed, a.lastUsed));
        return list;
    }

    /** Avoided entries, most recently avoided first. */
    public static List<Entry> avoided(Map<String, Entry> all) {
        List<Entry> list = new ArrayList<>();
        for (Entry e : all.values()) {
            if (e.state == State.AVOIDED) {
                list.add(e);
            }
        }
        Collections.sort(list, (a, b) -> Long.compare(b.stateChangedAt, a.stateChangedAt));
        return list;
    }

    @Nullable
    public Current getCurrent() {
        String s = prefs.getString(KEY_CURRENT, null);
        if (TextUtils.isEmpty(s)) {
            return null;
        }
        try {
            JSONObject o = new JSONObject(s);
            String code = o.optString("c", "");
            if (!isValidCode(code)) {
                return null;
            }
            return new Current(code, o.optString("r", ""), o.optString("p", ""), o.optLong("t", 0));
        } catch (JSONException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------------------------------
    // UI-side writes (preference state)

    /** Sets the preference of a server. Pinning appends to the end of the pinned order. */
    public void setState(String code, State state) {
        if (!isValidCode(code)) {
            return;
        }
        synchronized (LOCK) {
            Map<String, Entry> all = loadAll();
            Entry e = all.get(code);
            if (e != null && e.state == state) {
                return;
            }
            long now = System.currentTimeMillis();
            if (state == State.NONE) {
                prefs.remove(PREFIX_STATE + code);
            } else if (state == State.PINNED) {
                int max = -1;
                for (Entry p : pinned(all)) {
                    max = Math.max(max, p.pinOrder);
                }
                writeState(code, State.PINNED, max + 1, now);
            } else {
                writeState(code, State.AVOIDED, 0, now);
                trimAvoided();
            }
            // Recent entries are trimmed by the service (onConnectedServerHash), which owns
            // the usage keys.
        }
    }

    /** Persists a new pin order. {@code codes} are the pinned codes in their new order. */
    public void setPinOrder(List<String> codes) {
        synchronized (LOCK) {
            Map<String, Entry> all = loadAll();
            int i = 0;
            for (String code : codes) {
                Entry e = all.get(code);
                if (e == null || e.state != State.PINNED) {
                    continue;
                }
                if (e.pinOrder != i) {
                    writeState(code, State.PINNED, i, e.stateChangedAt);
                }
                i++;
            }
        }
    }

    /** Forgets a server entirely. */
    public void remove(String code) {
        if (!isValidCode(code)) {
            return;
        }
        synchronized (LOCK) {
            prefs.remove(PREFIX_STATE + code);
            prefs.remove(PREFIX_USAGE + code);
        }
    }

    /** Puts back an entry exactly as it was (used by Undo). */
    public void restore(Entry e) {
        if (e == null || !isValidCode(e.code)) {
            return;
        }
        synchronized (LOCK) {
            // The service may have written usage since the snapshot (e.g. we reconnected to
            // this server): a live value is newer, keep it.
            if (e.hasUsage && TextUtils.isEmpty(prefs.getString(PREFIX_USAGE + e.code, null))) {
                writeUsage(e.code, e.region, e.protocol, e.lastUsed, e.unavailable, e.supportedProtocols);
            }
            if (e.state == State.NONE) {
                prefs.remove(PREFIX_STATE + e.code);
            } else {
                writeState(e.code, e.state, e.pinOrder, e.stateChangedAt);
            }
        }
    }

    /** Deletes all servers and replaces the salt so old codes can't be linked to new ones. */
    public void clearHistory() {
        synchronized (LOCK) {
            prefs.clear();
            prefs.put(KEY_SALT, newSalt());
        }
    }

    private void writeState(String code, State state, int pinOrder, long changedAt) {
        try {
            JSONObject o = new JSONObject();
            o.put("s", state == State.PINNED ? "P" : "A");
            o.put("o", pinOrder);
            o.put("t", changedAt);
            prefs.put(PREFIX_STATE + code, o.toString());
        } catch (JSONException ignored) {
        }
    }

    private void writeUsage(String code, String region, String protocol, long lastUsed,
                            boolean unavailable, @Nullable List<String> supportedProtocols) {
        try {
            JSONObject o = new JSONObject();
            o.put("r", region == null ? "" : region);
            o.put("p", protocol == null ? "" : protocol);
            o.put("t", lastUsed);
            if (unavailable) {
                o.put("x", true);
            }
            if (supportedProtocols != null) {
                o.put("sp", new JSONArray(supportedProtocols));
            }
            prefs.put(PREFIX_USAGE + code, o.toString());
        } catch (JSONException ignored) {
        }
    }

    /** Service only: the usage keys are the service's to trim. */
    private void trimRecent() {
        List<Entry> recent = recent(loadAll());
        for (int i = MAX_RECENT; i < recent.size(); i++) {
            prefs.remove(PREFIX_USAGE + recent.get(i).code);
        }
    }

    private void trimAvoided() {
        List<Entry> avoided = avoided(loadAll());
        // Oldest avoid drops off first: it goes back to "no preference".
        for (int i = MAX_AVOIDED; i < avoided.size(); i++) {
            prefs.remove(PREFIX_STATE + avoided.get(i).code);
        }
    }

    // ---------------------------------------------------------------------------------------
    // Tunnel service side

    /**
     * Adds the server preference fields to a tunnel-core config. Called in the tunnel service
     * process for the main tunnel only.
     */
    public void addToTunnelConfig(JSONObject json) throws JSONException {
        String salt = getOrCreateSalt();
        Map<String, Entry> all = loadAll();
        List<String> preferred = new ArrayList<>();
        for (Entry e : pinned(all)) {
            preferred.add(e.code);
        }
        List<String> avoided = new ArrayList<>();
        for (Entry e : avoided(all)) {
            avoided.add(e.code);
        }

        json.put("ServerPreferenceHashSalt", salt);
        if (!preferred.isEmpty()) {
            json.put("PreferredServerEntryHashes", new JSONArray(preferred));
        }
        if (!avoided.isEmpty()) {
            json.put("AvoidedServerEntryHashes", new JSONArray(avoided));
        }

        prefs.put(KEY_CONFIG_AT, System.currentTimeMillis());

        sentSalt = salt;
        sentPreferred = Collections.unmodifiableList(preferred);
        sentAvoided = Collections.unmodifiableList(avoided);
    }

    /**
     * When the service last built a tunnel config with the pin/avoid lists, or 0. Preference
     * changes made after this time haven't been applied to the running tunnel.
     */
    public long getConfigAt() {
        try {
            return prefs.getLong(KEY_CONFIG_AT, 0);
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /**
     * Handles a "ConnectedServerHash" notice payload:
     * {"hash":"K7MQ2X","region":"DE","protocol":"OSSH","supportedProtocols":["OSSH",...]}.
     * Records the server and publishes it as the current server.
     */
    public void onConnectedServerHash(String jsonData) {
        String code;
        String region;
        String protocol;
        List<String> supported;
        try {
            JSONObject o = new JSONObject(jsonData);
            code = o.optString("hash", "");
            region = o.optString("region", "");
            protocol = o.optString("protocol", "");
            supported = readProtocols(o.optJSONArray("supportedProtocols"));
        } catch (JSONException e) {
            return;
        }
        if (!isValidCode(code)) {
            return;
        }
        if (!REGION_PATTERN.matcher(region).matches()) {
            region = "";
        }
        if (!PROTOCOL_PATTERN.matcher(protocol).matches()) {
            protocol = "";
        }
        synchronized (LOCK) {
            // The salt changed (history cleared) after this tunnel was configured: the code
            // belongs to the old salt and must not be recorded.
            String salt = prefs.getString(KEY_SALT, null);
            if (sentSalt == null || !sentSalt.equals(salt)) {
                return;
            }
            long now = System.currentTimeMillis();
            if (supported == null) {
                // An older tunnel-core that doesn't report it: keep what we knew.
                Entry known = loadAll().get(code);
                supported = known == null ? null : known.supportedProtocols;
            }
            // We are connected to it, so it is available.
            writeUsage(code, region, protocol, now, false, supported);

            Current current = getCurrent();
            boolean wroteCurrent = false;
            if (current == null || !current.code.equals(code)) {
                try {
                    JSONObject c = new JSONObject();
                    c.put("c", code);
                    c.put("r", region);
                    c.put("p", protocol);
                    c.put("t", now);
                    prefs.put(KEY_CURRENT, c.toString());
                    wroteCurrent = true;
                } catch (JSONException ignored) {
                }
            }
            // LOCK doesn't span processes: the UI may have cleared the history (new salt)
            // between the check above and these writes. Take them back in that case.
            if (!sentSalt.equals(prefs.getString(KEY_SALT, null))) {
                prefs.remove(PREFIX_USAGE + code);
                if (wroteCurrent) {
                    prefs.remove(KEY_CURRENT);
                }
                return;
            }
            trimRecent();
        }
    }

    /**
     * Handles a "ServerPreferenceStatus" notice payload:
     * {"preferredFound":[...],"avoidedFound":[...]}.
     * Marks requested codes that matched no server entry as unavailable.
     */
    public void onServerPreferenceStatus(String jsonData) {
        Set<String> found = new HashSet<>();
        try {
            JSONObject o = new JSONObject(jsonData);
            addAll(found, o.optJSONArray("preferredFound"));
            addAll(found, o.optJSONArray("avoidedFound"));
        } catch (JSONException e) {
            return;
        }
        Set<String> requested = new HashSet<>(sentPreferred);
        requested.addAll(sentAvoided);
        if (requested.isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            Map<String, Entry> all = loadAll();
            for (String code : requested) {
                Entry e = all.get(code);
                if (e == null || !e.hasUsage) {
                    continue;
                }
                boolean unavailable = !found.contains(code);
                if (e.unavailable != unavailable) {
                    writeUsage(code, e.region, e.protocol, e.lastUsed, unavailable, e.supportedProtocols);
                }
            }
        }
    }

    /** Called when the tunnel is (re)connecting or stops: there is no current server. */
    public void clearCurrent() {
        synchronized (LOCK) {
            Current current = getCurrent();
            if (current != null) {
                // We were using it until now, so "last used" is now, not the connect time.
                Entry e = loadAll().get(current.code);
                if (e != null && e.hasUsage) {
                    writeUsage(e.code, e.region, e.protocol, System.currentTimeMillis(), e.unavailable,
                            e.supportedProtocols);
                }
            }
            if (prefs.getString(KEY_CURRENT, null) != null) {
                prefs.remove(KEY_CURRENT);
            }
        }
    }

    /** Reads a protocol name list, dropping anything that doesn't look like one. */
    @Nullable
    private static List<String> readProtocols(@Nullable JSONArray array) {
        if (array == null) {
            return null;
        }
        List<String> result = new ArrayList<>();
        for (int i = 0; i < array.length() && result.size() < 64; i++) {
            String p = array.optString(i, "");
            if (PROTOCOL_PATTERN.matcher(p).matches() && !result.contains(p)) {
                result.add(p);
            }
        }
        return result;
    }

    private static void addAll(Set<String> set, JSONArray array) {
        if (array == null) {
            return;
        }
        for (int i = 0; i < array.length(); i++) {
            String s = array.optString(i, "");
            if (isValidCode(s)) {
                set.add(s);
            }
        }
    }
}
