package io.github.elrn3.iwannaopen;

import android.app.Activity;
import android.app.AlertDialog;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** A dialog with a text and a list of buttons, each with a line about what it does, where a dialog's own three won't do. */
final class Choices {
    private final Activity activity;
    private final String title;
    private final LinearLayout column;
    private final int pad;
    private AlertDialog dialog;

    Choices(Activity activity, String title, CharSequence text) {
        this.activity = activity;
        this.title = title;
        pad = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(pad, pad / 2, pad, 0);
        if (text != null) add(text);
    }

    /** Adds a text */
    Choices add(CharSequence text) {
        column.addView(text(text, 14));
        return this;
    }

    private TextView text(CharSequence text, int size) {
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        return view;
    }

    /** Adds a button and the line about it, or 0 for none, both as numbers of {@code R.string} */
    Choices add(int label, int detail, Runnable action) {
        return add(label, detail == 0 ? null : activity.getString(detail), action);
    }

    Choices add(int label, String detail, Runnable action) {
        Button button = new Button(activity);
        button.setAllCaps(false);
        button.setText(label);
        button.setOnClickListener(v -> {
            dialog.dismiss();
            action.run();
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = pad / 2;
        column.addView(button, params);
        if (detail != null) {
            TextView view = text(detail, 12);
            view.setAlpha(0.7f);
            view.setPadding(pad / 4, 0, pad / 4, 0);
            column.addView(view);
        }
        return this;
    }

    /** Adds something else to the list */
    Choices add(View view) {
        column.addView(view);
        return this;
    }

    void show() {
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(column);
        dialog = new AlertDialog.Builder(activity).setTitle(title).setView(scroll)
                .setNegativeButton(R.string.close, null).show();
    }
}
