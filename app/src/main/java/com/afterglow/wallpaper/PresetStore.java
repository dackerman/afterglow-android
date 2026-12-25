package com.afterglow.wallpaper;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.AtomicFile;
import android.util.Log;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

final class PresetStore {
    static final String ACTIVE = "active";
    static final String LOCK = "activeLock";
    private static final String PENDING_SCREENS = "pendingScreens";
    static final String PENDING = "pending";

    private static final Object SEQUENCE_IO = new Object();

    final Context context;
    private final File root;
    private final File sequences;
    private final File cloudImports;
    final SharedPreferences state;

    PresetStore(Context context) {
        this.context = context.getApplicationContext();
        root = new File(context.getFilesDir(), "presets");
        sequences = new File(context.getFilesDir(), "sequences");
        cloudImports = new File(context.getFilesDir(), "cloud-imports");
        state = context.getSharedPreferences("wallpaper", Context.MODE_PRIVATE);
    }

    File media(Preset preset) {
        return new File(directory(preset), "media");
    }

    private File cover(Preset preset) {
        return new File(directory(preset), "cover.jpg");
    }

    private File legacyThumbnail(Preset preset) {
        return new File(directory(preset), "thumbnail.jpg");
    }

    File thumbnail(Preset preset) {
        File current = cover(preset);
        return current.isFile() ? current : legacyThumbnail(preset);
    }

    // Called by the gallery worker pool. Older list thumbnails were as small
    // as 112px. Upgrade only visible covers, without changing the saved preset.
    Bitmap galleryCover(Preset preset) {
        File current = cover(preset);
        if (current.isFile()) {
            Bitmap cached = BitmapFactory.decodeFile(current.getPath());
            if (cached != null) return cached;
        }
        try {
            Bitmap result;
            if (preset.video) {
                try (MediaMetadataRetriever video = new MediaMetadataRetriever()) {
                    video.setDataSource(media(preset).getPath());
                    result = CoverImage.video(video, preset.trimStartMs * 1000);
                }
            } else {
                result = CoverImage.photo(media(preset), null, 0, 0);
            }
            if (result != null) {
                writeCover(preset, result);
                return result;
            }
        } catch (IOException | RuntimeException error) {
            Log.w("Afterglow", "Could not rebuild cover", error);
        }
        return BitmapFactory.decodeFile(legacyThumbnail(preset).getPath());
    }

    WallpaperSequence active(int screen) {
        // Legacy installations have one active snapshot shared by both screens.
        String key = screen == WallpaperScreens.LOCK && state.contains(LOCK) ? LOCK : ACTIVE;
        WallpaperSequence sequence = selection(key);
        return sequence == null ? WallpaperSequence.single(Preset.demo()) : sequence;
    }

    WallpaperSequence pending() {
        return selection(PENDING);
    }

    boolean inUse(Preset preset) {
        WallpaperSequence pending = pending();
        return active(WallpaperScreens.HOME).contains(preset.id)
                || active(WallpaperScreens.LOCK).contains(preset.id)
                || (pending != null && pending.contains(preset.id));
    }

    private WallpaperSequence selection(String key) {
        String data = state.getString(key, null);
        if (data == null || data.isEmpty()) return null;
        try {
            WallpaperSequence sequence = WallpaperSequence.read(data);
            sequence.items.removeIf(item -> !item.isDemo() && !media(item).isFile());
            return sequence.items.isEmpty() ? null : sequence;
        } catch (JSONException error) {
            Log.w("Afterglow", "Could not read wallpaper selection", error);
            return null;
        }
    }

    void stage(int screens, WallpaperSequence sequence) throws IOException {
        WallpaperSequence previous = pending();
        state.edit().putString(PENDING, encode(sequence)).putInt(PENDING_SCREENS, screens).apply();
        reclaimDetached(previous);
    }

    private int pendingScreens() {
        return state.getInt(PENDING_SCREENS, WallpaperScreens.BOTH);
    }

    void select(int screens, WallpaperSequence sequence) throws IOException {
        saveSelection(screens, encode(sequence));
    }

    boolean confirmPending(int installed) {
        String pending = state.getString(PENDING, null);
        if (pending == null) return true; // The preview may have already confirmed it.
        int screens = pendingScreens();
        if (!WallpaperScreens.includes(installed, screens)) return false;
        saveSelection(screens, pending);
        return true;
    }

