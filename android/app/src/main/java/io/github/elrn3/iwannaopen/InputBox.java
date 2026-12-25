package io.github.elrn3.iwannaopen;

import android.app.Dialog;
import android.content.Context;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** The parts of a box to type a line in, which has to fit above the keyboard */
final class InputBox {
    /** "Done" on the keyboard, which stays below the box rather than covering the screen with a text field of its own */
    static final int IME_OPTIONS = EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI
            | EditorInfo.IME_FLAG_NO_FULLSCREEN;

    private InputBox() {}

    /**
     * What's in the box, laid out for a phone held sideways, where the keyboard leaves only the top third of the
     * screen: the text, scrolling if it's long, over the field with the buttons beside it.
     */
    static View contents(Context context, String text, EditText field, Button... buttons) {
        float dp = context.getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Math.round(20 * dp), Math.round(9 * dp), Math.round(12 * dp), Math.round(4 * dp));
        if (!text.isEmpty()) {
            TextView prompt = new TextView(context);
            prompt.setText(text);
            prompt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            ScrollView scroll = new ScrollView(context);
            scroll.addView(prompt);
            // Gives up room for the field if the box doesn't fit
            box.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(field, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        for (Button button : buttons) row.addView(button);
        box.addView(row);
        return box;
    }

    /** A button styled like the ones at the bottom of a dialog */
    static Button button(Context context, int label) {
        Button button = new Button(context, null, android.R.attr.buttonBarButtonStyle);
        button.setText(label);
        return button;
    }

    /** The keyboard comes up with the box, which moves above it. */
    @SuppressWarnings("deprecation") // (what replaces ADJUST_RESIZE needs Android 11)
    static void openKeyboardWith(Dialog dialog) {
        Window window = dialog.getWindow();
        if (window != null) {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
    }
}
