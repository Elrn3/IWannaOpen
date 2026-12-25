package io.github.elrn3.iwannaopen;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Moves saves, or whole games, to another device in a file: works out what goes in, writes it, and puts what's in one
 * where it belongs. What the player sees of it is in {@link TransferScreens}.
 *
 * <p>All of this reads and writes files, so it's for threads other than the UI's. Nothing else may use the games
 * folder during {@link #finish} and {@link #undo}, and no game may run.
 */
final class Transfer {
    private Transfer() {}

    /** A folder in the games folder */
    static final class Installed {
        final File folder;
        /** Where the exes of its games are in there, with slashes. None if there's no game in it that can be played */
        final List<String> exes;
        private final Map<String, String> identities = new HashMap<>();

        Installed(File folder, List<String> exes) {
            this.folder = folder;
            this.exes = exes;
        }

        String name() {
            return folder.getName();
        }

        /** See {@link SaveFiles#identity} */
        String identity(String exe) throws IOException {
            String identity = identities.get(exe);
            if (identity == null) {
                identity = SaveFiles.identity(new File(folder, exe));
                identities.put(exe, identity);
            }
            return identity;
        }
    }

    // Writing

    /** Everything that's going to be written, worked out beforehand, so that the player can be told how much it is */
    static final class Parcel {
        final TransferIndex index = new TransferIndex();
        RegistryFile registry = new RegistryFile();
        /** The folder and, if they're to be written too, the other files of each game in the index */
        private final List<File> folders = new ArrayList<>();
        private final List<SaveFiles.Contents> rest = new ArrayList<>();

        /** How many bytes it is altogether */
        long size() {
            long size = 0;
            for (TransferIndex.Game game : index.games) size += game.savesSize() + game.restSize;
            return size;
        }

        private TransferIndex.Game add(Installed game, List<SaveFiles.Item> saves, SaveFiles.Contents rest) throws IOException {
            TransferIndex.Game entry = new TransferIndex.Game(game.name());
            for (String exe : game.exes) entry.exes.put(exe, game.identity(exe));
            for (SaveFiles.Item save : saves) {
                long crc = SaveFiles.crc(new File(game.folder, save.path));
                entry.saves.add(new TransferIndex.Save(save.path, save.size, save.time, crc));
            }
            if (rest != null) {
                entry.whole = true;
                entry.restFiles = rest.files.size();
                entry.restSize = rest.size();
            }
            index.games.add(entry);
            folders.add(game.folder);
            this.rest.add(rest);
            return entry;
        }

        void write(OutputStream out, Work.Copying work) throws IOException {
            work.total = Math.max(1, size());
            try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(out, 1 << 16), StandardCharsets.UTF_8)) {
                put(zip, TransferIndex.NAME, index.toJson().getBytes(StandardCharsets.UTF_8));
                put(zip, TransferIndex.REGISTRY, registry.toBytes());
                // All saves first, so that taking only those doesn't mean going through whole games
                for (int i = 0; i < folders.size(); i++) {
                    TransferIndex.Game game = index.games.get(i);
                    for (TransferIndex.Save save : game.saves) {
                        File file = new File(folders.get(i), save.path);
                        put(zip, TransferIndex.SAVES + game.folder + "/" + save.path, file, save.time, work);
                    }
                }
                // Most of what's in games is packed already
                zip.setLevel(Deflater.BEST_SPEED);
                for (int i = 0; i < folders.size(); i++) {
                    if (rest.get(i) == null) continue;
                    String place = TransferIndex.GAMES + index.games.get(i).folder + "/";
                    for (String folder : rest.get(i).emptyFolders) {
                        zip.putNextEntry(new ZipEntry(place + folder + "/"));
                        zip.closeEntry();
                    }
                    for (SaveFiles.Item file : rest.get(i).files) {
                        put(zip, place + file.path, new File(folders.get(i), file.path), file.time, work);
                    }
                }
            }
        }

        private static void put(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(bytes);
            zip.closeEntry();
        }

        private static void put(ZipOutputStream zip, String name, File file, long time, Work.Copying work) throws IOException {
            ZipEntry entry = new ZipEntry(name);
            // (This one is kept to the second, whatever the time zone. setTime isn't.)
            entry.setLastModifiedTime(FileTime.fromMillis(time));
            zip.putNextEntry(entry);
            try (InputStream in = new FileInputStream(file)) {
                work.copy(in, zip);
            }
            zip.closeEntry();
        }
    }

    /** Works out what to write to have only a game's saves. */
    static Parcel packSaves(Context context, Installed game) throws IOException {
        Parcel parcel = start(context);
        addGame(parcel, new GameNotes(context), context, game, false);
        parcel.registry.take(RegistryFile.read(Folders.registry(context)), game.name(), game.name());
        return parcel;
    }

    /**
     * Works out what to write to have everything from all of these games but the games themselves, or, with {@code
     * whole}, those too.
     */
    static Parcel packAll(Context context, List<Installed> games, boolean whole) throws IOException {
        Parcel parcel = start(context);
        GameNotes notes = new GameNotes(context);
        for (Installed game : games) {
            // A folder without a game that can be played has no saves, but later versions may be able to play it
            if (whole || !game.exes.isEmpty()) addGame(parcel, notes, context, game, whole);
        }
        // All of it: older versions of the app didn't note which game has used what
        parcel.registry = RegistryFile.read(Folders.registry(context));
        parcel.index.settings = settings(context);
        return parcel;
    }

    private static Parcel start(Context context) {
        Parcel parcel = new Parcel();
        try {
            parcel.index.app = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        parcel.index.made = System.currentTimeMillis();
        return parcel;
    }

    private static void addGame(Parcel parcel, GameNotes notes, Context context, Installed game, boolean whole)
            throws IOException {
        SaveFiles.Contents contents = SaveFiles.contents(game.folder);
        List<SaveFiles.Item> saves = saves(notes, game, contents);
        if (whole) contents.files.removeAll(saves);
        String name = game.name();
        TransferIndex.Game entry = parcel.add(game, saves, whole ? contents : null);
        entry.unpacked = notes.unpacked(name);
        entry.added = notes.added(name, 0);
        entry.played = notes.played(name);
        entry.tags.addAll(notes.tags(name));
        entry.layout = Layouts.text(context, name);
        entry.zoom = Layouts.zoomText(context, name);
    }

    /** The saves among what's in a game's folder */
    static List<SaveFiles.Item> saves(GameNotes notes, Installed game, SaveFiles.Contents contents) {
        if (game.exes.isEmpty()) return new ArrayList<>();
        String name = game.name();
        long unpackedBy = SaveFiles.unpackedBy(contents.files, game.exes, notes.unpacked(name));
        return SaveFiles.saves(game.folder, contents.files, unpackedBy, notes.knownSaves(name));
    }

    // What's set for all games

    /** The names of GameActivity's settings that move along */
    private static final List<String> SWITCHES = Arrays.asList("clock", "key_panel_keep_open");
    private static final String CLOCK_PLACE = "clock_place";

    private static JSONObject settings(Context context) {
        JSONObject settings = new JSONObject();
        SharedPreferences game = GameActivity.settings(context);
        try {
            settings.put("sort", new GameNotes(context).sort());
            for (String name : SWITCHES) {
                if (game.contains(name)) settings.put(name, game.getBoolean(name, false));
            }
            if (game.contains(CLOCK_PLACE)) settings.put(CLOCK_PLACE, game.getInt(CLOCK_PLACE, 0));
            String layout = Layouts.text(context, null);
            if (layout != null) settings.put("layout", new JSONObject(layout));
            String pad = Layouts.padText(context);
            if (pad != null) settings.put("controller", pad);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        return settings;
    }

    /** Whether anything was set here for all games, which {@link #finish} would replace with what's in a file */
    static boolean hasSettings(Context context) {
        // (How the list is sorted is always among them)
        return settings(context).length() > 1;
    }

    private static void applySettings(Context context, JSONObject settings) {
        if (settings.has("sort")) new GameNotes(context).setSort(settings.optInt("sort"));
        SharedPreferences.Editor game = GameActivity.settings(context).edit();
        for (String name : SWITCHES) {
            if (settings.has(name)) game.putBoolean(name, settings.optBoolean(name));
        }
        if (settings.has(CLOCK_PLACE)) game.putInt(CLOCK_PLACE, settings.optInt(CLOCK_PLACE));
        // Right away, as the game's process reads it from the file
        game.commit();
        JSONObject layout = settings.optJSONObject("layout");
        if (layout != null) Layouts.putText(context, null, layout.toString());
        if (settings.has("controller")) Layouts.savePadKeys(context, PadKeys.parse(settings.optString("controller")));
    }

    // Reading

    /** A file the player picked, which is read more than once */
    interface Opener {
        InputStream open() throws IOException;
    }

    /** What a file says is in it */
    static final class Arrival {
        final TransferIndex index;
        final RegistryFile registry;

        Arrival(TransferIndex index, RegistryFile registry) {
            this.index = index;
            this.registry = registry;
        }

        /** Whether there's something a game saved in there */
        boolean hasSaves(TransferIndex.Game game) {
            return !game.saves.isEmpty() || registry.count(registry.keys(game.folder)) > 0;
        }
    }

    /** What a file says is in it, or null if it isn't one that {@link Parcel#write} wrote */
    static Arrival look(Opener file) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(file.open()), StandardCharsets.UTF_8)) {
            ZipEntry first;
            try {
                first = zip.getNextEntry();
            } catch (IOException | IllegalArgumentException e) {
                // Not a ZIP, or one with names in another encoding
                return null;
            }
            if (first == null || !first.getName().equals(TransferIndex.NAME)) return null;
            TransferIndex index = TransferIndex.parse(new String(readAll(zip), StandardCharsets.UTF_8));
            if (index == null) return null;
            ZipEntry second = zip.getNextEntry();
            boolean registry = second != null && second.getName().equals(TransferIndex.REGISTRY);
            return new Arrival(index, registry ? RegistryFile.parse(readAll(zip)) : new RegistryFile());
        }
    }

    /** More than any of these would ever be: a damaged file shouldn't fill the memory */
    private static final int MOST_TEXT = 64 << 20;

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[1 << 14];
        for (int n; (n = in.read(buffer)) > 0; ) {
            if (out.size() > MOST_TEXT) throw new Problem(R.string.damaged);
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    /** Where an exe that both have is: in the file, and here. Or null */
    private static String[] sameExe(TransferIndex.Game game, Installed here) {
        for (String exe : here.exes) {
            // Its size is quick to look at
            String size = new File(here.folder, exe).length() + "-";
            for (Map.Entry<String, String> other : game.exes.entrySet()) {
                try {
                    if (other.getValue().startsWith(size) && other.getValue().equals(here.identity(exe))) {
                        return new String[] {other.getKey(), exe};
                    }
                } catch (IOException ignored) {
                }
            }
        }
        return null;
    }

    /** Which game here each of a file's games is, going by their exes. Those that aren't here are left out. */
    private static Map<TransferIndex.Game, Installed> match(List<TransferIndex.Game> games, List<Installed> installed) {
        Map<TransferIndex.Game, Installed> matches = new HashMap<>();
        Set<Installed> left = new HashSet<>(installed);
        // One in a folder of the same name first, as there can be several copies of a game
        for (boolean sameName : new boolean[] {true, false}) {
            for (TransferIndex.Game game : games) {
                if (matches.containsKey(game)) continue;
                for (Installed here : installed) {
                    if (!left.contains(here) || (sameName && !here.name().equals(game.folder))) continue;
                    // (Without a game that can be played, there's only the name to go by)
                    if (sameExe(game, here) != null || (sameName && game.exes.isEmpty() && here.exes.isEmpty())) {
                        matches.put(game, here);
                        left.remove(here);
                        break;
                    }
                }
            }
        }
        return matches;
    }

    /** What to do with one of a file's games */
    static final class Step {
        final TransferIndex.Game game;
        /** The game here that takes what's in the file, or null to add the whole game */
        final Installed here;
        /** Whether to put its saves over those here */
        boolean takeSaves = true;
        /** Whether to add its tags, and use its button layout and zoom if there are none here */
        boolean takeNotes = true;
        /** Whether the file is the one that {@link #keep} wrote here, to go back to */
        private boolean takesBack;
        /** Where its files are until all of them are there */
        private File arriving;

        Step(TransferIndex.Game game, Installed here) {
            this.game = game;
            this.here = here;
        }

        /** Whether this save is among the files to unpack */
        private boolean wants(TransferIndex.Save save) {
            return here == null || (takeSaves && SaveFiles.canBeSave(save.path, save.size));
        }

        /** The paths of the saves to unpack */
        private Set<String> wanted() {
            Set<String> paths = new HashSet<>();
            for (TransferIndex.Save save : game.saves) {
                if (wants(save)) paths.add(save.path);
            }
            return paths;
        }

        /** How many bytes it puts here */
        long size() {
            long size = here == null ? game.restSize : 0;
            for (TransferIndex.Save save : game.saves) {
                if (wants(save)) size += save.size;
            }
            return size;
        }
    }

    /** What reading a file would do here */
    static final class Plan {
        final Arrival arrival;
        /** Games that aren't here yet, and are in the file whole */
        final List<Step> toAdd = new ArrayList<>();
        /** Games that are here, but without saves */
        final List<Step> withoutSaves = new ArrayList<>();
        /** Games whose saves here are other than those in the file, by which were changed last */
        final List<Step> newerHere = new ArrayList<>(), newerInFile = new ArrayList<>();
        /** Games whose saves are the same, or that have none in the file */
        final List<Step> same = new ArrayList<>();
        /** Games that aren't here, and that the file only has the saves of */
        final List<TransferIndex.Game> missing = new ArrayList<>();

        Plan(Arrival arrival) {
            this.arrival = arrival;
        }

        List<Step> all() {
            List<Step> all = new ArrayList<>(toAdd);
            for (List<Step> steps : Arrays.asList(withoutSaves, newerHere, newerInFile, same)) all.addAll(steps);
            return all;
        }
    }

    static Plan plan(Context context, Arrival arrival, List<Installed> installed) throws IOException {
        Plan plan = new Plan(arrival);
        GameNotes notes = new GameNotes(context);
        RegistryFile registry = RegistryFile.read(Folders.registry(context));
        Map<TransferIndex.Game, Installed> matches = match(arrival.index.games, installed);
        for (TransferIndex.Game game : arrival.index.games) {
            Installed here = matches.get(game);
            Step step = new Step(game, here);
            if (here != null) {
                List<Step> steps = compare(arrival, step, notes, registry, plan);
                step.takeSaves = steps != plan.same;
                steps.add(step);
            } else if (game.whole) {
                plan.toAdd.add(step);
            } else if (arrival.hasSaves(game)) {
                plan.missing.add(game);
            }
        }
        return plan;
    }

    /** Which of the plan's lists a game that's here belongs in */
    private static List<Step> compare(Arrival arrival, Step step, GameNotes notes, RegistryFile registry, Plan plan)
            throws IOException {
        boolean same = !registry.differs(arrival.registry, step.game.folder);
        String[] exes = exes(step.game, step.here);
        for (TransferIndex.Save save : step.game.saves) {
            if (!same) break;
            File file = new File(step.here.folder, place(save.path, exes));
            same = !step.wants(save) || (file.length() == save.size && file.isFile() && SaveFiles.crc(file) == save.crc);
        }
        if (same) return plan.same;
        long inFile = step.game.lastSaved(), last = lastSaved(notes, step.here);
        if (last == 0 && registry.count(arrival.registry.keys(step.game.folder)) == 0) return plan.withoutSaves;
        if (inFile == 0 || last == 0) {
            // The registry has no times, so when the game was last played has to do if it only saves there
            inFile = Math.max(inFile, step.game.played);
            last = Math.max(last, notes.played(step.here.name()));
        }
        return inFile > last ? plan.newerInFile : plan.newerHere;
    }

    /** When a game's saves here were last changed, or 0 if it has none */
    static long lastSaved(GameNotes notes, Installed here) {
        long last = 0;
        for (SaveFiles.Item save : saves(notes, here, SaveFiles.contents(here.folder))) last = Math.max(last, save.time);
        return last;
    }

    /**
     * What a file has for one game here: that game, or else one from a folder of the same name, or else the only one
     * there is. Null if it's none of these.
     */
    static TransferIndex.Game choose(Arrival arrival, Installed here) {
        List<TransferIndex.Game> games = arrival.index.games;
        for (TransferIndex.Game game : games) {
            if (isSame(game, here) && (game.folder.equals(here.name()) || arrival.hasSaves(game))) return game;
        }
        for (TransferIndex.Game game : games) {
            if (game.folder.equals(here.name())) return game;
        }
        return games.size() == 1 ? games.get(0) : null;
    }

    static boolean isSame(TransferIndex.Game game, Installed here) {
        return sameExe(game, here) != null;
    }

    /** The exes that tell where a file's saves go here: the same one if there is one, or else the first of either */
    private static String[] exes(TransferIndex.Game game, Installed here) {
        String[] same = sameExe(game, here);
        if (same != null || game.exes.isEmpty() || here.exes.isEmpty()) return same;
        return new String[] {game.exes.keySet().iterator().next(), here.exes.get(0)};
    }

    /** Where a save in a file goes here */
    private static String place(String path, String[] exes) {
        return exes == null ? path : SaveFiles.moved(path, exes[0], exes[1]);
    }

    /**
     * Takes the files for these steps out of a file, to places where they aren't used yet. {@link #finish} then puts
     * them where they belong.
     */
    static void unpack(Context context, Opener file, List<Step> steps, Work.Copying work) throws IOException {
        File arriving = Folders.arriving(context);
        Folders.delete(arriving);
        Map<String, Step> byFolder = new HashMap<>();
        Map<Step, Set<String>> wanted = new HashMap<>();
        long total = 0;
        boolean whole = false;
        for (Step step : steps) {
            step.arriving = new File(arriving, String.valueOf(byFolder.size()));
            if (!step.arriving.mkdirs()) throw new Problem(R.string.cant_make_folder, step.arriving);
            byFolder.put(step.game.folder, step);
            wanted.put(step, step.wanted());
            total += step.size();
            whole |= step.here == null;
        }
        work.total = Math.max(1, total);
        Map<Step, Integer> restFiles = new HashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(file.open(), 1 << 16), StandardCharsets.UTF_8)) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                String name = entry.getName();
                boolean save = name.startsWith(TransferIndex.SAVES);
                if (!save && !name.startsWith(TransferIndex.GAMES)) continue;
                // What comes after the saves is only for whole games
                if (!save && !whole) break;
                String place = name.substring((save ? TransferIndex.SAVES : TransferIndex.GAMES).length());
                int slash = place.indexOf('/');
                Step step = slash < 0 ? null : byFolder.get(place.substring(0, slash));
                if (step == null || (step.here != null && !(save && step.takeSaves))) continue;
                if (!save && !entry.isDirectory()) restFiles.merge(step, 1, Integer::sum);
                String path = place.substring(slash + 1);
                if (entry.isDirectory()) path = path.substring(0, Math.max(0, path.length() - 1));
                if (!SaveFiles.isSafePath(path) || (step.here != null && !wanted.get(step).contains(path))) continue;
                File target = new File(step.arriving, path);
                if (entry.isDirectory()) {
                    target.mkdirs();
                    continue;
                }
                target.getParentFile().mkdirs();
                try (OutputStream out = new FileOutputStream(target)) {
                    work.copy(zip, out);
                }
                if (entry.getLastModifiedTime() != null) target.setLastModified(entry.getLastModifiedTime().toMillis());
            }
        }
        // A file that was cut off somewhere (by a full disk, say) can look like one that just ends there
        for (Step step : steps) {
            boolean complete = step.here != null || restFiles.getOrDefault(step, 0) >= step.game.restFiles;
            for (TransferIndex.Save save : step.game.saves) {
                complete &= !step.wants(save) || new File(step.arriving, save.path).length() == save.size;
            }
            if (!complete) throw new Problem(R.string.missing_end, step.game.folder);
        }
    }

    /**
     * Puts files that were picked one by one into a game's folder, at the paths given with them. (The files are in {@link
     * Folders#arriving}, and gone from there afterwards.)
     */
    static void finishLoose(Context context, Installed here, Map<String, File> files) throws IOException {
        TransferIndex.Game game = new TransferIndex.Game(here.name());
        Step step = new Step(game, here);
        step.takeNotes = false;
        step.arriving = new File(Folders.arriving(context), "in_place");
        for (Map.Entry<String, File> file : files.entrySet()) {
            File target = new File(step.arriving, file.getKey());
            target.getParentFile().mkdirs();
            long size = file.getValue().length(), time = file.getValue().lastModified();
            if (!file.getValue().renameTo(target)) throw new Problem(R.string.cant_write, file.getKey());
            game.saves.add(new TransferIndex.Save(file.getKey(), size, time, 0));
        }
        finish(context, new Arrival(new TransferIndex(), new RegistryFile()), Collections.singletonList(step), false);
    }

    /**
     * Puts what {@link #unpack} took out where it belongs, which only takes a moment. With {@code settings}, also what
     * the file has set for all games.
     */
    static void finish(Context context, Arrival arrival, List<Step> steps, boolean settings) throws IOException {
        GameNotes notes = new GameNotes(context);
        RegistryFile registry = RegistryFile.read(Folders.registry(context));
        try {
            for (Step step : steps) {
                if (step.here == null) {
                    addWhole(context, arrival, step, registry, notes);
                    continue;
                }
                if (step.takeSaves) takeSaves(context, arrival, step, registry, notes);
                if (step.takeNotes) takeNotes(context, step.game, step.here.name(), notes);
            }
            if (arrival.index.settings != null) registry.addUnclaimed(arrival.registry);
            if (settings && arrival.index.settings != null) applySettings(context, arrival.index.settings);
        } finally {
            // Even if something went wrong: the games that were done need theirs
            registry.write(Folders.registry(context));
            Folders.delete(Folders.arriving(context));
        }
    }

    private static void addWhole(Context context, Arrival arrival, Step step, RegistryFile registry, GameNotes notes)
            throws IOException {
        TransferIndex.Game game = step.game;
        List<String> saves = new ArrayList<>();
        for (TransferIndex.Save save : game.saves) {
            // (The file's own times are only to the second)
            new File(step.arriving, save.path).setLastModified(save.time);
            saves.add(save.path);
        }
        File folder = LauncherActivity.unique(Folders.games(context), game.folder);
        if (!step.arriving.renameTo(folder)) throw new Problem(R.string.cant_make_folder, folder.getName());
        String name = folder.getName();
        notes.setAdded(name, game.added > 0 ? game.added : System.currentTimeMillis());
        if (game.unpacked > 0) notes.setUnpacked(name, game.unpacked);
        notes.addKnownSaves(name, saves);
        takeNotes(context, game, name, notes);
        registry.take(arrival.registry, game.folder, name);
    }

    private static void takeNotes(Context context, TransferIndex.Game game, String name, GameNotes notes) {
        if (!game.tags.isEmpty()) {
            Set<String> tags = notes.tags(name);
            tags.addAll(game.tags);
            notes.setTags(name, tags);
        }
        if (game.played > notes.played(name)) notes.setPlayed(name, game.played);
        if (game.layout != null && !Layouts.hasOwn(context, name)) Layouts.putText(context, name, game.layout);
        if (game.zoom != null && Layouts.loadZoom(context, name) == null) Layouts.putZoomText(context, name, game.zoom);
    }

    /** Puts a game's saves over those here, having kept what that replaces (see {@link #undo}). */
    private static void takeSaves(Context context, Arrival arrival, Step step, RegistryFile registry, GameNotes notes)
            throws IOException {
        TransferIndex.Game game = step.game;
        Installed here = step.here;
        String[] exes = exes(game, here);
        Map<String, TransferIndex.Save> places = new HashMap<>();
        for (TransferIndex.Save save : game.saves) {
            // (Unless it's from here, the file could have been made to replace the game's own files)
            if (step.wants(save) && (step.takesBack || SaveFiles.canBeSave(new File(step.arriving, save.path)))) {
                places.put(place(save.path, exes), save);
            }
        }
        List<String> absent = new ArrayList<>();
        for (String path : step.takesBack ? game.absent : Collections.<String>emptyList()) absent.add(place(path, exes));
        keep(context, step, places.keySet(), absent, registry.part(arrival.registry.keys(game.folder), here.name()), notes);
        for (Map.Entry<String, TransferIndex.Save> place : places.entrySet()) {
            File target = new File(here.folder, place.getKey());
            target.getParentFile().mkdirs();
            if (!new File(step.arriving, place.getValue().path).renameTo(target)) {
                throw new Problem(R.string.cant_write, place.getKey());
            }
            target.setLastModified(place.getValue().time);
        }
        for (String path : absent) new File(here.folder, path).delete();
        notes.addKnownSaves(here.name(), places.keySet());
        registry.take(arrival.registry, game.folder, here.name());
    }

    // Going back to the saves from before an import

    /**
     * Keeps the files that are about to be replaced or deleted, notes which of them aren't there, and keeps the part of
     * the registry, to go back to all of that if the player wants to. Replaces what was kept for the game before.
     */
    private static void keep(Context context, Step step, Collection<String> replaced, Collection<String> deleted,
            RegistryFile registry, GameNotes notes) throws IOException {
        Installed here = step.here;
        List<SaveFiles.Item> there = new ArrayList<>();
        List<String> absent = new ArrayList<>(), original = new ArrayList<>();
        Set<String> paths = new TreeSet<>(replaced), saves = new HashSet<>();
        paths.addAll(deleted);
        for (SaveFiles.Item save : saves(notes, here, SaveFiles.contents(here.folder))) saves.add(save.path);
        for (String path : paths) {
            File file = new File(here.folder, path);
            if (file.isFile()) there.add(new SaveFiles.Item(path, file.length(), file.lastModified()));
            else absent.add(path);
            if (!saves.contains(path)) original.add(path);
        }
        Parcel parcel = start(context);
        TransferIndex.Game entry = parcel.add(here, there, null);
        entry.absent.addAll(absent);
        entry.original.addAll(original);
        entry.wentBack = step.takesBack;
        parcel.registry = registry;
        File undo = Folders.undo(context, here.name());
        File temp = new File(undo.getPath() + ".tmp");
        try (OutputStream out = new FileOutputStream(temp)) {
            parcel.write(out, new Work.Copying("", null));
        }
        if (!temp.renameTo(undo)) throw new Problem(R.string.cant_keep_saves);
    }

    /** When the saves that {@link #undo} would go back to made way for others, or 0 if none have been kept */
    static long canUndoSince(Context context, String game) {
        return Folders.undo(context, game).lastModified();
    }

    /** Whether they made way by {@link #undo} itself, so that it would now undo that, and not an import */
    static boolean hasGoneBack(Context context, String game) {
        try {
            Arrival kept = look(() -> new FileInputStream(Folders.undo(context, game)));
            return kept != null && !kept.index.games.isEmpty() && kept.index.games.get(0).wentBack;
        } catch (IOException e) {
            // Going back will say so
            return false;
        }
    }

    /** Goes back to the saves from before the last import. What's there now is kept instead, so this can be undone too. */
    static void undo(Context context, Installed here) throws IOException {
        Opener kept = () -> new FileInputStream(Folders.undo(context, here.name()));
        Arrival arrival = look(kept);
        if (arrival == null || arrival.index.games.isEmpty()) throw new Problem(R.string.cant_read_kept_saves);
        Step step = new Step(arrival.index.games.get(0), here);
        step.takesBack = true;
        // Reads all that's needed of the file, which is then replaced by one with the saves that are there now
        unpack(context, kept, Collections.singletonList(step), new Work.Copying("", null));
        finish(context, arrival, Collections.singletonList(step), false);
        new GameNotes(context).removeKnownSaves(here.name(), step.game.original);
    }
}
