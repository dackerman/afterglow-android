package com.afterglow.wallpaper;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class GalleryCovers {
    private final Activity activity;
    private final int maxWidth;
    private final PresetStore store;
    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private final LruCache<String, Bitmap> cache = new LruCache<>(16 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getAllocationByteCount(); }
    };
    private final Map<String, List<ImageView>> pending = new HashMap<>();

    GalleryCovers(Activity activity, PresetStore store) {
        this(activity, store, Integer.MAX_VALUE);
    }

    GalleryCovers(Activity activity, PresetStore store, int maxWidth) {
        this.maxWidth = maxWidth;
        this.activity = activity;
        this.store = store;
    }

    void show(ImageView target, Preset item, CloudSyncClient client, CloudSyncClient.Listing remote) {
        String key = (remote == null ? "local:" : "remote:") + item.id;
        target.setTag(key);
        target.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Bitmap existing = cache.get(key);
        target.setImageBitmap(existing);
        if (existing != null) return;
        List<ImageView> waiting = pending.get(key);
        if (waiting != null) {
            if (!waiting.contains(target)) waiting.add(target);
            return;
        }
        List<ImageView> views = new ArrayList<>();
        views.add(target);
        pending.put(key, views);
        pool.execute(() -> {
            Bitmap cover = null;
            try {
                if (item.spook >= 0) {
                    try (java.io.InputStream stream = activity.getAssets().open("skittish.png")) {
                        cover = BitmapFactory.decodeStream(stream);
                    }
                } else if (remote != null) cover = client.cover(remote, item, activity.getCacheDir());
                else if (item.isDemo()) {
                    try (MediaMetadataRetriever retriever = new MediaMetadataRetriever()) {
                        retriever.setDataSource(activity, android.net.Uri.parse(
                                "android.resource://" + activity.getPackageName() + "/" + R.raw.aurora));
                        cover = CoverImage.video(retriever, 2000000);
                    }
                } else cover = store.galleryCover(item);
                // A long detail strip keeps every thumbnail attached, unlike the recycled gallery grid.
                if (cover != null && cover.getWidth() > maxWidth) {
                    cover = Bitmap.createScaledBitmap(cover, maxWidth,
                            Math.max(1, Math.round(cover.getHeight() * (float) maxWidth / cover.getWidth())), true);
                }
            } catch (IOException | RuntimeException ignored) {
                // A missing preview should never block opening the original.
            }
            Bitmap result = cover;
            activity.runOnUiThread(() -> {
                if (!pending.remove(key, views)) return;
                if (result != null) cache.put(key, result);
                for (ImageView image : views) {
                    if (!key.equals(image.getTag())) continue;
                    if (result != null) image.setImageBitmap(result);
                    else {
                        image.setScaleType(ImageView.ScaleType.CENTER);
                        image.setImageResource(item.video ? android.R.drawable.ic_media_play : android.R.drawable.ic_menu_gallery);
                    }
                }
            });
        });
    }

    void clear() {
        pending.clear();
        cache.evictAll();
    }

    void close() {
        clear();
        pool.shutdownNow();
    }
}
