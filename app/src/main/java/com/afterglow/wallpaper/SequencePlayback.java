package com.afterglow.wallpaper;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.function.IntConsumer;

final class SequencePlayback {
    final WallpaperRenderer renderer;
    private final Runnable onError;
    private final IntConsumer onItemChanged;
    private final Handler main = new Handler(Looper.getMainLooper());
    private WallpaperSequence sequence;
    private int index;
    private int consecutiveErrors;
    private int generation;

    SequencePlayback(Context context, PresetStore store, IntConsumer onItemChanged, Runnable onError) {
        this.onItemChanged = onItemChanged;
        this.onError = onError;
        renderer = new WallpaperRenderer(context, store, this::skipFailedItem);
    }

    void show(WallpaperSequence sequence) {
        this.sequence = sequence;
        index = 0;
        consecutiveErrors = 0;
        showCurrent();
    }

    void invalidate() {
        generation++;
    }

    private void showCurrent() {
        int itemGeneration = ++generation;
        onItemChanged.accept(index);
        boolean sequencePlays = sequence.items.size() > 1;
        renderer.show(sequence.items.get(index), sequencePlays ? () -> {
            if (generation != itemGeneration) return;
            consecutiveErrors = 0;
            advance();
        } : null);
    }

    private void advance() {
        index = (index + 1) % sequence.items.size();
        showCurrent();
    }

    private void skipFailedItem() {
        int itemGeneration = generation;
        main.post(() -> {
            if (generation != itemGeneration) return;
            if (++consecutiveErrors >= sequence.items.size()) onError.run();
            else advance();
        });
    }
}
