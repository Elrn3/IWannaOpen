package io.github.elrn3.iwannaopen;

/** Windows virtual-key codes, which GameMaker games use, and the keys an on-screen button can send. */
final class Keys {
    private Keys() {}

    static final int VK_BACK = 8, VK_TAB = 9, VK_RETURN = 13, VK_SHIFT = 16, VK_CONTROL = 17, VK_ALT = 18,
            VK_PAUSE = 19, VK_ESCAPE = 27, VK_SPACE = 32, VK_PAGE_UP = 33, VK_PAGE_DOWN = 34, VK_END = 35,
            VK_HOME = 36, VK_LEFT = 37, VK_UP = 38, VK_RIGHT = 39, VK_DOWN = 40, VK_INSERT = 45, VK_DELETE = 46,
            VK_R = 82, VK_Z = 90, VK_F1 = 112, VK_F2 = 113;

    /**
     * Not a key: the button that opens the list of every key (see GameActivity's key panel), for keys a game needs
     * too rarely to be worth a button of their own. Outside 0 to 255, so it can never be sent to a game.
     */
    static final int KEY_PANEL = 1000;

    /** Not a key either: the button that saves a bug report. Only on the screen if the player adds it. */
    static final int REPORT = 1001;

    /**
     * Every key a button can send, in the order the lists of keys show them: the ones most games want first, so that
     * they're there without scrolling. It's the same for every game: a list that puts the keys this game uses first,
     * or marks them, gives away what the player is meant to find out.
     */
    static final int[] ALL = buildList();

    private static int[] buildList() {
        int[] first = {VK_LEFT, VK_RIGHT, VK_UP, VK_DOWN, VK_SHIFT, VK_SPACE, VK_RETURN, VK_ESCAPE};
        int[] rare = {VK_CONTROL, VK_ALT, VK_TAB, VK_BACK, VK_DELETE, VK_INSERT, VK_HOME, VK_END, VK_PAGE_UP,
                VK_PAGE_DOWN, VK_PAUSE};
        int[] list = new int[first.length + 12 + 26 + 10 + rare.length + 10];
        int n = 0;
        for (int vk : first) list[n++] = vk;
        for (int i = 0; i < 12; i++) list[n++] = VK_F1 + i;
        for (int vk = 'A'; vk <= 'Z'; vk++) list[n++] = vk;
        for (int vk = '0'; vk <= '9'; vk++) list[n++] = vk;
        for (int vk : rare) list[n++] = vk;
        for (int i = 0; i < 10; i++) list[n++] = 96 + i; // numeric keypad
        return list;
    }

    /** Whether this isn't a key but something the app does, which a button can do too */
    static boolean isApps(int vk) {
        return vk == KEY_PANEL || vk == REPORT;
    }

    /**
     * What a key is called on a button and in the lists of keys, which is the same in every language. It's null for the
     * app's own buttons ({@link #isApps}), whose names are among its texts.
     */
    static String name(int vk) {
        switch (vk) {
            case KEY_PANEL:
            case REPORT: return null;
            case VK_BACK: return "BS";
            case VK_TAB: return "Tab";
            case VK_RETURN: return "Enter";
            case VK_SHIFT: return "Shift";
            case VK_CONTROL: return "Ctrl";
            case VK_ALT: return "Alt";
            case VK_PAUSE: return "Pause";
            case VK_ESCAPE: return "Esc";
            case VK_SPACE: return "Space";
            case VK_PAGE_UP: return "PgUp";
            case VK_PAGE_DOWN: return "PgDn";
            case VK_END: return "End";
            case VK_HOME: return "Home";
            case VK_LEFT: return "←";
            case VK_UP: return "↑";
            case VK_RIGHT: return "→";
            case VK_DOWN: return "↓";
            case VK_INSERT: return "Ins";
            case VK_DELETE: return "Del";
            default: break;
        }
        if ((vk >= 'A' && vk <= 'Z') || (vk >= '0' && vk <= '9')) return String.valueOf((char) vk);
        if (vk >= VK_F1 && vk < VK_F1 + 12) return "F" + (vk - VK_F1 + 1);
        if (vk >= 96 && vk <= 105) return "Num" + (vk - 96);
        return "#" + vk;
    }

    /**
     * Whether a button can have this key: one the game can be sent (see vk_to_key in android/native/src/lib.rs), or
     * one of the app's own.
     */
    static boolean isValid(int vk) {
        if (isApps(vk)) return true;
        for (int k : ALL) {
            if (k == vk) return true;
        }
        return false;
    }
}
