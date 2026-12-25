package io.github.elrn3.iwannaopen;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.text.format.Formatter;
import android.util.TypedValue;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * What the player sees of moving saves and games to another device, or a game's saves out and in: what's asked before
 * {@link Transfer} does it, and what's said afterwards.
 *
 * <p>While the player picks a file or a job runs, the list may be made anew, so what comes next is always shown by the
 * one that's there then.
 */
final class TransferScreens {
    private static final int REQUEST_WRITE = 10, REQUEST_READ = 11, REQUEST_READ_SAVES = 12;

    /** What's to be written once the player has picked where to */
    private static Transfer.Parcel leaving;
    /** The game whose saves are being picked */
    private static File into;

    private final LauncherActivity list;

    TransferScreens(LauncherActivity list) {
        this.list = list;
    }

    // All games

    void show() {
        new Choices(list, list.getString(R.string.transfer), list.getString(R.string.transfer_text))
                .add(R.string.export_saves, R.string.export_saves_detail, () -> pack(false))
                .add(R.string.export_everything, R.string.export_everything_detail, () -> pack(true))
                .add(R.string.import_file, R.string.import_file_detail, this::pickFile)
                .show();
    }

    private void pack(boolean whole) {
        if (list.isBusy()) return;
        Context app = list.getApplicationContext();
        LauncherActivity.start(new Work.Copying(list.getString(R.string.checking_export), null),
                () -> Transfer.packAll(app, LauncherActivity.installed(app), whole),
                (parcel, failure) -> LauncherActivity.whenVisible(list -> {
                    if (failure != null) list.transfers.say(R.string.cant_export, failure);
                    else list.transfers.confirmWrite(parcel, whole);
                }));
    }

    private void confirmWrite(Transfer.Parcel parcel, boolean whole) {
        int withSaves = 0;
        long saves = 0, rest = 0;
        for (TransferIndex.Game game : parcel.index.games) {
            if (!game.saves.isEmpty() || parcel.registry.count(parcel.registry.keys(game.folder)) > 0) withSaves++;
            saves += game.savesSize();
            rest += game.restSize;
        }
        String date = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date());
        String message, name;
        if (whole) {
            int games = parcel.index.games.size();
            name = list.getString(R.string.file_of_everything, date);
            message = list.getResources().getQuantityString(R.plurals.export_everything_games, games, games, size(rest))
                    + "\n\n" + list.getString(R.string.export_everything_notes);
        } else {
            name = list.getString(R.string.file_of_saves, date);
            message = (withSaves == 0 ? list.getString(R.string.export_settings_only) : list.getResources()
                    .getQuantityString(R.plurals.export_saves_games, withSaves, withSaves, size(saves)))
                    + "\n\n" + list.getString(R.string.export_saves_notes);
        }
        new AlertDialog.Builder(list)
                .setTitle(whole ? R.string.export_everything : R.string.export_saves)
                .setMessage(message)
                .setPositiveButton(R.string.choose_place, (d, w) -> pickPlace(parcel, name))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    @SuppressWarnings("deprecation")
    private void pickPlace(Transfer.Parcel parcel, String name) {
        leaving = parcel;
        list.startActivityForResult(newFile(name), REQUEST_WRITE);
    }

    /** Asks where to save a new ZIP file */
    static Intent newFile(String name) {
        return new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip")
                .putExtra(Intent.EXTRA_TITLE, name);
    }

    private void write(Transfer.Parcel parcel, Uri target) {
        Context app = list.getApplicationContext();
        Work.Copying work = new Work.Copying(list.getString(R.string.exporting), list.getString(R.string.stop_exporting));
        LauncherActivity.start(work, () -> {
            try (OutputStream out = openToWrite(app, target)) {
                parcel.write(out, work);
                return null;
            } catch (Exception e) {
                deleteDocument(app, target);
                throw e;
            }
        }, (nothing, failure) -> {
            if (failure == null) Toast.makeText(app, R.string.exported, Toast.LENGTH_LONG).show();
            else LauncherActivity.whenVisible(list -> list.transfers.say(R.string.cant_export, failure));
        });
    }

