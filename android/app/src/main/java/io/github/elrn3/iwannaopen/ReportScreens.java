package io.github.elrn3.iwannaopen;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.format.Formatter;
import android.util.TypedValue;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.OutputStream;
import java.util.List;

/** What the player sees of a game's bug reports (see {@link Reports}): the list, each one, its memo and its export. */
final class ReportScreens {
    private static final int REQUEST_EXPORT = 2;

    /** What's being exported, and whether for the public, while the player picks where to. The list may be made anew then */
    private static File exporting;
    private static boolean forPublic;

    private final LauncherActivity list;

    ReportScreens(LauncherActivity list) {
        this.list = list;
    }

    /** A game's bug reports, the latest first. {@code game} is the name of its folder. */
    void show(String game) {
        List<File> reports = Reports.of(list, game);
        if (reports.isEmpty()) return;
        String[] items = new String[reports.size()];
        for (int i = 0; i < items.length; i++) {
            File report = reports.get(i);
            String memo = Reports.memo(report);
            if (memo.isEmpty() && Reports.aboutError(report)) memo = list.getString(R.string.report_of_error);
            items[i] = Reports.when(list, report) + (memo.isEmpty() ? "" : "\n" + memo);
        }
        new AlertDialog.Builder(list)
                .setTitle(list.getString(R.string.reports_of, game))
                .setItems(items, (d, which) -> show(game, reports.get(which)))
                .setNegativeButton(R.string.close, null)
                .show();
    }

    private void show(String game, File report) {
        float density = list.getResources().getDisplayMetrics().density;
        int pad = Math.round(20 * density);
        LinearLayout box = new LinearLayout(list);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);
        Bitmap picture = Reports.picture(report);
        if (picture != null) {
            ImageView view = new ImageView(list);
            view.setImageBitmap(picture);
            view.setAdjustViewBounds(true);
            view.setMaxHeight(Math.round(260 * density));
            box.addView(view);
        }
        TextView text = new TextView(list);
        String memo = Reports.memo(report);
        text.setText((memo.isEmpty() ? list.getString(R.string.no_note) : memo) + "\n\n"
                + list.getString(R.string.report_contents, Formatter.formatFileSize(list, Reports.size(report))));
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        text.setPadding(0, pad / 2, 0, 0);
        box.addView(text);
        ScrollView scroll = new ScrollView(list);
        scroll.addView(box);
        new AlertDialog.Builder(list)
                .setTitle(Reports.when(list, report))
                .setView(scroll)
                .setPositiveButton(R.string.export_button, (d, w) -> chooseExport(report))
                .setNeutralButton(R.string.write_note, (d, w) -> editMemo(game, report))
                .setNegativeButton(R.string.delete, (d, w) -> confirmDelete(game, report))
                .show();
    }

    private void editMemo(String game, File report) {
        EditText input = new EditText(list);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setHint(R.string.note_hint);
        input.setText(Reports.memo(report));
        int pad = Math.round(20 * list.getResources().getDisplayMetrics().density);
        FrameLayout box = new FrameLayout(list);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(input);
        new AlertDialog.Builder(list)
                .setTitle(list.getString(R.string.note_of, Reports.when(list, report)))
                .setView(box)
                .setPositiveButton(R.string.save, (d, w) -> {
                    if (!Reports.setMemo(report, input.getText().toString())) {
                        Toast.makeText(list, R.string.cant_save_note, Toast.LENGTH_LONG).show();
                    }
                    show(game, report);
                })
                .setNegativeButton(R.string.cancel, (d, w) -> show(game, report))
                .show();
    }

    private void confirmDelete(String game, File report) {
        new AlertDialog.Builder(list)
                .setMessage(list.getString(R.string.delete_report, Reports.when(list, report)))
                .setPositiveButton(R.string.delete, (d, w) -> {
                    Folders.delete(report);
                    show(game);
                })
                .setNegativeButton(R.string.cancel, (d, w) -> show(game, report))
                .show();
    }

    /** A game's pictures and sounds belong to its author, so what's for everyone to see has to do without them. */
    private void chooseExport(File report) {
        Choices choices = new Choices(list, list.getString(R.string.export_report), null)
                .add(R.string.export_public, R.string.export_public_detail, () -> pickPlace(report, true))
                .add(R.string.export_full, R.string.export_full_detail, () -> pickPlace(report, false));
        if (About.hasPage(list)) {
            choices.add(R.string.open_report_page, R.string.open_report_page_detail,
                    () -> About.openPage(list, "/issues/new/choose"));
        }
        choices.show();
    }

    @SuppressWarnings("deprecation")
    private void pickPlace(File report, boolean forPublic) {
        exporting = report;
        ReportScreens.forPublic = forPublic;
        String name = report.getName() + (forPublic ? " (public)" : "") + ".zip";
        list.startActivityForResult(TransferScreens.newFile(name), REQUEST_EXPORT);
    }

    /** Returns whether the answer was to something asked here. */
    boolean onResult(int request, int result, Intent data) {
        if (request != REQUEST_EXPORT) return false;
        File report = exporting;
        exporting = null;
        if (result != Activity.RESULT_OK || data == null || data.getData() == null) return true;
        if (report != null) export(report, forPublic, data.getData());
        else Toast.makeText(list, list.getString(R.string.cant_export_because, list.getString(R.string.try_again)),
                Toast.LENGTH_LONG).show();
        return true;
    }

    private void export(File report, boolean forPublic, Uri target) {
        Context app = list.getApplicationContext();
        new Thread(() -> {
            Handler ui = new Handler(Looper.getMainLooper());
            try (OutputStream out = TransferScreens.openToWrite(app, target)) {
                if (forPublic) PublicReport.export(report, out);
                else Reports.export(report, out);
            } catch (Exception e) {
                ui.post(() -> LauncherActivity.tellFailure(R.string.cant_export_because, e));
                return;
            }
            ui.post(() -> Toast.makeText(app, forPublic ? R.string.exported_public : R.string.exported_report,
                    Toast.LENGTH_LONG).show());
        }, "export").start();
    }
}
