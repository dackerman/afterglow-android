package com.afterglow.wallpaper;

import android.opengl.GLES20;
import android.os.SystemClock;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;

final class WallpaperScene {
    private static final float TAU = 6.283185f;
    private static final int STRIDE = 10;
    private static final int MAX_QUADS = 1800;
    private static final int[] CORNERS = {-1, -1, 1, -1, -1, 1, -1, 1, 1, -1, 1, 1};
    private static final int[] FIREWORK_COLORS = {0xffbc58, 0xff73a6, 0x81cdff, 0x85edc3, 0xffe3a1, 0xb397ff};
    private static final int[] KOI_COLORS = {0xed6f32, 0xef963c, 0xc74323, 0xeead4a, 0xee7854, 0x536662};
    private static final int[] TREE_COLORS = {0xffc45c, 0xff674b, 0x8fdffd, 0xffe7a3};
    private static final int LIGHT = 0;
    private static final int STAR = 1;
    private static final int RING = 2;
    private static final int STREAK = 3;
    private static final int FISH = 4;

    private static final String VERTEX = """
            attribute vec2 position;
            attribute vec2 local;
            attribute vec4 color;
            attribute vec2 detail;
            varying mediump vec2 uv;
            varying mediump vec4 tint;
            varying mediump vec2 kind;
            void main() {
                gl_Position = vec4(position, 0.0, 1.0);
                uv = local;
                tint = color;
                kind = detail;
            }
            """;
    private static final String FRAGMENT = """
            precision mediump float;
            varying vec2 uv;
            varying vec4 tint;
            varying vec2 kind;
            uniform float clock;

            float oval(vec2 p, vec2 center, vec2 radius) {
                return 1.0 - smoothstep(0.91, 1.03, length((p - center) / radius));
            }

            vec4 fish(vec2 p, float phase) {
                // Flex the spine most strongly at the tail.
                float tail = clamp((0.40 - p.x) / 1.35, 0.0, 1.0);
                p.y -= 0.37 * tail * tail * sin(clock * 7.0 + phase + p.x * 3.0);
                float body = oval(p, vec2(0.22, 0.0), vec2(0.68, 0.48));
                float head = oval(p, vec2(0.60, 0.0), vec2(0.25, 0.36));
                float bridge = oval(p, vec2(-0.39, 0.0), vec2(0.26, 0.14));
                float fork = max(oval(vec2(p.x, p.y + (p.x + 0.55) * 1.22),
                                  vec2(-0.75, 0.0), vec2(0.25, 0.18)),
                                 oval(vec2(p.x, p.y - (p.x + 0.55) * 1.22),
                                  vec2(-0.75, 0.0), vec2(0.25, 0.18))) * 0.66;
                float fins = oval(vec2(p.x + abs(p.y) * 0.53, abs(p.y)),
                                  vec2(0.51, 0.49), vec2(0.28, 0.29)) * 0.58;
                float flesh = max(max(body, head), bridge);
                float silhouette = max(flesh, max(fork, fins));
                float markings = max(oval(p, vec2(0.62, 0.12 * sin(phase)), vec2(0.22, 0.28)),
                                     oval(p, vec2(-0.15, 0.13 * cos(phase)), vec2(0.31, 0.22)));
                markings = max(markings, oval(p, vec2(0.23, -0.25), vec2(0.15, 0.18)) * 0.82);
                float flank = (0.67 + 0.31 * (1.0 - min(1.0, abs(p.y) * 2.1)));
                vec3 white = vec3(0.91, 0.88, 0.74);
                vec3 pigment = mix(white, tint.rgb, max(0.09, markings) * flesh) * flank;
                float scales = sin(p.x * 36.0 + sin(p.y * 19.0) * 1.4) * sin(p.y * 21.0);
                pigment *= 0.98 + 0.028 * scales * flesh;
                float spine = oval(p, vec2(0.16, -0.04), vec2(0.56, 0.10));
                pigment += vec3(0.16, 0.17, 0.12) * spine;
                float eye = oval(vec2(p.x, abs(p.y)), vec2(0.65, 0.25), vec2(0.054, 0.074));
                pigment = mix(pigment, vec3(0.035, 0.048, 0.044), eye);
                if (kind.x > 4.5) pigment = tint.rgb;
                return vec4(pigment, silhouette * tint.a);
            }

            void main() {
                if (kind.x > 3.5) {
                    gl_FragColor = fish(uv, kind.y);
                    return;
                }
                float d = length(uv);
                float core = 1.0 - smoothstep(0.0, 0.26, d);
                float bloom = 1.0 - smoothstep(0.0, 1.0, d);
                float alpha = core * 0.82 + bloom * bloom * 0.40;
                if (kind.x > 2.5) {
                    alpha = (1.0 - smoothstep(0.12, 1.0, abs(uv.y))) *
                            (1.0 - smoothstep(0.74, 1.0, abs(uv.x)));
                } else if (kind.x > 1.5) {
                    alpha = 1.0 - smoothstep(0.015, 0.13, abs(d - 0.83));
                } else if (kind.x > 0.5) {
                    float crossGlow = pow(max(0.0, 1.0 - min(abs(uv.x), abs(uv.y)) * 8.0), 2.0);
                    alpha = max(alpha, crossGlow * bloom * 0.54);
                }
                gl_FragColor = vec4(mix(tint.rgb, vec3(1.0, 0.98, 0.90), core * 0.31),
                                    min(1.0, alpha) * tint.a);
            }
            """;

