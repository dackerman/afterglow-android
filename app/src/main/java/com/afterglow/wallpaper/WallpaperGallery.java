package com.afterglow.wallpaper;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

import static com.afterglow.wallpaper.GalleryItem.Filter;
import static com.afterglow.wallpaper.WallpaperScreens.HOME;
import static com.afterglow.wallpaper.WallpaperScreens.LOCK;

final class WallpaperGallery {
    private static final int WHITE = 0xfffaf7ff, MUTED = 0xffbcb6ca, INK = 0xff100e17,
            PANEL = 0xff25222f, LILAC = 0xffdac4ff, PINK = 0xffff769b;
    private static final String[] SORT = {"Newest first", "Oldest first", "Name A–Z", "Most items", "Longest first"};
    private final StudioActivity activity;
    private final PresetStore store;
    private final SharedPreferences prefs;
    private final GalleryCovers covers;
    private final BiConsumer<WallpaperSequence, Boolean> open;
    private final Runnable account, privacy;
    private final List<GalleryItem> all = new ArrayList<>(), visible = new ArrayList<>();
    private final EnumSet<Filter> filters = EnumSet.noneOf(Filter.class);
    private final Tiles tiles = new Tiles();
    private final LinearLayout root, shortcuts;
    private final TextView summary, sort, notice, empty;
    private final GridView grid;
    private final ImageView filterButton;
    private int order, generation;
    private boolean showing, favorites;
    private String search = "";
    private CloudSyncClient client;
    private final SharedPreferences.OnSharedPreferenceChangeListener synced = (p, key) -> {
        if (showing && ("updated".equals(key) || (key != null && key.startsWith("error:")))) refresh();
    };
    private StudioActivity.AppliedScreens screens;

