package com.afterglow.wallpaper;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONException;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public final class CloudSyncActivity extends Activity {
    static final String ORIGIN = "https://afterglow.ackermansoftware.com";
    static final ExecutorService SYNC = Executors.newSingleThreadExecutor();
    private static final int INK = 0xff100e17;
    private static final int PANEL = 0xff20192b;
    private static final int BORDER = 0xff42344e;
    private static final int TEXT = 0xfff8f1ff;
    private static final int MUTED = 0xffc5b7d0;
    private static final int LAVENDER = 0xffdec8ff;

    private final List<View> controls = new ArrayList<>();
    private CloudSession sessions;
    private CloudSession.Connection connection;
    private LinearLayout body;
    private TextView status;
    private boolean busy;
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener progress = (p, key) -> {
        if (!busy && connection != null && connection.writable()) setStatus(CloudUploads.status(this));
    };

    @Override protected void onStart() {
        super.onStart();
        CloudUploads.prefs(this).registerOnSharedPreferenceChangeListener(progress);
    }

    @Override protected void onStop() {
        CloudUploads.prefs(this).unregisterOnSharedPreferenceChangeListener(progress);
        super.onStop();
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        sessions = new CloudSession(this);
        setupScreen();
        perform("Opening account…", () -> {
            try {
                return sessions.load();
            } catch (IOException error) {
                sessions.clear();
                throw error;
            }
        }, restored -> {
            connection = restored;
            showScreen();
        }, error -> {
            showScreen();
            setStatus(message(error));
        });
    }

    private void setupScreen() {
        controls.clear();
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(INK);
        scroll.setFillViewport(true);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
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
        addButton(body, "‹  Library", false, this::finish, 0, false);
        add(body, text("Cloud account", 33, TEXT), 12, -2);
        status = text("", 14, LAVENDER);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);
        add(body, status, 10, -2);
    }

    private void showScreen() {
        setupScreen();
        if (connection == null) {
            showPairing();
            return;
        }
        add(body, text("Connected as " + connection.handle(), 18, TEXT), 10, -2);
        add(body, text(URI.create(connection.origin()).getAuthority(), 14, MUTED), 4, -2);
        add(body, text("Your cloud playlists appear alongside wallpapers on this phone. Download a tile to edit or apply it offline.", 15, MUTED), 18, -2);
        if (connection.writable()) {
            add(body, text("New wallpapers and edits sync automatically to your private library. Offline changes are queued. If Studio has a newer edit, both copies are kept.", 15, MUTED), 12, -2);
            setStatus(CloudUploads.status(this));
            addButton(body, "Retry sync", false, () -> {
                CloudUploads.schedule(this);
                setStatus(CloudUploads.status(this));
            }, 12, true);
        } else {
            add(body, text("This link is download-only. Disconnect and pair again to turn on automatic uploads.", 15, LAVENDER), 12, -2);
        }
        addButton(body, "Back to gallery", true, this::finish, 18, true);
        addButton(body, "Disconnect this phone", false, this::confirmDisconnect, 12, true);
    }

    private void showPairing() {
        add(body, text("Choose Link phone in your web studio to get a code. Pairing automatically uploads new and edited wallpapers and their media, including pending creations on this phone. Icon mapping screenshots stay on your phone.", 16, MUTED), 12, -2);
        EditText website = input("Studio address", "https://your-studio.example",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, 512);
        website.setText(ORIGIN);
        EditText code = input("Pairing code", "XXXX-XXXX-XXXX",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, 24);
        addButton(body, "Pair this phone", true, () -> {
            String address = website.getText().toString();
            String entered = code.getText().toString();
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(code.getWindowToken(), 0);
            perform("Connecting…", () -> {
                CloudSession.Connection paired = new CloudSyncClient(address, null).pair(entered);
                try {
                    sessions.save(paired);
                    CloudUploads.paired(this, paired);
                } catch (IOException error) {
                    // Revoke a newly issued token when it could not be saved on this phone.
                    try {
                        new CloudSyncClient(paired.origin(), paired.token()).logout();
                    } catch (IOException | JSONException ignored) {
                        // The original storage error is the actionable failure.
                    }
                    throw error;
                }
                return paired;
            }, paired -> finish(), error -> setStatus(message(error)));
        }, 20, true);
    }

    private void confirmDisconnect() {
        new AlertDialog.Builder(this)
                .setTitle("Disconnect this phone?")
                .setMessage("Your downloaded drafts stay on this phone.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Disconnect", (dialog, which) -> disconnect())
                .show();
    }

    private void disconnect() {
        CloudSession.Connection paired = connection;
        perform("Disconnecting…", () -> {
            try {
                client(paired).logout();
            } catch (CloudSyncClient.RequestFailure error) {
                if (error.status != 401) throw error;
            }
            sessions.clear();
            return null;
        }, ignored -> {
            connection = null;
            showScreen();
        }, error -> setStatus(message(error)));
    }

    private static CloudSyncClient client(CloudSession.Connection paired) throws IOException {
        return new CloudSyncClient(paired.origin(), paired.token());
    }

    private <T> void perform(String update, Callable<T> task, Consumer<T> success, Consumer<Exception> failure) {
        if (busy) return;
        setBusy(true);
        setStatus(update);
        SYNC.execute(() -> {
            try {
                T result = task.call();
                runOnUiThread(() -> {
                    if (!isOpen()) return;
                    setBusy(false);
                    setStatus("");
                    success.accept(result);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (!isOpen()) return;
                    setBusy(false);
                    failure.accept(error);
                });
            }
        });
    }

    private boolean isOpen() {
        return !isFinishing() && !isDestroyed();
    }

    private void setBusy(boolean value) {
        busy = value;
        for (View control : controls) {
            control.setEnabled(!value);
            control.setAlpha(value ? .55f : 1f);
        }
    }

    private void setStatus(String value) {
        status.setText(value);
        status.setVisibility(value.isEmpty() ? View.GONE : View.VISIBLE);
    }

    static String message(Exception error) {
        if (error instanceof CloudSyncClient.RequestFailure) return error.getMessage();
        if (error instanceof JSONException) return "The studio returned data this app could not read.";
        if (error instanceof javax.net.ssl.SSLException) return "Could not securely connect. Check the studio address.";
        if (error instanceof java.net.SocketTimeoutException || error instanceof java.net.SocketException
                || error instanceof java.net.UnknownHostException) {
            return "Could not reach the studio. Check the address and your internet connection.";
        }
        if (error instanceof IOException && error.getMessage() != null) return error.getMessage();
        return "Could not complete the cloud request.";
    }

    private EditText input(String label, String hint, int type, int maxLength) {
        TextView labelView = text(label, 14, TEXT);
        add(body, labelView, 16, -2);
        EditText field = new EditText(this);
        field.setId(View.generateViewId());
        labelView.setLabelFor(field.getId());
        field.setHint(hint);
        field.setTextColor(TEXT);
        field.setHintTextColor(MUTED);
        field.setSingleLine(true);
        field.setInputType(type);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maxLength)});
        add(body, field, 3, dp(52));
        controls.add(field);
        return field;
    }

    private Button addButton(LinearLayout container, String label, boolean primary, Runnable action,
                             int margin, boolean lockWhileBusy) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(label);
        button.setTextColor(primary ? 0xff251635 : TEXT);
        button.setTextSize(15);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40dec8ff),
                shape(primary ? LAVENDER : PANEL), null));
        button.setOnClickListener(view -> action.run());
        add(container, button, margin, dp(52));
        if (lockWhileBusy) controls.add(button);
        return button;
    }

    private GradientDrawable shape(int color) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(14));
        if (color == PANEL) drawable.setStroke(dp(1), BORDER);
        return drawable;
    }

    private TextView text(String label, int size, int color) {
        TextView text = new TextView(this);
        text.setText(label);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        return text;
    }

    private void add(LinearLayout container, View view, int margin, int height) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, height);
        params.topMargin = dp(margin);
        container.addView(view, params);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
