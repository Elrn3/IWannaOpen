package io.github.elrn3.iwannaopen;

import android.view.KeyEvent;

/** Maps the Android key codes of keyboards to Windows virtual-key codes. For game controllers, see {@link PadInput}. */
final class KeyMap {
    private KeyMap() {}

    /** Returns the virtual-key code, or 0 for keys the game should not get (e.g. Back, volume). */
    static int toVirtualKey(int keyCode) {
        if (keyCode >= KeyEvent.KEYCODE_A && keyCode <= KeyEvent.KEYCODE_Z) {
            return 'A' + (keyCode - KeyEvent.KEYCODE_A);
        }
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            return '0' + (keyCode - KeyEvent.KEYCODE_0);
        }
        if (keyCode >= KeyEvent.KEYCODE_F1 && keyCode <= KeyEvent.KEYCODE_F12) {
            return 112 + (keyCode - KeyEvent.KEYCODE_F1);
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT: return Keys.VK_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return Keys.VK_RIGHT;
            case KeyEvent.KEYCODE_DPAD_UP: return Keys.VK_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return Keys.VK_DOWN;
            case KeyEvent.KEYCODE_SHIFT_LEFT:
            case KeyEvent.KEYCODE_SHIFT_RIGHT: return Keys.VK_SHIFT;
            case KeyEvent.KEYCODE_CTRL_LEFT:
            case KeyEvent.KEYCODE_CTRL_RIGHT: return Keys.VK_CONTROL;
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER: return Keys.VK_RETURN;
            case KeyEvent.KEYCODE_ESCAPE: return Keys.VK_ESCAPE;
            case KeyEvent.KEYCODE_SPACE: return Keys.VK_SPACE;
            case KeyEvent.KEYCODE_DEL: return Keys.VK_BACK;
            case KeyEvent.KEYCODE_FORWARD_DEL: return Keys.VK_DELETE;
            case KeyEvent.KEYCODE_TAB: return Keys.VK_TAB;
            default: return 0;
        }
    }
}
