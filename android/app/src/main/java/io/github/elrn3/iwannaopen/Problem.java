package io.github.elrn3.iwannaopen;

import android.content.Context;

import java.io.EOFException;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.zip.ZipException;

/** A failure with a text of the app for it, which is only put into words when the player is told. */
final class Problem extends IOException {
    private final int text;
    private final Object[] values;

    /** {@code text} is one of {@code R.string}, and the values go into its places. */
    Problem(int text, Object... values) {
        super("problem " + Integer.toHexString(text));
        this.text = text;
        this.values = values;
    }

    /**
     * What {@link NativeBridge#nativeExtract} said: a word for the kind of reason (see why_not_extracted in
     * android/native/src/lib.rs) and, if there's more to know, that in English on a second line.
     */
    static IOException extracting(String said) {
        int end = said.indexOf('\n');
        String detail = end < 0 ? null : said.substring(end + 1);
        switch (end < 0 ? said : said.substring(0, end)) {
            case "not_archive": return new Problem(R.string.not_an_archive);
            case "password": return new Problem(R.string.has_password);
            case "parts": return new Problem(R.string.in_parts);
            case "unsupported": return new Problem(R.string.unknown_compression, detail);
            case "damaged":
                return detail == null ? new Problem(R.string.damaged) : new Problem(R.string.damaged_detail, detail);
            case "full": return new Problem(R.string.storage_full);
            case "memory": return new Problem(R.string.no_memory);
            case "empty": return new Problem(R.string.empty_archive);
            case "stopped": return new Work.Stopped();
            default: return new IOException(detail == null ? said : detail);
        }
    }

    /** What went wrong, for the player */
    static String text(Context context, Exception failure) {
        if (failure instanceof Problem) {
            Problem problem = (Problem) failure;
            return context.getString(problem.text, problem.values);
        }
        if (failure instanceof Work.Stopped) return context.getString(R.string.stopped);
        if (failure instanceof EOFException || failure instanceof ZipException) return context.getString(R.string.file_cut_off);
        if (failure instanceof FileNotFoundException) return context.getString(R.string.file_not_found);
        String message = failure.getMessage() == null ? failure.toString() : failure.getMessage();
        // (What Android says when the storage is full)
        return message.contains("ENOSPC") ? context.getString(R.string.storage_full) : message;
    }
}
