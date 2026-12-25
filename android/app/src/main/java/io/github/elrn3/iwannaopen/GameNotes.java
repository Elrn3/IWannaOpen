package io.github.elrn3.iwannaopen;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

/**
 * What the game list keeps about each game, by the name of its folder in the games folder (as {@link Layouts} does):
 * when it was added, when it was last played, the tags it was given and what's needed to tell its saves (see {@link
 * SaveFiles}). Also how the list is sorted and filtered.
 */
final class GameNotes {
    /** How the list can be sorted, in the order the sort menu shows them */
    static final int SORT_NAME = 0;
    static final int SORT_NEWEST = 1;
    static final int SORT_OLDEST = 2;
    static final int SORT_PLAYED = 3;
    static final int SORT_LARGEST = 4;
    static final int SORT_SMALLEST = 5;
    static final int[] SORT_NAMES = {R.string.sort_name, R.string.sort_newest, R.string.sort_oldest,
            R.string.sort_played, R.string.sort_largest, R.string.sort_smallest};

    private final SharedPreferences prefs;

    GameNotes(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences("game_notes", Context.MODE_PRIVATE);
    }

    /**
     * When the folder was added, in milliseconds. A folder that wasn't added by the import button is taken as added
     * when it was first seen, at {@code seen} (its modification time then), which is remembered from then on: the
     * folder's own time changes whenever a game saves into it.
     */
    long added(String folder, long seen) {
        long time = prefs.getLong("added/" + folder, 0);
        if (time == 0) {
            time = seen;
            prefs.edit().putLong("added/" + folder, time).apply();
        }
        return time;
    }

    void setAdded(String folder, long time) {
        prefs.edit().putLong("added/" + folder, time).apply();
    }

    /** Forgets what's only true for the files in the folders that aren't in {@code folders}: one that comes back is new */
    void keepOnly(Set<String> folders) {
        SharedPreferences.Editor edit = null;
        for (String key : prefs.getAll().keySet()) {
            for (String kind : new String[] {"added/", "unpacked/", "saves/"}) {
                if (key.startsWith(kind) && !folders.contains(key.substring(kind.length()))) {
                    if (edit == null) edit = prefs.edit();
                    edit.remove(key);
                }
            }
        }
        if (edit != null) edit.apply();
    }

    /** When the game in the folder had been unpacked, in milliseconds, or 0 if that isn't known */
    long unpacked(String folder) {
        return prefs.getLong("unpacked/" + folder, 0);
    }

    void setUnpacked(String folder, long time) {
        prefs.edit().putLong("unpacked/" + folder, time).apply();
    }

    /** Where files are in the folder that are saves, even if they're older than the game: they came from another device */
    Set<String> knownSaves(String folder) {
        return Collections.unmodifiableSet(prefs.getStringSet("saves/" + folder, Collections.emptySet()));
    }

    void addKnownSaves(String folder, Collection<String> paths) {
        if (paths.isEmpty()) return;
        Set<String> all = new HashSet<>(knownSaves(folder));
        all.addAll(paths);
        prefs.edit().putStringSet("saves/" + folder, all).apply();
    }

    void removeKnownSaves(String folder, Collection<String> paths) {
        Set<String> all = new HashSet<>(knownSaves(folder));
        if (all.removeAll(paths)) prefs.edit().putStringSet("saves/" + folder, all).apply();
    }

    /** When a game in the folder was last started, in milliseconds, or 0 if never */
    long played(String folder) {
        return prefs.getLong("played/" + folder, 0);
    }

    void setPlayed(String folder, long time) {
        prefs.edit().putLong("played/" + folder, time).apply();
    }

    /** The folder's tags, sorted; a copy that can be changed and given to {@link #setTags} */
    Set<String> tags(String folder) {
        return new TreeSet<>(prefs.getStringSet("tags/" + folder, Collections.emptySet()));
    }

    void setTags(String folder, Set<String> tags) {
        if (tags.isEmpty()) prefs.edit().remove("tags/" + folder).apply();
        else prefs.edit().putStringSet("tags/" + folder, new HashSet<>(tags)).apply();
    }

    /** For a folder that was deleted */
    void forget(String folder) {
        prefs.edit().remove("added/" + folder).remove("unpacked/" + folder).remove("saves/" + folder)
                .remove("played/" + folder).remove("tags/" + folder).apply();
    }

    int sort() {
        int sort = prefs.getInt("sort", SORT_NAME);
        return sort >= 0 && sort < SORT_NAMES.length ? sort : SORT_NAME;
    }

    void setSort(int sort) {
        prefs.edit().putInt("sort", sort).apply();
    }

    static boolean bySize(int sort) {
        return sort == SORT_LARGEST || sort == SORT_SMALLEST;
    }

    /** The tag the list shows the games of: null for all of them, "" for the ones without tags */
    String filter() {
        return prefs.getString("filter", null);
    }

    void setFilter(String filter) {
        if (filter == null) prefs.edit().remove("filter").apply();
        else prefs.edit().putString("filter", filter).apply();
    }
}
