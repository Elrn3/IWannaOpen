package io.github.elrn3.iwannaopen;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.hardware.input.InputManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextClock;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.IntConsumer;

/**
 * Plays one game. Runs in its own process (":game"), which ends when the game ends, so every game starts with a
 * fresh emulator.
 *
 * <p>"Back" (with gesture navigation, a swipe from the left or right edge) only shows a hint the first time, so a
 * swipe by accident doesn't interrupt the game. A second one soon after opens the menu, which pauses the game and
 * leads to the button editor and to quitting.
 */
public final class GameActivity extends Activity
        implements SurfaceHolder.Callback, ControllerView.Listener, PadHold.Listener {
    static final String EXTRA_EXE = "exe";
    /** The name of the game's folder, which the game's own button layout is saved under */
    static final String EXTRA_GAME_ID = "game_id";
    /** When the game had been unpacked, in milliseconds, if that's known (see {@link GameNotes#unpacked}) */
    static final String EXTRA_UNPACKED = "unpacked";
    /** The paths of files that are saves even if they're older than that, one on each line */
    static final String EXTRA_KNOWN_SAVES = "known_saves";

    /** How soon a second "back" has to follow the first to open the menu */
    private static final long BACK_AGAIN_MS = 2000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideHintLater = this::hideHint;
    private ControllerView controller;
    private TextView hint;
    private LinearLayout editBar;
    /** The bar shown while zooming into the game's picture, and the layer above the buttons that takes the touches then */
    private LinearLayout zoomBar;
    private View zoomLayer;
    /** The zoom when zooming started, to go back to if it's cancelled */
    private float[] zoomBefore;
    private TextClock clock;
    private Button scopeButton;
    private String gameId;
    private SurfaceView surface;
    private boolean resumed, menuOpen, editing, zooming, choosingClock, choosingKey, choosingPadKeys, writingMemo;
    private boolean quitting, saveForAll;
    private long lastBack;
    /** The game's pop-up box on the screen, if any */
    private AlertDialog gameDialog;
    /** Keys of a keyboard held down in the game (as Windows virtual-key codes) */
    private final Set<Integer> heldKeys = new HashSet<>();
    /** Game controllers: what's held down on them, what they send, and what keeps them from sending it late */
    private PadHold padHold;
    private PadInput padInput;
    private PadLink padLink;
    private PadScreen padScreen;
    /** Buttons without a key that the player was told about */
    private final Set<Integer> keylessButtons = new HashSet<>();
    /** The list of every key, opened by the key list's button ({@link Keys#KEY_PANEL}), and its keys */
    private KeyPicker.Box keyPanel;
    private CheckBox keepOpen;
    /** Shown for a moment after a bug report was saved, to write a note about it */
    private LinearLayout reportBar;
    private File lastReport;
    /** The game as it was on the screen when a bug report was asked for, and until when to wait for that picture */
    private Bitmap windowPicture;
    private long windowPictureBy;
    private final Runnable hideReportBarLater = () -> reportBar.setVisibility(View.GONE);
    /** The latest tap of each key (see tapKey), so an earlier tap's let-go doesn't end it early */
    private final Map<Integer, Integer> lastTap = new HashMap<>();
    private int taps;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                // Nothing is typed into this window (dialogs have their own). Otherwise all that a keyboard or a
                // controller sends goes to the on-screen keyboard's app first, which takes time.
                | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        gameId = getIntent().getStringExtra(EXTRA_GAME_ID);
        padHold = new PadHold(Layouts.padKeys(this), this);
        padInput = new PadInput(padHold, () -> controller.comeBack());
        padLink = new PadLink(this);
        getSystemService(InputManager.class).registerInputDeviceListener(padInput, handler);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        surface = new SurfaceView(this);
        surface.getHolder().addCallback(this);
        root.addView(surface, matchParent());
        controller = new ControllerView(this);
        controller.setListener(this);
        controller.setButtons(Layouts.load(this, gameId));
        root.addView(controller, matchParent());
        keyPanel = makeKeyPanel();
        root.addView(keyPanel, bottomCentre(dp(8)));
        hint = makeHint();
        root.addView(hint, topCentre(dp(24)));
        editBar = makeEditBar();
        root.addView(editBar, topCentre(dp(8)));
        reportBar = makeReportBar();
        root.addView(reportBar, topCentre(dp(8)));
        zoomLayer = new ZoomLayer(this);
        zoomLayer.setVisibility(View.GONE);
        root.addView(zoomLayer, matchParent());
        zoomBar = makeZoomBar();
        root.addView(zoomBar, bottomCentre(dp(12)));
        clock = makeClock();
        root.addView(clock, clockPlace(settings().getInt("clock_place", 0)));
        clock.setVisibility(settings().getBoolean("clock", false) ? View.VISIBLE : View.GONE);
        loadZoom();
        setContentView(root);
        hideSystemBars();

        if (Build.VERSION.SDK_INT >= 33) {
            Api33.onBack(this, this::onBack);
        }

        String exe = getIntent().getStringExtra(EXTRA_EXE);
        if (exe == null
                || !NativeBridge.nativeStart(exe, getCacheDir().getAbsolutePath(), Folders.registry(this).getAbsolutePath(),
                        Folders.reports(this).getAbsolutePath(), gameId, Reports.about(this),
                        getIntent().getLongExtra(EXTRA_UNPACKED, 0), getIntent().getStringExtra(EXTRA_KNOWN_SAVES),
                        Locale.getDefault().toLanguageTag())) {
            finish();
            return;
        }
        handler.postDelayed(statusCheck, 500);
    }

    /** Watches for the game to end, and then closes this screen (showing the error, if there was one). */
    private final Runnable statusCheck = new Runnable() {
        @Override
        public void run() {
            int status = NativeBridge.nativeGetStatus();
            if (status == NativeBridge.RUNNING) {
                checkGameDialog();
                checkReport();
                handler.postDelayed(this, 100);
            } else if (status == NativeBridge.ENDED) {
                String next = NativeBridge.nativeTakeNextGame();
                if (next != null) {
                    // The game started another game to take over from it: the game list starts that one once this
                    // process is gone
                    Intent intent = new Intent(GameActivity.this, LauncherActivity.class);
                    intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    intent.putExtra(LauncherActivity.EXTRA_NEXT_EXE, next);
                    startActivity(intent);
                }
                finish();
            } else {
                showFailure();
            }
        }
    };

    /** The game stopped with an error, for which a bug report was saved, if it got as far as running. */
    private void showFailure() {
        String saved = NativeBridge.nativeTakeReport();
        String message = NativeBridge.nativeGetMessage();
        boolean ran = saved != null && !saved.startsWith("!");
        if (ran) {
            lastReport = new File(saved);
            Reports.addFromApp(this, lastReport, null);
            message += "\n\n" + getString(R.string.report_was_saved);
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(ran ? R.string.game_stopped : R.string.cant_run_game)
                .setMessage(message)
                .setPositiveButton(R.string.close, (d, w) -> finish())
                .setOnCancelListener(d -> finish());
        if (lastReport != null) builder.setNeutralButton(R.string.write_note, (d, w) -> writeMemo(this::finish));
        builder.show();
    }

    // The game's pop-up boxes (show_message, get_string and the like), which the game waits on

    /** Shows the box the game is waiting on, if there's one and nothing else is in the way. */
    private void checkGameDialog() {
        if (gameDialog != null || !resumed || inMenus() || quitting) return;
        String request = NativeBridge.nativeGetDialog();
        if (request == null) return;
        String[] fields = request.split("\0", -1);
        if (fields.length != 7) return;
        showGameDialog(Long.parseLong(fields[0]), fields[1], fields[2],
                new String[] {fields[3], fields[4], fields[5]}, fields[6]);
    }

    private void showGameDialog(long id, String kind, String text, String[] labels, String defaultText) {
        hideHint();
        lastBack = 0;
        // The box takes the touches and keys, so let go of whatever is held, as no release would reach the game
        releaseKeys();

        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        // Views in the box take its style
        Context style = builder.getContext();
        boolean input = kind.equals("text") || kind.equals("number");
        EditText field = input ? makeField(style, kind.equals("number"), defaultText) : null;
        boolean[] answered = {false};
        IntConsumer answer = button -> {
            if (answered[0]) return;
            answered[0] = true;
            String typed = field != null && button != 0 ? field.getText().toString() : defaultText;
            NativeBridge.nativeAnswerDialog(id, button, typed);
        };

        if (!text.isEmpty() && !input) builder.setMessage(text);
        Button cancelInput = null, okInput = null;
        boolean anyButton = true;
        if (kind.equals("message_box")) {
            for (int i = 0; i < 3; i++) labels[i] = windowsButton(labels[i]);
        }
        switch (kind) {
            case "question":
                builder.setPositiveButton(R.string.yes, (d, w) -> answer.accept(1));
                builder.setNegativeButton(R.string.no, (d, w) -> answer.accept(2));
                break;
            case "message_box":
            case "buttons": {
                // In the game's order from left to right: Android puts the positive button at the right, the negative
                // one left of it and the neutral one at the far left
                List<Integer> shown = new ArrayList<>();
                for (int i = 0; i < 3; i++) {
                    if (!labels[i].isEmpty()) shown.add(i + 1);
                }
                int count = shown.size();
                anyButton = count > 0;
                if (count >= 1) {
                    int button = shown.get(count - 1);
                    builder.setPositiveButton(labels[button - 1], (d, w) -> answer.accept(button));
                }
                if (count >= 2) {
                    int button = shown.get(count - 2);
                    builder.setNegativeButton(labels[button - 1], (d, w) -> answer.accept(button));
                }
                if (count >= 3) {
                    int button = shown.get(0);
                    builder.setNeutralButton(labels[button - 1], (d, w) -> answer.accept(button));
                }
                break;
            }
            case "text":
            case "number":
                cancelInput = InputBox.button(style, R.string.cancel);
                okInput = InputBox.button(style, R.string.ok);
                builder.setView(InputBox.contents(style, text, field, cancelInput, okInput));
                break;
            default:
                builder.setPositiveButton(R.string.ok, (d, w) -> answer.accept(1));
        }
        // "Back" closes it like Esc does in GM8; a tap beside it only does if there's no button
        AlertDialog dialog = builder.setCancelable(true).create();
        dialog.setCanceledOnTouchOutside(!anyButton);
        dialog.setOnDismissListener(d -> {
            answer.accept(0); // unless a button already answered
            gameDialog = null;
            hideSystemBars();
        });
        if (field != null) {
            cancelInput.setOnClickListener(v -> dialog.cancel());
            okInput.setOnClickListener(v -> {
                answer.accept(1);
                dialog.dismiss();
            });
            field.setOnEditorActionListener((v, action, event) -> {
                boolean enter = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER;
                if (action != EditorInfo.IME_ACTION_DONE && !enter) return false;
                if (event == null || event.getAction() == KeyEvent.ACTION_UP) {
                    answer.accept(1);
                    dialog.dismiss();
                }
                return true;
            });
            InputBox.openKeyboardWith(dialog);
            field.requestFocus();
        }
        gameDialog = dialog;
        showDialog(dialog);
    }

    /** What the button with this number says in Windows' own message boxes (IDOK and so on), or "" for no button */
    private String windowsButton(String number) {
        switch (number) {
            case "1": return getString(R.string.ok);
            case "2": return getString(R.string.cancel);
            case "3": return getString(R.string.windows_abort);
            case "4": return getString(R.string.windows_retry);
            case "5": return getString(R.string.windows_ignore);
            case "6": return getString(R.string.yes);
            case "7": return getString(R.string.no);
            case "10": return getString(R.string.windows_try_again);
            case "11": return getString(R.string.windows_continue);
            default: return number;
        }
    }

    private static EditText makeField(Context context, boolean number, String text) {
        EditText field = new EditText(context);
        field.setInputType(number
                ? InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED | InputType.TYPE_NUMBER_FLAG_DECIMAL
                // Typed as is: no suggestions, and no capital letter put first (games compare passwords exactly)
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setSingleLine(true);
        // Keyboards are asked to start with letters and digits rather than Japanese, as games' passwords are mostly those
        // (Gboard's 12-key layout doesn't, but its number and letter modes type them half-width).
        field.setImeOptions(InputBox.IME_OPTIONS | EditorInfo.IME_FLAG_FORCE_ASCII);
        field.setText(text);
        // Selected, so typing replaces it, as in GM8
        field.selectAll();
        return field;
    }

    /** Lets go of the touch buttons and keys held down in the game. */
    private void releaseKeys() {
        controller.releaseAll();
        padHold.releaseAll();
        for (int vk : heldKeys) NativeBridge.nativeKey(vk, false);
        heldKeys.clear();
    }

    // Back and the menu

    private void onBack() {
        if (quitting || menuOpen) return;
        if (editing) {
            finishEditing(true);
            return;
        }
        if (zooming) {
            finishZooming(true);
            return;
        }
        if (keyPanel.getVisibility() == View.VISIBLE) {
            closeKeyPanel();
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (lastBack != 0 && now - lastBack <= BACK_AGAIN_MS) {
            lastBack = 0;
            hideHint();
            openMenu();
        } else {
            lastBack = now;
            showHint(R.string.back_again, BACK_AGAIN_MS);
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        // Only called before Android 13; newer versions use the callback registered in onCreate
        onBack();
    }

    private void openMenu() {
        menuOpen = true;
        updatePaused();
        Map<String, Runnable> items = new LinkedHashMap<>();
        items.put(getString(R.string.back_to_game), () -> {});
        items.put(getString(R.string.press_key), this::pressKey);
        items.put(getString(R.string.edit_buttons), this::startEditing);
        items.put(getString(R.string.controller), this::choosePadKeys);
        items.put(getString(R.string.zoom), this::startZooming);
        items.put(getString(R.string.clock), this::chooseClock);
        // Saved as the game goes on, so a moment later
        items.put(getString(R.string.save_report), () -> handler.postDelayed(this::saveReport, 50));
        items.put(getString(R.string.quit_game), this::quit);
        String[] names = items.keySet().toArray(new String[0]);
        // In two columns, as a phone on its side has no room for all of them below each other
        GridView grid = new GridView(this);
        grid.setNumColumns(2);
        grid.setPadding(dp(8), 0, dp(8), dp(8));
        grid.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, names));
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.paused)
                .setView(grid)
                .setOnDismissListener(d -> {
                    menuOpen = false;
                    updatePaused();
                    hideSystemBars();
                })
                .create();
        grid.setOnItemClickListener((parent, view, which, id) -> {
            dialog.dismiss();
            items.get(names[which]).run();
        });
        showDialog(dialog);
    }

    private void quit() {
        if (quitting) return;
        quitting = true;
        // Let the game close itself (it may run "game end" code), but don't wait forever
        NativeBridge.nativeQuit();
        handler.postDelayed(this::finish, 3000);
    }

    private void showHint(int text, long millis) {
        showHint(getString(text), millis);
    }

    private void showHint(String text, long millis) {
        hint.setText(text);
        hint.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideHintLater);
        handler.postDelayed(hideHintLater, millis);
    }

    private void hideHint() {
        handler.removeCallbacks(hideHintLater);
        hint.setVisibility(View.GONE);
    }

    // Bug reports (see Reports)

    /**
     * Saves a bug report: what the game looks and sounds like, everything it did, and what the player did since it
     * started, so that the same can be played back later. The game goes on meanwhile.
     */
    private void saveReport() {
        if (quitting) return;
        reportBar.setVisibility(View.GONE);
        NativeBridge.nativeSaveReport();
        copyWindow();
        showHint(R.string.saving_report, 10000);
    }

    /** Takes a picture of the game as it's on the screen, for the report that's being saved (see checkReport). */
    private void copyWindow() {
        windowPicture = null;
        windowPictureBy = 0;
        if (surface.getWidth() <= 0 || surface.getHeight() <= 0) return;
        try {
            Bitmap picture = Bitmap.createBitmap(surface.getWidth(), surface.getHeight(), Bitmap.Config.ARGB_8888);
            windowPictureBy = SystemClock.uptimeMillis() + 1000;
            PixelCopy.request(surface, picture, result -> {
                if (result == PixelCopy.SUCCESS) windowPicture = picture;
                windowPictureBy = 0;
            }, handler);
        } catch (IllegalArgumentException | OutOfMemoryError e) {
            // The game has nothing on the screen at the moment
            windowPictureBy = 0;
        }
    }

    /** Says so once a report has been saved, and offers to write a note about it. */
    private void checkReport() {
        if (SystemClock.uptimeMillis() < windowPictureBy) return;
        String saved = NativeBridge.nativeTakeReport();
        if (saved == null) return;
        if (saved.startsWith("!")) {
            showHint(getString(R.string.cant_save_report, saved.substring(1)), 5000);
            return;
        }
        lastReport = new File(saved);
        Reports.addFromApp(this, lastReport, windowPicture);
        windowPicture = null;
        hideHint();
        reportBar.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideReportBarLater);
        handler.postDelayed(hideReportBarLater, 8000);
    }

    private LinearLayout makeReportBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(14), dp(2), dp(6), dp(2));
        bar.setBackground(panel());
        TextView text = new TextView(this);
        text.setText(R.string.report_saved);
        text.setTextColor(Color.WHITE);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        text.setPadding(0, 0, dp(8), 0);
        bar.addView(text);
        bar.addView(barButton(R.string.write_note, v -> writeMemo(null)));
        bar.addView(barButton(R.string.close, v -> reportBar.setVisibility(View.GONE)));
        bar.setVisibility(View.GONE);
        return bar;
    }

    /** Lets the player write what went wrong into the last report. The game stays paused meanwhile. */
    private void writeMemo(Runnable then) {
        File report = lastReport;
        if (report == null || quitting) return;
        writingMemo = true;
        updatePaused();
        reportBar.setVisibility(View.GONE);
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        Context style = builder.getContext();
        EditText field = new EditText(style);
        field.setInputType(InputType.TYPE_CLASS_TEXT);
        field.setSingleLine(true);
        field.setImeOptions(InputBox.IME_OPTIONS);
        field.setHint(R.string.note_example);
        field.setText(Reports.memo(report));
        Button cancel = InputBox.button(style, R.string.cancel), ok = InputBox.button(style, R.string.save);
        AlertDialog dialog = builder
                .setView(InputBox.contents(style, getString(R.string.note_title), field, cancel, ok)).create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnDismissListener(d -> {
            writingMemo = false;
            updatePaused();
            hideSystemBars();
            if (then != null) then.run();
        });
        Runnable save = () -> {
            boolean saved = Reports.setMemo(report, field.getText().toString());
            dialog.dismiss();
            showHint(saved ? R.string.note_saved : R.string.cant_save_note, 2000);
        };
        cancel.setOnClickListener(v -> dialog.cancel());
        ok.setOnClickListener(v -> save.run());
        field.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            save.run();
            return true;
        });
        InputBox.openKeyboardWith(dialog);
        field.requestFocus();
        showDialog(dialog);
    }

    // Zoom and clock

    /**
     * Settings for all games. They're this screen's; the game list only copies them from or to another device, never
     * while this is open. As that's in a different process, which keeps what it read before, they're read again there.
     */
    @SuppressWarnings("deprecation") // MODE_MULTI_PROCESS: enough for that
    static SharedPreferences settings(Context context) {
        return context.getSharedPreferences("settings", MODE_PRIVATE | MODE_MULTI_PROCESS);
    }

    private SharedPreferences settings() {
        return settings(this);
    }

    /** Where the clock can go, after "not shown" (the corners and the top's middle, so it can keep clear of buttons) */
    private static final int[] CLOCK_PLACES = {R.string.clock_hidden, R.string.top_right, R.string.top_left,
            R.string.top_centre, R.string.bottom_right, R.string.bottom_left};

    /** Shows or hides the clock and picks its place. The game stays paused meanwhile. */
    private void chooseClock() {
        choosingClock = true;
        updatePaused();
        int current = clock.getVisibility() == View.VISIBLE ? 1 + settings().getInt("clock_place", 0) : 0;
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.clock)
                .setSingleChoiceItems(Language.texts(this, CLOCK_PLACES), current, (d, which) -> {
                    d.dismiss();
                    boolean shown = which > 0;
                    SharedPreferences.Editor edit = settings().edit().putBoolean("clock", shown);
                    if (shown) {
                        edit.putInt("clock_place", which - 1);
                        clock.setLayoutParams(clockPlace(which - 1));
                    }
                    edit.apply();
                    clock.setVisibility(shown ? View.VISIBLE : View.GONE);
                })
                .setOnDismissListener(d -> {
                    choosingClock = false;
                    updatePaused();
                    hideSystemBars();
                })
                .create();
        showDialog(dialog);
    }

    /** Where the clock goes on the screen, for a place in {@link #CLOCK_PLACES} after the first */
    private FrameLayout.LayoutParams clockPlace(int place) {
        int gravity;
        switch (place) {
            case 1: gravity = Gravity.TOP | Gravity.START; break;
            case 2: gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL; break;
            case 3: gravity = Gravity.BOTTOM | Gravity.END; break;
            case 4: gravity = Gravity.BOTTOM | Gravity.START; break;
            default: gravity = Gravity.TOP | Gravity.END;
        }
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, gravity);
        int margin = dp(6);
        params.setMargins(margin, margin, margin, margin);
        return params;
    }

    /** Zooms the picture as it was when this game was last played (before it starts, so the game shows that way) */
    private void loadZoom() {
        float[] zoom = Layouts.loadZoom(this, gameId);
        if (zoom != null) NativeBridge.nativeSetZoom(zoom[0], zoom[1], zoom[2]);
    }

    private void startZooming() {
        zooming = true;
        zoomBefore = NativeBridge.nativeGetZoom();
        zoomLayer.setVisibility(View.VISIBLE);
        zoomBar.setVisibility(View.VISIBLE);
        updatePaused();
        showHint(R.string.zoom_hint, 4000);
    }

    private void finishZooming(boolean save) {
        if (!zooming) return;
        if (save) {
            Layouts.saveZoom(this, gameId, NativeBridge.nativeGetZoom());
        } else if (zoomBefore != null) {
            NativeBridge.nativeSetZoom(zoomBefore[0], zoomBefore[1], zoomBefore[2]);
        }
        zooming = false;
        zoomLayer.setVisibility(View.GONE);
        zoomBar.setVisibility(View.GONE);
        hideHint();
        updatePaused();
        hideSystemBars();
    }

    /**
     * Takes the touches while zooming: one finger moves the game's picture, two pinch it bigger or smaller (and move
     * it as they go). The picture itself is placed by the native side, which keeps it covering the screen's game area.
     */
    private static final class ZoomLayer extends View {
        private float lastX, lastY, lastSpan;
        private int lastCount;
        private boolean tracking;

        ZoomLayer(Context context) {
            super(context);
        }

        @Override
        @SuppressWarnings("ClickableViewAccessibility")
        public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            // A finger that's being lifted no longer counts
            int lifted = action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP ? event.getActionIndex() : -1;
            float sumX = 0, sumY = 0;
            int count = 0;
            for (int i = 0; i < event.getPointerCount(); i++) {
                if (i == lifted) continue;
                sumX += event.getX(i);
                sumY += event.getY(i);
                count++;
            }
            if (count == 0 || action == MotionEvent.ACTION_CANCEL) {
                tracking = false;
                return true;
            }
            float x = sumX / count, y = sumY / count;
            float span = 0;
            for (int i = 0; i < event.getPointerCount(); i++) {
                if (i == lifted) continue;
                span += (float) Math.hypot(event.getX(i) - x, event.getY(i) - y);
            }
            span /= count;
            if (action == MotionEvent.ACTION_MOVE && tracking) {
                float factor = count >= 2 && lastCount == count && lastSpan > 0 ? span / lastSpan : 1f;
                NativeBridge.nativeZoom(factor, lastX, lastY, x - lastX, y - lastY);
            }
            lastX = x;
            lastY = y;
            lastSpan = span;
            lastCount = count;
            tracking = true;
            return true;
        }
    }

    // Button editor

    private void startEditing() {
        editing = true;
        // Changes are for all games, unless this game already has a layout of its own
        saveForAll = !Layouts.hasOwn(this, gameId);
        updateScopeButton();
        controller.setEditing(true);
        editBar.setVisibility(View.VISIBLE);
        updatePaused();
    }

    private void finishEditing(boolean save) {
        if (!editing) return;
        if (save) {
            boolean forAll = saveForAll || gameId == null;
            boolean saved;
            if (forAll && controller.isBuiltIn()) {
                // Nothing is saved, so that the built-in layout is used, which fits any screen
                Layouts.resetForAll(this, gameId);
                saved = true;
            } else if (forAll) {
                saved = Layouts.saveForAll(this, gameId, controller.buttons());
            } else {
                saved = Layouts.saveForGame(this, gameId, controller.buttons());
            }
            if (!saved) showHint(R.string.cant_save_layout, 3000);
        } else {
            controller.setButtons(Layouts.load(this, gameId));
        }
        editing = false;
        controller.setEditing(false);
        editBar.setVisibility(View.GONE);
        updatePaused();
        hideSystemBars();
    }

    private void updateScopeButton() {
        scopeButton.setText(saveForAll || gameId == null ? R.string.for_all_games : R.string.for_this_game);
    }

    /** A button was tapped in the editor: its key, size, or removing it. */
    @Override
    public void onEditButton(ControllerView.TouchButton button) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        Button key = new Button(this);
        key.setAllCaps(false);
        key.setText(keyText(button.vk));
        box.addView(key);
        TextView sizeLabel = new TextView(this);
        sizeLabel.setText(R.string.size);
        sizeLabel.setPadding(0, dp(16), 0, dp(4));
        box.addView(sizeLabel);
        SeekBar size = new SeekBar(this);
        float min = ControllerView.MIN_SIZE, max = ControllerView.MAX_SIZE;
        size.setMax(100);
        size.setProgress(Math.round((button.size - min) / (max - min) * 100));
        size.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) controller.setSize(button, min + (max - min) * progress / 100f);
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {}

            @Override
            public void onStopTrackingTouch(SeekBar bar) {}
        });
        box.addView(size);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.button_settings)
                .setView(box)
                .setPositiveButton(R.string.ok, null)
                .setNegativeButton(R.string.remove_button, (d, w) -> controller.removeButton(button))
                .create();
        key.setOnClickListener(v -> pickKey(R.string.pick_key, true, vk -> {
            controller.setKey(button, vk);
            key.setText(keyText(vk));
        }));
        showDialog(dialog);
        Window window = dialog.getWindow();
        if (window != null) {
            // Beside the button rather than over it, and without dimming, so its new size can be seen
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams attrs = window.getAttributes();
            boolean buttonOnLeft = button.px < controller.getWidth() / 2f;
            attrs.gravity = (buttonOnLeft ? Gravity.RIGHT : Gravity.LEFT) | Gravity.CENTER_VERTICAL;
            attrs.width = Math.min(controller.getWidth() / 2 - dp(24), dp(460));
            attrs.x = dp(24);
            window.setAttributes(attrs);
        }
    }

    private String keyText(int vk) {
        return getString(R.string.key_is, vk == Keys.KEY_PANEL ? getString(R.string.open_key_list)
                : vk == Keys.REPORT ? getString(R.string.save_report) : Keys.name(vk));
    }

    /** Lets the player pick a key, and with {@code withApps} the app's own buttons too. Returns the dialog, which is showing. */
    private AlertDialog pickKey(int title, boolean withApps, IntConsumer chosen) {
        AlertDialog dialog = KeyPicker.dialog(this, getString(title), withApps, null, chosen);
        showDialog(dialog);
        return dialog;
    }

    // Pressing a key that has no button

    /**
     * How long a key picked from a list of keys stays down. Games look at the keys once a frame (every 20 to 33 ms), so
     * this is long enough for one that wants the key held, and short enough to count as one press.
     */
    private static final long KEY_TAP_MS = 150;

    /**
     * From the menu: presses a key once, for keys a game needs too rarely to be worth a button (F2 to start again,
     * Enter for the options). The game stays paused while the list is up and gets the key when it goes on.
     */
    private void pressKey() {
        choosingKey = true;
        updatePaused();
        int[] picked = {0};
        AlertDialog dialog = pickKey(R.string.press_key, false, vk -> picked[0] = vk);
        dialog.setOnDismissListener(d -> {
            choosingKey = false;
            updatePaused();
            hideSystemBars();
            // A moment for the game to go on first, so the press doesn't arrive while it's still paused
            if (picked[0] != 0) handler.postDelayed(() -> tapKey(picked[0]), 50);
        });
    }

    private void tapKey(int vk) {
        if (quitting || inMenus()) return;
        if (heldKeys.contains(vk)) {
            // Still down from the last tap: let go now, and press again once the game has seen that, so each tap is
            // a press of its own
            heldKeys.remove(vk);
            NativeBridge.nativeKey(vk, false);
            handler.postDelayed(() -> tapKey(vk), 70);
            return;
        }
        int tap = ++taps;
        lastTap.put(vk, tap);
        // Kept with the held keys, so it's let go of if the game pauses meanwhile
        heldKeys.add(vk);
        NativeBridge.nativeKey(vk, true);
        handler.postDelayed(() -> {
            Integer last = lastTap.get(vk);
            if (last != null && last == tap && heldKeys.remove(vk)) NativeBridge.nativeKey(vk, false);
        }, KEY_TAP_MS);
        showHint(getString(R.string.key_pressed, Keys.name(vk)), 1500);
    }

    // The key list's panel

    /**
     * The button for the list of every key was pressed. The list opens over the game, which goes on meanwhile, so a
     * key can be pressed without stopping (twice in a row, or a word into a game that asks for one).
     */
    private void onKeyPanelButton() {
        if (keyPanel.getVisibility() == View.VISIBLE) closeKeyPanel();
        else openKeyPanel();
    }

    @Override
    public void onAppButton(int vk) {
        if (vk == Keys.REPORT) saveReport();
        else onKeyPanelButton();
    }

    private void openKeyPanel() {
        if (quitting || inMenus()) return;
        View root = (View) keyPanel.getParent();
        int w = root.getWidth(), h = root.getHeight();
        if (w <= 0 || h <= 0) return;
        // In the middle of the bottom, which the built-in layout keeps clear (the arrows are left, Jump and Shot right)
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) keyPanel.getLayoutParams();
        params.width = Math.min(w - dp(16), Math.max(dp(320), Math.min(dp(620), Math.round(w * 0.56f))));
        keyPanel.setLayoutParams(params);
        keyPanel.maxHeight = Math.round(h * 0.72f);
        keyPanel.setVisibility(View.VISIBLE);
    }

    private void closeKeyPanel() {
        if (keyPanel != null) keyPanel.setVisibility(View.GONE);
    }

    private KeyPicker.Box makeKeyPanel() {
        KeyPicker.Box view = new KeyPicker.Box(this);
        view.setPadding(dp(10), dp(2), dp(10), dp(10));
        view.setBackground(panel());
        // Touches between the keys stay here, rather than pressing the buttons underneath
        view.setClickable(true);
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText(R.string.press_key);
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        title.setPadding(dp(6), 0, dp(6), 0);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        keepOpen = new CheckBox(this);
        keepOpen.setText(R.string.keep_open);
        keepOpen.setTextColor(Color.WHITE);
        keepOpen.setChecked(settings().getBoolean("key_panel_keep_open", false));
        keepOpen.setOnCheckedChangeListener(
                (box, checked) -> settings().edit().putBoolean("key_panel_keep_open", checked).apply());
        header.addView(keepOpen);
        header.addView(barButton(R.string.bug_report, v -> {
            closeKeyPanel();
            saveReport();
        }));
        header.addView(barButton(R.string.close, v -> closeKeyPanel()));
        view.addView(header);
        GridView grid = KeyPicker.grid(this, false);
        grid.setOnItemClickListener((parent, cell, position, id) -> {
            tapKey((Integer) parent.getItemAtPosition(position));
            // Closed after one key, unless the player wants to press more
            if (!keepOpen.isChecked()) closeKeyPanel();
        });
        view.addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        view.setVisibility(View.GONE);
        return view;
    }

    // Views

    private TextView makeHint() {
        TextView view = new TextView(this);
        view.setTextColor(Color.WHITE);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        view.setPadding(dp(16), dp(8), dp(16), dp(8));
        view.setBackground(panel());
        view.setVisibility(View.GONE);
        return view;
    }

    private LinearLayout makeEditBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(6), dp(2), dp(6), dp(2));
        bar.setBackground(panel());
        bar.addView(barButton(R.string.add_button,
                v -> pickKey(R.string.key_for_new_button, true, controller::addButton)));
        bar.addView(barButton(R.string.built_in_layout, v -> controller.resetLayout()));
        scopeButton = barButton(R.string.for_all_games, v -> {
            saveForAll = !saveForAll;
            updateScopeButton();
        });
        bar.addView(scopeButton);
        bar.addView(barButton(R.string.cancel, v -> finishEditing(false)));
        bar.addView(barButton(R.string.done, v -> finishEditing(true)));
        bar.setVisibility(View.GONE);
        return bar;
    }

    private LinearLayout makeZoomBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(6), dp(2), dp(6), dp(2));
        bar.setBackground(panel());
        bar.addView(barButton(R.string.zoom_reset, v -> NativeBridge.nativeSetZoom(1f, 0.5f, 0.5f)));
        bar.addView(barButton(R.string.zoom_fill, v -> NativeBridge.nativeZoomFill()));
        bar.addView(barButton(R.string.cancel, v -> finishZooming(false)));
        bar.addView(barButton(R.string.done, v -> finishZooming(true)));
        bar.setVisibility(View.GONE);
        return bar;
    }

    /** The time, small in a corner, for games played full screen (which hides the phone's own clock) */
    private TextClock makeClock() {
        TextClock view = new TextClock(this);
        view.setFormat24Hour("H:mm");
        view.setFormat12Hour("h:mm");
        view.setTextColor(Color.argb(230, 255, 255, 255));
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        view.setPadding(dp(8), dp(2), dp(8), dp(2));
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.argb(110, 0, 0, 0));
        background.setCornerRadius(dp(10));
        view.setBackground(background);
        return view;
    }

    private Button barButton(int label, View.OnClickListener onClick) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setOnClickListener(onClick);
        return button;
    }

    private GradientDrawable panel() {
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.argb(200, 20, 20, 20));
        background.setCornerRadius(dp(14));
        return background;
    }

    private static FrameLayout.LayoutParams matchParent() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private static FrameLayout.LayoutParams topCentre(int margin) {
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        params.topMargin = margin;
        return params;
    }

    private static FrameLayout.LayoutParams bottomCentre(int margin) {
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        params.bottomMargin = margin;
        return params;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    // Lifecycle

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        padLink.start();
        updatePaused();
        hideSystemBars();
    }

    @Override
    protected void onPause() {
        resumed = false;
        padLink.stop();
        updatePaused();
        super.onPause();
    }

    /** Whether something is open that the game waits for */
    private boolean inMenus() {
        return menuOpen || editing || zooming || choosingClock || choosingKey || choosingPadKeys || writingMemo;
    }

    private void updatePaused() {
        boolean paused = !resumed || (!quitting && inMenus());
        if (paused) {
            releaseKeys();
            closeKeyPanel();
        }
        NativeBridge.nativeSetPaused(paused);
    }

    @Override
    protected void onDestroy() {
        if (gameDialog != null) gameDialog.dismiss();
        getSystemService(InputManager.class).unregisterInputDeviceListener(padInput);
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        if (isFinishing()) {
            // The emulator can't be restarted inside the same process, so end it with the game
            System.exit(0);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus) return;
        hideSystemBars();
        if (Build.VERSION.SDK_INT >= 30) Api30.hurryControllers(getWindow());
    }

    // System bars

    private void hideSystemBars() {
        hideSystemBars(getWindow(), true);
    }

    /**
     * Shows a dialog without bringing back the system bars, which a dialog taking focus otherwise does: it's shown
     * unfocusable first, told to hide the bars too, and only then allowed to take focus.
     */
    private static void showDialog(AlertDialog dialog) {
        Window window = dialog.getWindow();
        if (window == null) {
            dialog.show();
            return;
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        dialog.show();
        hideSystemBars(window, false);
        window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
    }

    @SuppressWarnings("deprecation")
    private static void hideSystemBars(Window window, boolean drawBehindBars) {
        if (Build.VERSION.SDK_INT >= 30) {
            Api30.hideSystemBars(window, drawBehindBars);
        } else {
            int flags = View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            if (drawBehindBars) {
                flags |= View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
            }
            window.getDecorView().setSystemUiVisibility(flags);
        }
    }

    // Physical keyboards and game controllers

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        // While editing and zooming, the game is paused, and these work the bar's buttons
        if (editing || zooming) return super.dispatchKeyEvent(event);
        if (padInput.onKey(event)) return true;
        int vk = KeyMap.toVirtualKey(event.getKeyCode());
        if (vk == 0) return super.dispatchKeyEvent(event);
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            controller.hideAway();
            heldKeys.add(vk);
            NativeBridge.nativeKey(vk, true);
        } else if (event.getAction() == KeyEvent.ACTION_UP) {
            heldKeys.remove(vk);
            NativeBridge.nativeKey(vk, false);
        }
        return true;
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (!editing && !zooming && padInput.onMotion(event)) return true;
        return super.dispatchGenericMotionEvent(event);
    }

    @Override
    public void onKey(int vk, boolean down) {
        NativeBridge.nativeKey(vk, down);
    }

    @Override
    public void onPress(int device, int button, int vk) {
        padLink.used();
        controller.hideAway();
        if (Keys.isApps(vk)) {
            onAppButton(vk);
        } else if (!settings().getBoolean("pad_told", false)) {
            settings().edit().putBoolean("pad_told", true).apply();
            showHint(R.string.pad_first_time, 6000);
        } else if (vk == 0 && keylessButtons.add(button)) {
            showHint(getString(R.string.pad_no_key, padInput.pad(device).name(button, this::getString)), 3000);
        }
    }

    /** Shows the controllers' buttons and their keys. The game stays paused meanwhile. */
    private void choosePadKeys() {
        choosingPadKeys = true;
        updatePaused();
        padScreen = new PadScreen(this, padLink, GameActivity::showDialog, () -> {
            padScreen = null;
            padHold.setKeys(Layouts.padKeys(this));
            choosingPadKeys = false;
            updatePaused();
            hideSystemBars();
        });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == PadScreen.REQUEST_PERMISSION && padScreen != null) padScreen.onPermission();
    }

    // Surface

    @Override
    public void surfaceCreated(SurfaceHolder holder) {}

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        NativeBridge.nativeSurfaceChanged(holder.getSurface(), width, height);
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        NativeBridge.nativeSurfaceDestroyed();
    }

    /** Kept in separate classes so older Android versions never load the newer APIs. */
    private static final class Api30 {
        /** Sticks and d-pads are heard at once, instead of when the screen is drawn next. */
        static void hurryControllers(Window window) {
            window.getDecorView().requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_JOYSTICK);
        }

        @SuppressWarnings("deprecation") // setDecorFitsSystemWindows: still needed before Android 15
        static void hideSystemBars(Window window, boolean drawBehindBars) {
            if (drawBehindBars) window.setDecorFitsSystemWindows(false);
            WindowInsetsController c = window.getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        }
    }

    private static final class Api33 {
        static void onBack(Activity activity, Runnable action) {
            OnBackInvokedCallback callback = action::run;
            activity.getOnBackInvokedDispatcher()
                    .registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
        }
    }
}
