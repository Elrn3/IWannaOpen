package io.github.elrn3.iwannaopen;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The screen for game controllers, opened from the game list or a game's menu: which key each button sends, which can be
 * changed, and the switch for {@link PadLink}. A button that's pressed while it's open is shown by its row.
 */
final class PadScreen implements PadHold.Listener {
    static final int REQUEST_PERMISSION = 21;

    private final Activity activity;
    private final PadLink link;
    /** Shows a dialog the way the activity needs it */
    private final Consumer<AlertDialog> show;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final PadKeys keys;
    private final PadInput input;
    /** The controller whose names the buttons have: the last one that was used, or the first one there is */
    private Pad pad = PadInput.pad(null);
    private int padId = -1;

    private final AlertDialog dialog;
    private final TextView connected, awakeState;
    private final Switch awake;
    private final LinearLayout[] columns;
    private final Map<Integer, Row> rows = new HashMap<>();
    private Row lit;

    /** Opens it. {@code closed} is run once it's closed. */
    PadScreen(Activity activity, PadLink link, Consumer<AlertDialog> show, Runnable closed) {
        this.activity = activity;
        this.link = link;
        this.show = show;
        keys = Layouts.padKeys(activity);
        input = new PadInput(new PadHold(keys, this), () -> {});

        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(8), dp(20), 0);
        connected = text(14);
        content.addView(connected);
        awake = new Switch(activity);
        awake.setText(R.string.awake);
        awake.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        awake.setPadding(0, dp(12), 0, 0);
        awake.setChecked(PadLink.isOn(activity) && PadLink.isAllowed(activity));
        awake.setOnCheckedChangeListener((view, on) -> setAwake(on));
        content.addView(awake);
        awakeState = text(12);
        awakeState.setAlpha(0.7f);
        awakeState.setPadding(0, dp(4), 0, dp(10));
        awakeState.setOnClickListener(v -> explainSearches());
        content.addView(awakeState);
        TextView how = text(14);
        how.setText(R.string.pad_how);
        how.setPadding(0, dp(6), 0, dp(8));
        content.addView(how);