    WallpaperGallery(StudioActivity activity, PresetStore store, BiConsumer<WallpaperSequence, Boolean> open,
                     Runnable add, Runnable account, Runnable privacy) {
        this.activity = activity;
        this.store = store;
        this.open = open;
        this.account = account;
        this.privacy = privacy;
        prefs = activity.getSharedPreferences("gallery", 0);
        covers = new GalleryCovers(activity, store);
        order = prefs.getInt("sort", 0);
        root = column();
        root.setBackgroundColor(INK);
        if (Build.VERSION.SDK_INT >= 35) root.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets edges = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(edges.left, edges.top, edges.right, edges.bottom);
            return insets;
        });

        LinearLayout header = row();
        header.setPadding(dp(16), dp(6), dp(8), 0);
        TextView title = label("Afterglow", 29, WHITE);
        title.setLetterSpacing(-.045f);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(action(R.drawable.gallery_cloud, "Cloud account", account));
        ImageView plus = action(R.drawable.gallery_plus, "Import photos and videos", add);
        plus.setColorFilter(INK);
        plus.setBackground(round(LILAC, 24));
        header.addView(plus);
        ImageView more = action(R.drawable.gallery_more, "More options", null);
        more.setOnClickListener(v -> menu(v));
        header.addView(more);
        root.addView(header, -1, dp(66));

        LinearLayout tools = row();
        tools.setPadding(dp(16), 0, dp(6), 0);
        summary = label("", 14, MUTED);
        tools.addView(summary, new LinearLayout.LayoutParams(0, -2, 1));
        sort = label(SORT[order], 14, WHITE);
        sort.setCompoundDrawables(null, null, icon(R.drawable.gallery_down, 16, MUTED), null);
        sort.setCompoundDrawablePadding(dp(5));
        sort.setOnClickListener(v -> present(new AlertDialog.Builder(activity).setTitle("Sort wallpapers")
                .setSingleChoiceItems(SORT, order, (dialog, index) -> {
                    order = index;
                    prefs.edit().putInt("sort", order).apply();
                    sort.setText(SORT[index]);
                    dialog.dismiss();
                    apply(true);
                })));
        tools.addView(sort, -2, dp(48));
        filterButton = action(R.drawable.gallery_filters, "Search and filter", this::filters);
        tools.addView(filterButton);
        root.addView(tools);

        HorizontalScrollView strip = new HorizontalScrollView(activity);
        strip.setHorizontalScrollBarEnabled(false);
        shortcuts = row();
        shortcuts.setPadding(dp(12), 0, dp(6), dp(10));
        strip.addView(shortcuts);
        root.addView(strip);
        notice = label("", 13, LILAC);
        notice.setPadding(dp(16), 0, dp(16), dp(10));
        notice.setVisibility(View.GONE);
        root.addView(notice);
        empty = label("No matches  ·  Clear filters", 16, LILAC);
        empty.setGravity(Gravity.CENTER);
        empty.setOnClickListener(v -> reset());
        root.addView(empty, -1, dp(100));

        grid = new GridView(activity);
        grid.setPadding(dp(10), 0, dp(10), dp(18));
        grid.setClipToPadding(false);
        grid.setHorizontalSpacing(dp(8));
        grid.setVerticalSpacing(dp(8));
        grid.setNumColumns(Math.max(2, activity.getResources().getConfiguration().screenWidthDp / 175));
        grid.setVerticalScrollBarEnabled(false);
        grid.setAdapter(tiles);
        root.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    void show(StudioActivity.AppliedScreens screens) {
        this.screens = screens;
        showing = true;
        CloudUploads.prefs(activity).registerOnSharedPreferenceChangeListener(synced);
        activity.setContentView(root);
        refresh();
    }

    void hide() { CloudUploads.prefs(activity).unregisterOnSharedPreferenceChangeListener(synced); showing = false; generation++; }
    void close() { hide(); covers.close(); }

    void accountChanged() {
        covers.clear();
        all.clear();
        client = null;
        reset();
    }

    private void refresh() {
        int request = ++generation;
        message("Loading wallpapers…");
        StudioActivity.AppliedScreens active = screens;
        CloudSyncActivity.SYNC.execute(() -> {
            store.reclaimInterruptedCloudDrafts();
            List<GalleryItem> entries = new ArrayList<>();
            Map<String, GalleryItem> copies = new HashMap<>();
            List<WallpaperSequence> saved = store.sequences();
            // A cloud update makes a new local copy. Keep older edits independently accessible.
            saved.sort(Comparator.comparingLong((WallpaperSequence s) -> s.cloudVersion).reversed());
            for (WallpaperSequence sequence : saved) {
                String key = sequence.cloudKey;
                boolean linked = !key.isEmpty() && !copies.containsKey(key);
                GalleryItem entry = local(active, sequence, linked ? key : sequence.id, false);
                entries.add(entry);
                if (linked) copies.put(key, entry);
            }
            for (Preset preset : store.library()) {
                WallpaperSequence sequence = WallpaperSequence.single(preset);
                sequence.createdAt = store.media(preset).lastModified();
                CloudUploads.link(activity, sequence);
                String key = sequence.cloudKey.isEmpty() ? preset.id : sequence.cloudKey;
                GalleryItem entry = local(active, sequence, key, true);
                entries.add(entry);
                if (!sequence.cloudKey.isEmpty()) copies.put(key, entry);
            }
            Preset demo = Preset.demo();
            demo.tilt = .6f;
            demo.ripple = .85f;
            WallpaperSequence aurora = WallpaperSequence.single(demo);
            aurora.createdAt = -1;
            entries.add(local(active, aurora, demo.id, true));
            activity.runOnUiThread(() -> {
                if (generation != request) return;
                List<GalleryItem> provisional = new ArrayList<>(entries);
                for (GalleryItem previous : all) {
                    if (previous.remote == null) continue;
                    GalleryItem copy = copies.get(previous.key);
                    if (copy != null) copy.remote = previous.remote;
                    else if (!previous.local) provisional.add(previous);
                }
                replace(provisional, client);
                message("Checking cloud…");
            });
            try {
                CloudSession.Connection session = new CloudSession(activity).load();
                String origin = session == null ? CloudSyncActivity.ORIGIN : session.origin();
                CloudSyncClient connected = new CloudSyncClient(origin, session == null ? null : session.token());
                List<CloudSyncClient.Listing> listings = connected.playlists();
                activity.runOnUiThread(() -> {
                    if (request != generation) return;
                    for (GalleryItem copy : copies.values()) copy.remote = null;
                    for (CloudSyncClient.Listing listing : listings) {
                        WallpaperSequence remote = listing.playlist();
                        boolean publicDemo = listing.demoPath() != null;
                        String key = (publicDemo ? "demo:" : "cloud:") + origin + "/"
                                + (publicDemo ? "" : session.handle() + "/") + remote.id;
                        GalleryItem item = copies.get(key);
                        if (item == null) {
                            item = new GalleryItem(key, remote, false, false, publicDemo, 0, "");
                            entries.add(item);
                        }
                        item.remote = listing;
                    }
                    replace(entries, connected);
                    String status = CloudUploads.status(activity);
                    if (session != null && !session.writable()) {
                        message("Pair again to enable automatic uploads ›");
                        notice.setOnClickListener(v -> account.run());
                    } else if (status.contains("pending")) {
                        message(status);
                        notice.setOnClickListener(v -> account.run());
                    } else message("");
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    if (generation != request) return;
                    for (GalleryItem copy : copies.values()) copy.remote = null;
                    replace(entries, null);
                    message(CloudSyncActivity.message(e) + "  Retry");
                });
            }
        });
    }

    private GalleryItem local(StudioActivity.AppliedScreens active, WallpaperSequence s, String key, boolean single) {
        int applied = (active.home != null && s.id.equals(active.home.id) ? HOME : 0)
                | (active.lock != null && s.id.equals(active.lock.id) ? LOCK : 0);
        return new GalleryItem(key, s, true, single, key.startsWith("demo:") || key.equals(Preset.DEMO_ID),
                applied, active.status(s));
    }

    private void replace(List<GalleryItem> entries, CloudSyncClient connected) {
        client = connected;
        all.clear();
        all.addAll(entries);
        apply(false);
    }

    private void message(String value) {
        notice.setText(value);
        notice.setVisibility(value.isEmpty() ? View.GONE : View.VISIBLE);
        notice.setOnClickListener(value.endsWith("Retry") ? v -> refresh() : null);
    }

    private void menu(View anchor) {
        PopupMenu popup = new PopupMenu(activity, anchor);
        popup.getMenu().add("Import wallpaper link").setOnMenuItemClickListener(i -> { activity.importLink(null); return true; });
        popup.getMenu().add("Refresh gallery").setOnMenuItemClickListener(i -> { refresh(); return true; });
        popup.getMenu().add("Cloud account").setOnMenuItemClickListener(i -> { account.run(); return true; });
        popup.getMenu().add("Privacy").setOnMenuItemClickListener(i -> { privacy.run(); return true; });
        popup.show();
    }

    private boolean favorite(GalleryItem item) { return prefs.getBoolean("favorite:" + item.key, false); }

    private void reset() {
        filters.clear();
        favorites = false;
        search = "";
        apply(true);
    }

    private void apply(boolean top) {
        visible.clear();
        for (GalleryItem entry : all) {
            if (favorites && !favorite(entry) || !entry.matches(search)) continue;
            if (filters.stream().allMatch(f -> f.test.test(entry))) visible.add(entry);
        }
        Comparator<GalleryItem> by = switch (order) {
            case 1 -> Comparator.comparingLong(i -> i.playlist.createdAt);
            case 2 -> Comparator.comparing(i -> i.playlist.title(), String.CASE_INSENSITIVE_ORDER);
            case 3 -> Comparator.comparingInt((GalleryItem i) -> i.playlist.items.size()).reversed();
            case 4 -> Comparator.comparingLong(GalleryItem::duration).reversed();
            default -> Comparator.comparingLong((GalleryItem i) -> i.playlist.createdAt).reversed();
        };
        // Demos have no creation timestamps. Surface the interactive collection first on ties.
        if (order == 0) by = by.thenComparing(i -> !i.any(Preset::hasScene));
        visible.sort(Comparator.comparing(this::favorite).reversed().thenComparing(by));
        summary.setText(visible.size() + (visible.size() == 1 ? " wallpaper" : " wallpapers"));
        empty.setVisibility(visible.isEmpty() && !all.isEmpty() ? View.VISIBLE : View.GONE);
        shortcuts.removeAllViews();
        boolean clear = filters.isEmpty() && !favorites && search.isEmpty();
        filterButton.setColorFilter(clear ? WHITE : LILAC);
        chip("All", clear, this::reset);
        chip("Favorites", favorites, () -> { favorites = !favorites; apply(true); });
        for (Filter f : new Filter[]{Filter.DEMO, Filter.DYNAMIC, Filter.PHONE, Filter.CLOUD, Filter.PHOTO, Filter.VIDEO}) {
            chip(f.label, filters.contains(f), () -> {
                if (!filters.remove(f)) filters.add(f);
                apply(true);
            });
        }
        tiles.notifyDataSetChanged();
        if (top) grid.setSelection(0);
    }

    private void chip(String name, boolean selected, Runnable run) {
        TextView chip = label(name, 13, selected ? INK : WHITE);
        chip.setPadding(dp(15), 0, dp(15), 0);
        chip.setBackground(round(selected ? LILAC : PANEL, 20));
        chip.setOnClickListener(v -> run.run());
        chip.setSelected(selected);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(37));
        params.rightMargin = dp(7);
        shortcuts.addView(chip, params);
    }

    private void filters() {
        LinearLayout options = column();
        options.setPadding(dp(20), dp(8), dp(20), dp(8));
        EditText query = new EditText(activity);
        query.setHint("Playlist or item name");
        query.setSingleLine();
        query.setCompoundDrawables(icon(R.drawable.gallery_search, 19, MUTED), null, null, null);
        query.setCompoundDrawablePadding(dp(8));
        query.setText(search);
        options.addView(query);
        options.addView(label("Match all selected properties", 13, MUTED));
        EnumSet<Filter> next = filters.clone();
        CheckBox liked = check("Favorites only", favorites);
        options.addView(liked);
        for (Filter filter : Filter.values()) {
            String title = switch (filter) {
                case PHONE -> "Availability";
                case HOME -> "Applied to";
                case EMPTY -> "Contents";
                case DYNAMIC -> "Interactive effects";
                case STILL -> "Playback";
                case SMOOTH -> "Motion curve";
                default -> "";
            };
            if (!title.isEmpty()) options.addView(label(title, 15, LILAC), -1, dp(40));
            CheckBox box = check(filter.label, next.contains(filter));
            box.setOnCheckedChangeListener((v, checked) -> {
                if (checked) next.add(filter); else next.remove(filter);
            });
            options.addView(box);
        }
        ScrollView scroller = new ScrollView(activity);
        scroller.addView(options);
        present(new AlertDialog.Builder(activity).setTitle("Search & filter").setView(scroller)
                .setNeutralButton("Reset", (d, w) -> reset()).setNegativeButton("Cancel", null)
                .setPositiveButton("Apply", (d, w) -> {
                    filters.clear();
                    filters.addAll(next);
                    favorites = liked.isChecked();
                    search = query.getText().toString().trim();
                    apply(true);
                }));
    }

    private CheckBox check(String name, boolean on) {
        CheckBox box = new CheckBox(activity);
        box.setMinHeight(dp(44));
        box.setText(name);
        box.setChecked(on);
        return box;
    }

    private void select(GalleryItem item) {
        if (item.local && !item.updated()) {
            open.accept(item.playlist, item.single);
            return;
        }
        CloudSyncClient source = client;
        WallpaperSequence remote = item.remote.playlist();
        LinearLayout contents = column();
        contents.setPadding(dp(20), dp(14), dp(20), 0);
        if (!remote.items.isEmpty()) {
            HorizontalScrollView strip = new HorizontalScrollView(activity);
            strip.setHorizontalScrollBarEnabled(false);
            LinearLayout photos = row();
            for (int n = 0; n < Math.min(remote.items.size(), 5); n++) {
                ImageView photo = new ImageView(activity);
                photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
                photo.setBackground(round(PANEL, 10));
                photo.setClipToOutline(true);
                if (remote.items.size() == 1) {
                    contents.addView(photo, -1, dp(240));
                    covers.show(photo, remote.items.get(n), source, item.remote);
                    break;
                }
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(114), dp(176));
                params.rightMargin = dp(6);
                photos.addView(photo, params);
                covers.show(photo, remote.items.get(n), source, item.remote);
            }
            if (photos.getChildCount() > 0) {
                strip.addView(photos);
                contents.addView(strip);
            }
        }
        String detail = item.updated() ? "New cloud version available. Downloading keeps your current copy."
                : remote.items.isEmpty() ? "This cloud playlist is empty." : item.summary();
        TextView description = label(detail, 15, WHITE);
        description.setPadding(0, dp(14), 0, dp(8));
        contents.addView(description);
        AlertDialog.Builder dialog = new AlertDialog.Builder(activity).setTitle(remote.title())
                .setView(contents).setNegativeButton("Cancel", null);
        if (item.local) dialog.setNeutralButton("Open local", (d, w) -> open.accept(item.playlist, item.single));
        if (!remote.items.isEmpty()) dialog.setPositiveButton(item.updated() ? "Save new copy" : "Download",
                (d, w) -> download(item, source));
        present(dialog);
    }

    private AlertDialog present(AlertDialog.Builder builder) {
        AlertDialog dialog = builder.create();
        dialog.getWindow().setBackgroundDrawable(round(PANEL, 22));
        dialog.show();
        return dialog;
    }

    private void download(GalleryItem item, CloudSyncClient source) {
        java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        AlertDialog progress = present(new AlertDialog.Builder(activity).setTitle(item.remote.playlist().title())
                .setMessage("Preparing download…").setCancelable(false)
                .setNegativeButton("Cancel", (d, w) -> cancelled.set(true)));
        CloudSyncActivity.SYNC.execute(() -> {
            try {
                WallpaperSequence local = source.download(item.remote, store, item.key, cancelled::get,
                        text -> activity.runOnUiThread(() -> {
                            if (progress.isShowing()) progress.setMessage(text);
                        }));
                activity.runOnUiThread(() -> {
                    if (activity.isDestroyed() || cancelled.get()) return;
                    progress.dismiss();
                    if (showing) open.accept(local, false);
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    if (activity.isDestroyed() || cancelled.get()) return;
                    progress.dismiss();
                    Toast.makeText(activity, CloudSyncActivity.message(e), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private final class Tiles extends BaseAdapter {
        @Override public int getCount() { return visible.size(); }
        @Override public GalleryItem getItem(int p) { return visible.get(p); }
        @Override public long getItemId(int p) { return p; }
        @Override public View getView(int p, View recycled, ViewGroup parent) {
            Tile tile = recycled instanceof Tile old ? old : new Tile();
            tile.bind(getItem(p));
            return tile;
        }
    }

    private final class Tile extends FrameLayout {
        final ImageView photo = new ImageView(activity);
        final ImageView heart = action(R.drawable.gallery_heart, "Favorite", null);
        final TextView count = label("", 12, WHITE);
        final TextView title = label("", 16, WHITE);
        final TextView info = label("", 12, WHITE);
        final TextView badge = label("", 11, WHITE);

        Tile() {
            super(activity);
            setBackground(round(PANEL, 15));
            setClipToOutline(true);
            photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
            addView(photo, -1, -1);
            View shade = new View(activity);
            shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0x66000000, 0x00000000, 0x12000000, 0xee090712}));
            addView(shade, -1, -1);
            count.setCompoundDrawables(icon(R.drawable.gallery_stack, 14, WHITE), null, null, null);
            count.setCompoundDrawablePadding(dp(4));
            count.setBackground(round(0x850c0915, 12));
            count.setPadding(dp(7), 0, dp(8), 0);
            LayoutParams counter = new LayoutParams(-2, dp(25), Gravity.TOP | Gravity.START);
            counter.setMargins(dp(10), dp(10), 0, 0);
            addView(count, counter);
            addView(heart, new LayoutParams(dp(46), dp(46), Gravity.END | Gravity.TOP));
            LinearLayout footer = column();
            footer.setPadding(dp(11), 0, dp(9), dp(11));
            badge.setBackground(round(0xa3100c1b, 8));
            badge.setPadding(dp(6), 0, dp(7), 0);
            badge.setCompoundDrawables(icon(R.drawable.gallery_bolt, 12, LILAC), null, null, null);
            badge.setCompoundDrawablePadding(dp(3));
            footer.addView(badge, -2, dp(21));
            title.setSingleLine();
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setPadding(0, dp(5), 0, dp(3));
            footer.addView(title);
            info.setSingleLine();
            info.setEllipsize(TextUtils.TruncateAt.END);
            info.setCompoundDrawablePadding(dp(4));
            footer.addView(info);
            addView(footer, new LayoutParams(-1, -2, Gravity.BOTTOM));
        }

        @Override protected void onMeasure(int w, int h) {
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(w) * 5 / 4, MeasureSpec.EXACTLY));
        }

        void bind(GalleryItem item) {
            WallpaperSequence s = item.playlist;
            boolean liked = favorite(item);
            count.setText(String.valueOf(s.items.size()));
            title.setText(s.title());
            heart.setImageResource(liked ? R.drawable.gallery_liked : R.drawable.gallery_heart);
            heart.setColorFilter(liked ? PINK : WHITE);
            heart.setContentDescription((liked ? "Unfavorite " : "Favorite ") + s.title());
            heart.setOnClickListener(v -> {
                prefs.edit().putBoolean("favorite:" + item.key, !liked).apply();
                apply(!liked);
            });
            badge.setText("Dynamic");
            badge.setVisibility(item.dynamic() ? VISIBLE : GONE);
            String location = item.updated() ? "Update available" : item.local
                    ? item.applied != 0 ? WallpaperScreens.label(item.applied) : item.remote != null && !item.demo ? "Phone + cloud" : "On phone"
                    : item.demo ? "Demo" : "Cloud";
            info.setText(location);
            info.setCompoundDrawables(item.local ? null : icon(R.drawable.gallery_download, 14, WHITE), null, null, null);
            setContentDescription(s.title() + ", " + item.summary() + ", " + location);
            setOnClickListener(v -> select(item));
            photo.setTag(null);
            photo.setImageDrawable(null);
            if (!s.items.isEmpty()) covers.show(photo, s.items.get(0), client, item.local ? null : item.remote);
        }
    }

    private int dp(int value) { return Math.round(value * activity.getResources().getDisplayMetrics().density); }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private TextView label(String value, int size, int color) {
        TextView text = new TextView(activity);
        text.setText(value);
        text.setTextColor(color);
        text.setTextSize(size);
        text.setGravity(Gravity.CENTER_VERTICAL);
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return text;
    }

    private Drawable icon(int id, int size, int color) {
        Drawable drawable = activity.getDrawable(id).mutate();
        drawable.setBounds(0, 0, dp(size), dp(size));
        drawable.setTint(color);
        return drawable;
    }

    private ImageView action(int id, String description, Runnable run) {
        ImageView image = new ImageView(activity);
        image.setImageResource(id);
        image.setContentDescription(description);
        image.setLayoutParams(new LinearLayout.LayoutParams(dp(46), dp(46)));
        image.setPadding(dp(11), dp(11), dp(11), dp(11));
        if (run != null) image.setOnClickListener(v -> run.run());
        return image;
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }
}