    /** Opens a file the player picked to write to, emptied if there was something in it. */
    static OutputStream openToWrite(Context context, Uri target) throws IOException {
        OutputStream out;
        try {
            out = context.getContentResolver().openOutputStream(target, "wt");
        } catch (FileNotFoundException | RuntimeException e) {
            // Not everything that keeps files knows about emptying them first
            out = context.getContentResolver().openOutputStream(target);
        }
        if (out == null) throw new Problem(R.string.cant_open);
        return out;
    }

    /** For a file that writing failed halfway of, which is no use */
    static void deleteDocument(Context context, Uri document) {
        try {
            DocumentsContract.deleteDocument(context.getContentResolver(), document);
        } catch (Exception ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    private void pickFile() {
        if (list.isBusy()) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"application/zip", "application/x-zip-compressed",
                        "application/octet-stream"});
        list.startActivityForResult(intent, REQUEST_READ);
    }

    static Transfer.Opener opener(Context context, Uri file) {
        return () -> {
            InputStream in = context.getContentResolver().openInputStream(file);
            if (in == null) throw new Problem(R.string.cant_open);
            return in;
        };
    }

    private void read(Uri file) {
        Context app = list.getApplicationContext();
        Transfer.Opener opener = opener(app, file);
        LauncherActivity.start(new Work.Copying(list.getString(R.string.checking_file), null), () -> plan(app, opener),
                (plan, failure) -> LauncherActivity.whenVisible(list -> {
                    if (failure != null) list.transfers.say(R.string.cant_import, failure);
                    else if (plan != null) list.transfers.confirmRead(plan, opener);
                    else list.transfers.say(R.string.cant_import, list.getString(R.string.not_our_file));
                }));
    }

    /** What reading a file would do, or null if it isn't one of ours */
    static Transfer.Plan plan(Context app, Transfer.Opener file) throws Exception {
        Transfer.Arrival arrival = Transfer.look(file);
        return arrival == null ? null : Transfer.plan(app, arrival, LauncherActivity.installed(app));
    }

    /** Says what's in a file and what that would do here, and asks what to do where both have saves. */
    void confirmRead(Transfer.Plan plan, Transfer.Opener file) {
        long needed = 0, added = 0;
        for (Transfer.Step step : plan.all()) needed += step.size();
        for (Transfer.Step step : plan.toAdd) added += step.size();
        long free = Folders.games(list).getUsableSpace();
        StringBuilder text = new StringBuilder(list.getString(R.string.exported_on, date(plan.arrival.index.made)));
        if (!plan.toAdd.isEmpty()) {
            text.append("\n\n").append(list.getString(R.string.import_new_games, plan.toAdd.size(), size(added),
                    names(plan.toAdd)));
        }
        if (!plan.withoutSaves.isEmpty()) {
            text.append("\n\n").append(list.getString(R.string.import_saves_for, plan.withoutSaves.size(),
                    names(plan.withoutSaves)));
        }
        if (!plan.missing.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (TransferIndex.Game game : plan.missing) names.add(game.folder);
            text.append("\n\n").append(list.getString(R.string.import_missing, names.size(), some(names)));
        }
        int differing = plan.newerHere.size() + plan.newerInFile.size();
        if (differing > 0) {
            text.append("\n\n").append(list.getString(R.string.import_differing, differing));
            if (!plan.newerInFile.isEmpty()) {
                text.append("\n").append(list.getString(R.string.newer_in_file, names(plan.newerInFile)));
            }
            if (!plan.newerHere.isEmpty()) {
                text.append("\n").append(list.getString(R.string.newer_here, names(plan.newerHere)));
            }
        }
        boolean nothing = plan.toAdd.isEmpty() && plan.withoutSaves.isEmpty() && differing == 0;
        if (nothing && plan.missing.isEmpty()) text.append("\n\n").append(list.getString(R.string.import_nothing_new));

        int pad = Math.round(20 * list.getResources().getDisplayMetrics().density);
        LinearLayout column = new LinearLayout(list);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(pad, pad / 2, pad, 0);
        TextView view = new TextView(list);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        column.addView(view);
        RadioGroup which = new RadioGroup(list);
        if (differing > 0) {
            int[] labels = {R.string.use_newer, R.string.use_file, R.string.use_here};
            for (int i = 0; i < labels.length; i++) {
                RadioButton button = new RadioButton(list);
                button.setId(i + 1);
                button.setText(labels[i]);
                which.addView(button);
            }
            which.check(1);
            column.addView(which);
        }
        CheckBox settings = new CheckBox(list);
        if (plan.arrival.index.settings != null) {
            settings.setText(R.string.import_settings);
            settings.setChecked(!Transfer.hasSettings(list));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            params.topMargin = pad / 2;
            column.addView(settings, params);
        }
        ScrollView scroll = new ScrollView(list);
        scroll.addView(column);
        AlertDialog.Builder builder = new AlertDialog.Builder(list).setTitle(R.string.import_title).setView(scroll);
        if (needed > free) {
            text.append("\n\n").append(list.getString(R.string.space_needed, size(needed - free)));
            view.setText(text);
            builder.setNegativeButton(R.string.close, null);
        } else {
            builder.setPositiveButton(R.string.import_button, (d, w) -> {
                int choice = which.getCheckedRadioButtonId();
                for (Transfer.Step step : plan.newerHere) step.takeSaves = choice == 2;
                for (Transfer.Step step : plan.newerInFile) step.takeSaves = choice != 3;
                read(plan, file, settings.isChecked());
            }).setNegativeButton(R.string.cancel, null);
        }
        builder.show();
    }

