package io.github.elrn3.iwannaopen;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.CRC32;

/**
 * Which files in a game's folder are its saves, and how to tell which game it is on another device.
 *
 * <p>Games save wherever they like in their folder, under any name, so saves are told by their time: everything a game
 * came with was written when it was unpacked, and what changed later was written by the game. Taking too much for a
 * save does no harm; missing one would.
 *
 * <p>Nothing here needs Android, so it can be tested on a PC (see android/tests).
 */
final class SaveFiles {
    private SaveFiles() {}

    /** A file in a game's folder */
    static final class Item {
        /** Where it is in the folder, with slashes */
        final String path;
        final long size;
        /** When it was last changed, in milliseconds */
        final long time;

        Item(String path, long size, long time) {
            this.path = path;
            this.size = size;
            this.time = time;
        }
    }

    /** What's in a game's folder */
    static final class Contents {
        final List<Item> files = new ArrayList<>();
        /** Folders with nothing in them, which a game may count on being there */
        final List<String> emptyFolders = new ArrayList<>();

        long size() {
            return SaveFiles.size(files);
        }
    }

    static long size(Collection<Item> files) {
        long size = 0;
        for (Item file : files) size += file.size;
        return size;
    }

    static Contents contents(File folder) {
        Contents contents = new Contents();
        Path top = folder.toPath();
        // Whether anything was found in each of the folders being looked into, the innermost last
        List<Boolean> filled = new ArrayList<>();
        try {
            Files.walkFileTree(top, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                    if (!filled.isEmpty()) filled.set(filled.size() - 1, true);
                    filled.add(false);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    filled.set(filled.size() - 1, true);
                    if (attributes.isRegularFile()) {
                        contents.files.add(new Item(name(file), attributes.size(), attributes.lastModifiedTime().toMillis()));
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException e) {
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException e) {
                    if (!filled.remove(filled.size() - 1) && !dir.equals(top)) contents.emptyFolders.add(name(dir));
                    return FileVisitResult.CONTINUE;
                }

                private String name(Path path) {
                    return top.relativize(path).toString().replace(File.separatorChar, '/');
                }
            });
        } catch (IOException e) {
            // What was found until then
        }
        Collections.sort(contents.files, (a, b) -> a.path.compareTo(b.path));
        Collections.sort(contents.emptyFolders);
        return contents;
    }

    /**
     * Longer than this after the file before it (and after the time it takes to write it, on a slow device), a file
     * wasn't unpacked with that. On a phone with 90 games, no pause within an archive was longer than 0.2 seconds, while
     * a game that was started at once wrote its first file after 1.9.
     */
    private static final long PAUSE_MS = 1000;
    private static final long BYTES_PER_MS = 2000;

    /**
     * When the last of the files that came with the game had been written. {@code exes} are the paths of its exes.
     * {@code unpacked} is that time if it was kept, or 0. Bug reports have the same rule (see unpacked_by in report.rs).
     */
    static long unpackedBy(List<Item> files, Collection<String> exes, long unpacked) {
        long exe = 0;
        for (Item file : files) {
            if (exes.contains(file.path)) exe = Math.max(exe, file.time);
        }
        if (unpacked > 0 && exe <= unpacked) return unpacked;
        if (exe == 0) return Long.MAX_VALUE;
        // Files are unpacked one after the other, so the first pause after the exe is where that ended. (An exe that's
        // newer than the time that was kept came out of a self-extracting one.)
        List<Item> later = new ArrayList<>();
        for (Item file : files) {
            if (file.time > exe) later.add(file);
        }
        Collections.sort(later, (a, b) -> Long.compare(a.time, b.time));
        long last = exe;
        for (Item file : later) {
            if (file.time - last > PAUSE_MS + file.size / BYTES_PER_MS) break;
            last = file.time;
        }
        return last;
    }

    /**
     * Files that end with these aren't saves, however late they were written: programs, sounds, films and fonts that a
     * game unpacks next to itself when it's played, and unpacks again whenever they're missing; archives; and data.win.
     * But some games give their saves such a name (rukimin's are DataFile/save1.mp3), so a small file is only taken for
     * what it's called if that's what is in it.
     */
    private static final Set<String> OTHER_KINDS = new HashSet<>(Arrays.asList("exe", "dll", "mp3", "ogg", "wav", "mid",
            "midi", "wma", "flac", "it", "xm", "mod", "s3m", "avi", "mp4", "wmv", "mpg", "mpeg", "ttf", "otf", "zip",
            "7z", "rar", "lzh", "cab", "win"));
    private static final long SMALL = 256 << 10;

    private static boolean isOtherKind(String path) {
        int dot = path.lastIndexOf('.');
        return dot > path.lastIndexOf('/') && OTHER_KINDS.contains(path.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    /** Whether a file can be a save, as far as its name and size say */
    static boolean canBeSave(String path, long size) {
        return size <= SMALL || !isOtherKind(path);
    }

    /** Whether a file can be a save. {@code in} has what's in it. */
    static boolean canBeSave(String path, long size, InputStream in) throws IOException {
        return canBeSave(path, size) && !(isOtherKind(path) && Media.is(in));
    }

    static boolean canBeSave(File file) {
        if (!isOtherKind(file.getName())) return true;
        try (InputStream in = new FileInputStream(file)) {
            return canBeSave(file.getName(), file.length(), in);
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * The saves among a game's files, which are in {@code folder}. {@code known} are the paths of files that are saves
     * whatever their time says (see {@link GameNotes#knownSaves}).
     */
    static List<Item> saves(File folder, List<Item> files, long unpackedBy, Set<String> known) {
        List<Item> saves = new ArrayList<>();
        for (Item file : files) {
            if ((file.time > unpackedBy || known.contains(file.path) || inUserFolder(file.path))
                    && canBeSave(new File(folder, file.path))) {
                saves.add(file);
            }
        }
        return saves;
    }

    /** Whether a file is in the game's stand-in for a Windows user's AppData (see user_folders.rs): only games write there */
    private static boolean inUserFolder(String path) {
        String whole = "/" + path;
        return whole.contains("/AppData/Local/") || whole.contains("/AppData/Roaming/");
    }

    /** How much of each end of a file {@link #sum} looks at */
    private static final int PART = 1 << 20;

    /**
     * Tells a game, and which version of it: the size of its exe and a sum over the first and last megabyte, and the
     * same of the data.win next to it, if there is one. Bug reports have the same sums (see identify in report.rs).
     */
    static String identity(File exe) throws IOException {
        File data = new File(exe.getParentFile(), "data.win");
        return sum(exe) + (data.isFile() ? "+" + sum(data) : "");
    }

    private static String sum(File file) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            long length = in.length();
            byte[] part = new byte[(int) Math.min(length, PART)];
            in.readFully(part);
            long sum = sumUp(0xCBF29CE484222325L, part);
            in.seek(length - part.length);
            in.readFully(part);
            return String.format(Locale.ROOT, "%d-%016x", length, sumUp(sum, part));
        }
    }

    /** FNV-1a */
    private static long sumUp(long sum, byte[] bytes) {
        for (byte b : bytes) sum = (sum ^ (b & 0xff)) * 0x100000001B3L;
        return sum;
    }

    static long crc(File file) throws IOException {
        CRC32 crc = new CRC32();
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) crc.update(buffer, 0, n);
        }
        return crc.getValue();
    }

    /**
     * Whether a path from a file that came from elsewhere stays inside the folder it's put in: nothing in it leads
     * upwards or to somewhere else.
     */
    static boolean isSafePath(String path) {
        if (path.isEmpty() || path.length() > 1000) return false;
        for (String part : path.split("/", -1)) {
            if (!isSafeName(part)) return false;
        }
        return true;
    }

    /** Whether a name can be a file's or a folder's */
    static boolean isSafeName(String name) {
        return !name.isEmpty() && !name.equals(".") && !name.equals("..") && name.indexOf('/') < 0
                && name.indexOf('\\') < 0 && name.indexOf('\0') < 0;
    }

    /**
     * Where a save goes in a copy of the game that lies a folder deeper or higher than the one it's from: {@code from}
     * and {@code to} are the paths of the exe in either. Saves next to the exe, or below that, stay next to it.
     */
    static String moved(String path, String from, String to) {
        String fromFolder = from.substring(0, from.lastIndexOf('/') + 1);
        String toFolder = to.substring(0, to.lastIndexOf('/') + 1);
        return path.startsWith(fromFolder) ? toFolder + path.substring(fromFolder.length()) : path;
    }

    /**
     * Where a save that was picked by itself (from a Windows PC, say) goes: over the file of that name, if the game has
     * one, or else next to its exe. {@code saves} are the game's saves, which count before its other {@code files}.
     */
    static String placeFor(String name, List<Item> files, List<Item> saves, String exe) {
        for (List<Item> items : Arrays.asList(saves, files)) {
            String best = null;
            for (Item item : items) {
                String itemName = item.path.substring(item.path.lastIndexOf('/') + 1);
                // The one that's least deep
                if (itemName.equalsIgnoreCase(name) && (best == null || depth(item.path) < depth(best))) best = item.path;
            }
            if (best != null) return best;
        }
        return exe.substring(0, exe.lastIndexOf('/') + 1) + name;
    }

    private static int depth(String path) {
        int depth = 0;
        for (int i = 0; i < path.length(); i++) {
            if (path.charAt(i) == '/') depth++;
        }
        return depth;
    }
}
