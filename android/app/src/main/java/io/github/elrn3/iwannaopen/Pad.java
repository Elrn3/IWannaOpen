package io.github.elrn3.iwannaopen;

import android.view.KeyEvent;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * What's known about a game controller: which button is which, what's printed on it, and the key it sends to a game
 * until the player picks another.
 *
 * <p>A button goes by its place, whatever is printed on it, as in Android's own tables for the controllers it knows:
 * BUTTON_A is the lowest of the four under the right thumb, BUTTON_B the right one, BUTTON_X the left one and BUTTON_Y
 * the upper one. So the keys a player picked fit every controller. The arrows, which are the d-pad and the left stick,
 * are DPAD_LEFT and so on.
 */
final class Pad {
    /** Whose names the buttons have */
    enum Names {NINTENDO, PLAYSTATION, XBOX, OTHER}

    /** The buttons every controller has, more or less, in the order they're listed in */
    static final int[] BUTTONS = {
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2,
            KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START,
            KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR, KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN};

    /** Added to a button's scan code if that's all there is to tell it by */
    static final int BY_SCAN_CODE = 0x10000;

    /**
     * The buttons of controllers for the Nintendo Switch, which come in this order over Bluetooth, from scan code 0x130
     * on. Android only knows Nintendo's own; for the others it has the wrong names.
     */
    private static final int[] SWITCH_BLUETOOTH = {
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2,
            KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START,
            KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR, KeyEvent.KEYCODE_BUTTON_MODE,
            KeyEvent.KEYCODE_BUTTON_C};
    /** The same for those with a cable, whose first three are in another order */
    private static final int[] SWITCH_USB = SWITCH_BLUETOOTH.clone();
    static {
        SWITCH_USB[0] = KeyEvent.KEYCODE_BUTTON_X;
        SWITCH_USB[1] = KeyEvent.KEYCODE_BUTTON_A;
        SWITCH_USB[2] = KeyEvent.KEYCODE_BUTTON_B;
    }
    private static final int FIRST_SCAN_CODE = 0x130, LAST_SCAN_CODE = 0x13f;

    private static final int NINTENDO = 0x057e, SONY = 0x054c, MICROSOFT = 0x045e, HORI = 0x0f0d;
    /** HORI's controllers for the Switch, by product number: their names don't always say so, and it makes others too */
    private static final Set<Integer> HORI_SWITCH = new HashSet<>(Arrays.asList(0x0092, 0x00aa, 0x00c1, 0x00dc, 0x00f6));

    final Names names;
    /** What its scan codes stand for, or null if Android's key codes are right */
    private final int[] order;
    /** Whether Android has no table for it, so that its key codes may only number the buttons */
    private final boolean unknown;

