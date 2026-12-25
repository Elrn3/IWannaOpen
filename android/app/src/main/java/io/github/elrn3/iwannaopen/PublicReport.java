package io.github.elrn3.iwannaopen;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Writes a bug report (see {@link Reports}) for a place where anyone can see it, such as an issue on GitHub. A game's
 * pictures, sounds and texts belong to its author, so none of them are in it: only what's needed to do the same again
 * with one's own copy of the game (see scripts/replay-report.ps1), and what the emulator says about itself.
 *
 * <p>Nothing here needs Android, so it can be tested on a PC (see android/tests).
 */
final class PublicReport {
    private PublicReport() {}

    /**
     * What's taken along as it is, besides the log and the saves. Everything else is left out, so that something that a
     * later version adds to reports isn't made public before anyone thought about it. Not here, for example: screen.png,
     * window.jpg and recent (pictures), sound.wav, and state.txt (every variable of the game, with its texts).
     */
    private static final Set<String> FILES = new HashSet<>(Arrays.asList("report.txt", "inputs.txt", "files.txt",
            "registry.txt", "device.txt", "memo.txt"));

    private static final String LOG = "log.txt";
    /** How the log marks what the game itself wrote or said in a box, after the frame and what logged it */
    private static final Pattern GAMES_WORDS = Pattern.compile("(?:f\\d+ )?(?:\\[pc\\] )?\\[game\\] ");

    /** The folder with the game's saves */
    private static final String SAVES = "start";
    /** Saves are small. A larger file was more likely unpacked by the game itself */
    private static final long LARGEST_SAVE = 256 << 10;

    /** The file that says what the report is, and what's missing from it */
    private static final String ABOUT = "public.txt";
    private static final String ABOUT_TEXT = "公開用のバグレポートです。ゲームの画面、音、文章、ファイルは入っていません。\n"
            + "同じゲームを持っている人なら、inputs.txt と start から、同じ操作をもう一度再生できます。\n\n"
            + "This bug report is for the public. It has no pictures, sounds, texts or files of the game itself.\n"
            + "Whoever has the same game can play it back with inputs.txt and start.\n\n"
            + "入れなかったもの / Left out:\n";

    /** Writes it as a ZIP file, in a folder of its name, and closes {@code out}. */
    static void export(File report, OutputStream out) throws IOException {
        List<String> leftOut = new ArrayList<>();
        try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(out), StandardCharsets.UTF_8)) {
            for (File file : children(report)) {
                String name = file.getName(), place = report.getName() + "/" + name;
                if (name.equals(SAVES)) addSaves(zip, file, place, SAVES, leftOut);
                else if (name.equals(LOG)) put(zip, place, withoutGamesWords(file));
                else if (FILES.contains(name)) add(zip, file, place);
                else leftOut.add(name);
            }
            StringBuilder about = new StringBuilder(ABOUT_TEXT);
            for (String name : leftOut) about.append("- ").append(name).append('\n');
            put(zip, report.getName() + "/" + ABOUT, about.toString());
        }
    }

    /** The log, with only where the game's own words were */
    private static String withoutGamesWords(File file) throws IOException {
        StringBuilder log = new StringBuilder();
        for (String line : new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).split("\n")) {
            Matcher words = GAMES_WORDS.matcher(line);
            log.append(words.lookingAt() ? words.group() + "(left out)" : line).append('\n');
        }
        return log.toString();
    }

    /** Adds the saves in a folder that goes to {@code place} in the ZIP file, and is {@code name} in the report. */
    private static void addSaves(ZipOutputStream zip, File folder, String place, String name, List<String> leftOut)
            throws IOException {
        for (File file : children(folder)) {
            String path = "/" + file.getName();
            if (file.isDirectory()) addSaves(zip, file, place + path, name + path, leftOut);
            else if (isPlainSave(file)) add(zip, file, place + path);
            else leftOut.add(name + path);
        }
    }

    /** Whether a file is only what a game wrote down, and not one of its own files, or a picture made of those */
    private static boolean isPlainSave(File file) throws IOException {
        return file.length() <= LARGEST_SAVE && !Media.is(new FileInputStream(file));
    }

    private static File[] children(File folder) {
        File[] children = folder.listFiles();
        if (children == null) return new File[0];
        // (Files themselves are sorted in another way on Windows)
        Arrays.sort(children, Comparator.comparing(File::getName));
        return children;
    }

    private static void put(ZipOutputStream zip, String place, String text) throws IOException {
        zip.putNextEntry(new ZipEntry(place));
        zip.write(text.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static void add(ZipOutputStream zip, File file, String place) throws IOException {
        ZipEntry entry = new ZipEntry(place);
        entry.setTime(file.lastModified());
        zip.putNextEntry(entry);
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[1 << 14];
            for (int n; (n = in.read(buffer)) > 0; ) zip.write(buffer, 0, n);
        }
        zip.closeEntry();
    }
}
