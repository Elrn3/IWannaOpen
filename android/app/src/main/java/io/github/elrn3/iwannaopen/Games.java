package io.github.elrn3.iwannaopen;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Finds the games in the games folder, for {@link LauncherActivity} to list. */
final class Games {
    private Games() {}

    /** Ends the name of the folder a self-extracting exe is unpacked into, until that's done */
    static final String UNPACKING = ".unpacking";

    /** What was found out about each exe, by path, size and modification time */
    private static final Map<String, ExeInfo> INSPECTED = new HashMap<>();
    /** How much each game folder holds, by path, once worked out for sorting by size */
    private static final Map<String, Long> SIZES = new ConcurrentHashMap<>();

    /** For when something in the games folder has changed */
    static void forgetSizes() {
        SIZES.clear();
    }

    static void forgetSize(File folder) {
        SIZES.remove(folder.getAbsolutePath());
    }

    /**
     * A row of the list: a game, a self-extracting exe that a game can be unpacked from, or a folder in which neither
     * was found (exe is then null), so it can still be deleted.
     */
    static final class Entry {
        final File folder;
        final File exe;
        final String title;
        /** Shown under the title, if not null: the folder it's in, unless that says nothing more than the title */
        final String place;
        /** Shown under the title instead if it isn't a game that can be played: a number of {@code R.string}, else 0 */
        final int note;
        final Bitmap icon;
        /** When the folder was added (see {@link GameNotes#added}) */
        final long added;
        /** How much the folder holds, or -1 if that wasn't worked out */
        final long size;
        /** Whether exe is a self-extracting exe, which is unpacked rather than played when tapped */
        final boolean packed;

        Entry(File folder, File exe, String title, String place, int note, Bitmap icon, long added, long size) {
            this.folder = folder;
            this.exe = exe;
            this.title = title;
            this.place = place;
            this.note = note;
            this.icon = icon;
            this.added = added;
            this.size = size;
            packed = note == R.string.packed_exe;
        }

        /** Whether it's a game that can be played */
        boolean isGame() {
            return exe != null && !packed;
        }
    }

    /** What {@link NativeBridge#nativeInspectExe} found out about an exe. */
    private static final class ExeInfo {
        /** As the first byte nativeInspectExe returns: 1 for a game, 0 for anything else, 2 to 4 for a game made in a
         * way that can't be played yet, 5 for a self-extracting exe that has to be unpacked first */
        final int kind;
        final Bitmap icon;

        ExeInfo(int kind, Bitmap icon) {
            this.kind = kind;
            this.icon = icon;
        }
    }

    /** Why a game can't be played, for an {@link ExeInfo#kind} other than 0 and 1, as a number of {@code R.string}, or 0 */
    private static int whyNot(int kind) {
        switch (kind) {
            case 2: return R.string.unplayable_cpu;
            case 3: return R.string.unplayable_new;
            case 4: return R.string.unplayable_old;
            default: return 0;
        }
    }

    /**
     * Finds the games in each folder. Exes that aren't games (tools, uninstallers...) are left out. With {@code sizes},
     * also how much each folder holds, which takes a while. One thread at a time (see LauncherActivity's WORKER).
     */
    static List<Entry> scan(File games, float density, GameNotes notes, boolean sizes) {
        List<Entry> found = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Set<String> names = new HashSet<>();
        File[] folders = games.listFiles(File::isDirectory);
        if (folders != null) {
            Arrays.sort(folders);
            for (File folder : folders) {
                names.add(folder.getName());
                long added = notes.added(folder.getName(), folder.lastModified());
                long size = -1;
                if (sizes) {
                    Long known = SIZES.get(folder.getAbsolutePath());
                    size = known != null ? known : folderSize(folder, 0);
                    SIZES.put(folder.getAbsolutePath(), size);
                }
                List<File> exes = new ArrayList<>();
                findExes(folder, 0, exes);
                int before = found.size();
                Bitmap firstIcon = null;
                int whyNot = 0;
                List<File> gameExes = new ArrayList<>();
                List<Bitmap> gameIcons = new ArrayList<>();
                List<File> packedExes = new ArrayList<>();
                List<Bitmap> packedIcons = new ArrayList<>();
                for (File exe : exes) {
                    String key = exe.getAbsolutePath() + '\n' + exe.length() + '\n' + exe.lastModified();
                    seen.add(key);
                    ExeInfo info = inspect(exe, key, density);
                    if (firstIcon == null) firstIcon = info.icon;
                    if (info.kind == 1) {
                        gameExes.add(exe);
                        gameIcons.add(info.icon);
                    } else if (info.kind == 5) {
                        // Unless it has been unpacked already (whatever came out of it is then listed instead)
                        if (!new File(exe.getParentFile(), title(exe)).isDirectory()) {
                            packedExes.add(exe);
                            packedIcons.add(info.icon);
                        }
                    } else if (whyNot == 0 && whyNot(info.kind) != 0) {
                        whyNot = whyNot(info.kind);
                        firstIcon = info.icon;
                    }
                }
                for (int i = 0; i < gameExes.size(); i++) {
                    File exe = gameExes.get(i);
                    // A game in a folder below another game's is part of that one: I wanna Classic, for example, keeps
                    // the real game in bin/_e and unpacks it next to itself when it's played
                    if (belowAnotherGame(exe, gameExes)) continue;
                    String title = title(exe);
                    found.add(new Entry(folder, exe, title, where(games, exe, title), 0, gameIcons.get(i), added, size));
                }
                // No game to play yet: one may be packed in a self-extracting exe, to be unpacked by tapping it
                if (found.size() == before) {
                    for (int i = 0; i < packedExes.size(); i++) {
                        File exe = packedExes.get(i);
                        found.add(new Entry(folder, exe, title(exe), null, R.string.packed_exe, packedIcons.get(i), added,
                                size));
                    }
                }
                if (found.size() == before) {
                    int note = whyNot != 0 ? whyNot : exes.isEmpty() ? R.string.no_exe : R.string.no_playable_game;
                    found.add(new Entry(folder, null, folder.getName(), null, note, firstIcon, added, size));
                }
            }
        }
        // Forget exes that are gone or have changed
        INSPECTED.keySet().retainAll(seen);
        // A folder that's gone and comes back later (deleted some other way, then imported again) counts as new
        if (folders != null) notes.keepOnly(names);
        return found;
    }

