package com.afterglow.wallpaper;

import android.graphics.Bitmap;
import android.media.MediaDataSource;
import android.media.MediaMetadataRetriever;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

final class CloudSyncClient {
    private static final int JSON_LIMIT = 8 * 1024 * 1024;
    private static final int MEDIA_LIMIT = 48 * 1024 * 1024;
    private static final Pattern ID = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9._~-]{24,512}");
    private static final Pattern CODE = Pattern.compile("[0123456789ABCDEFGHJKMNPQRSTVWXYZ]{12}");
    private final URI origin;
    private final String token;

    CloudSyncClient(String origin, String token) throws IOException {
        this.origin = URI.create(httpsOrigin(origin));
        if (token != null && !TOKEN.matcher(token).matches()) {
            throw new IOException("This phone’s connection is invalid. Pair it again.");
        }
        this.token = token;
    }

    static String httpsOrigin(String value) throws IOException {
        try {
            URI uri = new URI(value.trim());
            int port = uri.getPort();
            if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && (port == -1 || (port > 0 && port <= 65535))
                    && uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
                    && (uri.getRawPath().isEmpty() || "/".equals(uri.getRawPath()))) {
                return new URI("https", null, uri.getHost().toLowerCase(Locale.ROOT),
                        port == 443 ? -1 : port, null, null, null).toString();
            }
        } catch (URISyntaxException | IllegalArgumentException ignored) {
            // Both malformed URLs and unsupported origins get the same actionable message.
        }
        throw new IOException("Enter the studio’s HTTPS address without a page path.");
    }

    CloudSession.Connection pair(String code) throws IOException, JSONException {
        String normalized = code.trim().replace("-", "").replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        if (!CODE.matcher(normalized).matches()) {
            throw new IOException("Enter the 12-character code shown in the web studio.");
        }
        JSONObject reply = json("POST", "/api/pairings/redeem", new JSONObject().put("code", normalized).put("sync", true));
        String issued = reply.getString("token");
        String handle = reply.getJSONObject("account").getString("handle");
        if (!TOKEN.matcher(issued).matches() || handle.isEmpty() || handle.length() > 80) {
            throw new IOException("The studio returned an invalid device connection.");
        }
        return new CloudSession.Connection(origin.toString(), handle, issued, reply.getJSONObject("account").optString("id"));
    }

    record Listing(WallpaperSequence playlist, String demoPath) {}

    List<Listing> playlists() throws IOException, JSONException {
        JSONObject response = json("GET", token == null ? "/api/demos" : "/api/playlists?demos&catalog", null);
        List<Listing> playlists = new ArrayList<>();
        JSONArray demos = response.optJSONArray("demos");
        if (demos != null) readListings(demos, true, playlists);
        if (token != null) {
            JSONArray rows = response.getJSONArray("playlists");
            // Older studios only expose modification times in the versions response.
            if (rows.length() > 0 && !rows.getJSONObject(0).has("createdAt")) {
                JSONObject versions = json("GET", "/api/playlists?versions", null).optJSONObject("versions");
                if (versions != null) for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.getJSONObject(i);
                    row.put("updatedAt", versions.optLong(row.getString("id"), 0));
                }
            }
            readListings(rows, false, playlists);
        }
        return playlists;
    }

    private static void readListings(JSONArray rows, boolean demos, List<Listing> playlists)
            throws IOException, JSONException {
        for (int i = 0; i < rows.length(); i++) {
            WallpaperSequence sequence = WallpaperSequence.read(rows.getJSONObject(i));
            JSONObject row = rows.getJSONObject(i);
            sequence.cloudVersion = row.optLong("updatedAt", 0);
            sequence.createdAt = row.optLong("createdAt", sequence.cloudVersion);
            validateId(sequence.id);
            if (sequence.name.length() > 80 || sequence.items.size() > 100) {
                throw new IOException("A playlist exceeds the studio’s supported size.");
            }
            for (Preset item : sequence.items) validate(item);
            String path = null;
            if (demos) {
                if (sequence.items.size() != 1) continue;
                path = rows.getJSONObject(i).getJSONArray("items").getJSONObject(0).getString("src");
                if (!path.matches("/scenes/[a-zA-Z0-9_-]+[.](mp4|png)")) continue;
            }
            playlists.add(new Listing(sequence, path));
        }
    }

    void logout() throws IOException, JSONException {
        json("POST", "/api/device/logout", new JSONObject());
    }

    WallpaperSequence download(Listing listing, PresetStore store, String key, BooleanSupplier cancelled, Consumer<String> progress)
            throws IOException, JSONException {
        return download(listing, store, key, cancelled, progress, null);
    }

    // Guest capabilities are only sent to the built-in service, never a paired studio.
    static WallpaperSequence receive(String transfer, PresetStore store, BooleanSupplier cancelled,
                                     Consumer<String> progress) throws IOException, JSONException {
        if (!transfer.matches("[A-Za-z0-9_-]{43}")) throw new IOException("Invalid wallpaper link.");
        CloudSyncClient guest = new CloudSyncClient(CloudSyncActivity.ORIGIN, transfer);
        JSONObject data = guest.json("GET", "/api/guest/playlist", null).getJSONObject("playlist");
        JSONArray entries = data.getJSONArray("items");
        if (entries.length() < 1 || entries.length() > 10) throw new IOException("Invalid wallpaper size.");
        List<Listing> checked = new ArrayList<>();
        readListings(new JSONArray().put(data), false, checked);
        return guest.download(checked.get(0), store, "", cancelled, progress, entries);
    }

    private WallpaperSequence download(Listing listing, PresetStore store, String key, BooleanSupplier cancelled,
                                       Consumer<String> progress, JSONArray guest) throws IOException, JSONException {
        WallpaperSequence remote = listing.playlist();
        WallpaperSequence local = new WallpaperSequence();
        local.name = remote.name;
        local.cloudKey = key;
        local.cloudVersion = remote.cloudVersion;
        if (guest == null) local.createdAt = remote.createdAt;
        for (Preset item : remote.items) {
            local.items.add(Preset.read(item.json().put("id", UUID.randomUUID().toString())));
        }
        store.beginCloudDraft(local);
        try {
            for (int i = 0; i < local.items.size(); i++) {
                if (cancelled.getAsBoolean()) throw new IOException("Cancelled");
                progress.accept("Downloading " + (i + 1) + " of " + local.items.size() + "…");
                String path = listing.demoPath();
                if (guest != null) {
                    path = guest.getJSONObject(i).optString("src", null);
                    if (path != null && !path.matches("/scenes/[a-zA-Z0-9_-]+[.](mp4|png)")) {
                        throw new IOException("Invalid demo path.");
                    }
                }
                copyMedia(remote.items.get(i), local.items.get(i), store, path, guest != null);
                if (guest == null && listing.demoPath() == null) {
                    CloudSession.Connection owner = new CloudSession(store.context).load();
                    if (owner != null && owner.token().equals(token) && owner.writable()) {
                        CloudUploads.remember(store.context, owner, local.items.get(i), remote.items.get(i).id);
                    }
                }
            }
            if (cancelled.getAsBoolean()) throw new IOException("Cancelled");
            store.commitCloudDraft(local);
            return local;
        } finally {
            store.finishCloudDraft(local);
        }
    }

    Bitmap cover(Listing listing, Preset item, java.io.File cacheDir) throws IOException {
        String path = "/api/media/" + validateId(item.id);
        if (listing.demoPath() == null && item.video) {
            try (VideoSource source = new VideoSource(path); MediaMetadataRetriever video = new MediaMetadataRetriever()) {
                video.setDataSource(source);
                return CoverImage.video(video, item.trimStartMs * 1000);
            }
        }
        HttpsURLConnection connection = listing.demoPath() == null
                ? connect("GET", path + "?thumbnail")
                : new CloudSyncClient(origin.toString(), null).connect("GET", listing.demoPath().replace(".mp4", ".png"));
        try {
            if (connection.getResponseCode() != 200) throw responseError(connection);
            // Legacy uploads may lack a thumbnail. Avoid buffering large originals in the heap.
            java.io.File file = java.io.File.createTempFile("cover-", ".tmp", cacheDir);
            try {
                try (InputStream input = connection.getInputStream(); OutputStream out = new java.io.FileOutputStream(file)) {
                    byte[] buffer = new byte[16384];
                    int n, total = 0;
                    while ((n = input.read(buffer)) != -1) {
                        total += n;
                        if (total > MEDIA_LIMIT) throw new IOException("Image too large");
                        out.write(buffer, 0, n);
                    }
                }
                return CoverImage.photo(file, null, 0, 0);
            } finally {
                file.delete();
            }
        } finally {
            connection.disconnect();
        }
    }

    // Fetch only the metadata and keyframe ranges requested by Android's decoder.
    private final class VideoSource extends MediaDataSource {
        private final String path;
        private final byte[] block = new byte[256 * 1024];
        private long start = -1, length;
        private int available;
        VideoSource(String path) throws IOException {
            this.path = path;
            // A streamed HEAD response may omit Content-Length. Read the size
            // from the first byte range, which the decoder also needs.
            fetch(0);
        }

        private void fetch(long offset) throws IOException {
            HttpsURLConnection request = connect("GET", path);
            request.setRequestProperty("Range", "bytes=" + offset + "-" + (offset + block.length - 1));
            try {
                String range = request.getHeaderField("Content-Range");
                if (request.getResponseCode() != 206 || range == null || !range.startsWith("bytes " + offset + "-")) {
                    throw new IOException("Video preview unavailable");
                }
                length = Long.parseLong(range.substring(range.lastIndexOf('/') + 1));
                if (length < 1 || length > MEDIA_LIMIT) throw new IOException("Unsupported video size");
                try (InputStream input = request.getInputStream()) {
                    start = offset;
                    available = 0;
                    while (available < block.length) {
                        int n = input.read(block, available, block.length - available);
                        if (n < 0) break;
                        available += n;
                    }
                }
            } finally { request.disconnect(); }
        }

        @Override public long getSize() { return length; }
        @Override public void close() {}
        @Override public synchronized int readAt(long offset, byte[] output, int pos, int count) throws IOException {
            if (offset < 0 || offset >= length) return -1;
            if (offset < start || offset >= start + available) fetch(offset);
            int index = (int) (offset - start);
            int n = Math.min(count, available - index);
            if (n <= 0) return -1;
            System.arraycopy(block, index, output, pos, n);
            return n;
        }
    }

    private void copyMedia(Preset remote, Preset local, PresetStore store, String demoPath, boolean guest) throws IOException {
        HttpsURLConnection connection = demoPath == null
                ? connect("GET", (guest ? "/api/guest/media/" : "/api/media/") + validateId(remote.id))
                : new CloudSyncClient(origin.toString(), null).connect("GET", demoPath);
        try {
            if (connection.getResponseCode() != 200) throw responseError(connection);
            String type = connection.getContentType();
            if (type == null || !type.toLowerCase(Locale.ROOT).startsWith(local.video ? "video/" : "image/")) {
                throw new IOException("A downloaded file does not match the playlist item.");
            }
            if (connection.getContentLengthLong() > MEDIA_LIMIT) {
                throw new IOException("A file in this playlist exceeds 48 MiB.");
            }
            try (InputStream input = connection.getInputStream()) {
                store.importCloudMedia(local, input, MEDIA_LIMIT, connection.getContentLengthLong());
            }
        } finally {
            connection.disconnect();
        }
    }

    String upload(PresetStore store, Preset item, JSONObject settings) throws IOException, JSONException {
        java.io.File file = store.media(item);
        long length = file.length();
        if (length < 1 || length > MEDIA_LIMIT) throw new IOException("Files must be between 1 byte and 48 MiB.");
        HttpsURLConnection request = connect("POST", "/api/media");
        try {
            request.setRequestProperty("Content-Type", store.mime(item));
            request.setRequestProperty("X-Media-Settings", android.net.Uri.encode(settings.toString()));
            request.setDoOutput(true);
            request.setFixedLengthStreamingMode(length);
            try (InputStream in = new java.io.FileInputStream(file); OutputStream out = request.getOutputStream()) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            }
            if (request.getResponseCode() != 201) throw responseError(request);
            try (InputStream in = request.getInputStream()) {
                return validateId(new JSONObject(readText(in, 8192)).getString("id"));
            }
        } finally { request.disconnect(); }
    }

    long write(JSONObject playlist) throws IOException, JSONException {
        return json("PUT", "/api/playlists/" + validateId(playlist.getString("id")), playlist).getLong("version");
    }

    private JSONObject json(String method, String path, JSONObject body) throws IOException, JSONException {
        HttpsURLConnection connection = connect(method, path);
        try {
            connection.setRequestProperty("Accept", "application/json");
            if (body != null) {
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(bytes);
                }
            }

            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw responseError(connection);
            if (status == 204) return new JSONObject();
            try (InputStream input = connection.getInputStream()) {
                String text = readText(input, JSON_LIMIT);
                return text.isEmpty() ? new JSONObject() : new JSONObject(text);
            }
        } finally {
            connection.disconnect();
        }
    }

    private HttpsURLConnection connect(String method, String path) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) origin.resolve(path).toURL().openConnection();
        connection.setRequestMethod(method);
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(15_000);
        connection.setReadTimeout(30_000);
        connection.setUseCaches(false);
        if (token != null) connection.setRequestProperty("Authorization", "Bearer " + token);
        return connection;
    }

    private static void validate(Preset item) throws IOException {
        validateId(item.id);
        if (item.name.length() > 80 || item.motionMs < 2_000 || item.motionMs > 30_000
                || !validFrame(item.start) || !validFrame(item.end)) {
            throw new IOException("A playlist item has unsupported settings.");
        }
        for (Preset.Frame point : item.keyframes) {
            if (!validFrame(point)) throw new IOException("Invalid motion keyframe.");
        }
        if (item.video && (item.trimStartMs < 0 || item.trimEndMs <= item.trimStartMs
                || item.trimEndMs > item.durationMs)) {
            throw new IOException("A playlist video has invalid trim points.");
        }
    }

    private static boolean validFrame(Preset.Frame frame) {
        return Math.abs(frame.x) <= 1f && Math.abs(frame.y) <= 1f && frame.zoom >= 1f && frame.zoom <= 3f;
    }

    private static String validateId(String id) throws IOException {
        if (!ID.matcher(id).matches()) throw new IOException("The studio returned an invalid playlist.");
        return id;
    }

    private static String readText(InputStream input, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8_192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (out.size() + count > max) throw new IOException("The studio returned too much data.");
            out.write(buffer, 0, count);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static RequestFailure responseError(HttpsURLConnection connection) throws IOException {
        int status = connection.getResponseCode();
        if (status >= 300 && status < 400) {
            return new RequestFailure(status, "Use the final HTTPS address of the web studio.");
        }
        String message = "The studio returned an error (" + status + ").";
        try (InputStream stream = connection.getErrorStream()) {
            if (stream != null) {
                String detail = new JSONObject(readText(stream, 8_192)).optString("error");
                if (!detail.trim().isEmpty() && detail.length() <= 160) message = detail;
            }
        } catch (IOException | JSONException ignored) {
            // Use the status when the server or a proxy did not send a defined JSON error.
        }
        return new RequestFailure(status, message);
    }

    static final class RequestFailure extends IOException {
        final int status;

        RequestFailure(int status, String message) {
            super(message);
            this.status = status;
        }
    }
}
