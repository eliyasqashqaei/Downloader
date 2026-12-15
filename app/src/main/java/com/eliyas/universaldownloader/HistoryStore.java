package com.eliyas.universaldownloader;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Download history stored as JSON in SharedPreferences. */
public final class HistoryStore {

    private static final String PREFS = "history_prefs";
    private static final String KEY = "items";
    private static final int MAX_ITEMS = 100;

    private HistoryStore() {
    }

    public static synchronized List<HistoryItem> load(Context context) {
        List<HistoryItem> list = new ArrayList<>();
        SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String raw = sp.getString(KEY, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                HistoryItem it = new HistoryItem();
                it.title = o.optString("t", "");
                it.uri = o.optString("u", "");
                it.mime = o.optString("m", "application/octet-stream");
                it.audio = o.optBoolean("a", false);
                it.size = o.optLong("s", 0);
                it.time = o.optLong("ts", 0);
                list.add(it);
            }
        } catch (Exception ignored) {
            // corrupted history: start fresh
        }
        return list;
    }

    public static synchronized void save(Context context, List<HistoryItem> items) {
        JSONArray arr = new JSONArray();
        int count = Math.min(items.size(), MAX_ITEMS);
        for (int i = 0; i < count; i++) {
            HistoryItem it = items.get(i);
            try {
                JSONObject o = new JSONObject();
                o.put("t", it.title == null ? "" : it.title);
                o.put("u", it.uri == null ? "" : it.uri);
                o.put("m", it.mime == null ? "application/octet-stream" : it.mime);
                o.put("a", it.audio);
                o.put("s", it.size);
                o.put("ts", it.time);
                arr.put(o);
            } catch (Exception ignored) {
            }
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, arr.toString()).apply();
    }

    public static synchronized void clear(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply();
    }
}
