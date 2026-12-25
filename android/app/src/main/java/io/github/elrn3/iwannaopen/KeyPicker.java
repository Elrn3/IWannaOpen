package io.github.elrn3.iwannaopen;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/** Lists of the keys a game can be sent, to pick one from. */
final class KeyPicker {
    private KeyPicker() {}

    /**
     * A grid of every key a button can send ({@link Keys#ALL}). With {@code withApps}, the app's own buttons ({@link
     * Keys#isApps}) come before them. Tapping one is up to the caller (setOnItemClickListener, whose item is the key).
     */
    static GridView grid(Context context, boolean withApps) {
        List<Integer> keys = new ArrayList<>();
        if (withApps) {
            keys.add(Keys.KEY_PANEL);
            keys.add(Keys.REPORT);
        }
        for (int vk : Keys.ALL) keys.add(vk);
        GridView grid = new GridView(context);
        grid.setColumnWidth(dp(context, 64));
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(context, 6));
        grid.setVerticalSpacing(dp(context, 6));
        grid.setAdapter(new BaseAdapter() {
            @Override
            public int getCount() {
                return keys.size();
            }

            @Override
            public Object getItem(int position) {
                return keys.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView cell = convertView instanceof TextView ? (TextView) convertView : cell(context);
                int vk = keys.get(position);
                if (vk == Keys.KEY_PANEL) cell.setText(R.string.key_list);
                else if (vk == Keys.REPORT) cell.setText(R.string.bug_report);
                else cell.setText(Keys.name(vk));
                cell.setTextSize(TypedValue.COMPLEX_UNIT_SP, Keys.isApps(vk) ? 13 : 16);
                return cell;
            }
        });
        return grid;
    }

    private static TextView cell(Context context) {
        TextView cell = new TextView(context);
        cell.setGravity(Gravity.CENTER);
        cell.setMinHeight(dp(context, 44));
        GradientDrawable border = new GradientDrawable();
        border.setStroke(Math.max(1, dp(context, 1)), Color.argb(120, 255, 255, 255));
        border.setCornerRadius(dp(context, 8));
        cell.setBackground(border);
        return cell;
    }

    /**
     * Lets the player pick one of the keys, and with {@code withApps} the app's own buttons too. With {@code none},
     * there's also a button of that name, for no key (0).
     */
    static AlertDialog dialog(Activity activity, String title, boolean withApps, String none, IntConsumer chosen) {
        GridView grid = grid(activity, withApps);
        int side = dp(activity, 16), above = dp(activity, 8);
        grid.setPadding(side, above, side, above);
        // No taller than half the screen, so the list scrolls and the buttons below it stay on the screen
        Box box = new Box(activity);
        box.maxHeight = activity.getResources().getDisplayMetrics().heightPixels / 2;
        box.addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(title)
                .setView(box)
                .setNegativeButton(R.string.cancel, null);
        if (none != null) builder.setNeutralButton(none, (d, w) -> chosen.accept(0));
        AlertDialog dialog = builder.create();
        grid.setOnItemClickListener((parent, view, position, id) -> {
            dialog.dismiss();
            chosen.accept((Integer) parent.getItemAtPosition(position));
        });
        return dialog;
    }

    /** A column no taller than {@link #maxHeight}, so a long list of keys scrolls rather than covering everything */
    static final class Box extends LinearLayout {
        int maxHeight;

        Box(Context context) {
            super(context);
            setOrientation(VERTICAL);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int mode = MeasureSpec.getMode(heightSpec), size = MeasureSpec.getSize(heightSpec);
            if (maxHeight > 0 && (mode == MeasureSpec.UNSPECIFIED || size > maxHeight)) {
                heightSpec = MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST);
            }
            super.onMeasure(widthSpec, heightSpec);
        }
    }

    private static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