    private static final class Touch {
        float x;
        float y;
        float time = -100;
        int seed;
        final int[] stars = new int[5];
    }

    private static final class Koi {
        float x;
        float y;
        float heading;
    }

    private final FloatBuffer vertices = ByteBuffer.allocateDirect(MAX_QUADS * 6 * STRIDE * Float.BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final int program;
    private final int position;
    private final int local;
    private final int color;
    private final int detail;
    private final int clock;
    private final Touch[] touches = new Touch[6];
    private final Koi[] koi = new Koi[6];
    private float aspect = 2;
    private float time;
    private float opacity;
    private float tiltX;
    private float tiltY;
    private long lastFrame;
    private String name = "";
    private int nextTouch;
    private int tapSerial;

    WallpaperScene() {
        program = WallpaperGl.program(VERTEX, FRAGMENT);
        position = GLES20.glGetAttribLocation(program, "position");
        local = GLES20.glGetAttribLocation(program, "local");
        color = GLES20.glGetAttribLocation(program, "color");
        detail = GLES20.glGetAttribLocation(program, "detail");
        clock = GLES20.glGetUniformLocation(program, "clock");
        Arrays.setAll(touches, index -> new Touch());
        Arrays.setAll(koi, index -> new Koi());
    }

    void reset() {
        name = "";
        time = 0;
        nextTouch = 0;
        tapSerial = 0;
        suspend();
        for (Touch touch : touches) touch.time = -100;
        for (int i = 0; i < koi.length; i++) {
            koi[i].x = .18f + random(i, 1) * .64f;
            koi[i].y = .20f + random(i, 2) * .62f;
            koi[i].heading = random(i, 3) * TAU;
        }
    }

    void suspend() {
        lastFrame = 0;
        for (Touch touch : touches) touch.time = -100;
    }

    void tap(float x, float y) {
        Touch touch = touches[nextTouch];
        nextTouch = (nextTouch + 1) % touches.length;
        touch.x = x;
        touch.y = y;
        touch.time = time;
        touch.seed = ++tapSerial;
        if (!name.equals("stars")) return;
        Arrays.fill(touch.stars, -1);
        float nearestX = x;
        float nearestY = y;
        for (int i = 0; i < touch.stars.length; i++) {
            int closest = -1;
            float distance = Float.POSITIVE_INFINITY;
            for (int star = 0; star < 64; star++) {
                boolean used = false;
                for (int prior = 0; prior < i; prior++) used |= touch.stars[prior] == star;
                if (used) continue;
                float dx = starX(star) - nearestX;
                float dy = (starY(star) - nearestY) * aspect;
                float next = dx * dx + dy * dy;
                if (next < distance) {
                    closest = star;
                    distance = next;
                }
            }
            touch.stars[i] = closest;
            nearestX = starX(closest);
            nearestY = starY(closest);
        }
    }

    void draw(String name, int width, int height, float tiltX, float tiltY, float opacity,
              float centerX, float centerY, float spanX, float spanY) {
        if (!this.name.equals(name)) {
            reset();
            this.name = name;
        }
        long now = SystemClock.uptimeMillis();
        float delta = lastFrame == 0 ? 0 : Math.min(.08f, (now - lastFrame) / 1000f);
        time += delta;
        lastFrame = now;
        this.tiltX = tiltX;
        this.tiltY = tiltY;
        this.opacity = opacity;
        aspect = (float) height / width;
        vertices.clear();
        switch (name) {
            case "fireflies" -> fireflies();
            case "koi" -> koi(delta);
            case "stars" -> stars();
            case "christmas" -> christmas(centerX, centerY, spanX, spanY);
            case "fireworks" -> fireworks();
        }
        int count = vertices.position() / STRIDE;
        if (count == 0) return;
        vertices.flip();
        GLES20.glUseProgram(program);
        GLES20.glUniform1f(clock, time % 256);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFuncSeparate(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA,
                GLES20.GL_ZERO, GLES20.GL_ONE);
        attribute(position, 2, 0);
        attribute(local, 2, 2);
        attribute(color, 4, 4);
        attribute(detail, 2, 8);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, count);
        GLES20.glDisableVertexAttribArray(position);
        GLES20.glDisableVertexAttribArray(local);
        GLES20.glDisableVertexAttribArray(color);
        GLES20.glDisableVertexAttribArray(detail);
        GLES20.glDisable(GLES20.GL_BLEND);
    }

