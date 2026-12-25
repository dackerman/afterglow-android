package com.afterglow.wallpaper;

import android.content.Context;
import android.graphics.*;
import android.net.Uri;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class IconMapView extends View {
    final List<Preset.Icon> icons;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Runnable changed;
    private Bitmap screenshot;
    private int selected;
    private float downX, downY;
    private boolean moved;

    IconMapView(Context context, List<Preset.Icon> icons, Runnable changed) {
        super(context);
        this.icons = icons;
        this.changed = changed;
        setContentDescription("Home screen icon positions");
    }

    record Detection(Bitmap image, List<Preset.Icon> points) {}
    private record Candidate(int x, int y, float score) {}

    // Match the Studio detector at 240 pixels wide, independent of device density.
    static Detection detect(Context context, Uri uri) throws IOException {
        Bitmap image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.getContentResolver(), uri),
                (decoder, info, source) -> {
                    int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                    if (h < w || h > 4L * w) throw new IllegalArgumentException();
                    decoder.setTargetSize(720, Math.round(720f * h / w));
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                });
        int w = 240, h = image.getHeight() / 3;
        Bitmap sample = Bitmap.createScaledBitmap(image, w, h, true);
        int[] pixels = new int[w*h];
        sample.getPixels(pixels, 0, w, 0, 0, w, h);
        List<Candidate> candidates = new ArrayList<>();
        for (int r = 11; r <= 17; r++) {
            int[] inner = offsets(r-2), outer = offsets(r+2);
            int margin = r + 2;
            for (int y = Math.max(margin, Math.round(.055f*h)); y < h-margin; y+=2) {
                for (int x = margin; x < w-margin; x+=2) {
                    float score = 0;
                    int center = y*w+x;
                    for (int i = 0; i < 24; i++) {
                        int a = pixels[center+inner[i]], b = pixels[center+outer[i]];
                        int diff = Math.abs(Color.red(a)-Color.red(b)) + Math.abs(Color.green(a)-Color.green(b))
                                + Math.abs(Color.blue(a)-Color.blue(b));
                        score += Math.min(1f, diff/180f);
                        if (score < i-4) break;
                    }
                    if (score >= 19) candidates.add(new Candidate(x,y,score));
                }
            }
        }
        candidates.sort((a,b) -> Float.compare(b.score(), a.score()));
        List<Preset.Icon> points = new ArrayList<>();
        next: for (Candidate c : candidates) {
            for (Preset.Icon p : points) {
                if (Math.hypot(p.x()*w-c.x(), p.y()*h-c.y()) <= 30.001) continue next;
            }
            points.add(new Preset.Icon((float)c.x()/w, (float)c.y()/h));
            if (points.size() == Preset.MAX_ICONS) break;
        }
        return new Detection(image, points);
    }

    private static int[] offsets(int radius) {
        int[] result = new int[24];
        for (int i = 0; i < 24; i++) {
            double angle = Math.PI * i / 12;
            result[i] = (int)(Math.round(radius * Math.cos(angle)) + 240 * Math.round(radius * Math.sin(angle)));
        }
        return result;
    }

    void replace(Bitmap image, List<Preset.Icon> points) {
        screenshot = image;
        icons.clear();
        icons.addAll(points);
        invalidate();
        changed.run();
    }

    @Override protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (screenshot != null) {
            paint.setAlpha(134);
            canvas.drawBitmap(screenshot, null, new Rect(0,0,w,h), paint);
        }
        paint.setStyle(Paint.Style.STROKE);
        for (Preset.Icon p : icons) {
            paint.setColor(0xb0000016);
            paint.setStrokeWidth(w*.013f);
            canvas.drawCircle(p.x()*w, p.y()*h, .055f*w, paint);
            paint.setColor(0xff9affed);
            paint.setStrokeWidth(w*.006f);
            canvas.drawCircle(p.x()*w, p.y()*h, .055f*w, paint);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        float x = event.getX(), y = event.getY();
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            getParent().requestDisallowInterceptTouchEvent(true);
            downX = x;
            downY = y;
            selected = -1;
            moved = false;
            double best = getWidth()*.082;
            for (int i = 0; i < icons.size(); i++) {
                Preset.Icon p = icons.get(i);
                double distance = Math.hypot(p.x()*getWidth()-x, p.y()*getHeight()-y);
                if (distance < best) { selected = i; best = distance; }
            }
        } else if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
            moved |= Math.hypot(x-downX,y-downY) > ViewConfiguration.get(getContext()).getScaledTouchSlop();
            Preset.Icon point = new Preset.Icon(Math.max(0,Math.min(1,x/getWidth())),Math.max(0,Math.min(1,y/getHeight())));
            if (moved && selected >= 0) icons.set(selected, point);
            else if (action == MotionEvent.ACTION_UP && !moved) {
                if (selected >= 0) icons.remove(selected);
                else if (icons.size() < Preset.MAX_ICONS) icons.add(point);
            } else return true;
            invalidate();
            changed.run();
        }
        return true;
    }
}