    private void saveSelection(int screens, String data) {
        WallpaperSequence home = selection(ACTIVE);
        WallpaperSequence lock = selection(LOCK);
        WallpaperSequence staged = pending();
        SharedPreferences.Editor edit = state.edit().remove(PENDING).remove(PENDING_SCREENS);
        if ((screens & WallpaperScreens.HOME) != 0) edit.putString(ACTIVE, data);
        if ((screens & WallpaperScreens.LOCK) != 0) {
            edit.putString(LOCK, data);
        } else if (!state.contains(LOCK)) {
            // Freeze the previous shared selection before replacing only home.
            edit.putString(LOCK, state.getString(ACTIVE, ""));
        }
        edit.apply();
        reclaimDetached(home, lock, staged);
    }

    void cancelPending() {
        WallpaperSequence previous = selection(PENDING);
        state.edit().remove(PENDING).remove(PENDING_SCREENS).apply();
        reclaimDetached(previous);
    }

    private void reclaimDetached(WallpaperSequence... previous) {
        List<Preset> candidates = new ArrayList<>();
        Set<String> inUse = new HashSet<>();
        for (Preset item : active(WallpaperScreens.HOME).items) inUse.add(item.id);
        for (Preset item : active(WallpaperScreens.LOCK).items) inUse.add(item.id);
        WallpaperSequence pending = pending();
        if (pending != null) {
            for (Preset item : pending.items) inUse.add(item.id);
        }
        for (WallpaperSequence snapshot : previous) {
            if (snapshot == null) continue;
            for (Preset item : snapshot.items) {
                if (!inUse.contains(item.id) && !isSaved(item)) candidates.add(item);
            }
        }
        if (candidates.isEmpty()) return;
        for (WallpaperSequence sequence : sequences()) {
            for (Preset item : sequence.items) inUse.add(item.id);
        }
        for (Preset item : candidates) {
            if (inUse.add(item.id)) delete(item);
        }
    }