    /** Starts a job that brings files in, and leaves none of them on their way if it fails or is stopped. */
    private static void bringIn(Context app, Work work, Callable<Void> job, LauncherActivity.After<Void> after) {
        LauncherActivity.start(work, () -> {
            try {
                return job.call();
            } finally {
                Folders.delete(Folders.arriving(app));
            }
        }, after);
    }

    private String names(List<Transfer.Step> steps) {
        List<String> names = new ArrayList<>();
        for (Transfer.Step step : steps) names.add(step.here != null ? step.here.name() : step.game.folder);
        return some(names);
    }

    /** The first of them, if there are so many that nobody would read them all */
    private String some(List<String> names) {
        String separator = list.getString(R.string.list_separator);
        int most = 20;
        if (names.size() <= most) return String.join(separator, names);
        return list.getString(R.string.and_more, String.join(separator, names.subList(0, most)), names.size() - most);
    }

    private void read(Transfer.Plan plan, Transfer.Opener file, boolean settings) {
        if (list.isBusy()) return;
        Context app = list.getApplicationContext();
        List<Transfer.Step> steps = plan.all();
        Work.Copying work = importing();
        bringIn(app, work, () -> {
            Transfer.unpack(app, file, steps, work);
            return LauncherActivity.whileNotScanning(() -> {
                Transfer.finish(app, plan.arrival, steps, settings);
                return null;
            });
        }, (nothing, failure) -> LauncherActivity.whenVisible(list -> {
            list.gamesChanged();
            if (failure != null) {
                list.transfers.say(R.string.cant_import, failure);
                return;
            }
            int replaced = 0;
            for (List<Transfer.Step> some : Arrays.asList(plan.newerHere, plan.newerInFile)) {
                for (Transfer.Step step : some) if (step.takeSaves) replaced++;
            }
            List<String> text = new ArrayList<>();
            Resources words = list.getResources();
            int added = plan.toAdd.size(), filled = plan.withoutSaves.size() + replaced;
            if (added > 0) text.add(words.getQuantityString(R.plurals.games_added, added, added));
            if (filled > 0) text.add(words.getQuantityString(R.plurals.saves_imported, filled, filled));
            if (replaced > 0) text.add("\n" + list.getString(R.string.saves_replaced, replaced));
            if (text.isEmpty()) text.add(list.getString(R.string.settings_imported));
            list.transfers.say(R.string.imported, String.join("\n", text));
        }));
    }

    // One game's saves

