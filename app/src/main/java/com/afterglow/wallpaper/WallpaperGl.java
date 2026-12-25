package com.afterglow.wallpaper;

import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.SystemClock;
import java.io.InputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.List;

final class WallpaperGl {
    static final float TILT_DISTANCE = .05f;
    private static final float RIPPLE_DISTANCE = .018f;
    private static final float HALO_RADIUS = .10f;
    private static final float[] HALO_CORNERS = {-1, -1, 1, -1, -1, 1, -1, 1, 1, -1, 1, 1};
    // mediump can round adjacent pixels to the same texture coordinate on large photos.
    private static final String COORDINATES = """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            varying vec2 uv;
            """;
    private static final String VERTEX = COORDINATES + """
            attribute vec2 position;
            void main() {
                gl_Position = vec4(position, 0.0, 1.0);
                uv = position * 0.5 + 0.5;
            }
            """;
    private static final String FRAGMENT = """
            uniform vec2 span;
            uniform vec2 center;
            uniform float opacity;
            uniform vec2 rippleOrigin;
            uniform float rippleAge;
            uniform float rippleStrength;
            uniform float aspect;
            void main() {
                vec2 p = center + (uv - 0.5) * span;
                float crest = 0.0;
                if (rippleStrength > 0.0) {
                    vec2 delta = (uv - rippleOrigin) * vec2(1.0, aspect);
                    float radius = length(delta);
                    float wave = (radius - rippleAge * 1.1) / 0.09;
                    float envelope = 1.0 - smoothstep(0.0, 1.0, abs(wave));
                    crest = envelope * envelope * (1.0 - rippleAge) * rippleStrength * 4.0;
                    float shift = sin(wave * 3.141593) * envelope * (1.0 - rippleAge) * rippleStrength;
                    p += delta / max(radius, 0.001) * vec2(1.0, 1.0 / aspect) * shift * span;
                }
                gl_FragColor = mix(vec4(0.04, 0.035, 0.075, 1.0), sampleFrame(p) + vec4(vec3(crest), 0.0), opacity);
            }
            """;
    private static final String HALO_VERTEX = """
            attribute vec2 position;
            attribute vec2 corner;
            varying mediump vec2 offset;
            void main() {
                gl_Position = vec4(position, 0.0, 1.0);
                offset = corner;
            }
            """;
    private static final String HALO_FRAGMENT = """
            varying mediump vec2 offset;
            void main() {
                mediump float opacity = 0.55 * (1.0 - smoothstep(0.1, 1.0, length(offset)));
                gl_FragColor = vec4(0.0, 0.0, 0.0, opacity);
            }
            """;
    private static final String IMAGE = COORDINATES + """
            uniform sampler2D frame;
            vec4 sampleFrame(vec2 p) {
                return texture2D(frame, vec2(p.x, 1.0 - p.y));
            }
            """;
    private static final String VIDEO = """
            #extension GL_OES_EGL_image_external : require
            """ + COORDINATES + """
            uniform samplerExternalOES frame;
            uniform highp mat4 transform;
            vec4 sampleFrame(vec2 p) {
                return texture2D(frame, (transform * vec4(p, 0.0, 1.0)).xy);
            }
            """;

