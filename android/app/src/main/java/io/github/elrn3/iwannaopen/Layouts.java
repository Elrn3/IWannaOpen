package io.github.elrn3.iwannaopen;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Saved on-screen button layouts: one for all games, and one per game that takes its place for that game. Also the keys
 * of game controllers' buttons, and how far each game is zoomed.
 *
 * They are small JSON files rather than SharedPreferences: the game screen runs in a different process from the
 * game list, and SharedPreferences are cached per process, so one process could overwrite what the other saved.
 */
final class Layouts {
    private Layouts() {}

    private static File dir(Context context) {
        File dir = new File(context.getFilesDir(), "layouts");
        dir.mkdirs();
        return dir;
    }

    private static File allGamesFile(Context context) {
        return new File(dir(context), "all-games.json");
    }

    /** Game folders can have any name, so the file is named after a hash of it. */
    private static File gameFile(Context context, String gameId) {
        return new File(dir(context), "game-" + hash(gameId) + ".json");
    }

    /** The layout for a game: its own, else the one for all games, else null (the built-in layout). */
    static List<ControllerView.TouchButton> load(Context context, String gameId) {
        if (gameId != null) {
            List<ControllerView.TouchButton> own = read(gameFile(context, gameId));
            if (own != null) return own;
        }
        return read(allGamesFile(context));
    }

    static boolean hasOwn(Context context, String gameId) {
        return gameId != null && gameFile(context, gameId).isFile();
    }

    /** Saves a layout for one game only. */
    static boolean saveForGame(Context context, String gameId, List<ControllerView.TouchButton> buttons) {
        if (gameId == null) return saveForAll(context, null, buttons);
        return write(gameFile(context, gameId), gameId, buttons);
    }

    /** Saves the layout for all games; the given game stops using a layout of its own, if it had one. */
    static boolean saveForAll(Context context, String gameId, List<ControllerView.TouchButton> buttons) {
        if (!write(allGamesFile(context), null, buttons)) return false;
        deleteForGame(context, gameId);
        return true;
    }

    /** Back to the built-in layout for all games; the given game stops using a layout of its own too. */
    static void resetForAll(Context context, String gameId) {
        allGamesFile(context).delete();
        deleteForGame(context, gameId);
    }

    static void deleteForGame(Context context, String gameId) {
        if (gameId != null) gameFile(context, gameId).delete();
    }

    /** A game's own layout, or the one for all games ({@code gameId} is null then), as text to take to another device */
    static String text(Context context, String gameId) {
        File file = gameId == null ? allGamesFile(context) : gameFile(context, gameId);
        // Only if it can be read
        return read(file) == null ? null : readText(file);
    }

    /** Keeps a layout that {@link #text} gave, maybe on another device. Does nothing with one that can't be read. */
    static void putText(Context context, String gameId, String text) {
        List<ControllerView.TouchButton> buttons = parse(text);
        if (buttons != null) write(gameId == null ? allGamesFile(context) : gameFile(context, gameId), gameId, buttons);
    }

    // The keys of game controllers' buttons, for all games

    private static File padFile(Context context) {
        return new File(dir(context), "controller.txt");
    }

    static PadKeys padKeys(Context context) {
        String text = padText(context);
        return text == null ? new PadKeys() : PadKeys.parse(text);
    }

