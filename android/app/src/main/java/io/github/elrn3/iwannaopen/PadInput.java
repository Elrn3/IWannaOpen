package io.github.elrn3.iwannaopen;

import android.hardware.input.InputManager;
import android.os.Build;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Reads what Android says about game controllers: which are connected, and which of their buttons go down and up. */
final class PadInput implements InputManager.InputDeviceListener {
    private final PadHold hold;
    /** Run when something that games are played with, or anything else to press, isn't connected any more */
    private final Runnable gone;
    /** The controllers that sent something, by Android's number for them (a new one each time they're connected) */
    private final Map<Integer, Pad> pads = new HashMap<>();

    PadInput(PadHold hold, Runnable gone) {
        this.hold = hold;
        this.gone = gone;
    }

    static boolean isPad(InputDevice device) {
        return device != null && (device.supportsSource(InputDevice.SOURCE_GAMEPAD)
                || device.supportsSource(InputDevice.SOURCE_JOYSTICK));
    }

    /** The controllers that are connected now */
    static List<InputDevice> connected() {
        List<InputDevice> all = new ArrayList<>();
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice device = InputDevice.getDevice(id);
            // Not something inside the phone that looks like one
            if (isPad(device) && (Build.VERSION.SDK_INT < 29 || device.isExternal())) all.add(device);
        }
        return all;
    }

    /** What's known about a controller, by Android's number for it */
    Pad pad(int id) {
        return pads.computeIfAbsent(id, i -> pad(InputDevice.getDevice(i)));
    }

    static Pad pad(InputDevice device) {
        if (device == null) return new Pad(null, 0, 0, false, false);
        boolean[] has = device.hasKeys(KeyEvent.KEYCODE_BUTTON_C, KeyEvent.KEYCODE_BUTTON_Z);
        return new Pad(device.getName(), device.getVendorId(), device.getProductId(), has[0] && has[1],
                device.getMotionRange(MotionEvent.AXIS_RX) != null);
    }

    @Override
    public void onInputDeviceAdded(int id) {}

    @Override
    public void onInputDeviceChanged(int id) {}

    @Override
    public void onInputDeviceRemoved(int id) {
        // No release comes for what was held down
        hold.release(id);
        pads.remove(id);
        gone.run();
    }

    /** Takes a button. Returns false if it's something else, such as a keyboard's key or a controller's volume. */
    boolean onKey(KeyEvent event) {
        int code = event.getKeyCode(), scan = event.getScanCode();
        if (!KeyEvent.isGamepadButton(code)) {
            boolean arrow = code >= KeyEvent.KEYCODE_DPAD_UP && code <= KeyEvent.KEYCODE_DPAD_RIGHT;
            boolean nameless = code == KeyEvent.KEYCODE_UNKNOWN && scan != 0;
            if (!arrow && !nameless || !isPad(event.getDevice())) return false;
        }
        int device = event.getDeviceId(), action = event.getAction();
        if (action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP) {
            hold.press(device, PadHold.BUTTON, pad(device).button(code, scan), action == KeyEvent.ACTION_DOWN);
        }
        return true;
    }

    /** Takes the movement of a stick, a d-pad or a trigger. Returns false if it's something else, such as a mouse. */
    boolean onMotion(MotionEvent event) {
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.getActionMasked() != MotionEvent.ACTION_MOVE) {
            return false;
        }
        // Each place it was at since the last time, so that a short push isn't missed
        for (int i = 0; i < event.getHistorySize(); i++) move(event, i);
        move(event, -1);
        return true;
    }

    private void move(MotionEvent event, int past) {
        arrows(event, past, PadHold.HAT, MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y);
        arrows(event, past, PadHold.STICK, MotionEvent.AXIS_X, MotionEvent.AXIS_Y);
        trigger(event, past, KeyEvent.KEYCODE_BUTTON_L2, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE);
        trigger(event, past, KeyEvent.KEYCODE_BUTTON_R2, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS);
    }

    private void arrows(MotionEvent event, int past, int from, int x, int y) {
        int device = event.getDeviceId();
        hold.axis(device, from, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, value(event, x, past));
        hold.axis(device, from, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, value(event, y, past));
    }

    /** Controllers give a trigger as one of two axes, or as both. */
    private void trigger(MotionEvent event, int past, int button, int axis, int other) {
        hold.axis(event.getDeviceId(), PadHold.TRIGGER, 0, button,
                Math.max(value(event, axis, past), value(event, other, past)));
    }

    private static float value(MotionEvent event, int axis, int past) {
        return past < 0 ? event.getAxisValue(axis) : event.getHistoricalAxisValue(axis, past);
    }
}
