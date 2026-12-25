package io.github.elrn3.iwannaopen;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** A job that takes a while, such as unpacking a game. There's one at a time, which goes on whatever screen is shown. */
abstract class Work {
    /** The one that's running, or null. Only used on the UI thread. */
    static Work current;

    /** What the status line says while it runs, before how far it has got */
    final String label;
    /** What the button that stops it says, or null if it's too short for that */
    final String stopLabel;
    /** Whether games can't be played meanwhile, as it reads or writes their saves */
    final boolean usesSaves;
    /** Whether the player told it to stop */
    volatile boolean stopping;

    private Work(String label, String stopLabel, boolean usesSaves) {
        this.label = label;
        this.stopLabel = stopLabel;
        this.usesSaves = usesSaves;
    }

    /** How far it has got, in thousandths, or -1 while that isn't known */
    abstract int permille();

    void stop() {
        stopping = true;
    }

    /** Thrown when a job ends because the player wanted it to */
    static final class Stopped extends IOException {
        Stopped() {
            super("stopped");
        }
    }

    /** Unpacks a game, which the native side does (see {@link NativeBridge#nativeExtract}) */
    static final class Unpacking extends Work {
        Unpacking(String label, String stopLabel) {
            super(label, stopLabel, false);
        }

        @Override
        int permille() {
            try {
                return NativeBridge.nativeExtractProgress();
            } catch (LinkageError e) {
                return -1;
            }
        }

        @Override
        void stop() {
            super.stop();
            try {
                NativeBridge.nativeExtractCancel();
            } catch (LinkageError ignored) {
            }
        }
    }

    /** Copies files, and keeps count of the bytes */
    static final class Copying extends Work {
        /** How many bytes there are to copy. Set once that's known */
        volatile long total;
        /** Only written by the thread that copies */
        private volatile long done;
        private final byte[] buffer = new byte[1 << 16];

        Copying(String label, String stopLabel) {
            super(label, stopLabel, true);
        }

        @Override
        int permille() {
            long total = this.total;
            return total > 0 ? (int) Math.min(1000, done * 1000 / total) : -1;
        }

        void copy(InputStream in, OutputStream out) throws IOException {
            for (int n; (n = in.read(buffer)) > 0; ) {
                if (stopping) throw new Stopped();
                out.write(buffer, 0, n);
                done += n;
            }
        }
    }
}
