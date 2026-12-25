package com.afterglow.wallpaper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

final class GalleryItem {
    final String key;
    final WallpaperSequence playlist;
    final boolean local, single, demo;
    final int applied;
    final String status;
    CloudSyncClient.Listing remote;

    GalleryItem(String key, WallpaperSequence playlist, boolean local, boolean single,
                boolean demo, int applied, String status) {
        this.key = key;
        this.playlist = playlist;
        this.local = local;
        this.single = single;
        this.demo = demo;
        this.applied = applied;
        this.status = status;
    }

    boolean updated() {
        return local && remote != null && remote.playlist().cloudVersion > playlist.cloudVersion;
    }

    boolean any(Predicate<Preset> test) {
        for (Preset p : playlist.items) if (test.test(p)) return true;
        return false;
    }

    boolean dynamic() {
        return any(p -> !p.scene.isEmpty() || p.tilt > 0 || p.spook > 0 || p.ripple > 0 || !p.icons.isEmpty());
    }

    long duration() {
        long ms = 0;
        for (Preset p : playlist.items) ms += p.playbackMs();
        return ms;
    }

    static String hint(String scene) {
        return switch (scene) {
            case "koi" -> "Tap to feed the koi";
            case "stars" -> "Tilt to explore and tap to connect stars";
            case "fireflies" -> "Tap to scatter the fireflies";
            case "christmas" -> "Tap for sparks and tree lights";
            case "fireworks" -> "Tap to launch fireworks";
            default -> "";
        };
    }

    String summary() {
        List<String> labels = new ArrayList<>();
        int n = playlist.items.size();
        labels.add(n + (n == 1 ? " item" : " items"));
        if (n > 0) labels.add(Math.round(duration() / 1000f) + "s");
        for (Preset p : playlist.items) if (!p.scene.isEmpty() && !labels.contains(hint(p.scene))) labels.add(hint(p.scene));
        if (any(p -> p.tilt > 0)) labels.add("Tilt");
        if (any(p -> p.spook > 0)) labels.add("Tap to spook the jellyfish");
        if (any(p -> p.ripple > 0)) labels.add("Ripples");
        if (any(p -> !p.icons.isEmpty())) labels.add("Icon shadows");
        return String.join(" · ", labels) + status;
    }

    boolean matches(String search) {
        String q = search.toLowerCase(Locale.ROOT).trim();
        return playlist.title().toLowerCase(Locale.ROOT).contains(q)
                || any(p -> p.name.toLowerCase(Locale.ROOT).contains(q));
    }

    // Each selected property must be present somewhere in the playlist.
    enum Filter {
        PHONE("On phone", i -> i.local),
        CLOUD("Cloud", i -> i.remote != null),
        DOWNLOAD("Not downloaded", i -> !i.local),
        UPDATED("Cloud update", GalleryItem::updated),
        DEMO("Demos", i -> i.demo),
        HOME("Home screen", i -> (i.applied & WallpaperScreens.HOME) != 0),
        LOCK("Lock screen", i -> (i.applied & WallpaperScreens.LOCK) != 0),
        EMPTY("Empty drafts", i -> i.playlist.items.isEmpty()),
        ONE("One item", i -> i.playlist.items.size() == 1),
        MULTIPLE("Multiple items", i -> i.playlist.items.size() > 1),
        PHOTO("Photos", i -> i.any(p -> !p.video)),
        VIDEO("Videos", i -> i.any(p -> p.video)),
        SHORT("Up to 15s", i -> i.duration() <= 15000),
        LONG("Over 15s", i -> i.duration() > 15000),
        DYNAMIC("Dynamic", GalleryItem::dynamic),
        TILT("Tilt", i -> i.any(p -> p.tilt > 0)),
        SCENES("Interactive scenes", i -> i.any(p -> !p.scene.isEmpty())),
        JELLYFISH("Jellyfish", i -> i.any(p -> p.spook >= 0)),
        RIPPLE("Ripples", i -> i.any(p -> p.ripple > 0)),
        ICONS("Icon shadows", i -> i.any(p -> !p.icons.isEmpty())),
        STILL("Still photos", i -> i.any(p -> !p.video && !p.motionEnabled)),
        MOTION("Animated photos", i -> i.any(p -> !p.video && p.motionEnabled)),
        PAN("Pan", i -> i.any(p -> frames(p, f -> f.x != 0 || f.y != 0))),
        ZOOM("Zoom", i -> i.any(p -> frames(p, f -> f.zoom != 1))),
        KEYFRAMES("Keyframes", i -> i.any(p -> p.keyframes.length > 0)),
        REVERSE("Reverse", i -> i.any(p -> !p.video && p.motionEnabled && p.pingPong)),
        FADE("Fade", i -> i.any(p -> p.fade)),
        TRIM("Trimmed video", i -> i.any(p -> p.video && (p.trimStartMs > 0 || p.trimEndMs < p.durationMs))),
        SMOOTH("Smooth", i -> i.curve("smooth")),
        LINEAR("Linear", i -> i.curve("linear")),
        LOG("Logarithmic", i -> i.curve("log")),
        BOUNCE("Bounce", i -> i.curve("bounce"));

        final String label;
        final Predicate<GalleryItem> test;
        Filter(String label, Predicate<GalleryItem> test) {
            this.label = label;
            this.test = test;
        }

        static boolean frames(Preset p, Predicate<Preset.Frame> test) {
            if (p.video) return false;
            if (test.test(p.start)) return true;
            if (!p.motionEnabled) return false;
            for (int n = 1; n <= p.keyframes.length + 1; n++) if (test.test(p.point(n))) return true;
            return false;
        }
    }

    private boolean curve(String name) {
        return any(p -> !p.video && p.motionEnabled && p.easing.equals(name));
    }
}
