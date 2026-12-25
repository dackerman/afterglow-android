package com.afterglow.wallpaper;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

// Keep revisions separate from applied wallpaper snapshots. Only user saves enqueue work.
public final class CloudUploads extends JobService {
    private static final int JOB = 1701;
    private static final ScheduledExecutorService WORK = Executors.newSingleThreadScheduledExecutor();
    private static ScheduledFuture<?> scheduled;
    private volatile JobParameters running;

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("uploads", MODE_PRIVATE);
    }

    private static String scope(Context context) {
        return context.getSharedPreferences("cloud", MODE_PRIVATE).getString("scope", "");
    }

    static synchronized void changed(Context context, WallpaperSequence sequence) {
        SharedPreferences p = prefs(context);
        String owner = scope(context);
        String original = p.getString("owner:" + sequence.id, "");
        if (!original.isEmpty() && !original.equals(owner)) {
            // Never let a pending write pick up later edits made under a different login.
            p.edit().remove("pending:" + sequence.id).apply();
            return;
        }
        if (owner.isEmpty() && sequence.cloudKey.startsWith("cloud:")) return;
        if (sequence.cloudKey.startsWith("cloud:") && !sequence.cloudKey.startsWith(
                context.getSharedPreferences("cloud", MODE_PRIVATE).getString("prefix", "unpaired"))) return;
        if (sequence.items.isEmpty() && sequence.cloudKey.isEmpty() && !p.contains("key:" + sequence.id) && !p.contains("pending:" + sequence.id)) return;
        p.edit().putString("pending:" + sequence.id, owner + UUID.randomUUID())
                .putString("owner:" + sequence.id, owner).apply();
        if (!owner.isEmpty()) schedule(context);
    }

    static synchronized void paired(Context context, CloudSession.Connection connection) {
        if (!connection.writable()) return;
        SharedPreferences p = prefs(context);
        SharedPreferences.Editor edit = p.edit();
        for (String key : p.getAll().keySet()) {
            if (!key.startsWith("pending:")) continue;
            String id = key.substring(8);
            if (p.getString("owner:" + id, "").isEmpty()) {
                edit.putString("owner:" + id, connection.scope()).putString(key, connection.scope() + UUID.randomUUID());
            }
        }
        edit.commit();
        schedule(context);
    }

    static void link(Context context, WallpaperSequence s) {
        SharedPreferences p = prefs(context);
        s.cloudKey = p.getString("key:" + s.id, s.cloudKey);
        s.cloudVersion = p.getLong("version:" + s.id, s.cloudVersion);
    }

    static void remember(Context context, CloudSession.Connection owner, Preset item, String remote) {
        prefs(context).edit().putString(owner.scope() + item.id, remote).commit();
    }

    static String status(Context context) {
        String owner = scope(context);
        if (owner.isEmpty()) return "";
        SharedPreferences p = prefs(context);
        int count = 0;
        for (Map.Entry<String, ?> row : p.getAll().entrySet()) {
            if (row.getKey().startsWith("pending:") && row.getValue().toString().startsWith(owner)) count++;
        }
        return count == 0 ? "All changes synced" : count + " pending · " + p.getString("error:" + owner, "Waiting to sync");
    }

    static synchronized void schedule(Context context) {
        if (scope(context).isEmpty()) return;
        Context app = context.getApplicationContext();
        if (prefs(app).getAll().keySet().stream().noneMatch(k -> k.startsWith("pending:"))) return;
        if (scheduled != null) scheduled.cancel(false);
        JobScheduler jobs = app.getSystemService(JobScheduler.class);
        if (jobs.getPendingJob(JOB) == null) {
            jobs.schedule(new JobInfo.Builder(JOB, new ComponentName(app, CloudUploads.class))
                        .setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setMinimumLatency(15000).build());
        }
        scheduled = WORK.schedule(() -> {
            boolean retry = drain(app);
            synchronized (CloudUploads.class) {
                if (!retry && scheduled.getDelay(TimeUnit.MILLISECONDS) <= 0) jobs.cancel(JOB);
            }
        }, 1200, TimeUnit.MILLISECONDS);
    }

    @Override public boolean onStartJob(JobParameters job) {
        running = job;
        WORK.execute(() -> {
            boolean retry = running == job && drain(getApplicationContext());
            new Handler(Looper.getMainLooper()).post(() -> {
                if (running == job) { running = null; jobFinished(job, retry); }
            });
        });
        return true;
    }

    @Override public boolean onStopJob(JobParameters job) {
        running = null;
        return true;
    }

    private static boolean drain(Context context) {
        SharedPreferences p = prefs(context);
        CloudSession.Connection user;
        try { user = new CloudSession(context).load(); }
        catch (IOException error) { return true; }
        if (user == null || !user.writable()) return false;
        PresetStore store = new PresetStore(context);
        boolean retry = false;
        String error = null;
        for (Map.Entry<String, ?> row : p.getAll().entrySet()) {
            String key = row.getKey();
            if (!key.startsWith("pending:") || !row.getValue().toString().startsWith(user.scope())) continue;
            if (!user.scope().equals(scope(context))) return false;
            String id = key.substring(8);
            try {
                WallpaperSequence s = store.sequence(id);
                if (s == null) {
                    for (Preset item : store.library()) if (item.id.equals(id)) s = WallpaperSequence.single(item);
                }
                if (s != null) {
                    link(context, s);
                    upload(store, user, s);
                }
                synchronized (CloudUploads.class) {
                    if (row.getValue().equals(p.getString(key, ""))) p.edit().remove(key).commit();
                    else retry = true;
                }
            } catch (CloudSyncClient.RequestFailure e) {
                error = e.status == 401 ? "Reconnect your account" : e.getMessage();
                retry |= e.status >= 500 || e.status == 429 || e.status == 408;
            } catch (Exception e) {
                boolean transientError = e instanceof java.net.SocketException || e instanceof java.net.UnknownHostException
                        || e instanceof java.io.InterruptedIOException || e instanceof javax.net.ssl.SSLException
                        || e instanceof java.io.EOFException;
                error = transientError ? "Waiting for connection" : e instanceof IOException ? e.getMessage() : "Check this wallpaper’s settings";
                retry |= e instanceof IOException;
            }
        }
        p.edit().putString("error:" + user.scope(), error).apply();
        return retry;
    }

    private static String title(String value) {
        value = value.replaceAll("[\\p{Cntrl}]", " ").trim();
        return value.length() <= 80 ? value : value.substring(0, Character.isHighSurrogate(value.charAt(79)) ? 79 : 80);
    }

    private static void upload(PresetStore store, CloudSession.Connection user, WallpaperSequence s) throws Exception {
        Context context = store.context;
        SharedPreferences p = prefs(context);
        CloudSyncClient client = new CloudSyncClient(user.origin(), user.token());
        boolean linked = s.cloudKey.startsWith(user.prefix());
        if (!linked && s.cloudKey.startsWith("cloud:")) throw new IOException("Reconnect the original studio account");
        String id = linked ? s.cloudKey.substring(user.prefix().length()) : s.id;
        JSONObject document = s.json().put("name", title(s.name)).put("id", id).put("version", linked ? s.cloudVersion : 0);
        JSONArray items = document.getJSONArray("items");
        for (int i = 0; i < s.items.size(); i++) {
            if (!user.scope().equals(scope(context))) throw new IOException("Account disconnected");
            Preset item = s.items.get(i);
            JSONObject data = items.getJSONObject(i).put("name", title(item.name));
            if (item.video) data.remove("keyframes");
            String media = p.getString(user.scope() + item.id, null);
            if (media == null) {
                media = client.upload(store, item, data);
                remember(context, user, item, media);
            }
            data.put("id", media);
        }
        if (!user.scope().equals(scope(context))) throw new IOException("Account disconnected");
        long version;
        try {
            version = client.write(document);
        } catch (CloudSyncClient.RequestFailure conflict) {
            if (conflict.status != 412) throw conflict;
            // Never overwrite a newer Studio edit. Persist the fork ID across retries.
            String fork = "fork:" + s.id + ":" + s.cloudVersion;
            id = p.getString(fork, UUID.randomUUID().toString());
            p.edit().putString(fork, id).commit();
            version = client.write(document.put("id", id).put("version", 0));
        }
        String key = user.prefix() + id;
        SharedPreferences gallery = context.getSharedPreferences("gallery", MODE_PRIVATE);
        String previous = s.cloudKey.isEmpty() ? s.id : s.cloudKey;
        if (gallery.getBoolean("favorite:" + previous, false)) gallery.edit().putBoolean("favorite:" + key, true).apply();
        p.edit().putString("key:" + s.id, key).putLong("version:" + s.id, version)
                .putLong("updated", System.currentTimeMillis()).commit();
    }
}
