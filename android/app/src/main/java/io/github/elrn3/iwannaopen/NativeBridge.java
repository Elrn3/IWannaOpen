package io.github.elrn3.iwannaopen;

import android.view.Surface;

/** The native (Rust) side of the app: OpenGMK running the game. See android/native/src/lib.rs. */
final class NativeBridge {
    static {
        System.loadLibrary("iwannaopen");
    }

    /** Status values returned by {@link #nativeGetStatus()}. */
    static final int RUNNING = -1;
    static final int ENDED = 0;
    static final int FAILED = 1;

    /**
     * Starts the game on its own thread. Only works once per process. What the game writes to the registry is kept in
     * {@code registryFile}, which all games share, and which also says what {@code game} (the name of its folder)
     * used of it. Bug reports go into {@code reportDir}. For them there's {@code about}, lines about the app and the
     * device, and what's needed to tell the game's saves: {@code unpacked}, when the game had been unpacked, in
     * milliseconds (or 0), and {@code knownSaves}, the paths of saves that may be older, one on each line. Games can ask
     * for the {@code language}, a tag such as "ja-JP".
     */
    static native boolean nativeStart(String exePath, String cacheDir, String registryFile, String reportDir,
            String game, String about, long unpacked, String knownSaves, String language);

    /**
     * Saves a bug report (see {@link Reports}) once the game is done with the frame it's on. That and writing the
     * files takes a moment: {@link #nativeTakeReport} tells when it's there.
     */
    static native void nativeSaveReport();

    /**
     * The folder of a bug report that was saved, or "!" followed by why it couldn't be, once for each; or null. One is
     * also saved by itself when the game stops with an error.
     */
    static native String nativeTakeReport();

    static native void nativeSurfaceChanged(Surface surface, int width, int height);

    /** Returns once the game has stopped drawing into the surface. */
    static native void nativeSurfaceDestroyed();

    static native void nativeSetPaused(boolean paused);

    /** A key, as a Windows virtual-key code (which GameMaker games use), was pressed or released. */
    static native void nativeKey(int vk, boolean down);

    /** Actions for {@link #nativeMouse}: the mouse only moves, or the left button is also pressed or released. */
    static final int MOUSE_MOVE = 0, MOUSE_DOWN = 1, MOUSE_UP = 2;

    /** A touch working as the mouse, at (x, y) in the surface's pixels. */
    static native void nativeMouse(int action, int x, int y);

    /** Whether (x, y), in the surface's pixels, is on the game's picture rather than beside it. */
    static native boolean nativeOnGame(int x, int y);

    /** Quits the game like players do on Windows: Esc, then the window's close button. */
    static native void nativeQuit();

    static native int nativeGetStatus();

    /**
     * The pop-up box the game is waiting on (show_message, get_string and the like), or null: its id, kind ("message",
     * "buttons", "message_box", "question", "text" or "number"), text, three button labels (empty where there's no
     * button) and default text, separated by NUL characters. A "message_box" is one of Windows' own, whose labels are
     * the numbers that Windows has for its buttons. The game waits until {@link #nativeAnswerDialog} is called.
     */
    static native String nativeGetDialog();

    /**
     * The player closed the pop-up box {@code id} with the button {@code button} (counting from 1: OK and Yes are 1,
     * No is 2; 0 if it was closed without a button), having typed {@code text} into it.
     */
    static native void nativeAnswerDialog(long id, int button, String text);

    static native String nativeGetMessage();

    /**
     * After the game ended: the exe of another game that it started to take over from it (such as the real game that
     * a game unpacks and then starts), or null.
     */
    static native String nativeTakeNextGame();

    /**
     * Looks at an exe without loading the game. Returns null if the file couldn't be read; otherwise the first byte
     * is 1 for a game this app can open, 0 for an exe that isn't a game, or for a GameMaker: Studio game it can't open
     * yet, why not (2 built with YYC for another processor than usual, 3 GameMaker Studio 2 or later, 4 an early
     * GameMaker: Studio), or 5 for an IExpress self-extracting exe, which has to be unpacked with {@link
     * #nativeExtract} first; followed by the exe's icon as an .ico file (if any).
     * Unlike the functions above, this one is also used by the game list, in the app's main process.
     */
    static native byte[] nativeInspectExe(String exePath);

    /**
     * Unpacks a downloaded archive (ZIP, 7z or RAR, or an IExpress self-extracting exe) into the folder {@code
     * target}, for the import button, then any IExpress self-extractors that were in it, each into a folder next to
     * it, deleting the exe afterwards. Takes over the file descriptor {@code fd} and closes it. Returns when done (so
     * it's called off the UI thread): null, or why it failed (see {@link Problem#extracting}). An archive that can only
     * be read from start to end (a pipe) is copied into {@code cacheDir} first. Also used in the app's main process.
     */
    static native String nativeExtract(int fd, String target, String cacheDir);

    /** How many bytes the IExpress self-extracting exe at {@code exePath} holds, or -1 if it isn't one. */
    static native long nativeSelfExtractorSize(String exePath);

    /** How far {@link #nativeExtract} has got, in thousandths, or -1 while that isn't known yet. */
    static native int nativeExtractProgress();

    /** Stops {@link #nativeExtract}, which then returns soon after. */
    static native void nativeExtractCancel();

    /**
     * A pinch or drag while zooming: scales the game's picture by {@code factor} around the point ({@code fx},
     * {@code fy}) of the surface, then moves it by ({@code dx}, {@code dy}) pixels. Shown even while the game is paused.
     */
    static native void nativeZoom(float factor, float fx, float fy, float dx, float dy);

    /** Zooms in just enough for the game's picture to fill the screen. */
    static native void nativeZoomFill();

    /**
     * The zoom, to keep: how many times bigger than fitted to the screen (1 for not zoomed), and the point of the
     * picture in the middle (0 to 1 across, then down).
     */
    static native float[] nativeGetZoom();

    /** Sets a zoom that {@link #nativeGetZoom} gave. */
    static native void nativeSetZoom(float scale, float x, float y);

    private NativeBridge() {}
}
