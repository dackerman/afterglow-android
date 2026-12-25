package com.afterglow.wallpaper;

import android.app.WallpaperManager;

final class WallpaperScreens {
    static final int HOME = WallpaperManager.FLAG_SYSTEM;
    static final int LOCK = WallpaperManager.FLAG_LOCK;
    static final int BOTH = HOME | LOCK;

    private WallpaperScreens() {}

    static String label(int screens) {
        return switch (screens) {
            case HOME -> "Home screen";
            case LOCK -> "Lock screen";
            case BOTH -> "Both screens";
            default -> throw new IllegalArgumentException("Unknown wallpaper destination");
        };
    }

    // A shared engine stays alive during unlock. Dedicated engines keep their
    // own destination even while Android is animating between screens.
    static int visibleScreen(int flags, boolean locked) {
        if (flags == HOME || flags == LOCK) return flags;
        return locked ? LOCK : HOME;
    }

    static boolean includes(int installed, int requested) {
        return requested != 0 && (requested & installed) == requested;
    }
}
