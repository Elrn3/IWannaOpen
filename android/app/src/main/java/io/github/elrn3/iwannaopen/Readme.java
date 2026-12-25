package io.github.elrn3.iwannaopen;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Locale;

/** Shows the readme that came with a game, which is where its author says how to play it and what's allowed. */
final class Readme {
    private Readme() {}

    static void show(Activity activity, File folder) {
        File readme = find(folder, 0);
        if (readme == null) {
            Toast.makeText(activity, R.string.no_readme, Toast.LENGTH_SHORT).show();
            return;
        }
        String text;
        try {
            text = decode(Files.readAllBytes(readme.toPath()));
        } catch (IOException e) {
            LauncherActivity.tellFailure(R.string.cant_read_readme, e);
            return;
        }
        int pad = (int) (16 * activity.getResources().getDisplayMetrics().density);
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTextIsSelectable(true);
        view.setPadding(pad, pad, pad, pad);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(view);
        new AlertDialog.Builder(activity).setTitle(readme.getName()).setView(scroll)
                .setPositiveButton(R.string.close, null).show();
    }

    private static File find(File dir, int depth) {
        File[] files = dir.listFiles();
        if (files == null) return null;
        Arrays.sort(files);
        for (File f : files) {
            String name = f.getName().toLowerCase(Locale.ROOT);
            if (f.isFile() && name.endsWith(".txt") && (name.contains("readme") || name.contains("read me")
                    || name.contains("りーどみー") || name.contains("説明") || name.contains("はじめに"))) {
                return f;
            }
        }
        if (depth < 3) {
            for (File f : files) {
                if (f.isDirectory()) {
                    File found = find(f, depth + 1);
                    if (found != null) return found;
                }
            }
        }
        return null;
    }

    /** Text files from Japanese fangames are usually Shift_JIS; newer ones may be UTF-8. */
    private static String decode(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            return new String(bytes, shiftJis());
        }
    }

    private static Charset shiftJis() {
        for (String name : new String[] {"windows-31j", "MS932", "Shift_JIS"}) {
            try {
                return Charset.forName(name);
            } catch (Exception ignored) {
            }
        }
        return StandardCharsets.ISO_8859_1;
    }
}
