package io.github.elrn3.iwannaopen;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import io.github.elrn3.iwannaopen.Games.Entry;

import java.io.File;
import java.io.IOException;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Lists the games in the app's folder (which {@link Games} finds), imports downloaded archives (ZIP, 7z, RAR) and starts
 * games. Moving saves to another device is in {@link TransferScreens}, and bug reports are in {@link ReportScreens}.
 */
public final class LauncherActivity extends Activity {
    /** (The others are in {@link ReportScreens} and {@link TransferScreens}) */
    private static final int REQUEST_ARCHIVE = 1;
    /** Set by GameActivity: the exe of a game that the game which just ended started to take over from it */
    static final String EXTRA_NEXT_EXE = "next_exe";
    /** How long to wait at most for the ended game's process to go away before starting the next game */
    private static final long NEXT_GAME_WAIT_MS = 5000;

    /** Looks through the games folder off the UI thread, one refresh at a time. */
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    /** Work done while no list was on the screen, whose rest needs one. UI thread only. */
    private static final List<Consumer<LauncherActivity>> WAITING = new ArrayList<>();
    /** The list on screen, if any, for {@link Work} to tell when it's done. UI thread only. */
    private static LauncherActivity visible;

    final TransferScreens transfers = new TransferScreens(this);
    private final ReportScreens reports = new ReportScreens(this);
    private final PadLink padLink = new PadLink(this);
    private PadScreen padScreen;
    private final Handler handler = new Handler(Looper.getMainLooper());
    /** Every game and folder found, in the order found */
    private final List<Entry> found = new ArrayList<>();
    /** What the list shows: those of {@link #found} with the chosen tag, sorted as chosen */
    private final List<Entry> entries = new ArrayList<>();
    private EntryAdapter adapter;
    private GameNotes notes;
    private TextView status;
    private Button importButton;
    private Button sortButton;
    private Button tagButton;

    /** Counts refreshes, so that only the latest one's result is shown. */
    private int refreshes;
    /** Whether a refresh has finished since the screen was made (until then the list is empty for that reason). */
    private boolean scanned;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        if (!isTaskRoot() && Intent.ACTION_MAIN.equals(intent.getAction())
                && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            // Some launchers start a new copy of this screen on top of a running game instead of
            // bringing the game back. Close it, which shows the game again; starting a second game
            // while one is running isn't possible anyway (one game per ":game" process).
            finish();
            return;
        }
        notes = new GameNotes(this);
        float density = getResources().getDisplayMetrics().density;
        int pad = (int) (16 * density);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.setFitsSystemWindows(true);

