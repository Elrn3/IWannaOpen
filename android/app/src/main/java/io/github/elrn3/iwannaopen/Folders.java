package io.github.elrn3.iwannaopen;

import android.content.Context;

import java.io.File;

/**
 * Where the app keeps things. Later versions have to find what earlier ones left there, so none of this can move
 * without also moving what's already on people's devices.
 */
final class Folders {
    private Folders() {}

    /** The app's folder on the shared storage (Android/data/PACKAGE/files). Android deletes it with the app. */
    static File base(Context context) {
        File base = context.getExternalFilesDir(null);
        return base != null ? base : context.getFilesDir();
    }

    /** A folder for each game, with what came in its archive and the saves it wrote next to that */
    static File games(Context context) {
        File dir = new File(base(context), "games");
        dir.mkdirs();
        return dir;
    }

    /** What games write to the registry, one file for all of them (see {@link RegistryFile}) */
    static File registry(Context context) {
        return new File(base(context), "registry.txt");
    }

    static File reports(Context context) {
        return new File(base(context), "reports");
    }

    /** For files on their way into a game's folder: on the same storage, so that they can be moved there at once */
    static File arriving(Context context) {
        return new File(base(context), "arriving");
    }

    /** Each game's saves as they were before others were imported over them, by a hash of its folder's name */
    static File undo(Context context, String game) {
        File dir = new File(context.getFilesDir(), "undo");
        dir.mkdirs();
        return new File(dir, "game-" + Layouts.hash(game) + ".zip");
    }

    static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) delete(child);
        }
        file.delete();
    }
}
