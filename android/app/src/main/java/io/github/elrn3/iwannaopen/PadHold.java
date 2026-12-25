package io.github.elrn3.iwannaopen;

import java.util.HashMap;
import java.util.Map;

/**
 * What's held down on game controllers, and the keys that holds down in the game. A key can be held by more than one
 * thing at a time (two buttons that both shoot, or the d-pad and the stick), and is let go of with the last of them.
 */
final class PadHold {
    interface Listener {
        /** A button went down. {@code vk} is its key, one of the app's own ({@link Keys#isApps}), or 0 for none. */
        void onPress(int device, int button, int vk);

        /** A key goes down or up in the game. */
        void onKey(int vk, boolean down);
    }

    /** What presses a button: the button itself, a d-pad or a stick (which Android gives as two axes), or a trigger */
    static final int BUTTON = 0, HAT = 1, STICK = 2, TRIGGER = 3;

    /**
     * How far a stick or a trigger has to be pushed, of 1, to count as pressed, and how far back to count as let go.
     * They differ, or a stick held right at that point would press and let go over and over. At its edge a stick presses
     * two arrows at once within 15 degrees of a diagonal, and one everywhere else.
     */
    private static final float ON = 0.5f, OFF = 0.4f;

    private final Listener listener;
    private PadKeys keys;
    /** Whatever holds a button down, and the key that went down with it (which stays, even if another is picked now) */
    private final Map<Long, Integer> held = new HashMap<>();

    PadHold(PadKeys keys, Listener listener) {
        this.keys = keys;
        this.listener = listener;
    }

    void setKeys(PadKeys keys) {
        this.keys = keys;
    }

    private static long id(int device, int from, int button) {
        return (long) device << 32 | (long) from << 24 | button;
    }

    private static int device(long id) {
        return (int) (id >> 32);
    }

    /** A button goes down or up, or something that works like one. Saying so again changes nothing. */
    void press(int device, int from, int button, boolean down) {
        long id = id(device, from, button);
        if (down == held.containsKey(id)) return;
        if (!down) {
            letGo(held.remove(id));
            return;
        }
        int vk = keys.key(button);
        boolean keyDown = held.containsValue(vk), buttonDown = false;
        for (int other = BUTTON; other <= TRIGGER; other++) buttonDown |= held.containsKey(id(device, other, button));
        held.put(id, vk);
        if (isKey(vk) && !keyDown) listener.onKey(vk, true);
        // Many controllers give a trigger both as a button and as an axis
        if (!buttonDown) listener.onPress(device, button, vk);
    }

    private void letGo(int vk) {
        if (isKey(vk) && !held.containsValue(vk)) listener.onKey(vk, false);
    }

    private static boolean isKey(int vk) {
        return vk != 0 && !Keys.isApps(vk);
    }

    /** An axis with a button at each end, such as left and right, or only at the upper one ({@code low} is 0 then) */
    void axis(int device, int from, int low, int high, float value) {
        boolean lowDown = low != 0 && isPushed(device, from, low, -value), highDown = isPushed(device, from, high, value);
        // What's let go of comes first, so the game never sees both at once
        if (low != 0 && !lowDown) press(device, from, low, false);
        press(device, from, high, highDown);
        if (lowDown) press(device, from, low, true);
    }

    private boolean isPushed(int device, int from, int button, float value) {
        return value >= (held.containsKey(id(device, from, button)) ? OFF : ON);
    }

    /** A controller is gone. */
    void release(int device) {
        for (Long id : held.keySet().toArray(new Long[0])) {
            if (device(id) == device) letGo(held.remove(id));
        }
    }

    /** Lets go of everything. A button that's still down only counts once it's pressed again (a stick, once it moves). */
    void releaseAll() {
        while (!held.isEmpty()) release(device(held.keySet().iterator().next()));
    }
}