    /**
     * @param numbered whether Android says it has both a BUTTON_C and a BUTTON_Z: it gives those two to controllers that
     *                 it has no table for
     * @param hasRx    whether it has an axis RX, which the ones for the Switch only have over Bluetooth
     */
    Pad(String name, int vendor, int product, boolean numbered, boolean hasRx) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        boolean forSwitch = lower.contains("pro controller") || lower.contains("joy-con") || lower.contains("switch")
                || vendor == HORI && HORI_SWITCH.contains(product);
        order = !forSwitch || !numbered ? null : hasRx ? SWITCH_BLUETOOTH : SWITCH_USB;
        unknown = numbered && order == null;
        if (vendor == NINTENDO || forSwitch) names = Names.NINTENDO;
        else if (vendor == SONY) names = Names.PLAYSTATION;
        else if (vendor == MICROSOFT || lower.contains("xbox") || lower.contains("x-box")) names = Names.XBOX;
        else names = Names.OTHER;
    }

    /** The button that Android's key code and the controller's own scan code stand for */
    int button(int keyCode, int scanCode) {
        if (order != null && scanCode >= FIRST_SCAN_CODE && scanCode <= LAST_SCAN_CODE) {
            int number = scanCode - FIRST_SCAN_CODE;
            // One that no such controller should have doesn't get a name that another one has already
            return number < order.length ? order[number] : BY_SCAN_CODE + scanCode;
        }
        return keyCode != KeyEvent.KEYCODE_UNKNOWN ? keyCode : BY_SCAN_CODE + scanCode;
    }

    /** What's printed on the button, more or less */
    String name(int button, Words words) {
        String name = null;
        switch (names) {
            case NINTENDO: name = nintendo(button, words); break;
            case PLAYSTATION: name = playStation(button, words); break;
            case XBOX: name = xbox(button, words); break;
            default: break;
        }
        if (name != null) return name;
        switch (button) {
            case KeyEvent.KEYCODE_DPAD_LEFT: return words.get(R.string.pad_arrow, "←");
            case KeyEvent.KEYCODE_DPAD_RIGHT: return words.get(R.string.pad_arrow, "→");
            case KeyEvent.KEYCODE_DPAD_UP: return words.get(R.string.pad_arrow, "↑");
            case KeyEvent.KEYCODE_DPAD_DOWN: return words.get(R.string.pad_arrow, "↓");
            case KeyEvent.KEYCODE_BUTTON_A: return "A";
            case KeyEvent.KEYCODE_BUTTON_B: return "B";
            case KeyEvent.KEYCODE_BUTTON_C: return "C";
            case KeyEvent.KEYCODE_BUTTON_X: return "X";
            case KeyEvent.KEYCODE_BUTTON_Y: return "Y";
            case KeyEvent.KEYCODE_BUTTON_Z: return "Z";
            case KeyEvent.KEYCODE_BUTTON_L1: return "L1";
            case KeyEvent.KEYCODE_BUTTON_R1: return "R1";
            case KeyEvent.KEYCODE_BUTTON_L2: return "L2";
            case KeyEvent.KEYCODE_BUTTON_R2: return "R2";
            case KeyEvent.KEYCODE_BUTTON_SELECT: return "SELECT";
            case KeyEvent.KEYCODE_BUTTON_START: return "START";
            case KeyEvent.KEYCODE_BUTTON_THUMBL: return words.get(R.string.pad_left_stick);
            case KeyEvent.KEYCODE_BUTTON_THUMBR: return words.get(R.string.pad_right_stick);
            case KeyEvent.KEYCODE_BUTTON_MODE: return "HOME";
            default: break;
        }
        boolean numbered = button >= KeyEvent.KEYCODE_BUTTON_1 && button <= KeyEvent.KEYCODE_BUTTON_16;
        return words.get(R.string.pad_button,
                numbered ? button - KeyEvent.KEYCODE_BUTTON_1 + 1 : button % BY_SCAN_CODE);
    }

    private static String nintendo(int button, Words words) {
        switch (button) {
            case KeyEvent.KEYCODE_BUTTON_A: return "B";
            case KeyEvent.KEYCODE_BUTTON_B: return "A";
            case KeyEvent.KEYCODE_BUTTON_X: return "Y";
            case KeyEvent.KEYCODE_BUTTON_Y: return "X";
            case KeyEvent.KEYCODE_BUTTON_L1: return "L";
            case KeyEvent.KEYCODE_BUTTON_R1: return "R";
            case KeyEvent.KEYCODE_BUTTON_L2: return "ZL";
            case KeyEvent.KEYCODE_BUTTON_R2: return "ZR";
            case KeyEvent.KEYCODE_BUTTON_SELECT: return "−";
            case KeyEvent.KEYCODE_BUTTON_START: return "＋";
            case KeyEvent.KEYCODE_BUTTON_C: return words.get(R.string.pad_capture);
            default: return null;
        }
    }

    private static String playStation(int button, Words words) {
        switch (button) {
            case KeyEvent.KEYCODE_BUTTON_A: return "×";
            case KeyEvent.KEYCODE_BUTTON_B: return "○";
            case KeyEvent.KEYCODE_BUTTON_X: return "□";
            case KeyEvent.KEYCODE_BUTTON_Y: return "△";
            case KeyEvent.KEYCODE_BUTTON_SELECT: return "SHARE";
            case KeyEvent.KEYCODE_BUTTON_START: return "OPTIONS";
            case KeyEvent.KEYCODE_BUTTON_MODE: return "PS";
            case KeyEvent.KEYCODE_BUTTON_1: return words.get(R.string.pad_touchpad);
            default: return null;
        }
    }

    private static String xbox(int button, Words words) {
        switch (button) {
            case KeyEvent.KEYCODE_BUTTON_L1: return "LB";
            case KeyEvent.KEYCODE_BUTTON_R1: return "RB";
            case KeyEvent.KEYCODE_BUTTON_L2: return "LT";
            case KeyEvent.KEYCODE_BUTTON_R2: return "RT";
            case KeyEvent.KEYCODE_BUTTON_SELECT: return words.get(R.string.pad_view);
            case KeyEvent.KEYCODE_BUTTON_START: return words.get(R.string.pad_menu);
            case KeyEvent.KEYCODE_BUTTON_MODE: return "Xbox";
            default: return null;
        }
    }

    /** Where the button is, for the four whose names differ from one controller to another, or null */
    String place(int button, Words words) {
        if (unknown) return null;
        switch (button) {
            case KeyEvent.KEYCODE_BUTTON_A: return words.get(R.string.pad_bottom);
            case KeyEvent.KEYCODE_BUTTON_B: return words.get(R.string.pad_right);
            case KeyEvent.KEYCODE_BUTTON_X: return words.get(R.string.pad_left);
            case KeyEvent.KEYCODE_BUTTON_Y: return words.get(R.string.pad_top);
            default: return null;
        }
    }

    /** The key a button sends until the player picks another (see {@link PadKeys}), or 0 for none */
    static int defaultKey(int button) {
        switch (button) {
            case KeyEvent.KEYCODE_DPAD_LEFT: return Keys.VK_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return Keys.VK_RIGHT;
            case KeyEvent.KEYCODE_DPAD_UP: return Keys.VK_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return Keys.VK_DOWN;
            // The lowest button jumps, as in most platform games, and those beside it shoot
            case KeyEvent.KEYCODE_BUTTON_A: return Keys.VK_SHIFT;
            case KeyEvent.KEYCODE_BUTTON_B:
            case KeyEvent.KEYCODE_BUTTON_X: return Keys.VK_Z;
            case KeyEvent.KEYCODE_BUTTON_Y: return Keys.VK_R;
            case KeyEvent.KEYCODE_BUTTON_SELECT: return Keys.VK_F2;
            case KeyEvent.KEYCODE_BUTTON_START: return Keys.VK_RETURN;
            default: return 0;
        }
    }
}