    private static long folderSize(File dir, int depth) {
        File[] files = dir.listFiles();
        if (files == null) return 0;
        long size = 0;
        for (File f : files) {
            if (f.isDirectory()) {
                if (depth < 16) size += folderSize(f, depth + 1);
            } else {
                size += f.length();
            }
        }
        return size;
    }

    private static ExeInfo inspect(File exe, String key, float density) {
        ExeInfo info = INSPECTED.get(key);
        if (info != null) return info;
        byte[] result;
        try {
            result = NativeBridge.nativeInspectExe(exe.getAbsolutePath());
        } catch (LinkageError e) {
            // The native library didn't load. Games can't start then either, but they're still listed.
            result = null;
        }
        // An exe it couldn't tell about is listed: showing a tool is better than hiding a game
        int kind = result == null || result.length == 0 ? 1 : result[0];
        Bitmap icon = result != null && result.length > 1 ? decodeIcon(result, density) : null;
        info = new ExeInfo(kind, icon);
        INSPECTED.put(key, info);
        return info;
    }

    /** The size of the place for an icon in the list */
    static int boxSize(float density) {
        return Math.round(52 * density);
    }

    /**
     * Decodes the .ico that follows the first byte. Large icons are shrunk; small ones are enlarged a whole number of
     * times to fit in {@link #boxSize}.
     */
    private static Bitmap decodeIcon(byte[] data, float density) {
        int iconSize = Math.round(48 * density), boxSize = boxSize(density);
        // An .ico can hold several sizes; the largest is decoded
        Bitmap icon = BitmapFactory.decodeByteArray(data, 1, data.length - 1);
        if (icon == null || icon.getWidth() <= 0 || icon.getHeight() <= 0) return null;
        int w = icon.getWidth();
        int h = icon.getHeight();
        Bitmap fitted;
        if (w > iconSize || h > iconSize) {
            float scale = Math.min((float) iconSize / w, (float) iconSize / h);
            fitted = Bitmap.createScaledBitmap(icon, Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)), true);
        } else {
            // Small icons are usually pixel art: enlarge them a whole number of times, without smoothing, so they stay sharp
            int factor = Math.min(boxSize / w, boxSize / h);
            fitted = factor > 1 ? Bitmap.createScaledBitmap(icon, w * factor, h * factor, false) : icon;
        }
        // Drawn at exactly this size, not scaled again for the screen's density
        fitted.setDensity(Bitmap.DENSITY_NONE);
        return fitted;
    }

    /** The exe's name without ".exe". */
    static String title(File exe) {
        String name = exe.getName();
        String title = name.substring(0, name.length() - ".exe".length());
        return title.isEmpty() ? name : title;
    }

    /**
     * The folder the exe is in, relative to the games folder. A folder name that repeats the one above it is left out
     * (games are often zipped as "Name/Name/Name.exe"), and null is returned if all that's left is the title again.
     */
    private static String where(File games, File exe, String title) {
        String folder = exe.getParentFile().getAbsolutePath();
        String base = games.getAbsolutePath() + File.separator;
        String relative = (folder.startsWith(base) ? folder.substring(base.length()) : folder).replace(File.separatorChar, '/');
        StringBuilder path = new StringBuilder();
        String previous = null;
        for (String part : relative.split("/")) {
            if (part.isEmpty() || part.equals(previous)) continue;
            if (path.length() > 0) path.append('/');
            path.append(part);
            previous = part;
        }
        return path.toString().equalsIgnoreCase(title) ? null : path.toString();
    }

    /** Whether another of the games is in a folder above this one's. */
    private static boolean belowAnotherGame(File exe, List<File> gameExes) {
        String dir = exe.getParentFile().getAbsolutePath() + File.separator;
        for (File other : gameExes) {
            String otherDir = other.getParentFile().getAbsolutePath() + File.separator;
            if (dir.length() > otherDir.length() && dir.startsWith(otherDir)) return true;
        }
        return false;
    }

    /** Finds the exes in dir and the folders below it, leaving out those that a self-extracting exe is being unpacked
     * into (or was, when that was cut short). */
    private static void findExes(File dir, int depth, List<File> out) {
        File[] files = dir.listFiles();
        if (files == null) return;
        Arrays.sort(files);
        for (File f : files) {
            if (f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".exe")) out.add(f);
        }
        if (depth < 3) {
            for (File f : files) {
                if (f.isDirectory() && !f.getName().endsWith(UNPACKING)) findExes(f, depth + 1, out);
            }
        }
    }

}