    List<WallpaperSequence> sequences() {
        List<WallpaperSequence> result = new ArrayList<>();
        synchronized (SEQUENCE_IO) {
            File[] files = sequences.listFiles((directory, name) -> name.endsWith(".json"));
            if (files != null) {
                for (File file : files) {
                    WallpaperSequence sequence = readSequence(new AtomicFile(file));
                    if (sequence != null) result.add(sequence);
                }
            }
        }
        result.sort(Comparator.comparing(WallpaperSequence::title, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    WallpaperSequence sequence(String id) {
        synchronized (SEQUENCE_IO) {
            return readSequence(sequenceFile(id));
        }
    }

    void save(WallpaperSequence sequence) throws IOException {
        persist(sequence);
        CloudUploads.changed(context, sequence);
    }

    private void persist(WallpaperSequence sequence) throws IOException {
        synchronized (SEQUENCE_IO) {
            if (!sequences.isDirectory() && !sequences.mkdirs()) {
                throw new IOException("Could not create the drafts folder.");
            }
            // Library provenance is independent of the applied wallpaper snapshot.
            try {
                write(sequenceFile(sequence.id), sequence.json().put("createdAt", sequence.createdAt)
                        .put("cloudKey", sequence.cloudKey).put("cloudVersion", sequence.cloudVersion).toString());
            } catch (JSONException error) {
                throw new IOException("Could not save playlist details.", error);
            }
        }
    }

    private WallpaperSequence readSequence(AtomicFile file) {
        try {
            JSONObject data = new JSONObject(new String(file.readFully(), StandardCharsets.UTF_8));
            WallpaperSequence sequence = WallpaperSequence.read(data);
            sequence.createdAt = data.optLong("createdAt", file.getBaseFile().lastModified());
            sequence.cloudKey = data.optString("cloudKey", "");
            sequence.cloudVersion = data.optLong("cloudVersion", 0);
            CloudUploads.link(context, sequence);
            return sequence;
        } catch (IOException | JSONException error) {
            Log.w("Afterglow", "Could not read sequence", error);
            return null;
        }
    }

    private AtomicFile sequenceFile(String id) {
        return new AtomicFile(new File(sequences, id + ".json"));
    }

    List<Preset> library() {
        List<Preset> presets = new ArrayList<>();
        File[] directories = root.listFiles(File::isDirectory);
        if (directories != null) {
            for (File directory : directories) {
                AtomicFile metadata = new AtomicFile(new File(directory, "preset.json"));
                if (!metadata.getBaseFile().exists()) continue;
                try {
                    Preset preset = Preset.read(new String(metadata.readFully(), StandardCharsets.UTF_8));
                    if (media(preset).isFile()) presets.add(preset);
                } catch (IOException | JSONException error) {
                    Log.w("Afterglow", "Could not read a saved preset", error);
                }
            }
        }
        presets.sort(Comparator.comparing(preset -> preset.name, String.CASE_INSENSITIVE_ORDER));
        return presets;
    }

    boolean isSaved(Preset preset) {
        return preset.isDemo() || metadata(preset).getBaseFile().exists();
    }

    void save(Preset preset) throws IOException {
        write(metadata(preset), encode(preset));
        CloudUploads.changed(context, WallpaperSequence.single(preset));
    }

    private static void write(AtomicFile metadata, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        FileOutputStream file = metadata.startWrite();
        try {
            file.write(bytes);
            metadata.finishWrite(file);
        } catch (IOException error) {
            metadata.failWrite(file);
            throw error;
        }
    }

    void delete(Preset preset) {
        if (!preset.isDemo()) {
            metadata(preset).delete();
            media(preset).delete();
            new AtomicFile(cover(preset)).delete();
            legacyThumbnail(preset).delete();
            directory(preset).delete();
        }
    }

    void reclaimInterruptedCloudDrafts() {
        File[] entries = cloudImports.listFiles((directory, name) -> name.endsWith(".json"));
        if (entries != null) {
            for (File entry : entries) {
                WallpaperSequence abandoned = readSequence(new AtomicFile(entry));
                if (abandoned != null) finishCloudDraft(abandoned);
            }
        }
    }

    void beginCloudDraft(WallpaperSequence draft) throws IOException {
        if (!cloudImports.isDirectory() && !cloudImports.mkdirs()) {
            throw new IOException("Could not create the cloud downloads folder.");
        }
        AtomicFile journal = cloudJournal(draft);
        write(journal, encode(draft));
        if (!journal.getBaseFile().isFile()) throw new IOException("Could not prepare this download.");
    }

    void commitCloudDraft(WallpaperSequence draft) throws IOException {
        persist(draft);
        if (!sequenceFile(draft.id).getBaseFile().isFile()) {
            throw new IOException("Could not save the downloaded draft.");
        }
    }

    void finishCloudDraft(WallpaperSequence draft) {
        if (!sequenceFile(draft.id).getBaseFile().isFile()) {
            for (Preset item : draft.items) delete(item);
        }
        cloudJournal(draft).delete();
    }

    private AtomicFile cloudJournal(WallpaperSequence draft) {
        return new AtomicFile(new File(cloudImports, draft.id + ".json"));
    }

    Preset importMedia(Uri uri, int screenWidth, int screenHeight) throws IOException {
        String mime = context.getContentResolver().getType(uri);
        if (mime == null || (!mime.startsWith("image/") && !mime.startsWith("video/"))) {
            throw new IOException("Choose a photo or a video.");
        }
        Preset preset = new Preset(UUID.randomUUID().toString(), mime.startsWith("video/"), name(uri, mime));
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new IOException("Could not open this file.");
            importMedia(preset, input, Long.MAX_VALUE, -1, screenWidth, screenHeight, false);
            state.edit().putString("mime:" + preset.id, mime).apply();
        } catch (IOException | RuntimeException error) {
            delete(preset);
            throw error;
        }
        return preset;
    }

    String mime(Preset item) throws IOException {
        String mime = state.getString("mime:" + item.id, null);
        if (mime != null) return mime;
        if (item.video) {
            android.media.MediaMetadataRetriever meta = new android.media.MediaMetadataRetriever();
            try {
                meta.setDataSource(media(item).getPath());
                mime = meta.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_MIMETYPE);
            } finally { meta.release(); }
        } else {
            android.graphics.BitmapFactory.Options options = new android.graphics.BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(media(item).getPath(), options);
            mime = options.outMimeType;
        }
        if (mime == null) throw new IOException("Could not identify the media type.");
        return mime;
    }

    void importCloudMedia(Preset preset, InputStream input, long limit, long expectedSize) throws IOException {
        importMedia(preset, input, limit, expectedSize, 0, 0, true);
    }

    private void importMedia(Preset preset, InputStream input, long limit, long expectedSize,
                             int screenWidth, int screenHeight, boolean cloud) throws IOException {
        if (!directory(preset).mkdirs()) throw new IOException("Could not create an import folder.");
        try {
            try (FileOutputStream output = new FileOutputStream(media(preset))) {
                byte[] buffer = new byte[64 * 1024];
                long total = 0;
                int count;
                while ((count = input.read(buffer)) != -1) {
                    total += count;
                    if (total > limit) throw new IOException("A file in this playlist exceeds 48 MiB.");
                    output.write(buffer, 0, count);
                }
                if (expectedSize >= 0 && expectedSize != total) {
                    throw new IOException("A download ended before the complete file arrived.");
                }
                if (cloud) output.getFD().sync();
            }
            if (preset.video) {
                inspectVideo(preset, cloud);
            } else {
                Bitmap thumbnail = CoverImage.photo(media(preset), cloud ? null : preset, screenWidth, screenHeight);
                writeThumbnail(preset, thumbnail);
            }
        } catch (IOException | RuntimeException error) {
            delete(preset);
            throw error;
        }
    }

    private void inspectVideo(Preset preset, boolean cloud) throws IOException {
        try (MediaMetadataRetriever metadata = new MediaMetadataRetriever()) {
            metadata.setDataSource(media(preset).getPath());
            String duration = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            String hasVideo = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO);
            if (duration == null || !"yes".equals(hasVideo)) {
                throw new IOException("This file has no playable video.");
            }
            long playableMs = Long.parseLong(duration);
            if (playableMs <= 0) throw new IOException("This video has no duration.");
            if (cloud) {
                boolean fullClip = preset.trimStartMs == 0 && preset.trimEndMs == preset.durationMs;
                preset.trimEndMs = fullClip ? playableMs : Math.min(preset.trimEndMs, playableMs);
                preset.trimStartMs = Math.min(preset.trimStartMs,
                        Math.max(0, preset.trimEndMs - Math.min(500L, playableMs)));
            } else {
                preset.trimEndMs = playableMs;
            }
            preset.durationMs = playableMs;
            try {
                writeThumbnail(preset, CoverImage.video(metadata, preset.trimStartMs * 1000));
            } catch (RuntimeException error) {
                Log.w("Afterglow", "Could not decode a video thumbnail", error);
            }
        }
    }

