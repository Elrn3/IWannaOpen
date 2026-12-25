package io.github.elrn3.iwannaopen;

import static io.github.elrn3.iwannaopen.DataTests.same;

import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Tests of what's known about game controllers and of how their buttons become keys. {@link DataTests} runs them. */
final class PadTests {
    private PadTests() {}

    private static final int A = KeyEvent.KEYCODE_BUTTON_A, B = KeyEvent.KEYCODE_BUTTON_B, C = KeyEvent.KEYCODE_BUTTON_C,
            X = KeyEvent.KEYCODE_BUTTON_X, Y = KeyEvent.KEYCODE_BUTTON_Y, L1 = KeyEvent.KEYCODE_BUTTON_L1,
            R2 = KeyEvent.KEYCODE_BUTTON_R2, LEFT = KeyEvent.KEYCODE_DPAD_LEFT, RIGHT = KeyEvent.KEYCODE_DPAD_RIGHT,
            UNKNOWN = KeyEvent.KEYCODE_UNKNOWN;

    /** With the app's texts in Japanese */
    static void run(Words words) {
        controllers(words);
        keys();
        holding();
        axes();
    }

    /** The names of the buttons with these scan codes, for which Android has only its general table */
    private static String names(Pad pad, Words words, int first, int last) {
        // BUTTON_A, B, C, X, Y, Z, L1, R1, L2, R2, SELECT, START, MODE, THUMBL, THUMBR, one after the other
        int[] general = {A, B, C, X, Y, KeyEvent.KEYCODE_BUTTON_Z, L1, KeyEvent.KEYCODE_BUTTON_R1,
                KeyEvent.KEYCODE_BUTTON_L2, R2, KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START,
                KeyEvent.KEYCODE_BUTTON_MODE, KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR};
        List<String> names = new ArrayList<>();
        for (int scan = first; scan <= last; scan++) {
            int button = pad.button(scan - 0x130 < general.length ? general[scan - 0x130] : UNKNOWN, scan);
            String place = pad.place(button, words);
            names.add(pad.name(button, words) + (place == null ? "" : place));
        }
        return String.join(" ", names);
    }

    private static void controllers(Words words) {
        // HORI's wireless one for the Switch, which Android gives the wrong names
        Pad wireless = new Pad("Lic Pro Controller", 0x0f0d, 0x00f6, true, true);
        same("B下 A右 Y左 X上 L R ZL ZR − ＋ 左スティックを押す 右スティックを押す HOME キャプチャー ボタン318",
                names(wireless, words, 0x130, 0x13e));
        // One with a cable, by its number alone
        Pad cable = new Pad("Pro Pad", 0x0f0d, 0x0092, true, false);
        same("Y左 B下 A右 X上 L R ZL ZR − ＋", names(cable, words, 0x130, 0x139));
        // One that Android has a table for: its codes are right already
        Pad known = new Pad("HORIPAD S", 0x0f0d, 0x00c1, false, false);
        same(A, known.button(A, 0x131));
        same("B下", known.name(A, words) + known.place(A, words));
        // HORI makes them for others too
        same("A", new Pad("HORI Fighting Commander", 0x0f0d, 0x0067, false, true).name(A, words));
        same("×", new Pad("Wireless Controller", 0x054c, 0x09cc, false, false).name(A, words));
        same("LB", new Pad("Xbox Wireless Controller", 0x045e, 0x0b13, false, false).name(L1, words));
        same("十字キー・左スティック ←", known.name(LEFT, words));
        // One that nothing is known about: its buttons have no places, and maybe no names
        Pad unknown = new Pad("USB Gamepad", 0x1234, 0x5678, true, false);
        same("A", unknown.name(unknown.button(A, 0x130), words));
        same(null, unknown.place(A, words));
        int nameless = unknown.button(UNKNOWN, 0x122);
        same("ボタン290", unknown.name(nameless, words));
        same(false, nameless == unknown.button(UNKNOWN, 0x123));
        same("ボタン3", unknown.name(KeyEvent.KEYCODE_BUTTON_3, words));
        same("ボタン1", new Pad(null, 0, 0, false, false).name(KeyEvent.KEYCODE_BUTTON_1, words));
    }

    private static void keys() {
        PadKeys keys = new PadKeys();
        same(Keys.VK_SHIFT, keys.key(A));
        same(0, keys.key(L1));
        same("", keys.text());
        keys.set(A, 0);
        keys.set(L1, Keys.KEY_PANEL);
        keys.set(B, 'X');
        same(Arrays.asList(A, B, L1), keys.changed());
        PadKeys read = PadKeys.parse(keys.text());
        same(keys.text(), read.text());
        same(0, read.key(A));
        same((int) 'X', read.key(B));
        same(Keys.VK_Z, read.key(X));
        // Back to what it was at first is no change
        read.set(A, Keys.VK_SHIFT);
        same(Arrays.asList(B, L1), read.changed());
        // What another version may have written, or a damaged file
        same("", PadKeys.parse("").text());
        same(L1 + " 65\n", PadKeys.parse("hello\n1 2 3\n" + L1 + " 65\r\n" + B + " 7777\n-5 65\n" + A + " x\n").text());
    }

