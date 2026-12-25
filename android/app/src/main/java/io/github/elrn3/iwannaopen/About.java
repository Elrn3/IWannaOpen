package io.github.elrn3.iwannaopen;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** What the app is and which version, its licences, and the way to its new versions and source code. */
final class About {
    private About() {}

    static void show(Activity activity) {
        Choices choices = new Choices(activity, activity.getString(R.string.app_name) + " " + version(activity), null);
        if (hasPage(activity)) {
            choices.add(R.string.check_for_update, R.string.check_for_update_detail,
                            () -> openPage(activity, "/releases/latest"))
                    .add(R.string.source_code, R.string.source_code_detail, () -> openPage(activity, ""));
        }
        choices.add(R.string.licences, R.string.licences_detail, () -> showLicences(activity))
                .add("\n" + activity.getString(R.string.about_text) + "\n\n" + activity.getString(R.string.commits))
                .show();
    }

    private static String version(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    // The project's page

    /** Whether the app knows where its project's page is (see res/values/strings.xml) */
    static boolean hasPage(Context context) {
        return !context.getString(R.string.project_page).isEmpty();
    }

    /** Opens a place on the project's page in the browser. */
    static void openPage(Activity activity, String place) {
        Uri page = Uri.parse(activity.getString(R.string.project_page) + place);
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, page));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(activity, activity.getString(R.string.no_browser, page), Toast.LENGTH_LONG).show();
        }
    }

    // Licences

    /** Shows the list that android/third-party.ps1 wrote. Each of its sections is a row, as it's too long for one text. */
    private static void showLicences(Activity activity) {
        String[] sections;
        try (InputStream in = activity.getAssets().open("licences.txt")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[1 << 14];
            for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
            sections = out.toString("UTF-8").split("\n={60,}\n");
        } catch (IOException e) {
            LauncherActivity.tellFailure(R.string.cant_read, e);
            return;
        }
        int pad = Math.round(16 * activity.getResources().getDisplayMetrics().density);
        ListView list = new ListView(activity);
        list.setAdapter(new ArrayAdapter<String>(activity, 0, sections) {
            @Override
            public View getView(int position, View old, ViewGroup parent) {
                TextView view = old instanceof TextView ? (TextView) old : new TextView(activity);
                view.setTypeface(Typeface.MONOSPACE);
                view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
                view.setPadding(pad, pad / 2, pad, pad / 2);
                view.setText(getItem(position).trim());
                return view;
            }
        });
        new AlertDialog.Builder(activity).setTitle(R.string.licences).setView(list)
                .setPositiveButton(R.string.close, null).show();
    }
}
