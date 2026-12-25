package com.afterglow.wallpaper;

final class PhotoSize {
    final int width;
    final int height;

    private PhotoSize(int width, int height) {
        this.width = width;
        this.height = height;
    }

    static PhotoSize required(int surfaceWidth, int surfaceHeight, float zoom) {
        return new PhotoSize((int) Math.ceil(surfaceWidth * zoom), (int) Math.ceil(surfaceHeight * zoom));
    }

    boolean coveredBy(int imageWidth, int imageHeight) {
        return imageWidth >= width && imageHeight >= height;
    }

    PhotoSize decodeSize(int imageWidth, int imageHeight, int textureLimit) {
        // Match the center crop in WallpaperGl. Both axes must cover the zoomed surface,
        // including when most of a landscape photo is offscreen on a portrait display.
        double scale = Math.max((double) width / imageWidth, (double) height / imageHeight);
        scale = Math.min(scale, 1);
        scale = Math.min(scale, (double) textureLimit / Math.max(imageWidth, imageHeight));
        return new PhotoSize(Math.min(textureLimit, (int) Math.ceil(imageWidth * scale)),
                Math.min(textureLimit, (int) Math.ceil(imageHeight * scale)));
    }
}