    /** What a {@link PadHold} tells: "+90" and "-90" for keys, and "a96" for a button that does something of the app's */
    private static final class Heard implements PadHold.Listener {
        private final StringBuilder text = new StringBuilder();

        @Override
        public void onPress(int device, int button, int vk) {
            if (vk == 0 || Keys.isApps(vk)) text.append(" a").append(button);
        }

        @Override
        public void onKey(int vk, boolean down) {
            text.append(down ? " +" : " -").append(vk);
        }

        /** What was heard since the last time */
        String now() {
            String now = text.toString().trim();
            text.setLength(0);
            return now;
        }
    }

    private static void holding() {
        PadKeys keys = new PadKeys();
        keys.set(L1, Keys.KEY_PANEL);
        Heard heard = new Heard();
        PadHold hold = new PadHold(keys, heard);
        hold.press(1, PadHold.BUTTON, A, true);
        // Again, as when Android repeats a key
        hold.press(1, PadHold.BUTTON, A, true);
        hold.press(1, PadHold.BUTTON, A, false);
        hold.press(1, PadHold.BUTTON, A, false);
        same("+16 -16", heard.now());
        // Two buttons that shoot: the key is let go of with the last one
        hold.press(1, PadHold.BUTTON, B, true);
        hold.press(1, PadHold.BUTTON, X, true);
        hold.press(1, PadHold.BUTTON, B, false);
        same("+90", heard.now());
        hold.press(1, PadHold.BUTTON, X, false);
        same("-90", heard.now());
        // The app's own button, and one without a key
        hold.press(1, PadHold.BUTTON, L1, true);
        hold.press(1, PadHold.BUTTON, L1, false);
        hold.press(1, PadHold.BUTTON, C, true);
        hold.press(1, PadHold.BUTTON, C, false);
        same("a" + L1 + " a" + C, heard.now());
        // A trigger that comes both as a button and as an axis is one press
        hold.axis(1, PadHold.TRIGGER, 0, R2, 0.7f);
        hold.press(1, PadHold.BUTTON, R2, true);
        hold.axis(1, PadHold.TRIGGER, 0, R2, 0);
        hold.press(1, PadHold.BUTTON, R2, false);
        same("a" + R2, heard.now());
        // The key is changed while the button is down: what went down comes up
        hold.press(1, PadHold.BUTTON, A, true);
        PadKeys other = new PadKeys();
        other.set(A, Keys.VK_SPACE);
        hold.setKeys(other);
        hold.press(1, PadHold.BUTTON, A, false);
        hold.press(1, PadHold.BUTTON, A, true);
        same("+16 -16 +32", heard.now());
        // Two controllers, and one of them is gone
        hold.press(2, PadHold.BUTTON, A, true);
        hold.press(2, PadHold.BUTTON, B, true);
        hold.release(2);
        same("+90 -90", heard.now());
        hold.press(1, PadHold.HAT, LEFT, true);
        hold.releaseAll();
        same(true, Arrays.asList("+37 -32 -37", "+37 -37 -32").contains(heard.now()));
        // It's still held, and is let go of: nothing is left to say
        hold.press(1, PadHold.BUTTON, A, false);
        same("", heard.now());
    }

    private static void axes() {
        Heard heard = new Heard();
        PadHold hold = new PadHold(new PadKeys(), heard);
        // Noise in the middle, a push to the right, trembling right where it counts, and back
        for (float x : new float[] {0.01f, -0.03f, 0.3f, 0.49f, 0.5f, 0.48f, 0.51f, 0.41f, 0.39f, 0.45f, 0}) {
            hold.axis(1, PadHold.STICK, LEFT, RIGHT, x);
        }
        same("+39 -39", heard.now());
        // From one side to the other: never both at once
        hold.axis(1, PadHold.STICK, LEFT, RIGHT, -1);
        hold.axis(1, PadHold.STICK, LEFT, RIGHT, 1);
        hold.axis(1, PadHold.STICK, LEFT, RIGHT, -1);
        hold.axis(1, PadHold.STICK, LEFT, RIGHT, 0);
        same("+37 -37 +39 -39 +37 -37", heard.now());
        // The stick and the d-pad together
        hold.axis(1, PadHold.STICK, LEFT, RIGHT, 1);
        hold.axis(1, PadHold.HAT, LEFT, RIGHT, 1);
        hold.axis(1, PadHold.STICK, LEFT, RIGHT, 0);
        same("+39", heard.now());
        hold.axis(1, PadHold.HAT, LEFT, RIGHT, 0);
        same("-39", heard.now());
    }
}