    private void fireflies() {
        for (int i = 0; i < 49; i++) {
            float depth = random(i, 1);
            float phase = random(i, 2) * TAU;
            float pace = .21f + .47f * depth;
            float x = .07f + random(i, 3) * .86f + sin(time * pace + phase) * (.016f + depth * .047f);
            float y = .20f + random(i, 4) * .77f + cos(time * pace * 1.81f + phase) * .062f / aspect;
            for (Touch touch : touches) {
                float age = time - touch.time;
                if (age > 2.9f) continue;
                float dx = x - touch.x;
                float dy = (y - touch.y) * aspect;
                float distance = Math.max(.01f, (float) Math.hypot(dx, dy));
                float shock = .27f * (1 - clamp(distance / .54f)) * sin(age * (float) Math.PI / 2.9f);
                x += dx / distance * shock;
                y += dy / distance * shock / aspect;
            }
            float pulse = .5f + .5f * sin(time * (1 + depth) + phase);
            float blink = .44f + .56f * pulse * pulse;
            light(x, y, .008f + .018f * depth, i % 4 == 0 ? 0xfae281 : 0xc6ef6a, blink, LIGHT);
        }
    }

    private void koi(float delta) {
        Touch food = null;
        for (Touch touch : touches) {
            if (time - touch.time >= 6) continue;
            if (food == null || food.time < touch.time) food = touch;
            float age = time - touch.time;
            for (int i = 0; i < 5; i++) {
                float angle = random(touch.seed, i + 20) * TAU;
                float distance = random(touch.seed, i + 25) * .041f;
                light(touch.x + cos(angle) * distance, touch.y + sin(angle) * distance / aspect,
                        .007f, 0xffdca0, .50f * (1 - age / 6), LIGHT);
            }
            float ring = (age * 1.6f) % 1;
            light(touch.x, touch.y, .021f + .16f * ring, 0xb1e5d3, .25f * (1 - ring) * (1 - age / 6), RING);
        }
        for (int i = 0; i < koi.length; i++) {
            Koi fish = koi[i];
            float phase = time * (.18f + .035f * i) + i * 2.41f;
            float targetX = .5f + .35f * cos(phase);
            float targetY = .54f + .29f * sin(phase * .86f);
            float speed = .105f + i * .013f;
            if (food != null) {
                targetX = edge(food.x + .055f * cos(phase * 2), .12f);
                targetY = edge(food.y + .065f * sin(phase * 2) / aspect, .09f);
                speed += .12f;
            }
            float dx = targetX - fish.x;
            float dy = (targetY - fish.y) * aspect;
            float desired = (float) Math.atan2(dy, dx);
            float turn = desired - fish.heading;
            fish.heading += (float) Math.atan2(sin(turn), cos(turn)) * Math.min(1, delta * 2.7f);
            speed *= .38f + .62f * clamp((float) Math.hypot(dx, dy) * 6);
            fish.x = edge(fish.x + cos(fish.heading) * speed * delta, .08f);
            fish.y = edge(fish.y + sin(fish.heading) * speed * delta / aspect, .045f);
            float size = .081f + .026f * random(i, 77);
            float wave = fish.heading + .045f * sin(time * 7 + i);
            quad(fish.x + .012f, fish.y + .017f, size, size * .42f, wave, 0x071c1e, .62f, FISH + 1, i);
            quad(fish.x, fish.y, size, size * .41f, wave, KOI_COLORS[i], .96f, FISH, i);
        }
    }