    /** What a game has saved, and what can be done with that. */
    void showSaves(Transfer.Installed game) {
        if (list.isBusy()) return;
        Context app = list.getApplicationContext();
        LauncherActivity.start(new Work.Copying(list.getString(R.string.checking_saves), null),
                () -> Transfer.packSaves(app, game),
                (parcel, failure) -> LauncherActivity.whenVisible(list -> {
                    if (failure != null) list.transfers.say(R.string.cant_read_saves, failure);
                    else list.transfers.showSaves(game, parcel);
                }));
    }

    private void showSaves(Transfer.Installed game, Transfer.Parcel parcel) {
        TransferIndex.Game entry = parcel.index.games.get(0);
        int values = parcel.registry.count(parcel.registry.keys(game.name()));
        List<String> text = new ArrayList<>();
        if (!entry.saves.isEmpty()) {
            text.add(list.getString(R.string.save_files, entry.saves.size(), size(entry.savesSize()),
                    date(entry.lastSaved())));
        }
        if (values > 0) text.add(list.getString(R.string.registry_values, values));
        boolean any = !text.isEmpty();
        if (!any) text.add(list.getString(R.string.no_saves));
        Choices choices = new Choices(list, list.getString(R.string.saves_of, game.name()), String.join("\n", text));
        if (any) {
            String today = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date());
            choices.add(R.string.export_button, R.string.export_game_detail,
                    () -> pickPlace(parcel, list.getString(R.string.file_of_game_saves, game.name(), today)));
        }
        choices.add(R.string.import_button, R.string.import_game_detail, () -> pickSaves(game.folder));
        long since = Transfer.canUndoSince(list, game.name());
        if (since > 0) {
            boolean again = Transfer.hasGoneBack(list, game.name());
            choices.add(again ? R.string.redo_import : R.string.undo_import,
                    list.getString(again ? R.string.redo_import_detail : R.string.undo_import_detail, date(since)),
                    () -> confirmUndo(game, again, since));
        }
        choices.show();
    }

    /** Asks before a game's saves become again what they were at {@code since}: before reading, or before going back */
    private void confirmUndo(Transfer.Installed game, boolean again, long since) {
        new AlertDialog.Builder(list)
                .setMessage(list.getString(again ? R.string.redo_import_confirm : R.string.undo_import_confirm,
                        game.name(), date(since)))
                .setPositiveButton(R.string.go_back, (d, w) -> {
                    if (list.isBusy()) return;
                    Context app = list.getApplicationContext();
                    LauncherActivity.start(new Work.Copying(list.getString(R.string.going_back), null),
                            () -> LauncherActivity.whileNotScanning(() -> {
                                Transfer.undo(app, game);
                                return null;
                            }),
                            (nothing, failure) -> done(app, R.string.went_back, R.string.cant_go_back, failure));
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private static void done(Context app, int success, int problem, Exception failure) {
        if (failure == null) Toast.makeText(app, success, Toast.LENGTH_LONG).show();
        LauncherActivity.whenVisible(list -> {
            list.gamesChanged();
            if (failure != null) list.transfers.say(problem, failure);
        });
    }

    @SuppressWarnings("deprecation")
    private void pickSaves(File folder) {
        into = folder;
        // Saves can have any name and so any type
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        list.startActivityForResult(intent, REQUEST_READ_SAVES);
    }

    /** What the player picked for a game: a file of ours, or files that a game saved on Windows */
    private static final class Picked {
        Transfer.Installed here;
        long lastSavedHere;
        Transfer.Arrival arrival;
        /** What the file has for this game, if it's one of ours */
        TransferIndex.Game game;
        /** Where the picked files go in the game's folder, if they aren't ours, and which of those are there already */
        final Map<String, Uri> places = new LinkedHashMap<>();
        final List<String> replaced = new ArrayList<>();
        /** The names of those that can't be saves */
        final List<String> refused = new ArrayList<>();
    }

    private void readSaves(File folder, List<Uri> files) {
        Context app = list.getApplicationContext();
        LauncherActivity.start(new Work.Copying(list.getString(R.string.checking_file), null),
                () -> sort(app, folder, files),
                (picked, failure) -> LauncherActivity.whenVisible(list -> {
                    if (failure != null) list.transfers.say(R.string.cant_import, failure);
                    else if (picked.arrival != null) list.transfers.confirmSaves(picked, opener(app, files.get(0)));
                    else list.transfers.confirmLoose(picked);
                }));
    }

    private static Picked sort(Context app, File folder, List<Uri> files) throws Exception {
        Picked picked = new Picked();
        for (Transfer.Installed game : LauncherActivity.installed(app)) {
            if (game.folder.equals(folder)) picked.here = game;
        }
        if (picked.here == null || picked.here.exes.isEmpty()) throw new Problem(R.string.game_not_found);
        GameNotes notes = new GameNotes(app);
        picked.lastSavedHere = Transfer.lastSaved(notes, picked.here);
        if (files.size() == 1) picked.arrival = Transfer.look(opener(app, files.get(0)));
        if (picked.arrival != null) {
            picked.game = Transfer.choose(picked.arrival, picked.here);
            return picked;
        }
        SaveFiles.Contents contents = SaveFiles.contents(folder);
        List<SaveFiles.Item> saves = Transfer.saves(notes, picked.here, contents);
        for (Uri file : files) {
            String name = LauncherActivity.displayName(app, file);
            try (InputStream in = opener(app, file).open()) {
                if (!SaveFiles.isSafeName(name) || !SaveFiles.canBeSave(name, 0, in)) {
                    picked.refused.add(name);
                    continue;
                }
            }
            String place = SaveFiles.placeFor(name, contents.files, saves, picked.here.exes.get(0));
            picked.places.put(place, file);
            if (new File(folder, place).exists()) picked.replaced.add(place);
        }
        return picked;
    }


    /** For a file of ours */
    private void confirmSaves(Picked picked, Transfer.Opener file) {
        TransferIndex.Game game = picked.game;
        if (game == null || !picked.arrival.hasSaves(game)) {
            say(R.string.cant_import, list.getString(R.string.no_saves_in_file, picked.here.name()));
            return;
        }
        StringBuilder text = new StringBuilder();
        if (!Transfer.isSame(game, picked.here)) {
            text.append(list.getString(R.string.other_exe, game.folder)).append("\n\n");
        }
        text.append(game.lastSaved() > 0
                ? list.getString(R.string.saves_in_file, date(game.lastSaved()), game.saves.size())
                : list.getString(R.string.saves_in_file_exported, date(picked.arrival.index.made)));
        if (picked.lastSavedHere > 0) {
            text.append("\n").append(list.getString(R.string.saves_here, date(picked.lastSavedHere)));
        }
        text.append("\n\n").append(list.getString(R.string.current_saves_kept));
        new AlertDialog.Builder(list)
                .setTitle(R.string.import_saves_title)
                .setMessage(text)
                .setPositiveButton(R.string.import_button, (d, w) -> {
                    if (list.isBusy()) return;
                    Context app = list.getApplicationContext();
                    Transfer.Step step = new Transfer.Step(game, picked.here);
                    step.takeNotes = Transfer.isSame(game, picked.here);
                    List<Transfer.Step> steps = Collections.singletonList(step);
                    Work.Copying work = importing();
                    bringIn(app, work, () -> {
                        Transfer.unpack(app, file, steps, work);
                        return LauncherActivity.whileNotScanning(() -> {
                            Transfer.finish(app, picked.arrival, steps, false);
                            return null;
                        });
                    }, (nothing, failure) -> done(app, R.string.imported_saves, R.string.cant_import, failure));
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** For files that a game saved on Windows, or that were copied from somewhere else */
    private void confirmLoose(Picked picked) {
        StringBuilder text = new StringBuilder();
        if (!picked.places.isEmpty()) {
            text.append(list.getString(R.string.loose_files, picked.here.name())).append("\n");
            for (String place : picked.places.keySet()) {
                int line = picked.replaced.contains(place) ? R.string.loose_replaces : R.string.loose_new;
                text.append("\n").append(list.getString(line, place));
            }
            text.append("\n\n").append(list.getString(R.string.current_saves_kept));
        }
        if (!picked.refused.isEmpty()) {
            if (text.length() > 0) text.append("\n\n");
            text.append(list.getString(R.string.loose_refused,
                    String.join(list.getString(R.string.list_separator), picked.refused)));
        }
        AlertDialog.Builder builder =
                new AlertDialog.Builder(list).setTitle(R.string.import_saves_title).setMessage(text);
        if (picked.places.isEmpty()) {
            builder.setNegativeButton(R.string.close, null);
        } else {
            builder.setPositiveButton(R.string.import_button, (d, w) -> readLoose(picked))
                    .setNegativeButton(R.string.cancel, null);
        }
        builder.show();
    }

    private void readLoose(Picked picked) {
        if (list.isBusy()) return;
        Context app = list.getApplicationContext();
        Work.Copying work = importing();
        bringIn(app, work, () -> {
            File arriving = Folders.arriving(app);
            Folders.delete(arriving);
            File from = new File(arriving, "picked");
            if (!from.mkdirs()) throw new Problem(R.string.cant_make_folder, from);
            Map<String, File> files = new LinkedHashMap<>();
            for (Map.Entry<String, Uri> place : picked.places.entrySet()) {
                File file = new File(from, String.valueOf(files.size()));
                try (InputStream in = opener(app, place.getValue()).open(); OutputStream out = new FileOutputStream(file)) {
                    work.copy(in, out);
                }
                long time = lastModified(app, place.getValue());
                if (time > 0) file.setLastModified(time);
                files.put(place.getKey(), file);
            }
            return LauncherActivity.whileNotScanning(() -> {
                Transfer.finishLoose(app, picked.here, files);
                return null;
            });
        }, (nothing, failure) -> done(app, R.string.imported_saves, R.string.cant_import, failure));
    }

    /** When a file the player picked was last changed, or 0 if what keeps it doesn't say */
    private static long lastModified(Context context, Uri file) {
        String[] columns = {DocumentsContract.Document.COLUMN_LAST_MODIFIED};
        try (Cursor c = context.getContentResolver().query(file, columns, null, null, null)) {
            return c != null && c.moveToFirst() && !c.isNull(0) ? c.getLong(0) : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    // Common

    private Work.Copying importing() {
        return new Work.Copying(list.getString(R.string.importing), list.getString(R.string.stop_importing));
    }

    /** Returns whether the answer was to something asked here. */
    boolean onResult(int request, int result, Intent data) {
        if (request != REQUEST_WRITE && request != REQUEST_READ && request != REQUEST_READ_SAVES) return false;
        Transfer.Parcel parcel = leaving;
        File folder = into;
        leaving = null;
        into = null;
        if (result != Activity.RESULT_OK || data == null || list.isBusy()) return true;
        List<Uri> files = new ArrayList<>();
        ClipData several = data.getClipData();
        for (int i = 0; several != null && i < several.getItemCount(); i++) files.add(several.getItemAt(i).getUri());
        if (files.isEmpty() && data.getData() != null) files.add(data.getData());
        if (files.isEmpty()) return true;
        if (request == REQUEST_READ) {
            read(files.get(0));
        } else if (request == REQUEST_WRITE ? parcel == null : folder == null) {
            // The app was closed while the player picked, and doesn't know any more what for
            Toast.makeText(list, R.string.try_again, Toast.LENGTH_LONG).show();
            if (request == REQUEST_WRITE) deleteDocument(list, files.get(0));
        } else if (request == REQUEST_WRITE) {
            write(parcel, files.get(0));
        } else {
            readSaves(folder, files);
        }
        return true;
    }

    private void say(int title, Exception failure) {
        if (failure instanceof Work.Stopped) Toast.makeText(list, R.string.stopped, Toast.LENGTH_LONG).show();
        else say(title, Problem.text(list, failure));
    }

    private void say(int title, String text) {
        new AlertDialog.Builder(list).setTitle(title).setMessage(text).setPositiveButton(R.string.close, null).show();
    }

    private String date(long time) {
        return Language.dayAndTime(list, time);
    }

    private String size(long bytes) {
        return Formatter.formatFileSize(list, bytes);
    }
}
