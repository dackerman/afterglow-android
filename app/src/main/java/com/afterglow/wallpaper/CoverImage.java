package com.afterglow.wallpaper;

import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.graphics.Rect;
import android.media.MediaMetadataRetriever;

import java.io.File;
import java.io.IOException;

// Match the gallery's 4:5 center crop. Fitting the longest side to the tile
// instead leaves just a narrow strip of usable pixels on tall or wide media.
final class CoverImage {
    private static final int WIDTH = 640;
    private static final int HEIGHT = 800;
    private static final PhotoSize TILE = PhotoSize.required(WIDTH, HEIGHT, 1);

    private CoverImage() {}

    static Bitmap photo(File file, Preset fit, int screenWidth, int screenHeight) throws IOException {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file), (decoder, info, source) -> {
            int width = info.getSize().getWidth();
            int height = info.getSize().getHeight();
            if (fit != null) fit.fitPhoto(width, height, screenWidth, screenHeight);
            PhotoSize size = TILE.decodeSize(width, height, 2560);
            decoder.setTargetSize(size.width, size.height);
            decoder.setCrop(crop(size.width, size.height));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
    }

    static Bitmap video(MediaMetadataRetriever retriever, long timeUs) {
        String width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
        String height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
        PhotoSize size = width == null || height == null ? TILE
                : TILE.decodeSize(Integer.parseInt(width), Integer.parseInt(height), 2560);
        // The retriever may rotate the frame before scaling it.
        int bound = Math.max(size.width, size.height);
        Bitmap frame = retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, bound, bound);
        if (frame == null) return null;
        Rect area = crop(frame.getWidth(), frame.getHeight());
        Bitmap result = Bitmap.createBitmap(frame, area.left, area.top, area.width(), area.height());
        if (result != frame) frame.recycle();
        return result;
    }

    private static Rect crop(int width, int height) {
        int w = Math.max(1, Math.min(width, height * WIDTH / HEIGHT));
        int h = Math.max(1, Math.min(height, width * HEIGHT / WIDTH));
        int x = (width - w) / 2, y = (height - h) / 2;
        return new Rect(x, y, x + w, y + h);
    }
}