    private float starX(int i) {
        return .02f + random(i, 11) * .96f + tiltX * (.006f + random(i, 12) * .076f);
    }

    private float starY(int i) {
        return .015f + random(i, 13) * .735f + tiltY * (.005f + random(i, 12) * .060f);
    }

    private void stars() {
        for (int i = 0; i < 64; i++) {
            float depth = random(i, 12);
            float twinkle = .62f + .35f * sin(time * (.72f + depth * 2.18f) + i * 1.91f);
            light(starX(i), starY(i), .003f + depth * .009f, i % 4 == 0 ? 0xffecc2 : 0xaacadf,
                    twinkle, depth > .66f ? STAR : LIGHT);
        }
        for (Touch touch : touches) {
            float age = time - touch.time;
            if (age > 4.5f) continue;
            float alpha = .90f * clamp((4.5f - age) / 1.6f);
            float x = starX(touch.stars[0]);
            float y = starY(touch.stars[0]);
            light(x, y, .024f, 0xceecff, alpha, STAR);
            for (int i = 1; i < touch.stars.length; i++) {
                float grow = clamp(age * 5 - i + 1);
                if (grow == 0) break;
                float nextX = starX(touch.stars[i]);
                float nextY = starY(touch.stars[i]);
                streak(x, y, x + (nextX - x) * grow, y + (nextY - y) * grow, .0023f, 0xa2d8ff, alpha);
                if (grow == 1) light(nextX, nextY, .017f, 0xe0f1ff, alpha, STAR);
                x = nextX;
                y = nextY;
            }
        }
    }

    private void christmas(float centerX, float centerY, float spanX, float spanY) {
        float hearthX = .5f + (.25f - centerX) / spanX;
        float hearthY = .5f + (.56f - centerY) / spanY;
        float lighting = 0, latest = 100;
        for (Touch touch : touches) {
            float age = time - touch.time;
            latest = Math.min(latest, age);
            lighting = Math.max(lighting, clamp(1 - age / 3.4f));
            if (age < 1.4f) {
                float fade = 1 - age / 1.4f;
                light(touch.x, touch.y, .17f, 0xffb43f, fade * fade * .84f, LIGHT);
                for (int i = 0; i < 24; i++) {
                    float a = TAU * i / 24 + touch.seed;
                    float d = (.10f + .20f * random(i, touch.seed)) * (1 - fade * fade * fade);
                    float x = touch.x + cos(a) * d;
                    float y = touch.y + (sin(a) * d + .10f * age * age) / aspect;
                    int color = i % 3 == 0 ? 0xffaf35 : 0xfff4c5;
                    streak(x - cos(a) * .04f * fade, y - sin(a) * .04f * fade / aspect,
                            x, y, .004f, color, fade);
                    light(x, y, .032f * fade + .008f, color, fade, STAR);
                }
            }
            if (age < 2) {
                for (int i = 0; i < 29; i++) {
                    ember(hearthX, hearthY, age - i * .020f, touch.seed * 31 + i, true);
                }
            }
        }
        light(hearthX, hearthY, .31f, 0xff7421, lighting * (.52f + .09f * sin(time * 17)), LIGHT);
        for (int i = 0; i < 17; i++) {
            ember(hearthX, hearthY, (time * (.64f + random(i, 1) * .23f) + random(i, 2) * 2) % 1.8f,
                    i, false);
        }
        for (int i = 0; i < 36; i++) {
            float height = random(i, 62);
            float y = .20f + height * .43f;
            float spread = .025f + height * .143f;
            float x = .80f - .047f * height + (random(i, 63) * 2 - 1) * spread;
            float blink = .38f + .25f * sin(time * (1.4f + random(i, 64)) + i * 4.31f);
            float wave = clamp(1 - Math.abs(latest - (1 - height) * .85f) * 3);
            float pulse = lighting * (.53f + .31f * sin(time * 8 + height * 9)) + wave;
            light(.5f + (x - centerX) / spanX, .5f + (y - centerY) / spanY,
                    .009f + pulse * .033f, TREE_COLORS[i % TREE_COLORS.length], blink + pulse, STAR);
        }
        light(.5f + (.80f - centerX) / spanX, .5f + (.20f - centerY) / spanY,
                .025f + .11f * lighting * clamp(1 - Math.abs(latest - 1)), 0xffde8d, .68f + .30f * lighting, STAR);
    }