        DisplayMetrics screen = activity.getResources().getDisplayMetrics();
        boolean wide = screen.widthPixels > screen.heightPixels;
        columns = new LinearLayout[wide ? 2 : 1];
        LinearLayout side = new LinearLayout(activity);
        for (int i = 0; i < columns.length; i++) {
            columns[i] = new LinearLayout(activity);
            columns[i].setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i > 0) params.leftMargin = dp(12);
            side.addView(columns[i], params);
        }
        content.addView(side);
        for (int button : Pad.BUTTONS) addRow(button);
        for (int button : keys.changed()) addRow(button);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(content);

        dialog = new Window(activity);
        dialog.setTitle(R.string.controller);
        dialog.setView(scroll);
        dialog.setButton(DialogInterface.BUTTON_POSITIVE, activity.getString(R.string.close), (d, w) -> {});
        dialog.setButton(DialogInterface.BUTTON_NEUTRAL, activity.getString(R.string.pad_reset), (d, w) -> {});
        dialog.setOnDismissListener(d -> {
            handler.removeCallbacksAndMessages(null);
            closed.run();
        });
        link.start();
        refresh.run();
        show.accept(dialog);
        // Doesn't close the screen, unlike a dialog's buttons
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener(v -> {
            for (int button : keys.changed()) keys.set(button, Pad.defaultKey(button));
            save();
        });
        if (wide && dialog.getWindow() != null) {
            dialog.getWindow().setLayout(Math.min(Math.round(screen.widthPixels * 0.9f), dp(720)),
                    WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    void close() {
        dialog.dismiss();
    }

    /** The dialog, which takes what controllers send, but for "back" and the like */
    private final class Window extends AlertDialog {
        Window(Context context) {
            super(context);
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            return input.onKey(event) || super.dispatchKeyEvent(event);
        }

        @Override
        public boolean dispatchGenericMotionEvent(MotionEvent event) {
            return input.onMotion(event) || super.dispatchGenericMotionEvent(event);
        }
    }

    // The buttons and their keys

    /** A button and the key it sends */
    private final class Row extends LinearLayout {
        final int button;
        final TextView name = text(15), key = text(15);
        final GradientDrawable background = new GradientDrawable();

        Row(int button) {
            super(activity);
            this.button = button;
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(dp(12), 0, dp(12), 0);
            setMinimumHeight(dp(44));
            background.setCornerRadius(dp(8));
            background.setStroke(Math.max(1, dp(1)), Color.argb(70, 255, 255, 255));
            setBackground(background);
            addView(name, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            addView(key);
            setOnClickListener(v -> pickKey(button));
            update();
        }

        void update() {
            String place = pad.place(button, activity::getString);
            name.setText(place == null ? buttonName(button)
                    : activity.getString(R.string.pad_name_and_place, buttonName(button), place));
            key.setText(keyText(keys.key(button)));
            key.setAlpha(keys.key(button) == 0 ? 0.5f : 1);
        }

        void light(boolean on) {
            background.setColor(on ? 0xFF2A6FB0 : Color.TRANSPARENT);
        }
    }

    private Row addRow(int button) {
        Row row = rows.get(button);
        if (row != null) return row;
        row = new Row(button);
        // The first half on the left, and what's not in the list in turn
        int place = rows.size(), half = Pad.BUTTONS.length / 2;
        LinearLayout column = columns[(place < Pad.BUTTONS.length ? place / half : place) % columns.length];
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(6);
        column.addView(row, params);
        rows.put(button, row);
        return row;
    }

    private String buttonName(int button) {
        return pad.name(button, activity::getString);
    }

    /** The key, and what it's for in most games of this kind */
    private String keyText(int vk) {
        switch (vk) {
            case 0: return activity.getString(R.string.pad_no_key_short);
            case Keys.VK_SHIFT: return activity.getString(R.string.key_shift);
            case Keys.VK_Z: return activity.getString(R.string.key_z);
            case Keys.VK_R: return activity.getString(R.string.key_r);
            case Keys.VK_F2: return activity.getString(R.string.key_f2);
            case Keys.VK_RETURN: return activity.getString(R.string.key_enter);
            case Keys.KEY_PANEL: return activity.getString(R.string.open_key_list);
            case Keys.REPORT: return activity.getString(R.string.save_report);
            default: return Keys.name(vk);
        }
    }

    private void pickKey(int button) {
        show.accept(KeyPicker.dialog(activity, activity.getString(R.string.pad_key_for, buttonName(button)), true,
                activity.getString(R.string.pad_no_key_short), vk -> {
                    keys.set(button, vk);
                    save();
                }));
    }

    private void save() {
        if (!Layouts.savePadKeys(activity, keys)) {
            Toast.makeText(activity, R.string.cant_save_keys, Toast.LENGTH_LONG).show();
        }
        for (Row row : rows.values()) row.update();
    }

    @Override
    public void onPress(int device, int button, int vk) {
        link.used();
        nameButtons(device);
        if (lit != null) lit.light(false);
        lit = addRow(button);
        lit.light(true);
        Row row = lit;
        // Once it has its place, if it's new
        row.post(() -> row.requestRectangleOnScreen(new Rect(0, 0, row.getWidth(), row.getHeight())));
    }

    @Override
    public void onKey(int vk, boolean down) {}

    /** Gives the buttons the names they have on this controller. */
    private void nameButtons(int device) {
        if (device == padId) return;
        padId = device;
        pad = input.pad(device);
        for (Row row : rows.values()) row.update();
    }

    // Keeping the radio awake

    private void setAwake(boolean on) {
        if (on && !PadLink.isAllowed(activity)) {
            awake.setChecked(false);
            show.accept(new AlertDialog.Builder(activity)
                    .setTitle(R.string.awake)
                    .setMessage(R.string.awake_text)
                    .setPositiveButton(R.string.turn_on,
                            (d, w) -> activity.requestPermissions(new String[] {PadLink.PERMISSION}, REQUEST_PERMISSION))
                    .setNegativeButton(R.string.cancel, null)
                    .create());
            return;
        }
        // Turning it on above and then off again changes nothing
        if (on == PadLink.isOn(activity)) return;
        PadLink.setOn(activity, on);
        if (on) link.start();
        else link.stop();
        showState();
    }

    /** The player answered Android's question for the permission. */
    void onPermission() {
        if (PadLink.isAllowed(activity)) {
            awake.setChecked(true);
        } else if (!activity.shouldShowRequestPermissionRationale(PadLink.PERMISSION)) {
            // Android doesn't ask again after a second "no"
            Intent settings = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", activity.getPackageName(), null));
            show.accept(new AlertDialog.Builder(activity)
                    .setMessage(R.string.awake_needs_permission)
                    .setPositiveButton(R.string.open_settings, (d, w) -> activity.startActivity(settings))
                    .setNegativeButton(R.string.close, null)
                    .create());
        }
    }

    /**
     * What else makes presses late, and only the player can turn off: Google's search for new earphones and the like,
     * which takes the radio for itself again and again.
     */
    private void explainSearches() {
        show.accept(new AlertDialog.Builder(activity)
                .setTitle(R.string.searches_title)
                .setMessage(R.string.searches_text)
                .setPositiveButton(R.string.open_settings,
                        (d, w) -> activity.startActivity(new Intent(Settings.ACTION_SETTINGS)))
                .setNegativeButton(R.string.close, null)
                .create());
    }

    // What's connected, and how it goes

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            List<String> names = new ArrayList<>();
            List<InputDevice> pads = PadInput.connected();
            boolean gone = true;
            for (InputDevice device : pads) {
                names.add(device.getName());
                if (device.getId() == padId) gone = false;
            }
            connected.setText(names.isEmpty() ? activity.getString(R.string.pad_not_connected) : activity.getString(
                    R.string.pad_connected, String.join(activity.getString(R.string.list_separator), names)));
            if (gone && !pads.isEmpty()) nameButtons(pads.get(0).getId());
            showState();
            handler.postDelayed(this, 500);
        }
    };

    private void showState() {
        awakeState.setText(stateText());
        awakeState.setClickable(link.state() == PadLink.State.WORKING);
    }

    /** One of {@code R.string} */
    private int stateText() {
        if (!PadLink.isOn(activity)) return R.string.awake_off;
        if (!PadLink.isAllowed(activity)) return R.string.awake_no_permission;
        switch (link.state()) {
            case WORKING: return R.string.awake_working;
            case TRYING: return R.string.awake_trying;
            case FAILED: return R.string.awake_failed;
            default: return R.string.awake_idle;
        }
    }

    private TextView text(int size) {
        TextView view = new TextView(activity);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        return view;
    }

    private int dp(float value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
