package io.github.elrn3.iwannaopen;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.hardware.display.DisplayManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.PowerManager;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.InputDevice;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Bug reports: folders that the emulator saves while a game is played (see OpenGMK/gm8emulator/src/report.rs for
 * what's in them), and the player's note about each. They stay on the device until the player exports one.
 */
final class Reports {
    private static final String MEMO = "memo.txt";
    /** What a report's name starts with, as the emulator writes it: "2026-12-31 23.59.59 " */
    private static final int DATE_LENGTH = 19;

    private Reports() {}

    /** What a report says about the app and the device. Nothing about the player. */
    static String about(Context context) {
        String version = "?", installed = "?";
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            version = info.versionName;
            installed = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(new Date(info.lastUpdateTime));
        } catch (Exception ignored) {
        }
        DisplayMetrics screen = context.getResources().getDisplayMetrics();
        return "app: " + context.getPackageName() + " " + version + ", installed " + installed + "\n"
                + "device: " + Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE
                + " (API " + Build.VERSION.SDK_INT + "), " + Arrays.toString(Build.SUPPORTED_ABIS) + "\n"
                + "screen: " + screen.widthPixels + "x" + screen.heightPixels + ", density " + screen.density;
    }

    /**
     * Adds what only the app knows to a report that was just saved: the game as it was on the screen ({@code window},
     * if there is such a picture), and how the device is doing. Written on the side, as it takes a moment.
     */
    static void addFromApp(Context context, File report, Bitmap window) {
        String device = device(context);
        new Thread(() -> {
            try (OutputStream out = new FileOutputStream(new File(report, "device.txt"))) {
                out.write(device.getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
            }
            if (window == null) return;
            try (OutputStream out = new FileOutputStream(new File(report, "window.jpg"))) {
                window.compress(Bitmap.CompressFormat.JPEG, 92, out);
            } catch (IOException ignored) {
            }
        }, "report-extras").start();
    }

    /** What can make a game slow or its sound break off. Nothing about the player: not even a headset's name. */
    private static String device(Context context) {
        StringBuilder text = new StringBuilder();
        AudioManager audio = context.getSystemService(AudioManager.class);
        List<String> outputs = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33) {
            AudioAttributes media = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build();
            for (AudioDeviceInfo device : audio.getAudioDevicesForAttributes(media)) outputs.add(output(device.getType()));
        } else {
            for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                outputs.add(output(device.getType()));
            }
        }
        text.append("sound goes to: ").append(outputs).append(", volume ")
                .append(audio.getStreamVolume(AudioManager.STREAM_MUSIC)).append(" of ")
                .append(audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).append('\n');
        Display screen = context.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        text.append("screen: ").append(screen.getRefreshRate()).append(" Hz\n");
        for (InputDevice pad : PadInput.connected()) {
            text.append(String.format(Locale.ROOT, "controller: %04x:%04x, kept awake: %b\n", pad.getVendorId(),
                    pad.getProductId(), PadLink.isOn(context) && PadLink.isAllowed(context)));
        }
        PowerManager power = context.getSystemService(PowerManager.class);
        text.append("power saving: ").append(power.isPowerSaveMode());
        if (Build.VERSION.SDK_INT >= 29) {
            text.append(", slowed down by heat: ").append(power.getCurrentThermalStatus()).append(" (0 is not at all, 6 the most)");
        }
        ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        context.getSystemService(ActivityManager.class).getMemoryInfo(memory);
        text.append("\nmemory: ").append(memory.availMem >> 20).append(" MB free of ").append(memory.totalMem >> 20)
                .append(memory.lowMemory ? " MB, which is low\n" : " MB\n");
        return text.toString();
    }

    private static String output(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER: return "the device's speaker";
            case AudioDeviceInfo.TYPE_BUILTIN_EARPIECE: return "earpiece";
            case AudioDeviceInfo.TYPE_WIRED_HEADSET: return "wired headset";
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES: return "wired headphones";
            case AudioDeviceInfo.TYPE_USB_DEVICE: return "USB";
            case AudioDeviceInfo.TYPE_USB_HEADSET: return "USB headset";
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP: return "Bluetooth";
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO: return "Bluetooth, for calls";
            case AudioDeviceInfo.TYPE_BLE_HEADSET: return "Bluetooth LE headset";
            case AudioDeviceInfo.TYPE_BLE_SPEAKER: return "Bluetooth LE speaker";
            case AudioDeviceInfo.TYPE_HDMI: return "HDMI";
            default: return "type " + type;
        }
    }

    /** A game's reports, the latest first. {@code game} is the name of its folder in the games folder. */
    static List<File> of(Context context, String game) {
        List<File> reports = new ArrayList<>();
        File[] all = Folders.reports(context).listFiles();
        if (all == null) return reports;
        for (File report : all) {
            // One that's still being written ends with ".part"
            if (report.isDirectory() && !report.getName().endsWith(".part") && game.equals(game(report))) reports.add(report);
        }
        Collections.sort(reports, (a, b) -> b.getName().compareTo(a.getName()));
        return reports;
    }

    /** The game a report is about: "game: NAME", the first line of report.txt */
    private static String game(File report) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(new File(report, "report.txt")), StandardCharsets.UTF_8))) {
            String line = reader.readLine();
            return line != null && line.startsWith("game: ") ? line.substring("game: ".length()) : null;
        } catch (IOException e) {
            return null;
        }
    }

    /** When it was saved, for the player: "Dec 31, 23:59" */
    static String when(Context context, File report) {
        String name = report.getName();
        try {
            Date date = new SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.ROOT).parse(name.substring(0, DATE_LENGTH));
            return Language.shortDayAndTime(context, date.getTime());
        } catch (Exception e) {
            return name;
        }
    }

    /** Whether it was saved by itself, as the game stopped with an error */
    static boolean aboutError(File report) {
        return report.getName().contains(" (error)");
    }

    static String memo(File report) {
        try (InputStream in = new FileInputStream(new File(report, MEMO))) {
            byte[] data = new byte[4096];
            int length = 0;
            for (int n; length < data.length && (n = in.read(data, length, data.length - length)) > 0; ) length += n;
            return new String(data, 0, length, StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "";
        }
    }

    /** Returns whether it was saved. An empty note deletes the one there was. */
    static boolean setMemo(File report, String memo) {
        File file = new File(report, MEMO);
        if (memo.trim().isEmpty()) return !file.exists() || file.delete();
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(memo.trim().getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** The picture of the game in a report, or null */
    static Bitmap picture(File report) {
        return BitmapFactory.decodeFile(new File(report, "screen.png").getPath());
    }

    static long size(File file) {
        File[] children = file.listFiles();
        if (children == null) return file.length();
        long size = 0;
        for (File child : children) size += size(child);
        return size;
    }

    /** Writes a report as a ZIP file, in a folder of its name, and closes {@code out}. */
    static void export(File report, OutputStream out) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(out), StandardCharsets.UTF_8)) {
            add(zip, report, report.getName());
        }
    }

    private static void add(ZipOutputStream zip, File file, String name) throws IOException {
        File[] children = file.listFiles();
        if (children != null) {
            Arrays.sort(children);
            for (File child : children) add(zip, child, name + "/" + child.getName());
            return;
        }
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(file.lastModified());
        zip.putNextEntry(entry);
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) zip.write(buffer, 0, n);
        }
        zip.closeEntry();
    }
}
