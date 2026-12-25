package io.github.elrn3.iwannaopen;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a file for moving saves, or whole games, to another device says about itself. That's the file's first entry; see
 * {@link Transfer} for the rest of it. Later versions of the app have to be able to read what this one writes.
 */
final class TransferIndex {
    /**
     * The entries of such a file, a ZIP: this, the registry's lines (see {@link RegistryFile}), each game's saves, in a
     * folder named after the game's, and then, if the games are in there too, the rest of their files in the same way.
     */
    static final String NAME = "iwannaopen.json", REGISTRY = "registry.txt", SAVES = "saves/", GAMES = "games/";

    private static final String FORMAT = "IWannaOpen transfer";
    /** Goes up when versions of the app from before couldn't make sense of the file any more */
    private static final int VERSION = 1;

    static final class Save {
        /** Where it is in the game's folder */
        final String path;
        final long size, time, crc;

        Save(String path, long size, long time, long crc) {
            this.path = path;
            this.size = size;
            this.time = time;
            this.crc = crc;
        }
    }

    static final class Game {
        /** The name of its folder */
        final String folder;
        /** What {@link SaveFiles#identity} says of its exes, by where they are in the folder */
        final Map<String, String> exes = new LinkedHashMap<>();
        /** When it had been unpacked, was added to the list and was last played (see {@link GameNotes}), or 0 */
        long unpacked, added, played;
        final List<String> tags = new ArrayList<>();
        /** Its own button layout, as {@link Layouts} keeps it, and its zoom, or null */
        String layout, zoom;
        final List<Save> saves = new ArrayList<>();
        /**
         * Only used to undo an import: files that weren't there, and are to be deleted to go back to that, and those of
         * the saves that the game came with, so that weren't saves yet.
         */
        final List<String> absent = new ArrayList<>(), original = new ArrayList<>();
        /** Likewise: these saves made way for ones from before an import, not for imported ones */
        boolean wentBack;
        /** Whether the rest of its files are in the file too, how many there are and how big they are together */
        boolean whole;
        int restFiles;
        long restSize;

        Game(String folder) {
            this.folder = folder;
        }

        /** When its saves were last changed, or 0 without any */
        long lastSaved() {
            long last = 0;
            for (Save save : saves) last = Math.max(last, save.time);
            return last;
        }

        long savesSize() {
            long size = 0;
            for (Save save : saves) size += save.size;
            return size;
        }
    }

    /** The version of the app that wrote it, and when */
    String app = "";
    long made;
    final List<Game> games = new ArrayList<>();
    /** Settings of the app for all games, or null */
    JSONObject settings;

    String toJson() {
        try {
            JSONArray games = new JSONArray();
            for (Game game : this.games) {
                JSONObject exes = new JSONObject();
                for (Map.Entry<String, String> exe : game.exes.entrySet()) exes.put(exe.getKey(), exe.getValue());
                JSONArray saves = new JSONArray();
                for (Save save : game.saves) {
                    saves.put(new JSONObject().put("path", save.path).put("size", save.size).put("time", save.time)
                            .put("crc", save.crc));
                }
                JSONObject o = new JSONObject().put("folder", game.folder).put("exes", exes)
                        .put("unpacked", game.unpacked).put("added", game.added).put("played", game.played)
                        .put("saves", saves);
                if (!game.tags.isEmpty()) o.put("tags", new JSONArray(game.tags));
                if (game.layout != null) o.put("layout", new JSONObject(game.layout));
                if (game.zoom != null) o.put("zoom", game.zoom);
                if (!game.absent.isEmpty()) o.put("absent", new JSONArray(game.absent));
                if (!game.original.isEmpty()) o.put("original", new JSONArray(game.original));
                if (game.wentBack) o.put("wentBack", true);
                if (game.whole) o.put("rest", new JSONObject().put("files", game.restFiles).put("size", game.restSize));
                games.put(o);
            }
            JSONObject root = new JSONObject().put("format", FORMAT).put("version", VERSION).put("app", app)
                    .put("made", made).put("games", games);
            if (settings != null) root.put("settings", settings);
            return root.toString(1);
        } catch (JSONException e) {
            // Only for numbers that JSON doesn't have
            throw new IllegalStateException(e);
        }
    }

    /** Returns null if the text isn't such a file's, and fails if it's one that this version can't read. */
    static TransferIndex parse(String json) throws IOException {
        JSONObject root;
        try {
            root = new JSONObject(json);
        } catch (JSONException e) {
            return null;
        }
        if (!FORMAT.equals(root.optString("format"))) return null;
        if (root.optInt("version") > VERSION) throw new Problem(R.string.newer_version);
        TransferIndex index = new TransferIndex();
        index.app = root.optString("app");
        index.made = root.optLong("made");
        index.settings = root.optJSONObject("settings");
        JSONArray games = root.optJSONArray("games");
        for (int i = 0; games != null && i < games.length(); i++) {
            JSONObject o = games.optJSONObject(i);
            // Paths and names come from the file, so nothing is done with ones that lead anywhere else
            if (o == null || !SaveFiles.isSafeName(o.optString("folder"))) continue;
            Game game = new Game(o.optString("folder"));
            JSONObject exes = o.optJSONObject("exes");
            if (exes != null) {
                for (Iterator<String> paths = exes.keys(); paths.hasNext(); ) {
                    String path = paths.next();
                    if (SaveFiles.isSafePath(path)) game.exes.put(path, exes.optString(path));
                }
            }
            game.unpacked = o.optLong("unpacked");
            game.added = o.optLong("added");
            game.played = o.optLong("played");
            game.tags.addAll(strings(o.optJSONArray("tags")));
            JSONObject layout = o.optJSONObject("layout");
            if (layout != null) game.layout = layout.toString();
            if (o.has("zoom")) game.zoom = o.optString("zoom");
            for (String path : strings(o.optJSONArray("absent"))) {
                if (SaveFiles.isSafePath(path)) game.absent.add(path);
            }
            game.original.addAll(strings(o.optJSONArray("original")));
            game.wentBack = o.optBoolean("wentBack");
            JSONObject rest = o.optJSONObject("rest");
            if (rest != null) {
                game.whole = true;
                game.restFiles = rest.optInt("files");
                game.restSize = rest.optLong("size");
            }
            JSONArray saves = o.optJSONArray("saves");
            for (int j = 0; saves != null && j < saves.length(); j++) {
                JSONObject save = saves.optJSONObject(j);
                if (save == null || !SaveFiles.isSafePath(save.optString("path"))) continue;
                game.saves.add(new Save(save.optString("path"), save.optLong("size"), save.optLong("time"), save.optLong("crc")));
            }
            index.games.add(game);
        }
        return index;
    }

    private static List<String> strings(JSONArray array) {
        List<String> strings = new ArrayList<>();
        for (int i = 0; array != null && i < array.length(); i++) strings.add(array.optString(i));
        return strings;
    }
}