    private static int displayUsers;
    final int maxTextureSize;
    private boolean initialized;
    private final FloatBuffer vertices = ByteBuffer.allocateDirect(8 * Float.BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final FloatBuffer haloVertices = ByteBuffer.allocateDirect(Preset.MAX_ICONS * 24 * Float.BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final float[] transform = new float[16];
    private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private EGLContext context = EGL14.EGL_NO_CONTEXT;
    private EGLSurface window = EGL14.EGL_NO_SURFACE;
    private int imageProgram;
    private int videoProgram;
    private int haloProgram;
    private WallpaperScene scene;
    private boolean sceneFailed;
    private int imageTexture;
    private int videoTexture;
    private SurfaceTexture videoFrames;

    private final AssetManager assets;
    private Jellyfish school;
    private boolean schoolFailed;

    WallpaperGl(Surface surface, AssetManager assets) {
        this.assets = assets;
        vertices.put(new float[]{-1, -1, 1, -1, -1, 1, 1, 1}).position(0);
        try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] version = new int[2];
            require(EGL14.eglInitialize(display, version, 0, version, 1), "initialize EGL");
            initialized = true;
            displayUsers++;
            int[] attributes = {
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE
            };
            EGLConfig[] configs = new EGLConfig[1];
            int[] count = new int[1];
            require(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0)
                    && count[0] > 0, "choose EGL config");
            int[] contextAttributes = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
            context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, contextAttributes, 0);
            require(context != EGL14.EGL_NO_CONTEXT, "create EGL context");
            window = EGL14.eglCreateWindowSurface(display, configs[0], surface, new int[]{EGL14.EGL_NONE}, 0);
            require(window != EGL14.EGL_NO_SURFACE, "create EGL surface");
            bind();
            int[] limit = new int[1];
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, limit, 0);
            maxTextureSize = limit[0];
            imageProgram = program(IMAGE + FRAGMENT);
            videoProgram = program(VIDEO + FRAGMENT);
            haloProgram = program(HALO_VERTEX, HALO_FRAGMENT);
            imageTexture = texture(GLES20.GL_TEXTURE_2D);
            videoTexture = texture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES);
        } catch (RuntimeException error) {
            close();
            throw error;
        } finally {
            unbind();
        }
    }

    SurfaceTexture newVideoFrames() {
        clearVideoFrames();
        bind();
        try {
            videoFrames = new SurfaceTexture(videoTexture);
            return videoFrames;
        } finally {
            unbind();
        }
    }

    void clearVideoFrames() {
        if (videoFrames == null) return;
        videoFrames.release();
        videoFrames = null;
    }

    boolean upload(Bitmap bitmap) {
        bind();
        try {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, imageTexture);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0);
            int error = GLES20.glGetError();
            if (error == GLES20.GL_OUT_OF_MEMORY) return false;
            if (error != GLES20.GL_NO_ERROR) {
                throw new IllegalStateException("Could not upload photo (GL " + Integer.toHexString(error) + ")");
            }
            return true;
        } finally {
            unbind();
        }
    }

    static float overscan(int width, int height, Preset preset) {
        return 1 + 2 * (TILT_DISTANCE * preset.tilt
                + RIPPLE_DISTANCE * preset.ripple * Math.max(1, (float) width / height));
    }

    void draw(int width, int height, int sourceWidth, int sourceHeight, boolean video,
              boolean ready, boolean updateVideo, float panX, float panY, float zoom, float opacity,
              Preset preset, float tiltX, float tiltY, float rippleX, float rippleY, float rippleAge) {
        bind();
        try {
            GLES20.glViewport(0, 0, width, height);
            GLES20.glClearColor(.04f, .035f, .075f, 1);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            if (ready && width > 0 && height > 0 && sourceWidth > 0 && sourceHeight > 0) {
                float ratio = ((float) width / height) / ((float) sourceWidth / sourceHeight);
                float spanX = Math.min(1, ratio) / zoom;
                float spanY = Math.min(1, 1 / ratio) / zoom;
                float centerX = .5f - panX * (1 - spanX) * .5f;
                float centerY = .5f + panY * (1 - spanY) * .5f;
                float overscan = overscan(width, height, preset);
                spanX /= overscan;
                spanY /= overscan;
                centerX -= tiltX * preset.tilt * TILT_DISTANCE * spanX;
                centerY += tiltY * preset.tilt * TILT_DISTANCE * spanY;
                int program = video ? videoProgram : imageProgram;
                GLES20.glUseProgram(program);
                GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "opacity"), opacity);
                GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "span"), spanX, spanY);
                GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "center"), centerX, centerY);
                GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "rippleOrigin"), rippleX, 1 - rippleY);
                GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "rippleAge"), rippleAge);
                GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "rippleStrength"),
                        rippleAge < 1 ? preset.ripple * RIPPLE_DISTANCE : 0);
                GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "aspect"), (float) height / width);
                if (video && videoFrames != null) {
                    if (updateVideo) videoFrames.updateTexImage();
                    videoFrames.getTransformMatrix(transform);
                    GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "transform"),
                            1, false, transform, 0);
                }
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(video ? GLES11Ext.GL_TEXTURE_EXTERNAL_OES : GLES20.GL_TEXTURE_2D,
                        video ? videoTexture : imageTexture);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "frame"), 0);
                int position = GLES20.glGetAttribLocation(program, "position");
                GLES20.glEnableVertexAttribArray(position);
                GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, vertices);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                GLES20.glDisableVertexAttribArray(position);
                if (preset.spook >= 0 && !schoolFailed) {
                    if (school == null) {
                        try {
                            school = new Jellyfish();
                        } catch (IOException | RuntimeException failure) {
                            schoolFailed = true;
                            android.util.Log.w("Afterglow", "Jellyfish layer unavailable", failure);
                        }
                    }
                    if (school != null) school.draw(width, height, preset.spook);
                } else if (school != null) {
                    school.release();
                    school = null;
                }
                if (preset.hasScene() && !sceneFailed) {
                    if (scene == null) {
                        try {
                            scene = new WallpaperScene();
                        } catch (RuntimeException failure) {
                            sceneFailed = true;
                            android.util.Log.w("Afterglow", "Interactive scene layer unavailable", failure);
                        }
                    }
                    if (scene != null) {
                        scene.draw(preset.scene, width, height, tiltX, tiltY, opacity,
                                centerX, 1 - centerY, spanX, spanY);
                    }
                }
                if (!preset.icons.isEmpty()) drawHalos(width, height, preset.icons);
            }
            require(EGL14.eglSwapBuffers(display, window), "present wallpaper frame");
        } finally {
            unbind();
        }
    }

    void startle(float x, float y) {
        if (school != null) school.tap(x, y);
    }

    void tapScene(float x, float y) {
        if (scene != null) scene.tap(x, y);
    }

    void resetScene() {
        if (scene != null) scene.reset();
    }

    void suspendScene() {
        if (scene != null) scene.suspend();
    }

    void resetStartles() {
        if (school != null) java.util.Arrays.fill(school.times, 0);
    }

    private String shaderSource(String file) throws IOException {
        try (InputStream stream = assets.open(file);
             java.io.BufferedReader input = new java.io.BufferedReader(
                     new java.io.InputStreamReader(stream, StandardCharsets.UTF_8))) {
            StringBuilder text = new StringBuilder();
            String line;
            while ((line = input.readLine()) != null) text.append(line).append('\n');
            return text.toString();
        }
    }

    // The same shader and animation frames ship with Studio. Draw the school
    // over the current video frame, before screen-fixed icon shadows.
    private final class Jellyfish {
        final int program, atlas, position, viewport, clock, sensitivity, taps, animal;
        final long started = SystemClock.uptimeMillis();
        final long[] times = new long[4];
        final float[] touches = new float[12];
        int next;

        Jellyfish() throws IOException {
            program = program(shaderSource("swim.vert"), shaderSource("swim.frag"));
            position = GLES20.glGetAttribLocation(program, "position");
            viewport = GLES20.glGetUniformLocation(program, "viewport");
            clock = GLES20.glGetUniformLocation(program, "clockSeconds");
            sensitivity = GLES20.glGetUniformLocation(program, "sensitivity");
            taps = GLES20.glGetUniformLocation(program, "taps[0]");
            animal = GLES20.glGetUniformLocation(program, "animal");
            atlas = texture(GLES20.GL_TEXTURE_2D);
            try (InputStream stream = assets.open("swim.webp")) {
                Bitmap bitmap = BitmapFactory.decodeStream(stream);
                if (bitmap == null) throw new IOException("Missing jellyfish frames");
                try {
                    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0);
                } finally {
                    bitmap.recycle();
                }
            }
        }

        void tap(float x, float y) {
            times[next] = SystemClock.uptimeMillis();
            touches[next * 3] = x;
            touches[next * 3 + 1] = y;
            next = (next + 1) % times.length;
        }

        void draw(int width, int height, float strength) {
            long now = SystemClock.uptimeMillis();
            for (int i = 0; i < times.length; i++) {
                touches[i * 3 + 2] = times[i] == 0 ? 4 : (now - times[i]) / 1000f;
            }
            GLES20.glUseProgram(program);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, atlas);
            GLES20.glUniform2f(viewport, width, height);
            GLES20.glUniform1f(clock, (now - started) / 1000f);
            GLES20.glUniform1f(sensitivity, strength);
            GLES20.glUniform3fv(taps, times.length, touches, 0);
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_COLOR);
            GLES20.glEnableVertexAttribArray(position);
            GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, vertices);
            for (int i = 0; i < 5; i++) {
                GLES20.glUniform1f(animal, i);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            }
            GLES20.glDisableVertexAttribArray(position);
            GLES20.glDisable(GLES20.GL_BLEND);
        }

        void release() {
            GLES20.glDeleteTextures(1, new int[]{atlas}, 0);
            GLES20.glDeleteProgram(program);
        }
    }

    private void drawHalos(int width, int height, List<Preset.Icon> icons) {
        float radiusX = 2 * HALO_RADIUS;
        float radiusY = radiusX * width / height;
        haloVertices.clear();
        for (Preset.Icon icon : icons) {
            for (int i = 0; i < HALO_CORNERS.length; i += 2) {
                float x = HALO_CORNERS[i];
                float y = HALO_CORNERS[i + 1];
                haloVertices.put(2 * icon.x() - 1 + x * radiusX)
                        .put(1 - 2 * icon.y() + y * radiusY).put(x).put(y);
            }
        }
        haloVertices.flip();
        GLES20.glUseProgram(haloProgram);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFuncSeparate(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA,
                GLES20.GL_ZERO, GLES20.GL_ONE);
        int position = GLES20.glGetAttribLocation(haloProgram, "position");
        int corner = GLES20.glGetAttribLocation(haloProgram, "corner");
        GLES20.glEnableVertexAttribArray(position);
        GLES20.glEnableVertexAttribArray(corner);
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 4 * Float.BYTES, haloVertices);
        haloVertices.position(2);
        GLES20.glVertexAttribPointer(corner, 2, GLES20.GL_FLOAT, false, 4 * Float.BYTES, haloVertices);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, icons.size() * 6);
        GLES20.glDisableVertexAttribArray(position);
        GLES20.glDisableVertexAttribArray(corner);
        GLES20.glDisable(GLES20.GL_BLEND);
    }

    void close() {
        clearVideoFrames();
        if (display == EGL14.EGL_NO_DISPLAY) return;
        unbind();
        if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window);
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context);
        if (initialized && --displayUsers == 0) EGL14.eglTerminate(display);
        initialized = false;
        display = EGL14.EGL_NO_DISPLAY;
    }

    private void bind() {
        require(EGL14.eglMakeCurrent(display, window, window, context), "bind EGL context");
    }

    private void unbind() {
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
        }
    }

    private static int texture(int target) {
        int[] id = new int[1];
        GLES20.glGenTextures(1, id, 0);
        GLES20.glBindTexture(target, id[0]);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        return id[0];
    }

    private static int program(String fragment) {
        return program(VERTEX, fragment);
    }

    static int program(String vertex, String fragment) {
        int vertexShader = shader(GLES20.GL_VERTEX_SHADER, vertex);
        int fragmentShader = shader(GLES20.GL_FRAGMENT_SHADER, fragment);
        int program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vertexShader);
        GLES20.glAttachShader(program, fragmentShader);
        GLES20.glLinkProgram(program);
        int[] status = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0);
        GLES20.glDeleteShader(vertexShader);
        GLES20.glDeleteShader(fragmentShader);
        if (status[0] == 0) throw new IllegalStateException(GLES20.glGetProgramInfoLog(program));
        return program;
    }

    private static int shader(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] status = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0);
        if (status[0] == 0) throw new IllegalStateException(GLES20.glGetShaderInfoLog(shader));
        return shader;
    }

    private static void require(boolean condition, String operation) {
        if (!condition) throw new IllegalStateException("Could not " + operation
                + " (EGL " + Integer.toHexString(EGL14.eglGetError()) + ")");
    }
}