    private void ember(float hearthX, float hearthY, float age, int i, boolean burst) {
        if (age < 0 || age >= 1.8f) return;
        float spread = (random(i, 3) - .5f) * (burst ? .33f : .09f);
        float x = hearthX + spread * age + sin(age * 3.7f + i) * .018f;
        float y = hearthY - age * (.11f + random(i, 4) * (burst ? .29f : .12f)) / aspect;
        float fade = 1 - age / 1.8f;
        float glow = fade * (.43f + .52f * random(i, 5)) * (burst ? 1 : .72f);
        if (burst) streak(x, y, x - spread * .08f, y + .023f / aspect, .004f, 0xffae3f, glow);
        light(x, y, (burst ? .018f : .005f) + random(i, 6) * .010f, i % 5 == 0 ? 0xffec9a : 0xff8a42, glow, LIGHT);
    }

    private void fireworks() {
        int ambient = (int) (time / 4.4f);
        float progress = time - ambient * 4.4f + .30f;
        for (int i = 0; i < 2; i++) {
            int seed = ambient * 2 + i + 721;
            firework(.19f + .62f * random(seed, 1), .19f + .23f * random(seed, 2),
                    progress - i * 1.16f, seed, .8f);
        }
        for (Touch touch : touches) {
            firework(edge(touch.x, .11f), Math.max(.12f, Math.min(.49f, touch.y)),
                    time - touch.time, touch.seed, 1);
        }
    }

