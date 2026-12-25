package io.github.elrn3.iwannaopen;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Which key each button of a game controller sends: what the player picked, else what's in {@link Pad#defaultKey}. */
final class PadKeys {
    /** What the player changed: a button (see {@link Pad}) and its key, or 0 for none */
    private final Map<Integer, Integer> changed = new TreeMap<>();

    /** The key a button sends, one of the app's own ({@link Keys#isApps}), or 0 for none */
    int key(int button) {
        Integer key = changed.get(button);
        return key != null ? key : Pad.defaultKey(button);
    }

    void set(int button, int key) {
        if (key == Pad.defaultKey(button)) changed.remove(button);
        else changed.put(button, key);
    }

    /** The buttons that don't send what they did at first */
    List<Integer> changed() {
        return new ArrayList<>(changed.keySet());
    }

    /** A button and its key on each line, for those that were changed */
    String text() {
        StringBuilder text = new StringBuilder();
        for (Map.Entry<Integer, Integer> e : changed.entrySet()) {
            text.append(e.getKey()).append(' ').append(e.getValue()).append('\n');
        }
        return text.toString();
    }

    /** Reads what {@link #text} wrote, maybe in another version: lines that mean nothing here are left out. */
    static PadKeys parse(String text) {
        PadKeys keys = new PadKeys();
        for (String line : text.split("\n")) {
            String[] words = line.trim().split(" ");
            if (words.length != 2) continue;
            try {
                int button = Integer.parseInt(words[0]), key = Integer.parseInt(words[1]);
                if (button > 0 && (key == 0 || Keys.isValid(key))) keys.set(button, key);
            } catch (NumberFormatException ignored) {
            }
        }
        return keys;
    }
}
