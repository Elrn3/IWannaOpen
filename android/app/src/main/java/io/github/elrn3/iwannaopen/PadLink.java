package io.github.elrn3.iwannaopen;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.input.InputManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.view.InputDevice;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Keeps what's pressed on Bluetooth controllers from arriving late.
 *
 * <p>To save power, Android lets a controller's radio rest between messages, and what's pressed meanwhile only arrives
 * when it wakes up. How long it may rest is up to the controller to say. For those that don't say, Android takes half a
 * second, except for Nintendo's own, which it knows by name: many other controllers for the Switch can hardly be played
 * with. An app can't change that, but the radio doesn't rest while there's something to say. So while a game is played,
 * this goes on asking the controller the smallest thing there is.
 *
 * <p>The player turns this on (see {@link PadScreen}), as it takes power, and Android's permission for devices nearby.
 */
final class PadLink {
    static final String PERMISSION = Manifest.permission.BLUETOOTH_CONNECT;

    /** What comes of it */
    enum State {
        OFF,
        /** There's no controller that this could be done for */
        NOBODY,
        TRYING, WORKING,
        /** The controller answers none of the questions */
        FAILED
    }

    private final Context context;
    private Run run;

    PadLink(Context context) {
        this.context = context;
    }

    static boolean isOn(Context context) {
        return GameActivity.settings(context).getBoolean("pad_awake", false);
    }

    static void setOn(Context context, boolean on) {
        GameActivity.settings(context).edit().putBoolean("pad_awake", on).commit();
    }

    static boolean isAllowed(Context context) {
        return Build.VERSION.SDK_INT < 31
                || context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED;
    }

    /** Starts, if the player turned this on. */
    void start() {
        if (run == null && isOn(context) && isAllowed(context)) run = new Run(context);
    }

    void stop() {
        if (run != null) run.end();
        run = null;
    }

    /** A button was pressed. */
    void used() {
        if (run != null) run.lastUsed = SystemClock.uptimeMillis();
    }

    State state() {
        return run == null ? State.OFF : run.state;
    }

    /** From one start to the next stop. All but the constructor and {@link #end} happens on a thread of its own. */
    private static final class Run implements InputManager.InputDeviceListener {
        /** Without a button pressed for this long, nobody is playing with the controller, and it may rest */
        private static final int IDLE_MS = 5 * 60_000;

        private final Context context;
        private final InputManager inputs;
        private final HandlerThread thread = new HandlerThread("controllers");
        private final Handler handler;
        /** The controllers this is done for, by address */
        private final Map<String, Link> links = new HashMap<>();
        volatile State state = State.NOBODY;
        volatile long lastUsed = SystemClock.uptimeMillis();

        Run(Context context) {
            this.context = context;
            inputs = context.getSystemService(InputManager.class);
            thread.start();
            handler = new Handler(thread.getLooper());
            inputs.registerInputDeviceListener(this, handler);
            handler.post(this::look);
        }

        void end() {
            inputs.unregisterInputDeviceListener(this);
            handler.post(() -> {
                for (Link link : links.values()) link.end();
                links.clear();
                thread.quit();
            });
        }

        boolean isIdle() {
            return SystemClock.uptimeMillis() - lastUsed > IDLE_MS;
        }

        @Override
        public void onInputDeviceAdded(int id) {
            look();
        }

        @Override
        public void onInputDeviceRemoved(int id) {
            look();
        }

        @Override
        public void onInputDeviceChanged(int id) {}

        /** Takes up the controllers that are connected now, and drops those that aren't any more. */
        private void look() {
            Map<String, BluetoothDevice> now = new HashMap<>();
            try {
                BluetoothManager manager = context.getSystemService(BluetoothManager.class);
                BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
                if (adapter != null && adapter.isEnabled()) {
                    for (InputDevice pad : PadInput.connected()) {
                        BluetoothDevice device = find(adapter.getBondedDevices(), pad);
                        if (device != null) now.put(device.getAddress(), device);
                    }
                }
            } catch (SecurityException ignored) {
                // The permission was taken back
            }
            links.entrySet().removeIf(e -> {
                if (now.containsKey(e.getKey())) return false;
                e.getValue().end();
                return true;
            });
            for (Map.Entry<String, BluetoothDevice> e : now.entrySet()) {
                if (!links.containsKey(e.getKey())) links.put(e.getKey(), new Link(this, e.getValue()));
            }
            update();
        }

        void update() {
            State best = links.isEmpty() ? State.NOBODY : State.FAILED;
            for (Link link : links.values()) {
                if (link.state == State.WORKING || best == State.FAILED) best = link.state;
            }
            state = best;
        }
    }

    // Which Bluetooth device a controller is