    private void firework(float x, float y, float age, int seed, float intensity) {
        if (age < 0 || age > 3.05f) return;
        float launch = .53f + random(seed, 4) * .23f;
        float baseX = .60f * x + .20f + (random(seed, 5) - .5f) * .25f;
        float originY = .76f;
        int color = FIREWORK_COLORS[(int) (random(seed, 3) * FIREWORK_COLORS.length)];
        if (age < launch) {
            float progress = age / launch;
            float headX = baseX + (x - baseX) * progress;
            float headY = y + (originY - y) * (1 - progress) * (1 - progress);
            for (int i = 0; i < 18; i++) {
                float trail = Math.max(0, progress - i * .020f);
                float trailX = baseX + (x - baseX) * trail + (random(seed, 35 + i) - .5f) * .015f;
                float trailY = y + (originY - y) * (1 - trail) * (1 - trail);
                light(trailX, trailY, .005f + .013f * (1 - i / 18f), 0xffc675,
                        intensity * .83f * (1 - i / 18f), LIGHT);
            }
            light(headX, headY, .023f, 0xfff6c0, intensity, STAR);
            return;
        }
        float burst = age - launch;
        if (burst < .34f) light(x, y, .055f + burst * .24f, color, intensity * (1 - burst / .34f), STAR);
        float fade = clamp(1 - burst / 2.35f);
        int particles = 42 + (int) (random(seed, 25) * 12);
        for (int i = 0; i < particles; i++) {
            float heading = i * TAU / particles + random(seed, i + 110) * .13f;
            float dx = cos(heading);
            float dy = sin(heading);
            float speed = (.14f + random(seed, i + 200) * .29f) * (.85f + .25f * intensity);
            float radius = speed * burst / (1 + burst * 1.12f);
            float px = x + dx * radius;
            float py = y + (dy * radius + .064f * burst * burst) / aspect;
            float sparkle = .70f + .28f * sin(i * 3.11f + burst * 23.9f);
            float tailAngle = (float) Math.atan2(dy * speed + .25f * burst, dx * speed);
            float tailLength = (.013f + .058f * fade) * clamp(burst * 4);
            int spark = i % 6 == 0 ? 0xffe8b1 : color;
            streak(px - cos(tailAngle) * tailLength, py - sin(tailAngle) * tailLength / aspect,
                    px, py, .0024f + .0016f * fade, spark, fade * .74f * intensity);
            light(px, py, .006f + .011f * fade, spark, fade * sparkle * intensity, i % 7 == 0 ? STAR : LIGHT);
            if (i % 3 == 0 && burst > .4f) {
                float confettiX = x + dx * radius * .64f + sin(burst * 5 + i) * .019f;
                float confettiY = y + (dy * radius * .61f + .125f * burst * burst) / aspect;
                quad(confettiX, confettiY, .009f, .0037f, burst * (2 + i % 5), spark,
                        fade * sparkle, STREAK, 0);
            }
        }
    }

    private void light(float x, float y, float radius, int color, float alpha, int type) {
        quad(x, y, radius, radius, 0, color, alpha, type, 0);
    }

    private void streak(float x, float y, float endX, float endY, float radius, int color, float alpha) {
        float dx = endX - x;
        float dy = (endY - y) * aspect;
        float length = (float) Math.hypot(dx, dy);
        if (length < .0001f) return;
        quad(.5f * (x + endX), .5f * (y + endY), .51f * length, radius,
                (float) Math.atan2(dy, dx), color, alpha, STREAK, 0);
    }

    private void quad(float x, float y, float halfWidth, float halfHeight, float angle,
                      int color, float alpha, int type, float detail) {
        if (alpha <= 0 || vertices.remaining() < 6 * STRIDE) return;
        float red = ((color >> 16) & 255) / 255f;
        float green = ((color >> 8) & 255) / 255f;
        float blue = (color & 255) / 255f;
        float cosine = cos(angle);
        float sine = sin(angle);
        for (int i = 0; i < CORNERS.length; i += 2) {
            float u = CORNERS[i];
            float v = CORNERS[i + 1];
            float dx = u * halfWidth;
            float dy = v * halfHeight;
            vertices.put(2 * (x + dx * cosine - dy * sine) - 1);
            vertices.put(1 - 2 * (y + (dx * sine + dy * cosine) / aspect));
            vertices.put(u).put(v).put(red).put(green).put(blue).put(clamp(alpha) * opacity).put(type).put(detail);
        }
    }

    private void attribute(int location, int components, int offset) {
        vertices.position(offset);
        GLES20.glEnableVertexAttribArray(location);
        GLES20.glVertexAttribPointer(location, components, GLES20.GL_FLOAT, false, STRIDE * Float.BYTES, vertices);
    }

    private static float sin(float angle) {
        return (float) Math.sin(angle);
    }

    private static float cos(float angle) {
        return (float) Math.cos(angle);
    }

    private static float clamp(float value) {
        return Math.max(0, Math.min(1, value));
    }

    private static float edge(float value, float margin) {
        return Math.max(margin, Math.min(1 - margin, value));
    }

    private static float random(int index, int field) {
        int hash = index * 0x1f123bb5 + field * 0x5f356495 + 0x1fd89a75;
        hash ^= hash >>> 16;
        hash *= 0x7feb352d;
        hash ^= hash >>> 15;
        hash *= 0x846ca68b;
        hash ^= hash >>> 16;
        return (hash >>> 8) / 16777216f;
    }
}
