package com.afterglow.wallpaper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

final class Preset {
    static final String DEMO_ID = "aurora";
    static final int MAX_ICONS = 64;

    record Icon(float x, float y) {}

    static final class Frame {
        float x;
        float y;
        float zoom = 1;

        JSONObject json() throws JSONException {
            return new JSONObject().put("x", x).put("y", y).put("zoom", zoom);
        }

        void read(JSONObject source) throws JSONException {
            x = (float) source.getDouble("x");
            y = (float) source.getDouble("y");
            zoom = (float) source.getDouble("zoom");
        }
    }

    final String id;
    final boolean video;
    String name;
    long durationMs;
    long trimStartMs;
    long trimEndMs;
    int motionMs = 6000;
    boolean pingPong = true;
    boolean motionEnabled = true;
    final Frame start = new Frame();
    final Frame end = new Frame();
    Frame[] keyframes = new Frame[0];
    String easing = "smooth";
    boolean fade;
    float tilt;
    float ripple;
    float spook = -1; // A zero response keeps the jellyfish swimming.
    String scene = "";
    final List<Icon> icons = new ArrayList<>();

    Frame point(int index) {
        if (index == 0) return start;
        if (index > keyframes.length) return end;
        return keyframes[index - 1];
    }

    float ease(float t) {
        return switch (easing) {
            case "linear" -> t;
            case "log" -> (float) Math.log10(1 + 9 * t);
            case "bounce" -> 1 - (1 - t) * (1 - t) * (float) Math.abs(Math.cos(2.5 * Math.PI * t));
            default -> t * t * (3 - 2 * t);
        };
    }

    Preset(String id, boolean video, String name) {
        this.id = id;
        this.video = video;
        this.name = name;
    }

    static Preset demo() {
        Preset demo = new Preset(DEMO_ID, true, "Aurora");
        demo.durationMs = 8000;
        demo.trimEndMs = demo.durationMs;
        return demo;
    }

    boolean isDemo() {
        return DEMO_ID.equals(id);
    }

    boolean hasScene() {
        return !video && !scene.isEmpty();
    }

    void fitPhoto(int imageWidth, int imageHeight, int screenWidth, int screenHeight) {
        pingPong = false;
        motionEnabled = imageWidth != screenWidth || imageHeight != screenHeight;
        if (!motionEnabled) return;
        float ratio = ((float) imageWidth / imageHeight) / ((float) screenWidth / screenHeight);
        end.zoom = 1.18f;
        if (ratio > 1.02f) {
            start.x = -.6f;
            end.x = .6f;
        } else if (ratio < .98f) {
            start.y = -.6f;
            end.y = .6f;
        }
    }

    long playbackMs() {
        if (video) return trimEndMs - trimStartMs;
        return (long) motionMs * (motionEnabled && pingPong ? 2 : 1);
    }

    JSONObject json() throws JSONException {
        JSONArray points = new JSONArray();
        for (Frame point : keyframes) points.put(point.json());
        JSONObject result = new JSONObject().put("keyframes", points).put("easing", easing).put("fade", fade)
                .put("id", id).put("video", video).put("name", name)
                .put("durationMs", durationMs).put("trimStartMs", trimStartMs)
                .put("trimEndMs", trimEndMs).put("motionMs", motionMs).put("pingPong", pingPong)
                .put("motionEnabled", motionEnabled)
                .put("start", start.json()).put("end", end.json());
        if (tilt != 0) result.put("tilt", tilt);
        if (spook >= 0) result.put("spook", spook);
        if (hasScene()) result.put("scene", scene);
        if (ripple != 0) result.put("ripple", ripple);
        if (!icons.isEmpty()) {
            JSONArray positions = new JSONArray();
            for (Icon icon : icons) positions.put(new JSONObject().put("x", icon.x()).put("y", icon.y()));
            result.put("icons", positions);
        }
        return result;
    }

    static Preset read(String json) throws JSONException {
        return read(new JSONObject(json));
    }

    static Preset read(JSONObject source) throws JSONException {
        Preset preset = new Preset(source.getString("id"), source.getBoolean("video"),
                source.getString("name"));
        preset.durationMs = source.getLong("durationMs");
        preset.trimStartMs = source.getLong("trimStartMs");
        preset.trimEndMs = source.getLong("trimEndMs");
        preset.motionMs = source.getInt("motionMs");
        preset.pingPong = source.getBoolean("pingPong");
        preset.motionEnabled = source.optBoolean("motionEnabled", true);
        preset.start.read(source.getJSONObject("start"));
        preset.end.read(source.getJSONObject("end"));
        preset.easing = source.optString("easing", "smooth");
        preset.fade = source.optBoolean("fade", false);
        if (source.has("tilt")) preset.tilt = unitValue(source, "tilt");
        if (preset.video && source.has("spook")) preset.spook = unitValue(source, "spook");
        if (!preset.video && source.has("scene")) {
            Object scene = source.get("scene");
            if (!(scene instanceof String name) || !validScene(name)) throw new JSONException("Invalid scene");
            preset.scene = name;
        }
        if (source.has("ripple")) preset.ripple = unitValue(source, "ripple");
        if (source.has("icons")) {
            JSONArray positions = source.getJSONArray("icons");
            if (positions.length() > MAX_ICONS) throw new JSONException("Too many icon positions");
            for (int i = 0; i < positions.length(); i++) {
                JSONObject position = positions.getJSONObject(i);
                preset.icons.add(new Icon(unitValue(position, "x"), unitValue(position, "y")));
            }
        }
        JSONArray points = source.optJSONArray("keyframes");
        if (points != null) {
            if (points.length() > 8) throw new JSONException("Too many keyframes");
            preset.keyframes = new Frame[points.length()];
            for (int i = 0; i < points.length(); i++) {
                Frame point = new Frame();
                point.read(points.getJSONObject(i));
                preset.keyframes[i] = point;
            }
        }
        return preset;
    }

    private static float unitValue(JSONObject source, String key) throws JSONException {
        Object value = source.get(key);
        if (value instanceof Number number) {
            double amount = number.doubleValue();
            if (amount >= 0 && amount <= 1) return (float) amount;
        }
        throw new JSONException("Invalid " + key);
    }

    static boolean validScene(String name) {
        return switch (name) {
            case "", "fireflies", "koi", "stars", "christmas", "fireworks" -> true;
            default -> false;
        };
    }
}
