package com.afterglow.wallpaper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class WallpaperSequence {
    final String id;
    final List<Preset> items = new ArrayList<>();
    String name;
    long createdAt = System.currentTimeMillis();
    String cloudKey = "";
    long cloudVersion;

    WallpaperSequence() {
        this(UUID.randomUUID().toString(), "");
    }

    private WallpaperSequence(String id, String name) {
        this.id = id;
        this.name = name;
    }

    static WallpaperSequence single(Preset preset) {
        WallpaperSequence sequence = new WallpaperSequence(preset.id, preset.name);
        sequence.items.add(preset);
        return sequence;
    }

    String title() {
        return name.isEmpty() ? "Untitled draft" : name;
    }

    boolean contains(String presetId) {
        return find(presetId) != null;
    }

    Preset find(String presetId) {
        for (Preset item : items) {
            if (item.id.equals(presetId)) return item;
        }
        return null;
    }

    boolean matches(WallpaperSequence applied) {
        try {
            return json().toString().equals(applied.json().toString());
        } catch (JSONException error) {
            return false;
        }
    }

    JSONObject json() throws JSONException {
        JSONArray entries = new JSONArray();
        for (Preset item : items) entries.put(item.json());
        return new JSONObject().put("id", id).put("name", name).put("items", entries);
    }

    static WallpaperSequence read(String json) throws JSONException {
        return read(new JSONObject(json));
    }

    static WallpaperSequence read(JSONObject source) throws JSONException {
        if (!source.has("items")) return single(Preset.read(source));
        WallpaperSequence sequence = new WallpaperSequence(source.getString("id"), source.getString("name"));
        JSONArray entries = source.getJSONArray("items");
        for (int i = 0; i < entries.length(); i++) {
            sequence.items.add(Preset.read(entries.getJSONObject(i)));
        }
        return sequence;
    }
}
