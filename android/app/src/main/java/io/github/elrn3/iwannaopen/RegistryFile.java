package io.github.elrn3.iwannaopen;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The file that keeps what games write to the registry (see OpenGMK/gm8emulator/src/game/registry.rs). All games share
 * it, as on Windows. It has a line for each value, "root, key, name, type, value", and one for each key that a game has
 * used, "used, root, key, game", with tabs between them, and \, tabs and line breaks escaped.
 *
 * <p>Lines are kept as they are, as text with one letter for each byte: values are in whatever encoding their game has.
 * Nothing here needs Android, so it can be tested on a PC (see android/tests).
 */
final class RegistryFile {
    /** Lines of values, by root, key and name, with tabs between them and in lower case */
    private final TreeMap<String, String> values = new TreeMap<>();
    /** The keys each game has used, as root and key, with a tab between them and in lower case */
    private final TreeMap<String, TreeSet<String>> used = new TreeMap<>();

    static RegistryFile read(File file) throws IOException {
        return file.isFile() ? parse(Files.readAllBytes(file.toPath())) : new RegistryFile();
    }

    static RegistryFile parse(byte[] bytes) {
        RegistryFile registry = new RegistryFile();
        for (String line : new String(bytes, StandardCharsets.ISO_8859_1).split("\n")) {
            String[] fields = line.split("\t", -1);
            if (fields.length == 5) {
                registry.values.put(lower(fields[0] + "\t" + fields[1] + "\t" + fields[2]), line);
            } else if (fields.length == 4 && fields[0].equals("used")) {
                registry.use(unescape(fields[3]), lower(fields[1] + "\t" + fields[2]));
            }
        }
        return registry;
    }

    byte[] toBytes() {
        StringBuilder text = new StringBuilder();
        for (String line : values.values()) text.append(line).append('\n');
        for (Map.Entry<String, TreeSet<String>> game : used.entrySet()) {
            for (String key : game.getValue()) {
                text.append("used\t").append(key).append('\t').append(escape(game.getKey())).append('\n');
            }
        }
        return text.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    /** Writes it next to the file, then over it, so a crash can't leave half a file */
    void write(File file) throws IOException {
        File temp = new File(file.getPath() + ".tmp");
        Files.write(temp.toPath(), toBytes());
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private void use(String game, String key) {
        used.computeIfAbsent(game, g -> new TreeSet<>()).add(key);
    }

    /** The keys a game has used */
    Set<String> keys(String game) {
        return Collections.unmodifiableSet(used.getOrDefault(game, new TreeSet<>()));
    }

    /** The values of a key */
    private Map<String, String> under(String key) {
        // No letter is above \u00ff here
        return values.subMap(key + "\t", key + "\t\uffff");
    }

    /** How many values there are under these keys */
    int count(Set<String> keys) {
        int count = 0;
        for (String key : keys) count += under(key).size();
        return count;
    }

    /** What there is under these keys, as used by {@code game} */
    RegistryFile part(Set<String> keys, String game) {
        RegistryFile part = new RegistryFile();
        for (String key : keys) {
            part.use(game, key);
            part.values.putAll(under(key));
        }
        return part;
    }

    /** Makes the keys that {@code game} used in {@code other} as they are there, now used by {@code here} */
    void take(RegistryFile other, String game, String here) {
        for (String key : other.keys(game)) {
            under(key).clear();
            values.putAll(other.under(key));
            use(here, key);
        }
    }

    /** Whether any of the keys that {@code game} used in {@code other} has other values here */
    boolean differs(RegistryFile other, String game) {
        for (String key : other.keys(game)) {
            if (!under(key).equals(other.under(key))) return true;
        }
        return false;
    }

    /** Forgets what a game used, and deletes what only that game did, as it was deleted. Returns whether there was any */
    boolean remove(String game) {
        TreeSet<String> keys = used.remove(game);
        if (keys == null) return false;
        for (TreeSet<String> others : used.values()) keys.removeAll(others);
        for (String key : keys) under(key).clear();
        return true;
    }

    /** Adds the values that {@code other} doesn't say any game used (older versions didn't note that), unless there are some here */
    void addUnclaimed(RegistryFile other) {
        Set<String> claimed = new TreeSet<>();
        for (TreeSet<String> keys : other.used.values()) claimed.addAll(keys);
        for (Map.Entry<String, String> value : other.values.entrySet()) {
            String key = value.getKey().substring(0, value.getKey().lastIndexOf('\t'));
            if (!claimed.contains(key)) values.putIfAbsent(value.getKey(), value.getValue());
        }
    }

    /** Only the letters a to z: the others may be halves of letters in the game's encoding */
    private static String lower(String text) {
        char[] letters = text.toCharArray();
        for (int i = 0; i < letters.length; i++) {
            if (letters[i] >= 'A' && letters[i] <= 'Z') letters[i] += 'a' - 'A';
        }
        return new String(letters);
    }

    private static String escape(String name) {
        return new String(name.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1)
                .replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r");
    }

    private static String unescape(String field) {
        StringBuilder name = new StringBuilder();
        for (int i = 0; i < field.length(); i++) {
            char c = field.charAt(i);
            if (c == '\\' && i + 1 < field.length()) {
                c = field.charAt(++i);
                if (c == 't') c = '\t';
                else if (c == 'n') c = '\n';
                else if (c == 'r') c = '\r';
            }
            name.append(c);
        }
        return new String(name.toString().getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
    }
}
