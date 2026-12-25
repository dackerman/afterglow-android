package com.afterglow.wallpaper;

import static com.afterglow.wallpaper.WallpaperScreens.BOTH;
import static com.afterglow.wallpaper.WallpaperScreens.HOME;
import static com.afterglow.wallpaper.WallpaperScreens.LOCK;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.WallpaperInfo;
import android.app.WallpaperManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;

public final class StudioActivity extends Activity {
    private static final int PICK_SCREENSHOT = 4;
    private static final int PICK_MEDIA = 1;
    private static final int INSTALL_WALLPAPER = 2;
    private static final int CLOUD_SYNC = 3;
    private static final int INK = 0xff100e17;
    private static final int PANEL = 0xff20192b;
    private static final int BORDER = 0xff42344e;
    private static final int TEXT = 0xfff8f1ff;
    private static final int MUTED = 0xffc5b7d0;
    private static final int LAVENDER = 0xffdec8ff;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable autosave = this::flushSequenceEdits;
    private final Runnable importWatcher = this::updateImportStatus;

    private PresetStore store;
    private WallpaperGallery gallery;
    private Preset draft;
    private WallpaperRenderer preview;
    private SequencePlayback previewPlayback;
    private WallpaperSequence sequence;
    private int sequenceScrollY;
    private TextView importStatus;
    private ScrollView scroll;
    private LinearLayout body;
    private boolean dirty;
    private boolean resumed;
    private boolean awaitingApply;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        store = new PresetStore(this);
        CloudUploads.schedule(this);
        if (state != null) {
            dirty = state.getBoolean("dirty");
            String sequenceId = state.getString("sequenceId");
            if (sequenceId != null) {
                sequence = store.sequence(sequenceId);
                sequenceScrollY = state.getInt("sequenceScrollY");
                page = state.getInt("page");
                ordering = state.getBoolean("ordering");
            }
            awaitingApply = state.getBoolean("awaitingApply");
            String savedDraft = state.getString("draft");
            if (sequence != null) {
                draft = sequence.find(state.getString("itemId"));
            } else if (savedDraft != null) {
                try {
                    draft = Preset.read(savedDraft);
                } catch (JSONException error) {
                    Log.w("Afterglow", "Could not restore wallpaper draft", error);
                }
            }
        }
        if (draft != null && state != null && state.containsKey("map")) {
            try {
                showMap(Preset.read(state.getString("map")));
                if (state.containsKey("reference")) loadReference(Uri.parse(state.getString("reference")), true);
                return;
            } catch (JSONException ignored) {}
        }
        if (sequence != null && draft != null) showEditor();
        else if (sequence != null) showSequence(sequenceScrollY);
        else if (draft == null) showLibrary();
        else if (draft.isDemo()) showDemo();
        else showEditor();
        Intent launch = getIntent();
        if (state == null && Intent.ACTION_VIEW.equals(launch.getAction()) && launch.getData() != null
                && "afterglow".equals(launch.getScheme()) && "receive".equals(launch.getData().getHost())) {
            String key = launch.getStringExtra("transfer");
            if (key != null && key.matches("[A-Za-z0-9_-]{43}")) importLink(key);
        }
    }

    void importLink(String key) {
        EditText field = new EditText(this);
        field.setSingleLine();
        field.setHint("Paste the Afterglow link");
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(220)});
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle("Import shared wallpaper?")
                .setMessage("Download a local copy from Afterglow. You can preview it before applying. Edits sync if you have paired a cloud account.")
                .setNegativeButton("Cancel", null).setPositiveButton("Download", null);
        if (key == null) builder.setView(field);
        AlertDialog dialog = builder.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String prefix = CloudSyncActivity.ORIGIN + "/receive#";
            String link = field.getText().toString().trim();
            String token = key != null ? key : link.startsWith(prefix) ? link.substring(prefix.length()) : "";
            if (!token.matches("[A-Za-z0-9_-]{43}")) {
                field.setError("Paste the full Afterglow wallpaper link.");
                return;
            }
            dialog.dismiss();
            receiveWallpaper(token);
        });
    }

    private void receiveWallpaper(String token) {
        java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        AlertDialog progress = new AlertDialog.Builder(this).setTitle("Opening wallpaper")
                .setMessage("Checking link…").setNegativeButton("Cancel", (d, i) -> cancelled.set(true))
                .setOnCancelListener(d -> cancelled.set(true)).show();
        CloudSyncActivity.SYNC.execute(() -> {
            try {
                WallpaperSequence result = CloudSyncClient.receive(token, store,
                        () -> cancelled.get() || isDestroyed() || isFinishing(),
                        status -> main.post(() -> { if (progress.isShowing()) progress.setMessage(status); }));
                main.post(() -> {
                    if (isDestroyed() || isFinishing() || cancelled.get()) return;
                    progress.dismiss();
                    if (gallery != null) gallery.accountChanged();
                    openGalleryItem(result, false);
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (isDestroyed() || isFinishing() || cancelled.get()) return;
                    progress.dismiss();
                    toast(CloudSyncActivity.message(e));
                });
            }
        });
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (mapping != null) {
            try { state.putString("map", mapping.json().toString()); } catch (JSONException ignored) {}
            if (reference != null) state.putString("reference", reference.toString());
        }
        if (sequence != null) {
            flushSequenceEdits();
            state.putString("sequenceId", sequence.id);
            state.putInt("sequenceScrollY", sequenceScrollY);
            state.putInt("page", page);
            state.putBoolean("ordering", ordering);
            if (draft != null) state.putString("itemId", draft.id);
        }
        state.putBoolean("dirty", dirty);
        state.putBoolean("awaitingApply", awaitingApply);
        if (draft != null && sequence == null) {
            try {
                state.putString("draft", draft.json().toString());
            } catch (JSONException error) {
                Log.w("Afterglow", "Could not retain wallpaper draft", error);
            }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (preview != null) preview.setVisible(true);
        if (importStatus != null) updateImportStatus();
    }

    @Override protected void onPause() {
        resumed = false;
        main.removeCallbacks(importWatcher);
        flushSequenceEdits();
        if (preview != null) preview.setVisible(false);
        super.onPause();
    }

    @Override public void onBackPressed() {
        if (mapping != null) finishMap(false);
        else if (draft != null) leaveEditor();
        else if (sequence != null) showLibrary();
        else super.onBackPressed();
    }

    private void showLibrary() {
        page = 0;
        ordering = false;
        sequence = null;
        draft = null;
        dirty = false;
        releaseScreen();
        if (gallery == null) gallery = new WallpaperGallery(this, store, this::openGalleryItem,
                this::pickMedia, () -> startActivityForResult(new Intent(this, CloudSyncActivity.class), CLOUD_SYNC),
                this::showPrivacy);
        gallery.show(new AppliedScreens());
    }

    private void openGalleryItem(WallpaperSequence saved, boolean single) {
        if (single) {
            draft = saved.items.get(0);
            if (draft.isDemo()) showDemo();
            else showEditor();
        } else {
            sequence = store.sequence(saved.id);
            if (sequence != null) showSequence();
        }
    }

    private void showPrivacy() {
        new AlertDialog.Builder(this)
                    .setTitle("Afterglow privacy")
                    .setMessage("Icon mapping screenshots stay on this phone. Pairing for automatic sync uploads new and edited wallpapers, selected media and applied icon positions to your private studio. Clear app storage to erase local drafts and downloads.\n\n"
                            + "The gallery loads public demo previews from Afterglow. Optional cloud sync sends a pairing code to the studio you choose, stores a device token and downloads your playlists over HTTPS. The studio can see your IP address. Disconnect in Cloud account to revoke access.\n\n"
                            + "To request deletion of an Afterglow cloud account, open Privacy in the web studio.")
                    .setPositiveButton("Close", null).show();
    }

    private void showDemo() {
        newScreen();
        addButton(body, "‹  Library", false, this::leaveEditor, 0);
        addText(body, "Aurora", 33, TEXT, 12);
        addPreview(draft);
        addInteractions(draft);
        addButton(body, "Apply Aurora", true, () -> apply(draft), 18);
    }

    private void showSequence() {
        showSequence(0);
    }

    private void showSequence(int scrollY) {
        draft = null;
        dirty = false;
        BatchImport batch = BatchImport.current;
        boolean importing = batch != null && batch.sequenceId.equals(sequence.id) && batch.isRunning();
        if (batch != null && batch.sequenceId.equals(sequence.id) && !importing) {
            WallpaperSequence saved = store.sequence(sequence.id);
            if (saved != null) sequence = saved;
            if (batch.skipped > 0) {
                toast(batch.skipped + (batch.skipped == 1 ? " item could" : " items could") + " not be imported.");
            }
            BatchImport.current = null;
        }
        newScreen();

        body.setPadding(dp(14), dp(8), dp(14), dp(24));
        int count = sequence.items.size();
        detailHeader(count, importing);
        if (importing) {
            importStatus = text("", 16, LAVENDER, "sans-serif-medium");
            addWithMargin(body, importStatus, 18);
            updateImportStatus();
            return;
        }
        if (count == 0) {
            addButton(body, "Add photos & videos", true, this::pickMedia, 18);
        } else {
            new DetailPager();
            if (count > 1) {
                addButton(body, ordering ? "Hide playback order" : "Playback order", false, () -> {
                    ordering = !ordering;
                    showSequence(scroll.getScrollY());
                }, 10);
                if (ordering) for (int i = 0; i < count; i++) addSequenceItem(i);
            }
        }
        if (scrollY > 0) {
            ScrollView currentScroll = scroll;
            currentScroll.post(() -> currentScroll.scrollTo(0, scrollY));
        }
    }

    private int page;
    private boolean ordering;
    private GalleryCovers detailCovers;

    private ImageView detailIcon(int drawable, String label, Runnable action) {
        ImageView icon = new ImageView(this);
        icon.setImageResource(drawable);
        icon.setColorFilter(TEXT);
        icon.setContentDescription(label);
        icon.setPadding(dp(11), dp(11), dp(11), dp(11));
        icon.setBackground(new android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(0x55dec8ff), null, shape(TEXT, 24, 0)));
        icon.setOnClickListener(v -> action.run());
        return icon;
    }

    private void detailHeader(int count, boolean importing) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ImageView back = detailIcon(R.drawable.detail_arrow, "Back to library", this::showLibrary);
        back.setRotation(180);
        row.addView(back, dp(46), dp(46));
        LinearLayout heading = vertical();
        TextView title = text(sequence.title(), 22, TEXT, "sans-serif-medium");
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setLetterSpacing(-.025f);
        heading.addView(title);
        addText(heading, count + (count == 1 ? " item" : " items") + new AppliedScreens().status(sequence), 13, MUTED, 2);
        row.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        if (!importing) {
            ImageView add = detailIcon(R.drawable.gallery_plus, "Add photos and videos", this::pickMedia);
            add.setPadding(dp(7),dp(7),dp(7),dp(7));
            add.setColorFilter(INK);
            add.setBackground(shape(LAVENDER, 20, 0));
            row.addView(add, dp(38), dp(38));
            ImageView more = detailIcon(R.drawable.gallery_more, "Wallpaper options", () -> {});
            more.setOnClickListener(v -> {
                android.widget.PopupMenu menu = new android.widget.PopupMenu(this, v);
                menu.getMenu().add("Rename").setOnMenuItemClickListener(i -> { nameSequence(); return true; });
                menu.getMenu().add("Add photos & videos").setOnMenuItemClickListener(i -> { pickMedia(); return true; });
                if (count > 1) menu.getMenu().add("Playback order").setOnMenuItemClickListener(i -> {
                    ordering = true;
                    showSequence();
                    ScrollView current = scroll;
                    current.post(() -> current.smoothScrollTo(0, dp(440)));
                    return true;
                });
                menu.show();
            });
            row.addView(more, dp(46), dp(46));
        }
        body.addView(row);
    }

    private void editPage(int index) {
        page = index;
        draft = sequence.items.get(page);
        sequenceScrollY = scroll.getScrollY();
        showEditor();
    }

    // Keep one renderer alive while paging. Only explicit playback advances on a timer.
    private final class DetailPager {
        final int count = sequence.items.size();
        final ImageView backdrop = new ImageView(StudioActivity.this);
        final LinearLayout strip = new LinearLayout(StudioActivity.this);
        final android.widget.HorizontalScrollView rail = new android.widget.HorizontalScrollView(StudioActivity.this);
        final TextView caption = text("", 15, TEXT, "sans-serif-medium");
        final TextView hint = text("", 13, MUTED, "sans-serif");
        final TextView position = text("", 13, TEXT, "sans-serif-medium");
        final FrameLayout stage;
        final Button play = button("Play all", false, this::togglePlayback);
        boolean playing;
        float downX, downY;

        DetailPager() {
            if (detailCovers == null) detailCovers = new GalleryCovers(StudioActivity.this, store, 192);
            page = Math.min(page, count - 1);
            addPreview(WallpaperSequence.single(sequence.items.get(page)), index -> {
                if (playing) describe(index);
            }, true);
            stage = (FrameLayout) previewPhone.getParent();
            stage.setClipToOutline(true);
            if (Build.VERSION.SDK_INT >= 31) {
                backdrop.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(
                        dp(28), dp(28), android.graphics.Shader.TileMode.CLAMP));
                backdrop.setAlpha(.45f);
                stage.addView(backdrop, 0, new FrameLayout.LayoutParams(-1, previewPhone.getLayoutParams().height));
            }
            if (count > 1) {
                for (int direction : new int[]{-1, 1}) {
                    ImageView arrow = detailIcon(R.drawable.detail_arrow, direction < 0 ? "Previous item" : "Next item",
                            () -> select(page + direction));
                    if (direction < 0) arrow.setRotation(180);
                    arrow.setBackground(shape(0x990e0c15, 24, 0));
                    FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(dp(44), dp(44),
                            Gravity.CENTER_VERTICAL | (direction < 0 ? Gravity.LEFT : Gravity.RIGHT));
                    params.setMargins(dp(6), 0, dp(6), 0);
                    stage.addView(arrow, params);
                }
                position.setGravity(Gravity.CENTER);
                position.setBackground(shape(0xb0100e17, 16, 0));
                position.setPadding(dp(11), dp(5), dp(11), dp(5));
                FrameLayout.LayoutParams badge = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
                badge.setMargins(0, dp(10), dp(10), 0);
                stage.addView(position, badge);
                rail.setHorizontalScrollBarEnabled(false);
                rail.addView(strip);
                for (int index = 0; index < count; index++) {
                    int target = index;
                    Preset item = sequence.items.get(index);
                    FrameLayout tile = new FrameLayout(StudioActivity.this);
                    tile.setPadding(dp(4),dp(4),dp(4),dp(4));
                    ImageView thumbnail = new ImageView(StudioActivity.this);
                    thumbnail.setBackground(shape(PANEL, 9, 0));
                    thumbnail.setClipToOutline(true);
                    detailCovers.show(thumbnail, item, null, null);
                    tile.addView(thumbnail, new FrameLayout.LayoutParams(-1,-1));
                    if (item.video) {
                        TextView play = text("▶", 10, TEXT, "sans-serif");
                        play.setGravity(Gravity.CENTER);
                        play.setBackground(shape(0xbb100e17, 10, 0));
                        tile.addView(play, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.END | Gravity.BOTTOM));
                    }
                    tile.setContentDescription("Show item " + (target + 1) + ", " + itemTitle(item));
                    tile.setOnClickListener(v -> select(target));
                    LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(dp(54), dp(68));
                    cell.rightMargin = dp(5);
                    strip.addView(tile, cell);
                }
                addWithMargin(body, rail, 10);
            }
            previewPhone.setOnTouchListener(this::touch);
            stage.setOnTouchListener(this::touch);
            caption.setGravity(Gravity.CENTER);
            caption.setSingleLine();
            caption.setEllipsize(android.text.TextUtils.TruncateAt.END);
            hint.setGravity(Gravity.CENTER);
            if (count > 1) addWithMargin(body, caption, 8);
            addWithMargin(body, hint, count > 1 ? 3 : 12);
            Button edit = button(count > 1 ? "Edit item" : "Edit", false, () -> editPage(page));
            Button apply = button("Apply", true, () -> apply(sequence));
            if (count > 1) {
                addActions(body, edit, play, apply);
            } else addActions(body, edit, apply);
            select(page);
        }

        boolean touch(android.view.View view, MotionEvent event) {
            float x = event.getX(), y = event.getY();
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> { downX = x; downY = y; }
                case MotionEvent.ACTION_MOVE -> {
                    if (count > 1 && Math.abs(x - downX) > Math.abs(y - downY) * 1.5f)
                        view.getParent().requestDisallowInterceptTouchEvent(true);
                }
                case MotionEvent.ACTION_UP -> {
                    float dx = x - downX, dy = y - downY;
                    if (count > 1 && Math.abs(dx) > dp(36) && Math.abs(dx) > Math.abs(dy)) {
                        select(page + (dx < 0 ? 1 : -1));
                    } else if (view == previewPhone && Math.hypot(dx, dy) < dp(12)) {
                        preview.tap(x / view.getWidth(), y / view.getHeight());
                    }
                }
            }
            return true;
        }

        void togglePlayback() {
            if (playing) select(page);
            else {
                playing = true;
                play.setText("Stop");
                previewError.setVisibility(android.view.View.GONE);
                previewPlayback.show(sequence);
            }
        }

        void select(int target) {
            int next = Math.floorMod(target, count);
            if (next != page || playing) {
                playing = false;
                play.setText("Play all");
                previewError.setVisibility(android.view.View.GONE);
                previewPlayback.show(WallpaperSequence.single(sequence.items.get(next)));
            }
            describe(next);
        }

        void describe(int next) {
            page = next;
            Preset item = sequence.items.get(page);
            if (Build.VERSION.SDK_INT >= 31) detailCovers.show(backdrop, item, null, null);
            String type = item.video ? "Video" : item.motionEnabled ? "Photo motion" : "Photo";
            String action = item.hasScene() ? GalleryItem.hint(item.scene)
                    : item.spook > 0 ? "Tap to spook the jellyfish"
                    : item.ripple > 0 ? "Tap for ripples" : item.tilt > 0 ? "Tilt to explore" : type;
            hint.setText(action + "  ·  " + seconds(item.playbackMs()));
            previewPhone.setContentDescription(itemTitle(item) + " preview. " + action);
            if (count == 1) return;
            caption.setText(itemTitle(item));
            position.setText((page + 1) + " / " + count);
            for (int i = 0; i < count; i++) {
                android.view.View tile = strip.getChildAt(i);
                tile.setSelected(i == page);
                tile.setBackground(i == page ? shape(0x332b2038, 12, LAVENDER) : null);
                tile.setAlpha(i == page ? 1 : .68f);
            }
            rail.post(() -> {
                android.view.View active = strip.getChildAt(page);
                if (active != null) rail.smoothScrollTo(active.getLeft() - (rail.getWidth() - active.getWidth()) / 2, 0);
            });
        }
    }

    private void addSequenceItem(int index) {
        Preset item = sequence.items.get(index);
        LinearLayout card = panel();
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout details = new LinearLayout(this);
        details.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout artwork = new FrameLayout(this);
        artwork.setBackground(shape(0xff362542, 10, 0));
        artwork.setClipToOutline(true);
        ImageView image = new ImageView(this);
        detailCovers.show(image, item, null, null);
        artwork.addView(image, new FrameLayout.LayoutParams(-1, -1));
        details.addView(artwork, new LinearLayout.LayoutParams(dp(44), dp(48)));
        LinearLayout labels = vertical();
        labels.setPadding(dp(10), 0, dp(4), 0);
        String type = item.video ? "Video" : item.motionEnabled ? "Photo motion" : "Still photo";
        if (!item.scene.isEmpty() || item.spook > 0 || item.tilt > 0 || item.ripple > 0 || !item.icons.isEmpty()) type = item.video ? "Dynamic video" : "Dynamic photo";
        addText(labels, itemTitle(item), 16, TEXT, 0);
        addText(labels, type + " · " + seconds(item.playbackMs()), 12, MUTED, 4);
        details.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        details.setContentDescription("Edit item " + (index + 1) + ", " + itemTitle(item) + ", " + type);
        details.setOnClickListener(view -> editPage(index));
        row.addView(details, new LinearLayout.LayoutParams(0, -2, 1));

        Button up = button("↑", false, () -> moveItem(index, index - 1));
        up.setContentDescription("Move item " + (index + 1) + " up");
        setEnabled(up, index > 0);
        Button down = button("↓", false, () -> moveItem(index, index + 1));
        down.setContentDescription("Move item " + (index + 1) + " down");
        setEnabled(down, index + 1 < sequence.items.size());
        for (Button arrow : new Button[]{up, down}) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(43), dp(48));
            params.leftMargin = dp(4);
            row.addView(arrow, params);
        }
        card.addView(row);
        addWithMargin(body, card, 8);
    }

    final class AppliedScreens {
        final int installed = installedScreens();
        final WallpaperSequence home = (installed & HOME) != 0 ? store.active(HOME) : null;
        final WallpaperSequence lock = (installed & LOCK) != 0 ? store.active(LOCK) : null;

        String status(WallpaperSequence saved) {
            int applied = 0, edited = 0;
            if (home != null && home.id.equals(saved.id)) {
                if (saved.matches(home)) applied |= HOME;
                else edited |= HOME;
            }
            if (lock != null && lock.id.equals(saved.id)) {
                if (saved.matches(lock)) applied |= LOCK;
                else edited |= LOCK;
            }
            String status = applied == 0 ? "" : " · " + WallpaperScreens.label(applied);
            if (edited != 0) status += " · " + WallpaperScreens.label(edited) + " (edited since apply)";
            return status;
        }
    }

    private String itemTitle(Preset item) {
        if (!item.name.trim().isEmpty()) return item.name;
        return item.video ? "Untitled video" : "Untitled photo";
    }

    private void moveItem(int from, int to) {
        int scrollY = scroll.getScrollY();
        Collections.swap(sequence.items, from, to);
        if (!saveSequence()) Collections.swap(sequence.items, from, to);
        else if (page == from) page = to;
        else if (page == to) page = from;
        showSequence(scrollY);
    }

    private void nameSequence() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(80)});
        input.setText(sequence.name);
        input.setHint("Wallpaper name");
        input.selectAll();
        LinearLayout field = vertical();
        field.setPadding(dp(22), 0, dp(22), 0);
        field.addView(input);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Name wallpaper")
                .setView(field)
                .setPositiveButton("Save", null).setNegativeButton("Cancel", null).create();
        dialog.setOnShowListener(shown -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String name = input.getText().toString().trim();
            if (name.isEmpty()) {
                input.setError("Enter a name");
                return;
            }
            String previous = sequence.name;
            sequence.name = name;
            if (saveSequence()) {
                dialog.dismiss();
                showSequence(scroll.getScrollY());
            } else {
                sequence.name = previous;
            }
        }));
        dialog.show();
    }

    private void removeItem() {
        Preset item = draft;
        new AlertDialog.Builder(this).setTitle("Remove from this wallpaper?")
                .setPositiveButton("Remove", (dialog, which) -> {
                    int index = sequence.items.indexOf(item);
                    sequence.items.remove(index);
                    if (saveSequence()) {
                        if (!store.inUse(item)) store.delete(item);
                        showSequence(sequenceScrollY);
                    } else {
                        sequence.items.add(index, item);
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    private void addActions(LinearLayout parent, Button... buttons) {
        LinearLayout row = new LinearLayout(this);
        for (int i = 0; i < buttons.length; i++) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(48), 1);
            if (i > 0) params.leftMargin = dp(6);
            row.addView(buttons[i], params);
        }
        addWithMargin(parent, row, 8);
    }

    private void showEditor() {
        newScreen();
        Preset project = draft;
        addButton(body, sequence == null ? "‹  Library" : "‹  Wallpaper", false, this::leaveEditor, 0);
        addText(body, project.video ? "Video loop" : "Photo motion", 33, TEXT, 12);
        addPreview(project);

        addText(body, sequence == null ? "Preset name" : "Item name", 13, MUTED, 18);
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setTextColor(TEXT);
        name.setTextSize(18);
        name.setHint("Wallpaper name");
        name.setHintTextColor(MUTED);
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(80)});
        name.setText(project.name);
        name.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                project.name = text.toString();
                settingsChanged();
            }
            @Override public void afterTextChanged(Editable text) {}
        });
        body.addView(name, new LinearLayout.LayoutParams(-1, -2));

        addInteractions(project);
        if (project.video) addVideoControls(project);
        else addPhotoControls(project);

        if (sequence != null) {
            addButton(body, "Done", true, this::leaveEditor, 18);
            addButton(body, "Remove from wallpaper", false, this::removeItem, 8);
            return;
        }

        LinearLayout actions = new LinearLayout(this);
        Button save = button("Save", false, () -> {
            if (saveDraft()) toast("Preset saved");
        });
        actions.addView(save, new LinearLayout.LayoutParams(0, dp(52), 1));
        Button apply = button("Save & apply", true, () -> {
            if (saveDraft()) apply(project);
        });
        LinearLayout.LayoutParams applyParams = new LinearLayout.LayoutParams(0, dp(52), 1.6f);
        applyParams.leftMargin = dp(10);
        actions.addView(apply, applyParams);
        addWithMargin(body, actions, 18);
        if (store.isSaved(project) && !store.inUse(project)) {
            addButton(body, "Delete preset", false, () -> deletePreset(project), 9);
        }
    }

    private FrameLayout previewPhone;
    private TextView previewError;
    private Preset mapping;
    private Uri reference;
    private IconMapView overlay;
    private TextView mapStatus;
    private int detection;

    private void showMap(Preset copy) {
        mapping = copy;
        newScreen();
        addActions(body, button("Cancel", false, () -> finishMap(false)),
                button("Use shadows", true, () -> finishMap(true)));
        Button toggle = button("Preview only", false, () -> {});
        addButton(body, "Pick home screen screenshot", false, () -> {
            if (overlay.getVisibility() != android.view.View.VISIBLE) toggle.performClick();
            Intent picker = Build.VERSION.SDK_INT >= 33 ? new Intent(MediaStore.ACTION_PICK_IMAGES)
                    : new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE);
            try { startActivityForResult(picker.setType("image/*"), PICK_SCREENSHOT); }
            catch (ActivityNotFoundException e) { toast("No photo picker is available."); }
        }, 8);
        addText(body, "Drag a ring to move it. Tap to add or remove one.", 14, MUTED, 4);
        addPreview(copy);
        mapStatus = text("", 14, LAVENDER, "sans-serif-medium");
        addWithMargin(body, mapStatus, 8);
        overlay = new IconMapView(this, copy.icons, () -> {
            mapStatus.setText(copy.icons.size() + " of 64 positions");
            preview.effectsChanged();
        });
        previewPhone.addView(overlay, new FrameLayout.LayoutParams(-1,-1));
        mapStatus.setText(copy.icons.size() + " of 64 positions");
        toggle.setOnClickListener(v -> {
            boolean editing = overlay.getVisibility() == android.view.View.VISIBLE;
            overlay.setVisibility(editing ? android.view.View.GONE : android.view.View.VISIBLE);
            toggle.setText(editing ? "Edit positions" : "Preview only");
        });
        addActions(body, toggle, button("Clear", false, () -> {
            copy.icons.clear();
            overlay.invalidate();
            preview.effectsChanged();
            mapStatus.setText("0 of 64 positions");
        }));
        addText(body, "Choose a full portrait screenshot to detect icons. Only the positions are saved.", 13, MUTED, 8);
        if (sequence != null && sequence.items.size() > 1) {
            addButton(body, "Use on all " + sequence.items.size() + " items", false, () -> {
                for (Preset other : sequence.items) {
                    other.icons.clear();
                    other.icons.addAll(copy.icons);
                }
                finishMap(true);
            }, 12);
        }
    }

    private void loadReference(Uri uri, boolean restore) {
        int request = ++detection;
        mapStatus.setText("Looking for icons…");
        new Thread(() -> {
            try {
                IconMapView.Detection result = IconMapView.detect(getApplicationContext(), uri);
                main.post(() -> {
                    if (request != detection || isDestroyed()) return;
                    reference = uri;
                    overlay.replace(result.image(), restore ? new ArrayList<>(mapping.icons) : result.points());
                    if (mapping.icons.isEmpty()) mapStatus.setText("No icons found. Tap to place them.");
                });
            } catch (IOException | RuntimeException e) {
                main.post(() -> {
                    if (request == detection && !isDestroyed()) mapStatus.setText("Choose a portrait screenshot or tap to place icons.");
                });
            }
        }, "icon-detection").start();
    }

    private void finishMap(boolean apply) {
        detection++;
        if (apply) {
            draft.icons.clear();
            draft.icons.addAll(mapping.icons);
            settingsChanged();
        }
        reference = null;
        mapping = null;
        overlay = null;
        mapStatus = null;
        if (draft.isDemo()) showDemo();
        else showEditor();
    }

    private void addPreview(Preset project) {
        addPreview(WallpaperSequence.single(project), index -> {}, false);
    }

    private void addPreview(WallpaperSequence playable, IntConsumer onItemChanged, boolean large) {
        FrameLayout container = new FrameLayout(this);
        container.setBackground(shape(PANEL, 19, BORDER));
        if (!large) container.setPadding(dp(12), dp(12), dp(12), dp(12));
        FrameLayout phone = new FrameLayout(this);
        phone.setBackground(shape(INK, 14, BORDER));
        phone.setClipToOutline(true);
        Point screen = displaySize();
        int portraitWidth = Math.min(screen.x, screen.y);
        int portraitHeight = Math.max(screen.x, screen.y);
        previewPhone = phone;
        int height = mapping == null ? dp(315) : Math.min(dp(460), Math.round(portraitHeight * .47f));
        if (large) {
            float fraction = sequence.items.size() == 1 ? .64f : .50f;
            height = Math.min(Math.round(screen.y * fraction), Math.round((screen.x - dp(32)) * (float) portraitHeight / portraitWidth));
        }
        int previewWidth = Math.round(height * ((float) portraitWidth / portraitHeight));
        FrameLayout.LayoutParams phoneParams = new FrameLayout.LayoutParams(previewWidth, height, Gravity.CENTER);
        container.addView(phone, phoneParams);

        SurfaceView video = new SurfaceView(this);
        video.getHolder().setFormat(PixelFormat.RGBA_8888);
        phone.addView(video, new FrameLayout.LayoutParams(-1, -1));
        TextView failed = text("Preview unavailable", 13, TEXT, "sans-serif-medium");
        previewError = failed;
        failed.setGravity(Gravity.CENTER);
        failed.setVisibility(TextView.GONE);
        phone.addView(failed, new FrameLayout.LayoutParams(-1, -1));
        SequencePlayback playback = new SequencePlayback(this, store, onItemChanged,
                () -> failed.setVisibility(TextView.VISIBLE));
        previewPlayback = playback;
        WallpaperRenderer renderer = playback.renderer;
        preview = renderer;
        playback.show(playable);
        renderer.setVisible(resumed);
        video.getHolder().addCallback(new SurfaceHolder.Callback2() {
            @Override public void surfaceCreated(SurfaceHolder holder) {
                renderer.attach(holder);
            }
            @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                renderer.resize(width, height);
            }
            @Override public void surfaceRedrawNeeded(SurfaceHolder holder) {
                renderer.draw();
            }
            @Override public void surfaceDestroyed(SurfaceHolder holder) {
                renderer.detach();
            }
        });
        phone.setContentDescription("Wallpaper preview");
        phone.setOnClickListener(view -> renderer.tap(.5f, .5f));
        phone.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                renderer.tap(event.getX() / view.getWidth(), event.getY() / view.getHeight());
            }
            return true;
        });
        addWithMargin(body, container, 12);
    }

    private void addInteractions(Preset project) {
        LinearLayout controls = panel();
        section(controls, "Interactions", 0);
        if (!project.scene.isEmpty()) addText(controls, GalleryItem.hint(project.scene), 15, LAVENDER, 8);
        else addText(controls, "Tilt your phone or tap the preview to try the effects.", 13, MUTED, 8);
        IntFunction<String> strength = value -> value == 0 ? "Off" : value + "%";
        if (project.spook >= 0) {
            slider(controls, "Startle response", 100, Math.round(project.spook * 100), strength,
                    (bar, value) -> {
                        project.spook = value / 100f;
                        settingsChanged();
                    }, () -> preview.tap(.45f, .55f));
        }
        slider(controls, "Tilt parallax", 100, Math.round(project.tilt * 100), strength,
                (bar, value) -> {
                    project.tilt = value / 100f;
                    settingsChanged();
                    preview.effectsChanged();
                }, null);
        slider(controls, "Touch ripples", 100, Math.round(project.ripple * 100), strength,
                (bar, value) -> {
                    project.ripple = value / 100f;
                    settingsChanged();
                    preview.effectsChanged();
                }, () -> preview.tap(.5f, .5f));
        addButton(controls, "Icon shadows · Map screenshot", false, () -> {
            try { showMap(Preset.read(project.json())); }
            catch (JSONException e) { toast("Could not open this map."); }
        }, 12);
        if (!project.icons.isEmpty()) {
            addButton(controls, "Remove icon shadows (" + project.icons.size() + ")", false, () -> {
                project.icons.clear();
                settingsChanged();
                preview.effectsChanged();
                controls.removeViewAt(controls.getChildCount() - 1);
            }, 8);
        }
        addWithMargin(body, controls, 12);
    }

    private void addVideoControls(Preset project) {
        LinearLayout controls = panel();
        section(controls, "Trim", 0);
        int steps = (int) Math.min(6000, project.durationMs);
        int gap = (int) Math.min(steps, Math.max(1, (500 * steps + project.durationMs - 1) / project.durationMs));
        SeekBar[] handles = new SeekBar[2];
        handles[0] = slider(controls, "Start", steps, toStep(project.trimStartMs, project.durationMs, steps),
                value -> seconds(toTime(value, steps, project.durationMs)), (bar, value) -> {
                    int limit = handles[1].getProgress() - gap;
                    int start = Math.min(value, limit);
                    if (start != value) bar.setProgress(start);
                    project.trimStartMs = toTime(start, steps, project.durationMs);
                    settingsChanged();
                }, () -> preview.restartClip());
        handles[1] = slider(controls, "End", steps, toStep(project.trimEndMs, project.durationMs, steps),
                value -> seconds(toTime(value, steps, project.durationMs)), (bar, value) -> {
                    int limit = handles[0].getProgress() + gap;
                    int end = Math.max(value, limit);
                    if (end != value) bar.setProgress(end);
                    project.trimEndMs = toTime(end, steps, project.durationMs);
                    settingsChanged();
                }, () -> preview.restartClip());
        addText(controls, "Video plays without sound.", 13, MUTED, 8);
        addWithMargin(body, controls, 12);
    }

    private void addPhotoControls(Preset project) {
        LinearLayout controls = panel();
        section(controls, "Motion", 0);
        slider(controls, "Duration", 28, project.motionMs / 1000 - 2,
                value -> (value + 2) + " sec", (bar, value) -> {
                    project.motionMs = (value + 2) * 1000;
                    settingsChanged();
                }, null);

        Switch motion = new Switch(this);
        motion.setText("Animate photo");
        motion.setTextColor(TEXT);
        motion.setMinHeight(dp(48));
        motion.setChecked(project.motionEnabled);
        motion.setOnCheckedChangeListener((button, checked) -> {
            project.motionEnabled = checked;
            settingsChanged();
            preview.editFrame(null);
        });
        controls.addView(motion, new LinearLayout.LayoutParams(-1, -2));

        Switch reverse = new Switch(this);
        reverse.setText("Reverse at the end");
        reverse.setTextColor(TEXT);
        reverse.setMinHeight(dp(48));
        reverse.setChecked(project.pingPong);
        reverse.setOnCheckedChangeListener((button, checked) -> {
            project.pingPong = checked;
            settingsChanged();
        });
        controls.addView(reverse, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout selectFrame = new LinearLayout(this);
        LinearLayout frameControls = vertical();
        Button start = button("Start", false, () -> editFrame(frameControls, project.start));
        Button end = button("End", false, () -> editFrame(frameControls, project.end));
        Button play = button("Play", true, () -> {
            frameControls.removeAllViews();
            preview.editFrame(null);
        });
        for (Button button : new Button[]{start, end, play}) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(47), 1);
            params.rightMargin = dp(4);
            selectFrame.addView(button, params);
        }
        addWithMargin(controls, selectFrame, 10);
        controls.addView(frameControls);
        addWithMargin(body, controls, 12);
    }

    private void editFrame(LinearLayout controls, Preset.Frame frame) {
        controls.removeAllViews();
        preview.editFrame(frame);
        addText(controls, frame == draft.start ? "Start frame" : "End frame", 16, LAVENDER, 12);
        slider(controls, "Zoom", 200, Math.round((frame.zoom - 1) * 100),
                value -> String.format(Locale.getDefault(), "%.2f×", 1 + value / 100f),
                (bar, value) -> {
                    frame.zoom = 1 + value / 100f;
                    settingsChanged();
                    preview.zoomChanged();
                }, null);
        slider(controls, "Horizontal pan", 200, 100 + Math.round(frame.x * 100),
                StudioActivity::panValue, (bar, value) -> {
                    frame.x = (value - 100) / 100f;
                    settingsChanged();
                    preview.draw();
                }, null);
        slider(controls, "Vertical pan", 200, 100 + Math.round(frame.y * 100),
                StudioActivity::panValue, (bar, value) -> {
                    frame.y = (value - 100) / 100f;
                    settingsChanged();
                    preview.draw();
                }, null);
    }

    private void pickMedia() {
        BatchImport batch = BatchImport.current;
        if (batch != null && batch.isRunning()) {
            toast("Another import is still in progress.");
            return;
        }
        Intent intent;
        if (Build.VERSION.SDK_INT >= 33) {
            intent = new Intent(MediaStore.ACTION_PICK_IMAGES)
                    .putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MediaStore.getPickImagesMaxLimit());
        } else {
            intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true).putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
        }
        try {
            startActivityForResult(intent, PICK_MEDIA);
        } catch (ActivityNotFoundException error) {
            toast("No photo picker is available.");
        }
    }

    private void importMedia(List<Uri> media) {
        if (sequence == null) sequence = new WallpaperSequence();
        if (!saveSequence()) return;
        BatchImport.start(store, sequence.id, media, displaySize());
        showSequence();
    }

    private void updateImportStatus() {
        main.removeCallbacks(importWatcher);
        BatchImport batch = BatchImport.current;
        if (sequence == null || importStatus == null || batch == null
                || !batch.sequenceId.equals(sequence.id)) return;
        if (batch.isRunning()) {
            importStatus.setText("Importing " + (batch.processed + 1) + " of " + batch.total + "…");
            if (resumed) main.postDelayed(importWatcher, 250);
            return;
        }
        showSequence();
    }

    private Point displaySize() {
        Point screen = new Point();
        getWindowManager().getDefaultDisplay().getRealSize(screen);
        return screen;
    }

    private void settingsChanged() {
        if (draft != null && draft.isDemo()) return;
        dirty = true;
        if (sequence == null) return;
        main.removeCallbacks(autosave);
        main.postDelayed(autosave, 250);
    }

    private boolean flushSequenceEdits() {
        main.removeCallbacks(autosave);
        return sequence == null || !dirty || saveSequence();
    }

    private boolean saveSequence() {
        try {
            store.save(sequence);
            dirty = false;
            return true;
        } catch (IOException error) {
            Log.w("Afterglow", "Could not save draft", error);
            toast("Could not save this draft.");
            return false;
        }
    }

    private boolean saveDraft() {
        draft.name = draft.name.trim();
        if (draft.name.isEmpty()) {
            toast("Enter a name for this preset.");
            return false;
        }
        try {
            store.save(draft);
            dirty = false;
            return true;
        } catch (IOException error) {
            Log.w("Afterglow", "Could not save preset", error);
            toast("Could not save this preset.");
            return false;
        }
    }

    private void apply(Preset preset) {
        apply(WallpaperSequence.single(preset));
    }

    private void apply(WallpaperSequence playable) {
        if (awaitingApply || playable.items.isEmpty()) return;
        AppliedScreens current = new AppliedScreens();
        LinearLayout options = vertical();
        options.setPadding(dp(19), dp(20), dp(19), dp(12));
        ScrollView scroller = new ScrollView(this);
        scroller.addView(options);
        AlertDialog dialog = new AlertDialog.Builder(this).setView(scroller).create();
        dialog.getWindow().setBackgroundDrawable(shape(INK, 22, BORDER));
        addText(options, "Apply wallpaper", 23, TEXT, 0);
        addText(options, playable.title(), 16, LAVENDER, 4);
        for (int screen : new int[]{HOME, LOCK, BOTH}) {
            WallpaperSequence selected = screen == HOME ? current.home : current.lock;
            String label = WallpaperScreens.label(screen);
            String detail = screen == BOTH ? "Use the same playlist on both"
                    : selected == null ? "Set up in Android" : "Now showing " + selected.title();
            LinearLayout row = panel();
            addText(row, label, 18, TEXT, 0);
            addText(row, detail, 14, MUTED, 3);
            row.setContentDescription(label + ". " + detail);
            row.setFocusable(true);
            row.setOnClickListener(view -> {
                dialog.dismiss();
                applyTo(playable, screen);
            });
            addWithMargin(options, row, screen == HOME ? 18 : 8);
        }
        if (current.installed != BOTH) {
            addText(options, "To use different playlists, first enable Afterglow on both screens in Android. Then apply a playlist to each screen here.", 14, MUTED, 14);
        }
        addButton(options, "Cancel", false, dialog::dismiss, 14);
        dialog.show();
    }

    private void applyTo(WallpaperSequence playable, int screens) {
        try {
            if (WallpaperScreens.includes(installedScreens(), screens)) {
                store.select(screens, playable);
                toast(WallpaperScreens.label(screens) + " updated");
                refreshAfterApply();
                return;
            }
            store.stage(screens, playable);
            Intent picker = new Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER);
            picker.putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                    new ComponentName(this, WallpaperEngineService.class));
            awaitingApply = true;
            startActivityForResult(picker, INSTALL_WALLPAPER);
        } catch (IOException | ActivityNotFoundException error) {
            awaitingApply = false;
            store.cancelPending();
            Log.w("Afterglow", "Could not apply wallpaper", error);
            toast("Could not open the system wallpaper preview.");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK_SCREENSHOT && mapping != null && result == RESULT_OK && data != null && data.getData() != null) {
            loadReference(data.getData(), false);
        }
        if (request == CLOUD_SYNC && gallery != null) {
            gallery.accountChanged();
            showLibrary();
        }
        if (request == PICK_MEDIA && result == RESULT_OK && data != null) {
            List<Uri> media = new ArrayList<>();
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri uri = clip.getItemAt(i).getUri();
                    if (uri != null) media.add(uri);
                }
            } else if (data.getData() != null) {
                media.add(data.getData());
            }
            if (!media.isEmpty()) importMedia(media);
        }
        if (request == INSTALL_WALLPAPER) {
            awaitingApply = false;
            if (result != RESULT_OK) {
                store.cancelPending();
            } else if (!store.confirmPending(installedScreens(true))) {
                store.cancelPending();
                toast("Android didn’t enable that destination. Choose both screens in the wallpaper picker.");
            }
            refreshAfterApply();
        }
    }

    private void refreshAfterApply() {
        if (sequence != null) showSequence(scroll.getScrollY());
        else if (sequence == null && draft == null) showLibrary();
    }

    private int installedScreens() {
        return installedScreens(false);
    }

    private int installedScreens(boolean pickerConfirmed) {
        WallpaperManager manager = getSystemService(WallpaperManager.class);
        ComponentName service = new ComponentName(this, WallpaperEngineService.class);
        WallpaperInfo home = manager.getWallpaperInfo();
        int installed = home != null && service.equals(home.getComponent()) ? HOME : 0;
        if (Build.VERSION.SDK_INT >= 34) {
            WallpaperInfo lock = manager.getWallpaperInfo(LOCK);
            if (lock != null) return service.equals(lock.getComponent()) ? installed | LOCK : installed;
        } else if (pickerConfirmed || WallpaperEngineService.hasLiveEngine()) {
            installed = HOME;
        }
        // A shared lock wallpaper has no separate wallpaper ID.
        if (installed == HOME && manager.getWallpaperId(LOCK) < 0) return BOTH;
        return installed;
    }

    private void leaveEditor() {
        if (sequence != null) {
            if (flushSequenceEdits()) showSequence(sequenceScrollY);
            return;
        }
        if (!dirty) {
            showLibrary();
            return;
        }
        new AlertDialog.Builder(this).setTitle("Discard unsaved changes?")
                .setPositiveButton("Discard", (dialog, which) -> {
                    if (!store.isSaved(draft)) store.delete(draft);
                    showLibrary();
                }).setNegativeButton("Keep editing", null).show();
    }

    private void deletePreset(Preset project) {
        new AlertDialog.Builder(this).setTitle("Delete this preset?")
                .setMessage("The original in your gallery stays there.")
                .setPositiveButton("Delete", (dialog, which) -> {
                    store.delete(project);
                    showLibrary();
                }).setNegativeButton("Cancel", null).show();
    }

    private void releaseScreen() {
        previewPhone = null;
        previewError = null;
        if (gallery != null) gallery.hide();
        main.removeCallbacks(importWatcher);
        importStatus = null;
        if (preview != null) {
            previewPlayback.invalidate();
            preview.setVisible(false);
            preview.detach();
            preview = null;
            previewPlayback = null;
        }
    }

    @Override protected void onDestroy() {
        releaseScreen();
        if (detailCovers != null) detailCovers.close();
        if (gallery != null) gallery.close();
        super.onDestroy();
    }

    private void newScreen() {
        releaseScreen();
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(INK);
        body = vertical();
        body.setPadding(dp(22), dp(18), dp(22), dp(32));
        body.setFocusableInTouchMode(true);
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            scroll.setOnApplyWindowInsetsListener((view, window) -> {
                android.graphics.Insets edges = window.getInsets(android.view.WindowInsets.Type.systemBars()
                        | android.view.WindowInsets.Type.displayCutout() | android.view.WindowInsets.Type.ime());
                view.setPadding(edges.left, edges.top, edges.right, edges.bottom);
                return window;
            });
        }
        setContentView(scroll);
    }

    private LinearLayout vertical() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout panel() {
        LinearLayout card = vertical();
        card.setBackground(shape(PANEL, 18, BORDER));
        card.setPadding(dp(15), dp(14), dp(15), dp(14));
        return card;
    }

    private GradientDrawable shape(int fill, int radius, int stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radius));
        if (stroke != 0) shape.setStroke(dp(1), stroke);
        return shape;
    }

    private TextView text(String content, int size, int color, String font) {
        TextView text = new TextView(this);
        text.setText(content);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setTypeface(Typeface.create(font, Typeface.NORMAL));
        return text;
    }

    private void addText(LinearLayout parent, String content, int size, int color, int margin) {
        addWithMargin(parent, text(content, size, color, "sans-serif"), margin);
    }

    private void section(LinearLayout parent, String content, int margin) {
        addWithMargin(parent, text(content, 20, TEXT, "sans-serif-medium"), margin);
    }

    private void addButton(LinearLayout parent, String label, boolean primary, Runnable action, int margin) {
        addWithMargin(parent, button(label, primary, action), margin, dp(52));
    }

    private void setEnabled(Button button, boolean enabled) {
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : .4f);
    }

    private Button button(String label, boolean primary, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(15);
        button.setTextColor(primary ? 0xff251635 : TEXT);
        button.setPadding(dp(8), 0, dp(8), 0);
        button.setBackground(new android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(primary ? 0x40251635 : 0x40dec8ff),
                shape(primary ? LAVENDER : PANEL, 14, primary ? 0 : BORDER), null));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private void addWithMargin(LinearLayout parent, android.view.View view, int margin) {
        addWithMargin(parent, view, margin, -2);
    }

    private void addWithMargin(LinearLayout parent, android.view.View view, int margin, int height) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, height);
        params.topMargin = dp(margin);
        parent.addView(view, params);
    }

    private interface SliderChanged {
        void accept(SeekBar bar, int value);
    }

    private SeekBar slider(LinearLayout parent, String label, int max, int initial, IntFunction<String> format,
                           SliderChanged onChange, Runnable onStop) {
        TextView caption = text(label + "  ·  " + format.apply(initial), 14, MUTED, "sans-serif");
        addWithMargin(parent, caption, 10);
        SeekBar slider = new SeekBar(this);
        slider.setMax(max);
        slider.setProgress(initial);
        slider.setContentDescription(label);
        slider.setProgressTintList(ColorStateList.valueOf(LAVENDER));
        slider.setThumbTintList(ColorStateList.valueOf(LAVENDER));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (fromUser) onChange.accept(bar, value);
                caption.setText(label + "  ·  " + format.apply(bar.getProgress()));
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {
                if (onStop != null) onStop.run();
            }
        });
        parent.addView(slider, new LinearLayout.LayoutParams(-1, dp(44)));
        return slider;
    }

    private static int toStep(long time, long duration, int steps) {
        return (int) Math.round((double) time * steps / duration);
    }

    private static long toTime(int step, int steps, long duration) {
        return Math.round((double) step * duration / steps);
    }

    private static String seconds(long millis) {
        return String.format(Locale.getDefault(), "%.1f sec", millis / 1000.0);
    }

    private static String panValue(int value) {
        return value == 100 ? "Center" : (value - 100) + "%";
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