        importButton = new Button(this);
        importButton.setAllCaps(false);
        importButton.setOnClickListener(v -> onImportButton());
        root.addView(importButton, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        sortButton = new Button(this);
        sortButton.setSingleLine(true);
        sortButton.setEllipsize(TextUtils.TruncateAt.END);
        sortButton.setAllCaps(false);
        sortButton.setOnClickListener(v -> chooseSort());
        tagButton = new Button(this);
        tagButton.setSingleLine(true);
        tagButton.setEllipsize(TextUtils.TruncateAt.END);
        tagButton.setAllCaps(false);
        tagButton.setOnClickListener(v -> chooseFilter());
        Button more = new Button(this);
        more.setText("⋮");
        more.setContentDescription(getString(R.string.more_options));
        more.setMinWidth(0);
        more.setMinimumWidth(0);
        more.setOnClickListener(v -> showMore());
        bar.addView(sortButton, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(tagButton, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(more, new LinearLayout.LayoutParams(Math.round(52 * density), ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        status = new TextView(this);
        status.setPadding(pad / 2, pad / 2, pad / 2, pad / 2);
        status.setText(R.string.looking_for_games);
        root.addView(status);

        ListView list = new ListView(this);
        adapter = new EntryAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            Entry entry = entries.get(position);
            if (entry.packed) confirmUnpack(entry);
            else if (entry.exe != null) launch(entry.exe);
            else showNoGame(entry);
        });
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            showGameMenu(entries.get(position));
            return true;
        });
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        workChanged();
        if (Work.current == null) {
            // Left by a job that was cut short, as the app was closed during it
            File arriving = Folders.arriving(this);
            WORKER.execute(() -> Folders.delete(arriving));
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = this;
        if (padScreen != null) padLink.start();
        workChanged();
        refresh();
        List<Consumer<LauncherActivity>> waiting = new ArrayList<>(WAITING);
        WAITING.clear();
        for (Consumer<LauncherActivity> rest : waiting) rest.accept(this);
        String next = getIntent().getStringExtra(EXTRA_NEXT_EXE);
        if (next != null) {
            getIntent().removeExtra(EXTRA_NEXT_EXE);
            startNextGame(new File(next), SystemClock.uptimeMillis() + NEXT_GAME_WAIT_MS);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (visible == this) visible = null;
        padLink.stop();
        handler.removeCallbacks(progressTick);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (padScreen != null) padScreen.close();
        handler.removeCallbacksAndMessages(null);
    }

    /**
     * Starts a game that the game which just ended started to take over from it (as on Windows, where it starts by
     * itself), once the ended game's process is gone: every game needs a fresh process (see GameActivity).
     */
    private void startNextGame(File exe, long deadline) {
        if (isFinishing() || isDestroyed()) return;
        if (gameProcessRunning() && SystemClock.uptimeMillis() < deadline) {
            handler.postDelayed(() -> startNextGame(exe, deadline), 100);
            return;
        }
        if (exe.isFile()) launch(exe);
    }

    private boolean gameProcessRunning() {
        ActivityManager manager = getSystemService(ActivityManager.class);
        List<ActivityManager.RunningAppProcessInfo> processes = manager == null ? null : manager.getRunningAppProcesses();
        if (processes == null) return false;
        String name = getPackageName() + ":game";
        for (ActivityManager.RunningAppProcessInfo process : processes) {
            if (name.equals(process.processName)) return true;
        }
        return false;
    }

    // jobs that take a while (see Work)

    /** What's left to do on the UI thread once a job is done, or has failed. The list may not be on the screen then. */
    interface After<T> {
        void run(T result, Exception failure);
    }

    /** Starts a job on a thread of its own. Only when there's none: see {@link #isBusy}. */
    static <T> void start(Work work, Callable<T> job, After<T> after) {
        Work.current = work;
        if (visible != null) visible.workChanged();
        new Thread(() -> {
            T result = null;
            Exception failure = null;
            try {
                result = job.call();
            } catch (Exception e) {
                failure = e;
            } catch (LinkageError e) {
                // The native library didn't load
                failure = new IOException(e.toString());
            }
            T done = result;
            Exception problem = failure;
            new Handler(Looper.getMainLooper()).post(() -> {
                Work.current = null;
                if (visible != null) visible.workChanged();
                after.run(done, problem);
            });
        }, "work").start();
    }

    /** Whether a job is running, which is then said. */
    boolean isBusy() {
        if (Work.current == null) return false;
        Toast.makeText(this, getString(R.string.busy, Work.current.label), Toast.LENGTH_LONG).show();
        return true;
    }

    /** Does the rest of something with the list on the screen: at once if there is one, or as soon as there is. */
    static void whenVisible(Consumer<LauncherActivity> rest) {
        if (visible != null) rest.accept(visible);
        else WAITING.add(rest);
    }

    /** Tells the player why something didn't work, with the reason in {@code text}: Android cuts a Toast after two lines. */
    static void tellFailure(int text, Exception failure) {
        whenVisible(list -> new AlertDialog.Builder(list)
                .setMessage(list.getString(text, Problem.text(list, failure)))
                .setPositiveButton(R.string.close, null)
                .show());
    }

    /** Does something while the list doesn't look through the games folder. Not for the UI thread. */
    static <T> T whileNotScanning(Callable<T> job) throws Exception {
        try {
            return WORKER.submit(job).get();
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
        }
    }

    /** Every folder in the games folder, and the games in it that can be played. Not for the UI thread. */
    static List<Transfer.Installed> installed(Context context) throws Exception {
        File games = Folders.games(context);
        GameNotes notes = new GameNotes(context);
        float density = context.getResources().getDisplayMetrics().density;
        return installed(whileNotScanning(() -> Games.scan(games, density, notes, false)));
    }

    private static List<Transfer.Installed> installed(List<Entry> entries) {
        Map<File, List<String>> exes = new LinkedHashMap<>();
        for (Entry entry : entries) {
            List<String> own = exes.computeIfAbsent(entry.folder, folder -> new ArrayList<>());
            if (entry.isGame()) {
                own.add(entry.folder.toPath().relativize(entry.exe.toPath()).toString().replace(File.separatorChar, '/'));
            }
        }
        List<Transfer.Installed> installed = new ArrayList<>();
        exes.forEach((folder, own) -> installed.add(new Transfer.Installed(folder, own)));
        return installed;
    }


    /** The top-level folder (inside the games folder) that a game's exe belongs to. */
    private File gameFolder(File exe) {
        File dir = exe.getParentFile();
        File games = Folders.games(this);
        while (dir != null && dir.getParentFile() != null && !games.equals(dir.getParentFile())) {
            dir = dir.getParentFile();
        }
        return dir == null ? exe.getParentFile() : dir;
    }

    // game list

    private void refresh() {
        int refresh = ++refreshes;
        File games = Folders.games(this);
        float density = getResources().getDisplayMetrics().density;
        boolean sizes = GameNotes.bySize(notes.sort());
        GameNotes notes = this.notes;
        WORKER.execute(() -> {
            List<Entry> result = Games.scan(games, density, notes, sizes);
            runOnUiThread(() -> {
                if (refresh == refreshes && !isDestroyed()) show(result);
            });
        });
    }

    /** Looks through the games folder again after something in it has changed. */
    void gamesChanged() {
        Games.forgetSizes();
        refresh();
    }

    private void show(List<Entry> result) {
        scanned = true;
        found.clear();
        found.addAll(result);
        arrange();
    }

    /** Fills {@link #entries} from {@link #found}, keeping those with the chosen tag, sorted as chosen. */
    private void arrange() {
        String filter = notes.filter();
        if (filter != null && !filter.isEmpty() && !allTags().contains(filter)) {
            // No game has that tag any more
            filter = null;
            notes.setFilter(null);
        }
        entries.clear();
        for (Entry entry : found) {
            Set<String> tags = notes.tags(entry.folder.getName());
            if (filter == null || (filter.isEmpty() ? tags.isEmpty() : tags.contains(filter))) entries.add(entry);
        }
        Collator collator = Collator.getInstance(Language.locale(this));
        Comparator<Entry> byName = (a, b) -> {
            int c = compareNames(collator, a.title, b.title);
            return c != 0 ? c : compareNames(collator, a.folder.getName(), b.folder.getName());
        };
        Comparator<Entry> order;
        switch (notes.sort()) {
            case GameNotes.SORT_NEWEST:
                order = (a, b) -> Long.compare(b.added, a.added);
                break;
            case GameNotes.SORT_OLDEST:
                order = (a, b) -> Long.compare(a.added, b.added);
                break;
            case GameNotes.SORT_PLAYED:
                order = (a, b) -> Long.compare(notes.played(b.folder.getName()), notes.played(a.folder.getName()));
                break;
            case GameNotes.SORT_LARGEST:
                order = (a, b) -> Long.compare(b.size, a.size);
                break;
            case GameNotes.SORT_SMALLEST:
                order = (a, b) -> Long.compare(a.size, b.size);
                break;
            default:
                order = byName;
        }
        Collections.sort(entries, order == byName ? byName : order.thenComparing(byName));
        adapter.notifyDataSetChanged();
        updateButtons();
        if (Work.current != null) return;
        if (!scanned) status.setText(R.string.looking_for_games);
        else if (found.isEmpty()) status.setText(R.string.no_games);
        else if (!entries.isEmpty()) status.setText(R.string.list_hint);
        else if (filter.isEmpty()) status.setText(R.string.no_untagged_games);
        else status.setText(getString(R.string.no_tagged_games, filter));
    }

    /** Shows what goes with the job that's running, or that there's none any more. */
    private void workChanged() {
        // Not made if this screen is about to close (see onCreate)
        if (importButton == null) return;
        if (Work.current != null) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            progressTick.run();
            updateButtons();
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            arrange();
        }
    }

    private void updateButtons() {
        Work work = Work.current;
        if (work == null) importButton.setText(R.string.add_game);
        else if (work.stopping) importButton.setText(R.string.stopping);
        else if (work.stopLabel != null) importButton.setText(work.stopLabel);
        else importButton.setText(R.string.please_wait);
        importButton.setEnabled(work == null || (work.stopLabel != null && !work.stopping));
        // Short enough for half the width of a phone held upright
        sortButton.setText("⇅ " + getString(GameNotes.SORT_NAMES[notes.sort()]));
        String filter = notes.filter();
        tagButton.setText(filter == null ? getString(R.string.tag_all)
                : filter.isEmpty() ? getString(R.string.tag_none) : getString(R.string.tag_is, filter));
    }

    /** Every tag that a game in the list has, sorted. */
    private List<String> allTags() {
        Collator collator = Collator.getInstance(Language.locale(this));
        Set<String> tags = new TreeSet<>((a, b) -> compareNames(collator, a, b));
        Set<String> folders = new HashSet<>();
        for (Entry entry : found) {
            if (folders.add(entry.folder.getName())) tags.addAll(notes.tags(entry.folder.getName()));
        }
        return new ArrayList<>(tags);
    }

    /**
     * Orders names as Japanese file lists usually do: symbols and digits first, then Latin letters, then kana, then
     * kanji and anything else, each group in the collator's order. (The collator alone put some kanji before Latin
     * letters.) Names only the collator can't tell apart are kept apart too, so a set of tags never loses one.
     */
    private static int compareNames(Collator collator, String a, String b) {
        int c = Integer.compare(nameGroup(a), nameGroup(b));
        if (c == 0) c = collator.compare(a, b);
        return c != 0 ? c : a.compareTo(b);
    }

    private static int nameGroup(String name) {
        if (name.isEmpty()) return 0;
        switch (Character.UnicodeScript.of(name.codePointAt(0))) {
            case COMMON:
            case INHERITED:
                return 0;
            case LATIN:
                return 1;
            case HIRAGANA:
            case KATAKANA:
                return 2;
            case HAN:
                return 3;
            default:
                return 4;
        }
    }

    private void chooseSort() {
        int before = notes.sort();
        new AlertDialog.Builder(this)
                .setTitle(R.string.sort_by)
                .setSingleChoiceItems(Language.texts(this, GameNotes.SORT_NAMES), before, (d, which) -> {
                    d.dismiss();
                    notes.setSort(which);
                    // Sizes are only worked out when they're needed
                    if (GameNotes.bySize(which) && !GameNotes.bySize(before)) {
                        status.setText(R.string.checking_sizes);
                        refresh();
                    }
                    else arrange();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void chooseFilter() {
        List<String> tags = allTags();
        List<String> items = new ArrayList<>();
        items.add(getString(R.string.all_games));
        items.add(getString(R.string.games_without_tags));
        for (String tag : tags) items.add(getString(R.string.games_with_tag, tag));
        String filter = notes.filter();
        int checked = filter == null ? 0 : filter.isEmpty() ? 1 : 2 + tags.indexOf(filter);
        new AlertDialog.Builder(this)
                .setTitle(tags.isEmpty() ? R.string.show_games_no_tags : R.string.show_games)
                .setSingleChoiceItems(items.toArray(new String[0]), checked, (d, which) -> {
                    d.dismiss();
                    notes.setFilter(which == 0 ? null : which == 1 ? "" : tags.get(which - 2));
                    arrange();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** The line under a row's title that goes with the chosen order (the size, or when it was added or played), and its tags. */
    private String notesLine(Entry entry) {
        String folder = entry.folder.getName();
        StringBuilder line = new StringBuilder();
        switch (notes.sort()) {
            case GameNotes.SORT_NEWEST:
            case GameNotes.SORT_OLDEST:
                line.append(getString(R.string.added_on, Language.day(this, entry.added)));
                break;
            case GameNotes.SORT_PLAYED:
                long played = notes.played(folder);
                line.append(played == 0 ? getString(R.string.not_played)
                        : getString(R.string.last_played, Language.day(this, played)));
                break;
            case GameNotes.SORT_LARGEST:
            case GameNotes.SORT_SMALLEST:
                if (entry.size >= 0) line.append(Formatter.formatFileSize(this, entry.size));
                break;
            default:
        }
        Set<String> tags = notes.tags(folder);
        if (!tags.isEmpty()) {
            if (line.length() > 0) line.append("   ");
            line.append(getString(R.string.tags_are, String.join(getString(R.string.list_separator), tags)));
        }
        return line.length() > 0 ? line.toString() : null;
    }


    private final class EntryAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return entries.size();
        }

        @Override
        public Object getItem(int position) {
            return entries.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Row row = convertView instanceof Row ? (Row) convertView : new Row(LauncherActivity.this);
            Entry entry = entries.get(position);
            row.show(entry, notesLine(entry));
            return row;
        }
    }

    /** How a row of the list looks: the icon, then the name, with the folder it's in and the game's tags underneath. */
    private static final class Row extends LinearLayout {
        private final ImageView icon;
        private final TextView title;
        private final TextView detail;
        private final TextView notes;

        Row(Context context) {
            super(context);
            float density = context.getResources().getDisplayMetrics().density;
            int boxSize = Games.boxSize(density);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            int pad = Math.round(8 * density);
            setPadding(0, pad, 0, pad);

            icon = new ImageView(context);
            icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            addView(icon, new LayoutParams(boxSize, boxSize));

            LinearLayout texts = new LinearLayout(context);
            texts.setOrientation(VERTICAL);
            title = new TextView(context);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
            detail = new TextView(context);
            detail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            detail.setTextColor(title.getTextColors().withAlpha(170));
            notes = new TextView(context);
            notes.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            notes.setTextColor(0xFF4A90D9);
            texts.addView(title);
            texts.addView(detail);
            texts.addView(notes);
            LayoutParams textsParams = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            textsParams.leftMargin = Math.round(14 * density);
            addView(texts, textsParams);
        }

        void show(Entry entry, String notesLine) {
            if (entry.icon != null) icon.setImageBitmap(entry.icon);
            else icon.setImageDrawable(null);
            title.setText(entry.title);
            if (entry.note != 0) detail.setText(entry.note);
            else detail.setText(entry.place);
            detail.setVisibility(entry.note != 0 || entry.place != null ? VISIBLE : GONE);
            notes.setText(notesLine);
            notes.setVisibility(notesLine != null ? VISIBLE : GONE);
            // A folder without a game is greyed out
            setAlpha(entry.exe != null ? 1f : 0.5f);
        }
    }

    private void launch(File exe) {
        // Its saves are being copied, or about to be replaced
        if (Work.current != null && Work.current.usesSaves && isBusy()) return;
        File folder = gameFolder(exe);
        String name = folder.getName();
        notes.setPlayed(name, System.currentTimeMillis());
        StringBuilder knownSaves = new StringBuilder();
        for (String save : notes.knownSaves(name)) knownSaves.append(new File(folder, save).getAbsolutePath()).append('\n');
        Intent intent = new Intent(this, GameActivity.class);
        intent.putExtra(GameActivity.EXTRA_EXE, exe.getAbsolutePath());
        intent.putExtra(GameActivity.EXTRA_GAME_ID, name);
        intent.putExtra(GameActivity.EXTRA_UNPACKED, notes.unpacked(name));
        intent.putExtra(GameActivity.EXTRA_KNOWN_SAVES, knownSaves.toString());
        startActivity(intent);
    }

    /** What the "⋮" button shows: what isn't about a single game */
    private void showMore() {
        Map<String, Runnable> items = new LinkedHashMap<>();
        items.put(getString(R.string.controllers), this::showControllers);
        items.put(getString(R.string.transfer), transfers::show);
        // Where every app can have a language of its own. The app is in the phone's language otherwise.
        if (Build.VERSION.SDK_INT >= 33) items.put(getString(R.string.app_language), this::chooseLanguage);
        items.put(getString(R.string.about), () -> About.show(this));
        showItems(new AlertDialog.Builder(this), items);
    }

    /** Shows a dialog with a list of things to do. */
    private static void showItems(AlertDialog.Builder dialog, Map<String, Runnable> items) {
        String[] names = items.keySet().toArray(new String[0]);
        dialog.setItems(names, (d, which) -> items.get(names[which]).run()).show();
    }

    /** Opens the phone's own list of the languages this app has. */
    private void chooseLanguage() {
        Uri app = Uri.fromParts("package", getPackageName(), null);
        try {
            startActivity(new Intent(Settings.ACTION_APP_LOCALE_SETTINGS, app));
        } catch (ActivityNotFoundException e) {
            // Some phones only have it further down
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app));
        }
    }

    private void showControllers() {
        padScreen = new PadScreen(this, padLink, AlertDialog::show, () -> {
            padScreen = null;
            padLink.stop();
        });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != PadScreen.REQUEST_PERMISSION) return;
        // The phone may have been turned meanwhile, which closes it
        if (padScreen == null) showControllers();
        padScreen.onPermission();
    }

    private void showGameMenu(Entry entry) {
        File folder = entry.folder;
        int count = Reports.of(this, folder.getName()).size();
        Map<String, Runnable> items = new LinkedHashMap<>();
        items.put(getString(R.string.read_readme), () -> Readme.show(this, folder));
        items.put(getString(R.string.set_tags), () -> editTags(folder));
        if (entry.isGame()) items.put(getString(R.string.saves), () -> showSaves(folder));
        if (count > 0) items.put(getString(R.string.bug_reports, count), () -> reports.show(folder.getName()));
        items.put(getString(R.string.delete), () -> confirmDelete(folder));
        showItems(new AlertDialog.Builder(this).setTitle(folder.getName()), items);
    }

    private void showSaves(File folder) {
        for (Transfer.Installed game : installed(found)) {
            if (game.folder.equals(folder)) transfers.showSaves(game);
        }
    }

    /** For a folder in which no game this app can open was found. */
    private void showNoGame(Entry entry) {
        boolean unknown = entry.note == R.string.no_exe || entry.note == R.string.no_playable_game;
        new AlertDialog.Builder(this)
                .setTitle(entry.folder.getName())
                .setMessage(unknown ? R.string.no_game_here : entry.note)
                .setPositiveButton(R.string.close, null)
                .setNeutralButton(R.string.read_readme, (d, w) -> Readme.show(this, entry.folder))
                .setNegativeButton(R.string.delete, (d, w) -> confirmDelete(entry.folder))
                .show();
    }

    // self-extracting exes

    /**
     * Offers to unpack a self-extracting exe (IExpress, Windows' own packager), which on Windows unpacks the game into
     * a temporary folder each time and runs it from there. Here it's unpacked once, into a folder next to it.
     */
    private void confirmUnpack(Entry entry) {
        if (isBusy()) return;
        File exe = entry.exe;
        long size;
        try {
            size = NativeBridge.nativeSelfExtractorSize(exe.getAbsolutePath());
        } catch (LinkageError e) {
            size = -1;
        }
        if (size < 0) {
            Toast.makeText(this, R.string.cant_read_exe, Toast.LENGTH_LONG).show();
            refresh();
            return;
        }
        String name = Games.title(exe);
        String message = getString(R.string.unpack_message, exe.getName(), Formatter.formatFileSize(this, size),
                unique(exe.getParentFile(), name).getName());
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle(name);
        long free = exe.getParentFile().getUsableSpace();
        if (size > free) {
            message += "\n\n" + getString(R.string.space_needed, Formatter.formatFileSize(this, size - free));
            builder.setPositiveButton(R.string.close, null);
        } else {
            builder.setPositiveButton(R.string.unpack, (d, w) -> unpack(exe)).setNegativeButton(R.string.cancel, null);
        }
        builder.setMessage(message).show();
    }

    /**
     * Unpacks a self-extracting exe into a folder next to it, named after it. The files go into a folder whose name
     * ends with {@link Games#UNPACKING} first, which the list leaves out, and which gets its real name once all is done.
     */
    private void unpack(File exe) {
        if (isBusy()) return;
        File parent = exe.getParentFile();
        String name = Games.title(exe);
        File unpacking = new File(parent, name + Games.UNPACKING);
        File top = gameFolder(exe);
        Context app = getApplicationContext();
        GameNotes notes = this.notes;
        Work work = new Work.Unpacking(getString(R.string.unpacking, exe.getName()), getString(R.string.stop_unpacking));
        start(work, () -> {
            try (ParcelFileDescriptor file = ParcelFileDescriptor.open(exe, ParcelFileDescriptor.MODE_READ_ONLY)) {
                extract(app, file, unpacking);
                File folder = unique(parent, name);
                if (!unpacking.renameTo(folder)) throw new Problem(R.string.cant_rename_folder);
                notes.setUnpacked(top.getName(), System.currentTimeMillis());
                return folder;
            } catch (Exception | LinkageError e) {
                Folders.delete(unpacking);
                throw e;
            }
        }, (folder, failure) -> {
            Games.forgetSize(top);
            if (failure != null) {
                if (work.stopping) Toast.makeText(app, R.string.stopped_unpacking, Toast.LENGTH_LONG).show();
                else tellFailure(R.string.cant_unpack, failure);
            } else if (visible == null) {
                Toast.makeText(app, app.getString(R.string.unpacked_name, folder.getName()), Toast.LENGTH_LONG).show();
            }
            if (visible != null) {
                visible.refresh();
                if (failure == null) visible.offerToDeletePacked(exe, folder);
            }
        });
    }

    /** Unpacks an archive or a self-extracting exe into a folder that isn't there yet. */
    private static void extract(Context context, ParcelFileDescriptor file, File target) throws IOException {
        // Left by an unpacking that was cut short (the app was closed during it)
        Folders.delete(target);
        String error = NativeBridge.nativeExtract(file.detachFd(), target.getAbsolutePath(), context.getCacheDir().getAbsolutePath());
        if (error != null) throw Problem.extracting(error);
    }

    /** After a self-extracting exe has been unpacked, it isn't needed to play: offers to delete it, to free the space. */
    private void offerToDeletePacked(File exe, File folder) {
        if (!exe.isFile()) return;
        new AlertDialog.Builder(this)
                .setTitle(R.string.unpacked)
                .setMessage(getString(R.string.unpacked_message, folder.getName(), exe.getName(),
                        Formatter.formatFileSize(this, exe.length())))
                .setPositiveButton(R.string.delete, (d, w) -> {
                    if (!exe.delete()) Toast.makeText(this, R.string.cant_delete, Toast.LENGTH_LONG).show();
                    Games.forgetSize(gameFolder(exe));
                    refresh();
                })
                .setNegativeButton(R.string.keep, null)
                .show();
    }

    // tags

    private void editTags(File folder) {
        String name = folder.getName();
        Set<String> mine = notes.tags(name);
        List<String> tags = allTags();
        String[] items = tags.toArray(new String[0]);
        boolean[] checked = new boolean[items.length];
        for (int i = 0; i < items.length; i++) checked[i] = mine.contains(items[i]);
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.tags_are, name))
                .setNeutralButton(R.string.new_tag, (d, w) -> {
                    notes.setTags(name, chosen(items, checked));
                    arrange();
                    newTag(folder);
                })
                .setNegativeButton(R.string.cancel, null);
        if (items.length == 0) {
            builder.setMessage(R.string.no_tags_yet);
        } else {
            builder.setMultiChoiceItems(items, checked, (d, which, isChecked) -> checked[which] = isChecked)
                    .setPositiveButton(R.string.ok, (d, w) -> {
                        notes.setTags(name, chosen(items, checked));
                        arrange();
                    });
        }
        builder.show();
    }

