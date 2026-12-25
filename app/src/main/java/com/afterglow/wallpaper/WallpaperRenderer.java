package com.afterglow.wallpaper;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceHolder;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class WallpaperRenderer {
    private static final ExecutorService IMAGE_DECODER = Executors.newSingleThreadExecutor();
    private static final long FRAME_INTERVAL_MS = 33;
    private static final long RIPPLE_DURATION_MS = 1000;

    private final Context context;
    private final PresetStore store;
    private final Runnable onError;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable animate = this::animatePhoto;
    private final Runnable refreshPhoto = this::ensurePhotoResolution;
    private final Runnable checkTrim = this::checkTrim;
    private final Runnable redrawEffects = this::draw;
    private final WallpaperTilt tiltSensor;
    private WallpaperGl gl;
    private Preset preset;
    private Runnable onFinished;
    private boolean hasDrawnMedia;
    private boolean holdingFrame;
    private Preset.Frame editingFrame;
    private MediaPlayer player;
    private Surface videoSurface;
    private boolean ready;
    private boolean visible;
    private boolean videoFrameReady;
    private boolean videoFrameUpdated;
    private boolean seeking;
    private boolean failed;
    private int width;
    private int height;
    private int sourceWidth;
    private int sourceHeight;
    private PhotoSize pendingPhoto;
    private boolean photoAtLimit;
    private long animationStarted;
    private long elapsedWhenHidden;
    private float tiltX;
    private float tiltY;
    private long rippleStarted = -1;
    private float rippleX;
    private float rippleY;

    WallpaperRenderer(Context context, PresetStore store, Runnable onError) {
        this.context = context.getApplicationContext();
        this.store = store;
        this.onError = onError;
        tiltSensor = new WallpaperTilt(context, this);
    }

    void attach(SurfaceHolder holder) {
        detach();
        try {
            gl = new WallpaperGl(holder.getSurface(), context.getAssets());
            width = holder.getSurfaceFrame().width();
            height = holder.getSurfaceFrame().height();
            if (preset != null) load();
            updateTiltSensor();
        } catch (RuntimeException error) {
            fail(error);
        }
    }

    void resize(int width, int height) {
        this.width = width;
        this.height = height;
        ensurePhotoResolution();
        draw();
    }

    void detach() {
        stopWork();
        if (gl != null) gl.close();
        gl = null;
        updateTiltSensor();
        hasDrawnMedia = false;
        holdingFrame = false;
    }

    // Never hold the other screen’s last frame while decoding a new selection.
    void clearFrame() {
        hasDrawnMedia = false;
        holdingFrame = false;
    }

    void show(Preset preset, Runnable onFinished) {
        holdingFrame = hasDrawnMedia;
        this.onFinished = onFinished;
        this.preset = preset;
        editingFrame = null;
        if (gl != null) load();
    }

    void editFrame(Preset.Frame frame) {
        editingFrame = frame;
        ensurePhotoResolution();
        handler.removeCallbacks(animate);
        restartClock();
        if (visible && ready && frame == null) animatePhoto();
        else draw();
    }

    void zoomChanged() {
        draw();
        // Keep the current texture interactive while the slider is moving.
        handler.removeCallbacks(refreshPhoto);
        handler.postDelayed(refreshPhoto, 120);
    }

    void effectsChanged() {
        updateTiltSensor();
        zoomChanged();
    }

    void setTilt(float x, float y) {
        if (Math.abs(x - tiltX) < .005f && Math.abs(y - tiltY) < .005f) return;
        tiltX = x;
        tiltY = y;
        if (visible && ready) draw();
    }

    private void updateTiltSensor() {
        boolean active = gl != null && visible && !failed && preset != null
                && (preset.tilt > 0 || (preset.hasScene() && preset.scene.equals("stars")));
        tiltSensor.setActive(active);
        if (!active) tiltX = tiltY = 0;
    }

    void tapPixels(float x, float y) {
        if (width > 0 && height > 0) tap(x / width, y / height);
    }

    void tap(float x, float y) {
        if (!visible || !ready || preset == null || (preset.ripple <= 0 && preset.spook <= 0 && !preset.hasScene())
                || x < 0 || x > 1 || y < 0 || y > 1) return;
        if (preset.spook > 0 && gl != null) gl.startle(x, y);
        if (preset.hasScene() && gl != null) gl.tapScene(x, y);
        rippleX = x;
        rippleY = y;
        rippleStarted = SystemClock.uptimeMillis();
        draw();
    }

    void restartClip() {
        if (ready && player != null && !failed) {
            player.setLooping(onFinished == null && isFullClip());
            seekToStart();
        }
    }

    void setVisible(boolean show) {
        if (visible == show) return;
        visible = show;
        updateTiltSensor();
        if (failed) return;
        if (show) {
            animationStarted = SystemClock.uptimeMillis() - elapsedWhenHidden;
            if (player != null) playIfReady();
            else if (ready && editingFrame == null) animatePhoto();
            else draw();
        } else {
            elapsedWhenHidden = SystemClock.uptimeMillis() - animationStarted;
            handler.removeCallbacks(animate);
            handler.removeCallbacks(checkTrim);
            handler.removeCallbacks(redrawEffects);
            rippleStarted = -1;
            if (gl != null) {
                gl.resetStartles();
                gl.suspendScene();
            }
            if (ready && player != null && player.isPlaying()) player.pause();
        }
    }

    void draw() {
        handler.removeCallbacks(redrawEffects);
        if (gl == null || failed || width <= 0 || height <= 0) return;
        try {
            boolean video = preset != null && preset.video;
            boolean hasMedia = ready && (!video || videoFrameReady);
            if (holdingFrame && !hasMedia) return;
            float x = 0;
            float y = 0;
            float zoom = 1;
            float opacity = 1;
            if (preset != null && !video) {
                if (editingFrame != null) {
                    x = editingFrame.x;
                    y = editingFrame.y;
                    zoom = editingFrame.zoom;
                } else if (!preset.motionEnabled) {
                    x = preset.start.x;
                    y = preset.start.y;
                    zoom = preset.start.zoom;
                } else {
                    long elapsed = visible ? SystemClock.uptimeMillis() - animationStarted : elapsedWhenHidden;
                    float progress = onFinished != null && elapsed >= preset.playbackMs()
                            ? (preset.pingPong ? 0 : 1)
                            : motionProgress(elapsed, preset.motionMs, preset.pingPong);
                    float position = progress * (preset.keyframes.length + 1);
                    int segment = Math.min((int) position, preset.keyframes.length);
                    Preset.Frame from = preset.point(segment);
                    Preset.Frame to = preset.point(segment + 1);
                    float amount = preset.ease(position - segment);
                    x = mix(from.x, to.x, amount);
                    y = mix(from.y, to.y, amount);
                    zoom = mix(from.zoom, to.zoom, amount);
                }
                if (preset.fade && editingFrame == null) {
                    long elapsed = visible ? SystemClock.uptimeMillis() - animationStarted : elapsedWhenHidden;
                    long total = preset.playbackMs();
                    long phase = onFinished == null ? elapsed % total : Math.min(elapsed, total);
                    opacity = Math.min(1f, Math.min(phase, total - phase) / 450f);
                }
            }
            float rippleAge = rippleStarted < 0 ? 1
                    : Math.min(1, (SystemClock.uptimeMillis() - rippleStarted) / (float) RIPPLE_DURATION_MS);
            gl.draw(width, height, sourceWidth, sourceHeight, video, hasMedia,
                    videoFrameUpdated, x, y, zoom, opacity, preset, tiltX, tiltY, rippleX, rippleY, rippleAge);
            boolean animatedPhoto = hasMedia && !video && editingFrame == null
                    && (preset.motionEnabled || preset.fade);
            if (hasMedia && visible && !animatedPhoto
                    && ((rippleAge < 1 && preset.ripple > 0) || preset.hasScene())) {
                handler.postDelayed(redrawEffects, FRAME_INTERVAL_MS);
            }
            videoFrameUpdated = false;
            holdingFrame = false;
            hasDrawnMedia = hasMedia;
        } catch (RuntimeException error) {
            fail(error);
        }
    }

    static float motionProgress(long elapsed, int duration, boolean pingPong) {
        float t = (float) (Math.max(elapsed, 0) % (duration * (pingPong ? 2L : 1L))) / duration;
        if (t > 1) t = 2 - t;
        return t;
    }

    private static float mix(float start, float end, float progress) {
        return start + (end - start) * progress;
    }

    private void load() {
        stopWork();
        failed = false;
        updateTiltSensor();
        restartClock();
        draw();
        if (failed) return;
        if (preset.video) loadVideo();
        else ensurePhotoResolution();
    }

    private void ensurePhotoResolution() {
        if (gl == null || failed || preset == null || preset.video || width <= 0 || height <= 0
                || pendingPhoto != null || photoAtLimit) return;
        float zoom = preset.motionEnabled ? Math.max(preset.start.zoom, preset.end.zoom) : preset.start.zoom;
        if (preset.motionEnabled) {
            for (Preset.Frame frame : preset.keyframes) zoom = Math.max(zoom, frame.zoom);
        }
        if (editingFrame != null) zoom = Math.max(zoom, editingFrame.zoom);
        PhotoSize required = PhotoSize.required(width, height, zoom * WallpaperGl.overscan(width, height, preset));
        if (required.coveredBy(sourceWidth, sourceHeight)) return;

        pendingPhoto = required;
        loadPhoto(required, gl.maxTextureSize);
    }

    private void loadPhoto(PhotoSize required, int textureLimit) {
        Preset requested = preset;
        IMAGE_DECODER.execute(() -> {
            try {
                Bitmap bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(store.media(requested)),
                        (decoder, info, source) -> {
                            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
                            PhotoSize size = required.decodeSize(info.getSize().getWidth(),
                                    info.getSize().getHeight(), textureLimit);
                            decoder.setTargetSize(size.width, size.height);
                        });
                handler.post(() -> uploadPhoto(required, textureLimit, bitmap));
            } catch (OutOfMemoryError error) {
                handler.post(() -> photoAllocationFailed(required, textureLimit, error));
            } catch (IOException | RuntimeException error) {
                handler.post(() -> {
                    if (pendingPhoto == required) fail(error);
                });
            }
        });
    }

    private void uploadPhoto(PhotoSize required, int textureLimit, Bitmap bitmap) {
        try {
            if (pendingPhoto != required) return;
            if (!gl.upload(bitmap)) {
                photoAllocationFailed(required, textureLimit, null);
                return;
            }
            pendingPhoto = null;
            sourceWidth = bitmap.getWidth();
            sourceHeight = bitmap.getHeight();
            // A smaller result means the original or the device is already at its limit.
            photoAtLimit = !required.coveredBy(sourceWidth, sourceHeight);
            if (!ready) restartClock();
            ready = true;
            // A resize or edit may have arrived during the decode.
            ensurePhotoResolution();
            if (visible && editingFrame == null) animatePhoto();
            else draw();
        } catch (RuntimeException error) {
            fail(error);
        } finally {
            bitmap.recycle();
        }
    }

    private void photoAllocationFailed(PhotoSize required, int textureLimit, OutOfMemoryError cause) {
        if (pendingPhoto != required) return;
        // Keep an existing preview, or retry a first load once at a screen-sized long edge.
        int fallback = Math.max(width, height);
        if (ready) {
            pendingPhoto = null;
            photoAtLimit = true;
        } else if (fallback > 0 && fallback < textureLimit) {
            loadPhoto(required, fallback);
        } else {
            fail(new IOException("Not enough memory for this photo", cause));
        }
    }

    private void loadVideo() {
        try {
            SurfaceTexture frames = gl.newVideoFrames();
            videoSurface = new Surface(frames);
            player = new MediaPlayer();
            MediaPlayer requested = player;
            frames.setOnFrameAvailableListener(texture -> {
                if (player != requested || failed) return;
                videoFrameReady = true;
                videoFrameUpdated = true;
                if (visible) draw();
            }, handler);
            player.setSurface(videoSurface);
            player.setVolume(0, 0);
            player.setOnVideoSizeChangedListener((clip, w, h) -> {
                if (player != clip || w == 0 || h == 0) return;
                sourceWidth = w;
                sourceHeight = h;
                if (visible) draw();
            });
            player.setOnPreparedListener(clip -> {
                if (player != clip) return;
                ready = true;
                clip.setLooping(onFinished == null && isFullClip());
                if (preset.trimStartMs > 0) seekToStart();
                else playIfReady();
            });
            player.setOnSeekCompleteListener(clip -> {
                if (player != clip) return;
                seeking = false;
                playIfReady();
            });
            player.setOnCompletionListener(clip -> {
                if (player != clip) return;
                if (onFinished != null) onFinished.run();
                else if (visible) seekToStart();
            });
            player.setOnErrorListener((clip, what, extra) -> {
                if (player == clip) fail(new IOException("MediaPlayer error " + what + "/" + extra));
                return true;
            });
            if (preset.isDemo()) {
                try (AssetFileDescriptor asset = context.getResources().openRawResourceFd(R.raw.aurora)) {
                    player.setDataSource(asset.getFileDescriptor(), asset.getStartOffset(), asset.getLength());
                }
            } else {
                player.setDataSource(store.media(preset).getPath());
            }
            player.prepareAsync();
        } catch (IOException | RuntimeException error) {
            fail(error);
        }
    }

    private void restartClock() {
        animationStarted = SystemClock.uptimeMillis();
        elapsedWhenHidden = 0;
    }

    private void animatePhoto() {
        handler.removeCallbacks(animate);
        if (!visible || !ready || editingFrame != null || failed) return;
        draw();
        if (failed) return;
        if (onFinished != null) {
            long remaining = preset.playbackMs() - (SystemClock.uptimeMillis() - animationStarted);
            if (remaining <= 0) onFinished.run();
            else handler.postDelayed(animate, preset.motionEnabled || preset.fade ? Math.min(remaining, FRAME_INTERVAL_MS) : remaining);
        } else if (preset.motionEnabled || preset.fade) {
            handler.postDelayed(animate, FRAME_INTERVAL_MS);
        }
    }

    private boolean isFullClip() {
        return preset.trimStartMs == 0 && preset.trimEndMs == preset.durationMs;
    }

    private void playIfReady() {
        if (!visible || failed || !ready || seeking || player == null) return;
        if (!player.isPlaying()) player.start();
        if (videoFrameUpdated) draw();
        handler.removeCallbacks(checkTrim);
        if (!isFullClip()) handler.post(checkTrim);
    }

    private void checkTrim() {
        if (!visible || failed || !ready || seeking || player == null) return;
        long remaining = preset.trimEndMs - player.getCurrentPosition();
        if (remaining > 0) {
            handler.postDelayed(checkTrim, Math.max(12, Math.min(remaining, 100)));
        } else if (onFinished != null) {
            onFinished.run();
        } else {
            seekToStart();
        }
    }

    private void seekToStart() {
        if (player == null) return;
        handler.removeCallbacks(checkTrim);
        seeking = true;
        if (player.isPlaying()) player.pause();
        player.seekTo(preset.trimStartMs, MediaPlayer.SEEK_CLOSEST);
    }

    private void stopWork() {
        if (gl != null) gl.resetScene();
        handler.removeCallbacks(refreshPhoto);
        pendingPhoto = null;
        photoAtLimit = false;
        handler.removeCallbacks(animate);
        handler.removeCallbacks(checkTrim);
        handler.removeCallbacks(redrawEffects);
        rippleStarted = -1;
        ready = false;
        seeking = false;
        videoFrameReady = false;
        videoFrameUpdated = false;
        sourceWidth = 0;
        sourceHeight = 0;
        if (player != null) player.release();
        player = null;
        if (videoSurface != null) videoSurface.release();
        videoSurface = null;
        if (gl != null) {
            gl.resetStartles();
            gl.clearVideoFrames();
        }
    }

    private void fail(Exception error) {
        if (failed) return;
        failed = true;
        updateTiltSensor();
        stopWork();
        Log.e("Afterglow", "Could not render wallpaper", error);
        onError.run();
    }
}