    private void writeThumbnail(Preset preset, Bitmap bitmap) {
        if (bitmap == null) return;
        writeCover(preset, bitmap);
        bitmap.recycle();
    }

    private void writeCover(Preset preset, Bitmap bitmap) {
        synchronized (SEQUENCE_IO) {
            if (!media(preset).isFile()) return;
            AtomicFile target = new AtomicFile(cover(preset));
            FileOutputStream file = null;
            try {
                file = target.startWrite();
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, file)) {
                    throw new IOException("Could not encode cover");
                }
                target.finishWrite(file);
            } catch (IOException | RuntimeException error) {
                target.failWrite(file);
                Log.w("Afterglow", "Could not save gallery cover", error);
            }
        }
    }

    private String name(Uri uri, String mime) {
        String fallback = mime.startsWith("video/") ? "Untitled video" : "Untitled photo";
        try (Cursor cursor = context.getContentResolver().query(
                uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) return fallback;
            String name = cursor.getString(0);
            if (name == null || name.trim().isEmpty()) return fallback;
            int extension = name.lastIndexOf('.');
            String title = extension > 0 ? name.substring(0, extension) : name;
            return title.matches("[0-9]+") ? fallback : title;
        }
    }

    private File directory(Preset preset) {
        return new File(root, preset.id);
    }

    private AtomicFile metadata(Preset preset) {
        return new AtomicFile(new File(directory(preset), "preset.json"));
    }

    private static String encode(WallpaperSequence sequence) throws IOException {
        try {
            return sequence.json().toString();
        } catch (JSONException error) {
            throw new IOException("Could not encode this sequence.", error);
        }
    }

    private static String encode(Preset preset) throws IOException {
        try {
            return preset.json().toString();
        } catch (JSONException error) {
            throw new IOException("Could not encode this preset.", error);
        }
    }
}
