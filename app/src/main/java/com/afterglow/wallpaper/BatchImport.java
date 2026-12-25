package com.afterglow.wallpaper;

import android.graphics.Point;
import android.net.Uri;
import android.util.Log;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class BatchImport {
    private static final ExecutorService IMPORTS = Executors.newSingleThreadExecutor();
    static volatile BatchImport current;

    final String sequenceId;
    final int total;
    volatile int processed;
    volatile int skipped;

    private BatchImport(String sequenceId, int total) {
        this.sequenceId = sequenceId;
        this.total = total;
    }

    static void start(PresetStore store, String sequenceId, List<Uri> media, Point screen) {
        BatchImport batch = new BatchImport(sequenceId, media.size());
        current = batch;
        IMPORTS.execute(() -> batch.copy(store, media, screen));
    }

    boolean isRunning() {
        return processed < total;
    }

    private void copy(PresetStore store, List<Uri> media, Point screen) {
        WallpaperSequence sequence = store.sequence(sequenceId);
        if (sequence == null) {
            skipped = total;
            processed = total;
            return;
        }
        for (Uri uri : media) {
            Preset added = null;
            try {
                added = store.importMedia(uri, screen.x, screen.y);
                sequence.items.add(added);
                store.save(sequence);
            } catch (IOException | RuntimeException error) {
                if (added != null) {
                    sequence.items.remove(added);
                    store.delete(added);
                }
                skipped++;
                Log.w("Afterglow", "Could not add a media item to the draft", error);
            } finally {
                processed++;
            }
        }
    }
}