    private static Set<String> chosen(String[] items, boolean[] checked) {
        Set<String> tags = new TreeSet<>();
        for (int i = 0; i < items.length; i++) {
            if (checked[i]) tags.add(items[i]);
        }
        return tags;
    }

    private void newTag(File folder) {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        Context style = builder.getContext();
        EditText field = new EditText(style);
        field.setInputType(InputType.TYPE_CLASS_TEXT);
        field.setSingleLine(true);
        field.setImeOptions(InputBox.IME_OPTIONS);
        field.setHint(R.string.tag_example);
        Button cancel = InputBox.button(style, R.string.cancel), ok = InputBox.button(style, R.string.add);
        AlertDialog dialog = builder
                .setView(InputBox.contents(style, getString(R.string.new_tag), field, cancel, ok)).create();
        dialog.setOnDismissListener(d -> editTags(folder));
        Runnable add = () -> {
            String tag = field.getText().toString().trim();
            if (!tag.isEmpty()) {
                Set<String> tags = notes.tags(folder.getName());
                tags.add(tag);
                notes.setTags(folder.getName(), tags);
                arrange();
            }
            dialog.dismiss();
        };
        cancel.setOnClickListener(v -> dialog.cancel());
        ok.setOnClickListener(v -> add.run());
        field.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            add.run();
            return true;
        });
        InputBox.openKeyboardWith(dialog);
        field.requestFocus();
        dialog.show();
    }

    // delete

    private void confirmDelete(File folder) {
        if (Work.current != null && Work.current.usesSaves && isBusy()) return;
        List<File> reports = Reports.of(this, folder.getName());
        new AlertDialog.Builder(this)
                .setMessage(reports.isEmpty() ? getString(R.string.delete_game, folder.getName())
                        : getString(R.string.delete_game_and_reports, folder.getName(), reports.size()))
                .setPositiveButton(R.string.delete, (d, w) -> {
                    Folders.delete(folder);
                    for (File report : reports) Folders.delete(report);
                    Layouts.deleteForGame(this, folder.getName());
                    Layouts.saveZoom(this, folder.getName(), null);
                    Folders.undo(this, folder.getName()).delete();
                    deleteRegistryOf(folder.getName());
                    notes.forget(folder.getName());
                    Games.forgetSize(folder);
                    refresh();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** What the game kept in the registry belongs to its saves too. */
    private void deleteRegistryOf(String game) {
        File file = Folders.registry(this);
        try {
            RegistryFile registry = RegistryFile.read(file);
            if (registry.remove(game)) registry.write(file);
        } catch (IOException ignored) {
        }
    }

    // import

    /** Shows how far the job that's running has got, four times a second. */
    private final Runnable progressTick = new Runnable() {
        @Override
        public void run() {
            handler.removeCallbacks(this);
            if (Work.current == null) return;
            int permille = Work.current.permille();
            status.setText(permille < 0 ? getString(R.string.working, Work.current.label)
                    : getString(R.string.working_percent, Work.current.label, permille / 10));
            handler.postDelayed(this, 250);
        }
    };

    private void onImportButton() {
        if (Work.current == null) {
            pickArchive();
        } else {
            Work.current.stop();
            updateButtons();
        }
    }

    @SuppressWarnings("deprecation")
    private void pickArchive() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[] {
                "application/zip", "application/x-zip-compressed",
                "application/x-7z-compressed",
                "application/rar", "application/vnd.rar", "application/x-rar-compressed", "application/x-rar",
                // Self-extracting exes (IExpress), and the CAB files they hold
                "application/x-msdownload", "application/x-msdos-program", "application/vnd.microsoft.portable-executable",
                "application/x-dosexec", "application/vnd.ms-cab-compressed",
                "application/octet-stream"});
        startActivityForResult(intent, REQUEST_ARCHIVE);
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (transfers.onResult(requestCode, resultCode, data)) return;
        if (reports.onResult(requestCode, resultCode, data)) return;
        if (requestCode != REQUEST_ARCHIVE || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        if (isBusy()) return;
        Uri uri = data.getData();
        String name = sanitize(displayName(this, uri).replaceAll("(?i)\\.(zip|7z|rar|exe|cab)$", ""));
        Context app = getApplicationContext();
        GameNotes notes = this.notes;
        Transfer.Opener opener = TransferScreens.opener(app, uri);
        String[] added = {name};
        Work work = new Work.Unpacking(getString(R.string.adding, name), getString(R.string.stop_adding));
        start(work, () -> {
            // It may be a file with saves or games from another device, instead of a game's archive
            Transfer.Plan plan = TransferScreens.plan(app, opener);
            if (plan != null) return plan;
            File arriving = Folders.arriving(app);
            try (ParcelFileDescriptor file = app.getContentResolver().openFileDescriptor(uri, "r")) {
                if (file == null) throw new Problem(R.string.cant_open);
                extract(app, file, arriving);
                File folder = unique(Folders.games(app), name);
                if (!arriving.renameTo(folder)) throw new Problem(R.string.cant_rename_folder);
                added[0] = folder.getName();
                notes.setAdded(added[0], System.currentTimeMillis());
                notes.setUnpacked(added[0], System.currentTimeMillis());
                return null;
            } finally {
                Folders.delete(arriving);
            }
        }, (plan, failure) -> {
            if (plan != null) {
                whenVisible(list -> list.transfers.confirmRead(plan, opener));
                return;
            }
            if (failure != null && !work.stopping) {
                tellFailure(R.string.cant_add, failure);
            } else {
                Toast.makeText(app, failure == null ? app.getString(R.string.added, added[0])
                        : app.getString(R.string.stopped_adding), Toast.LENGTH_LONG).show();
            }
            if (visible != null) visible.refresh();
        });
    }

    static String displayName(Context context, Uri uri) {
        try (Cursor c = context.getContentResolver().query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
        } catch (Exception ignored) {
        }
        String last = uri.getLastPathSegment();
        return last == null ? "game" : last;
    }

    private static String sanitize(String name) {
        String s = name.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f]", "_").trim();
        return s.isEmpty() || s.equals(".") || s.equals("..") ? "game" : s;
    }

    /** A name in dir that isn't taken: name, else "name (2)" and so on. */
    static File unique(File dir, String name) {
        File f = new File(dir, name);
        for (int i = 2; f.exists(); i++) f = new File(dir, name + " (" + i + ")");
        return f;
    }
}
