package com.afterglow.wallpaper;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.view.Surface;
import android.view.WindowManager;

final class WallpaperTilt implements SensorEventListener {
    private final SensorManager sensors;
    private final Sensor sensor;
    private final WindowManager windows;
    private final WallpaperRenderer renderer;
    private boolean active;
    private int referenceRotation = -1;
    private float referenceX;
    private float referenceY;
    private float tiltX;
    private float tiltY;

    WallpaperTilt(Context context, WallpaperRenderer renderer) {
        this.renderer = renderer;
        windows = context.getSystemService(WindowManager.class);
        sensors = context.getSystemService(SensorManager.class);
        Sensor gravity = sensors == null ? null : sensors.getDefaultSensor(Sensor.TYPE_GRAVITY);
        sensor = gravity != null || sensors == null ? gravity : sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
    }

    void setActive(boolean enabled) {
        if (active == enabled || sensor == null || windows == null) return;
        if (enabled) {
            active = sensors.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI);
        } else {
            sensors.unregisterListener(this);
            active = false;
            referenceRotation = -1;
            tiltX = tiltY = 0;
        }
    }

    @Override public void onSensorChanged(SensorEvent event) {
        if (!active) return;
        int rotation = windows.getDefaultDisplay().getRotation();
        float x = event.values[0];
        float y = event.values[1];
        float screenX = switch (rotation) {
            case Surface.ROTATION_90 -> y;
            case Surface.ROTATION_180 -> -x;
            case Surface.ROTATION_270 -> -y;
            default -> x;
        };
        float screenY = switch (rotation) {
            case Surface.ROTATION_90 -> x;
            case Surface.ROTATION_180 -> y;
            case Surface.ROTATION_270 -> -x;
            default -> -y;
        };
        if (referenceRotation != rotation) {
            referenceRotation = rotation;
            referenceX = screenX;
            referenceY = screenY;
            tiltX = tiltY = 0;
        } else {
            tiltX += .22f * (scaled(screenX - referenceX) - tiltX);
            tiltY += .22f * (scaled(screenY - referenceY) - tiltY);
        }
        renderer.setTilt(tiltX, tiltY);
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    private static float scaled(float delta) {
        return Math.max(-1, Math.min(1, delta / (SensorManager.GRAVITY_EARTH * .45f)));
    }
}
