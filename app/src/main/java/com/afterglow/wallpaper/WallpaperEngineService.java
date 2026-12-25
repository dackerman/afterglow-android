package com.afterglow.wallpaper;

import android.app.KeyguardManager;
import android.app.wallpaper.WallpaperDescription;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.os.Build;
import android.service.wallpaper.WallpaperService;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.ViewConfiguration;

public final class WallpaperEngineService extends WallpaperService {
    // Android 13 and earlier can hide getWallpaperInfo() even from the wallpaper
    // itself. The service and studio share a process and run on the main thread.
    private static int liveEngines;

    static boolean hasLiveEngine() {
        return liveEngines > 0;
    }

    @Override public Engine onCreateEngine() {
        return new AfterglowEngine();
    }

    private final class AfterglowEngine extends Engine {
        private final PresetStore store = new PresetStore(WallpaperEngineService.this);
        private final KeyguardManager keyguard = getSystemService(KeyguardManager.class);
        private final SequencePlayback playback = new SequencePlayback(WallpaperEngineService.this, store,
                index -> {}, this::fallBackToDemo);
        private final WallpaperRenderer renderer = playback.renderer;
        private final int touchSlop = ViewConfiguration.get(WallpaperEngineService.this).getScaledTouchSlop();
        private boolean tapCandidate;
        private float downX;
        private float downY;
        private int flags = WallpaperScreens.BOTH;
        private int displayedScreen;
        private WallpaperSequence displayed;
        private final SharedPreferences.OnSharedPreferenceChangeListener selectionChanged =
                (preferences, key) -> {
                    if (PresetStore.ACTIVE.equals(key) || PresetStore.LOCK.equals(key)
                            || (isPreview() && PresetStore.PENDING.equals(key))) updateWallpaper();
                };
        private final BroadcastReceiver screenChanged = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (flags == WallpaperScreens.BOTH && !isPreview()) updateWallpaper();
            }
        };

        @Override public void onCreate(SurfaceHolder holder) {
            super.onCreate(holder);
            if (!isPreview()) liveEngines++;
            holder.setFormat(PixelFormat.RGBA_8888);
            setTouchEventsEnabled(true);
            if (Build.VERSION.SDK_INT >= 34) flags = getWallpaperFlags();
            store.state.registerOnSharedPreferenceChangeListener(selectionChanged);
            IntentFilter events = new IntentFilter(Intent.ACTION_USER_PRESENT);
            events.addAction(Intent.ACTION_SCREEN_ON);
            registerReceiver(screenChanged, events);
            updateWallpaper();
        }

        @Override public void onWallpaperFlagsChanged(int which) {
            flags = which;
            updateWallpaper();
        }

        @Override public void onSurfaceCreated(SurfaceHolder holder) {
            super.onSurfaceCreated(holder);
            renderer.attach(holder);
            renderer.setVisible(isVisible());
        }

        @Override public void onSurfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            super.onSurfaceChanged(holder, format, width, height);
            renderer.resize(width, height);
        }

        @Override public void onSurfaceRedrawNeeded(SurfaceHolder holder) {
            renderer.draw();
        }

        @Override public void onVisibilityChanged(boolean visible) {
            if (visible) updateWallpaper();
            else tapCandidate = false;
            renderer.setVisible(visible);
        }

        @Override public void onTouchEvent(MotionEvent event) {
            float x = event.getX();
            float y = event.getY();
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    downX = x;
                    downY = y;
                    tapCandidate = isVisible();
                }
                case MotionEvent.ACTION_MOVE -> {
                    if (moved(x, y)) tapCandidate = false;
                }
                case MotionEvent.ACTION_UP -> {
                    if (tapCandidate && !moved(x, y)
                            && event.getEventTime() - event.getDownTime() < ViewConfiguration.getLongPressTimeout()) {
                        renderer.tapPixels(x, y);
                    }
                    tapCandidate = false;
                }
                case MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> tapCandidate = false;
            }
        }

        private boolean moved(float x, float y) {
            float dx = x - downX;
            float dy = y - downY;
            return dx * dx + dy * dy > touchSlop * touchSlop;
        }

        @Override public void onSurfaceDestroyed(SurfaceHolder holder) {
            renderer.setVisible(false);
            renderer.detach();
            super.onSurfaceDestroyed(holder);
        }

        @Override public void onDestroy() {
            if (!isPreview()) liveEngines--;
            unregisterReceiver(screenChanged);
            store.state.unregisterOnSharedPreferenceChangeListener(selectionChanged);
            playback.invalidate();
            renderer.detach();
            super.onDestroy();
        }

        @Override public WallpaperDescription onApplyWallpaper(int which) {
            if (isPreview()) store.confirmPending(which);
            return super.onApplyWallpaper(which);
        }

        private void updateWallpaper() {
            int screen = WallpaperScreens.visibleScreen(flags, keyguard.isKeyguardLocked());
            WallpaperSequence preview = isPreview() ? store.pending() : null;
            WallpaperSequence next = preview == null ? store.active(screen) : preview;
            boolean changedScreen = displayedScreen != screen;
            displayedScreen = screen;
            if (displayed != null && displayed.matches(next)) return;
            if (changedScreen) renderer.clearFrame();
            displayed = next;
            playback.show(displayed);
        }

        private void fallBackToDemo() {
            if (displayed == null || Preset.DEMO_ID.equals(displayed.id)) return;
            displayed = WallpaperSequence.single(Preset.demo());
            playback.show(displayed);
        }
    }
}