    static boolean savePadKeys(Context context, PadKeys keys) {
        File file = padFile(context);
        String text = keys.text();
        if (text.isEmpty()) return file.delete() || !file.exists();
        try {
            write(file, text);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** What the player changed, as text to take to another device, or null */
    static String padText(Context context) {
        return readText(padFile(context));
    }

    // Each game's zoom (see GameActivity), kept in a small file of its own for the same reason

    private static File zoomFile(Context context, String gameId) {
        File dir = new File(context.getFilesDir(), "zoom");
        dir.mkdirs();
        return new File(dir, "game-" + hash(gameId) + ".txt");
    }

    /** How many times the game's picture is zoomed and the point of it in the middle, or null if it isn't. */
    static float[] loadZoom(Context context, String gameId) {
        return gameId == null ? null : parseZoom(readText(zoomFile(context, gameId)));
    }

    private static float[] parseZoom(String text) {
        if (text == null) return null;
        try {
            String[] parts = text.trim().split(" ");
            return new float[] {Float.parseFloat(parts[0]), Float.parseFloat(parts[1]), Float.parseFloat(parts[2])};
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** The game's zoom as text to take to another device, or null. */
    static String zoomText(Context context, String gameId) {
        return loadZoom(context, gameId) == null ? null : readText(zoomFile(context, gameId));
    }

    /** Keeps a zoom that {@link #zoomText} gave, maybe on another device. */
    static void putZoomText(Context context, String gameId, String text) {
        saveZoom(context, gameId, parseZoom(text));
    }

    /** Keeps the game's zoom ({@code null}, or a zoom of 1, for none). */
    static void saveZoom(Context context, String gameId, float[] zoom) {
        if (gameId == null) return;
        File file = zoomFile(context, gameId);
        if (zoom == null || zoom.length < 3 || !(zoom[0] > 1f)) {
            file.delete();
            return;
        }
        try {
            String text = String.format(Locale.ROOT, "%.4f %.5f %.5f", zoom[0], zoom[1], zoom[2]);
            Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    /** What's in the file, or null if there's none */
    private static String readText(File file) {
        try {
            return file.isFile() ? new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8) : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static List<ControllerView.TouchButton> read(File file) {
        return parse(readText(file));
    }

    private static List<ControllerView.TouchButton> parse(String text) {
        if (text == null) return null;
        try {
            JSONObject root = new JSONObject(text);
            JSONArray array = root.getJSONArray("buttons");
            List<ControllerView.TouchButton> buttons = new ArrayList<>();
            boolean keyPanel = false;
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.getJSONObject(i);
                int vk = o.getInt("vk");
                if (!Keys.isValid(vk)) continue;
                keyPanel |= vk == Keys.KEY_PANEL;
                buttons.add(new ControllerView.TouchButton(vk, o.optString("label", Keys.name(vk)),
                        clamp((float) o.getDouble("x"), 0f, 1f), clamp((float) o.getDouble("y"), 0f, 1f),
                        clamp((float) o.getDouble("size"), ControllerView.MIN_SIZE, ControllerView.MAX_SIZE)));
            }
            if (root.optInt("version", 1) < 2 && !keyPanel) {
                // Saved before the key list's button existed: it's added (where it fits, once the screen's size is
                // known), and stays unless it's removed in the editor, which saves the layout as version 2
                buttons.add(new ControllerView.TouchButton(Keys.KEY_PANEL, Keys.name(Keys.KEY_PANEL), Float.NaN,
                        Float.NaN, 0.05f));
            }
            return buttons;
        } catch (JSONException e) {
            return null;
        }
    }

    private static boolean write(File file, String gameId, List<ControllerView.TouchButton> buttons) {
        try {
            JSONArray array = new JSONArray();
            for (ControllerView.TouchButton b : buttons) {
                array.put(new JSONObject().put("vk", b.vk).put("label", b.label)
                        .put("x", round(b.x)).put("y", round(b.y)).put("size", round(b.size)));
            }
            JSONObject root = new JSONObject().put("version", 2).put("buttons", array);
            if (gameId != null) root.put("game", gameId);
            write(file, root.toString(1));
            return true;
        } catch (IOException | JSONException e) {
            return false;
        }
    }

    /** Written next to the file, then moved over it, so a crash can't leave half a file */
    private static void write(File file, String text) throws IOException {
        File temp = new File(file.getPath() + ".tmp");
        Files.write(temp.toPath(), text.getBytes(StandardCharsets.UTF_8));
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private static float clamp(float value, float min, float max) {
        return Float.isNaN(value) ? min : Math.max(min, Math.min(max, value));
    }

    private static double round(float value) {
        return Math.round(value * 10000.0) / 10000.0;
    }

    static String hash(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 12; i++) hex.append(String.format(Locale.ROOT, "%02x", digest[i] & 0xff));
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