    private static BluetoothDevice find(Set<BluetoothDevice> bonded, InputDevice pad) {
        BluetoothDevice named = null;
        int sameName = 0;
        for (BluetoothDevice device : bonded) {
            // Bluetooth LE has other rules for its rests
            if (device.getType() == BluetoothDevice.DEVICE_TYPE_LE) continue;
            if (descriptor(pad, device.getAddress()).equals(pad.getDescriptor())) return device;
            if (pad.getName().equals(device.getName())) {
                named = device;
                sameName++;
            }
        }
        return sameName == 1 ? named : null;
    }

    /** What {@link InputDevice#getDescriptor} gives for a controller with this address, in Android's versions up to now */
    private static String descriptor(InputDevice pad, String address) {
        String text = String.format(Locale.ROOT, ":%04x:%04x:uniqueId:%s", pad.getVendorId(), pad.getProductId(),
                address.toLowerCase(Locale.ROOT));
        try {
            StringBuilder hex = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-1").digest(text.getBytes(StandardCharsets.UTF_8))) {
                hex.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Keeps one controller's radio awake. */
    private static final class Link extends BluetoothGattCallback {
        /** How often to try before giving up */
        private static final int TRIES = 3;
        /** A service that no controller has */
        private static final UUID NOBODYS = UUID.fromString("5f0e8c52-6a4b-4d1e-9a37-c1b1f3a2d846");

        private final Run run;
        private final Handler handler;
        private final BluetoothDevice device;
        State state = State.TRYING;
        private BluetoothGatt gatt;
        /** When the last question was asked */
        private long asked;
        /** Tries that came to nothing since the last answer */
        private int failures;
        private volatile boolean ended;
        private final Runnable open = this::open, ask = this::ask, failed = this::failed;

        Link(Run run, BluetoothDevice device) {
            this.run = run;
            this.device = device;
            handler = run.handler;
            open();
        }

        private void set(State state) {
            this.state = state;
            run.update();
        }

        private void open() {
            // Over the connection that's there already, not a new one with Bluetooth LE
            gatt = device.connectGatt(run.context, false, this, BluetoothDevice.TRANSPORT_BREDR,
                    BluetoothDevice.PHY_LE_1M_MASK, handler);
            if (gatt != null) handler.postDelayed(failed, 10_000);
            else failed();
        }

        @Override
        public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
            if (gatt != this.gatt) return;
            if (newState == BluetoothProfile.STATE_CONNECTED) ask();
            else if (newState == BluetoothProfile.STATE_DISCONNECTED) failed();
        }

        private void ask() {
            handler.removeCallbacks(failed);
            if (run.isIdle()) {
                handler.postDelayed(ask, 500);
                return;
            }
            handler.postDelayed(failed, 5000);
            asked = SystemClock.uptimeMillis();
            // "Forget what I was going to write", which is nothing: a few bytes each way that change nothing
            gatt.abortReliableWrite();
        }

        @Override
        public void onReliableWriteCompleted(BluetoothGatt gatt, int status) {
            if (gatt != this.gatt) return;
            handler.removeCallbacks(failed);
            if (SystemClock.uptimeMillis() - asked < 2) {
                // Too soon for the controller to have been asked (it takes 6 ms or more). To go on like this would only
                // keep the phone busy.
                failed();
                return;
            }
            failures = 0;
            if (state != State.WORKING) set(State.WORKING);
            // At once, which makes about 50 a second. Going by when messages came from the controller this was tried
            // with (HORI's wireless one for the Switch), what's pressed then waits for 12 ms on average. With 30 ms
            // between an answer and the next question it's 17 ms, and with no questions 250 ms.
            ask();
        }

        private void failed() {
            close();
            set(State.TRYING);
            if (++failures < TRIES) handler.postDelayed(open, 1000);
            else new Thread(this::knock, "controller").start();
        }

        private void close() {
            handler.removeCallbacks(open);
            handler.removeCallbacks(ask);
            handler.removeCallbacks(failed);
            if (gatt != null) gatt.close();
            gatt = null;
        }

        void end() {
            ended = true;
            close();
        }

        /**
         * The other way, for a controller that takes no such connection: looks for a service that it doesn't have, over
         * and over, for which Android has to ask it. This has a thread of its own, as it waits for each answer.
         */
        private void knock() {
            State last = State.TRYING;
            for (int failures = 0; failures < TRIES && !ended; ) {
                if (run.isIdle()) {
                    SystemClock.sleep(500);
                    continue;
                }
                long start = SystemClock.uptimeMillis();
                try (BluetoothSocket socket = device.createInsecureRfcommSocketToServiceRecord(NOBODYS)) {
                    socket.connect();
                } catch (IOException | SecurityException ignored) {
                    // It never has that service
                }
                // In no time, the controller can't have been asked, and after a long one, it hasn't answered
                long took = SystemClock.uptimeMillis() - start;
                State now = took >= 10 && took < 3000 ? State.WORKING : State.TRYING;
                if (now == State.WORKING) {
                    failures = 0;
                } else {
                    failures++;
                    SystemClock.sleep(1000);
                }
                if (now != last) handler.post(() -> set(now));
                last = now;
            }
            if (!ended) handler.post(() -> set(State.FAILED));
        }
    }
}
