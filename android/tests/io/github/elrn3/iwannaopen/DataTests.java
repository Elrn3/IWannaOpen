package io.github.elrn3.iwannaopen;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Tests of the parts of the app that don't need Android, most of all those that players' saves depend on. They run on
 * the PC, with the app's folder "res" as the argument: see scripts/test-java.ps1.
 */
public final class DataTests {
    private static int checks;

    public static void main(String[] args) throws IOException {
        unpackedByTheFirstPause();
        savesByTimeAndPlace();
        savesWithOddNames();
        paths();
        placesForLooseFiles();
        identities();
        folders();
        registry();
        publicReports();
        File res = new File(args[0]);
        TextTests.run(res);
        PadTests.run(TextTests.words(new File(res, "values-ja/strings.xml")));
        System.out.println("ok: " + checks + " checks");
    }

    static void same(Object expected, Object actual) {
        checks++;
        if (!Objects.equals(expected, actual)) throw new AssertionError("expected " + expected + ", not " + actual);
    }

    static void check(boolean right, String otherwise) {
        checks++;
        if (!right) throw new AssertionError(otherwise);
    }

    private static final long MINUTE = 60_000;

    private static SaveFiles.Item at(String path, long time) {
        return new SaveFiles.Item(path, 1, time);
    }

    private static List<String> paths(Collection<SaveFiles.Item> items) {
        List<String> paths = new ArrayList<>();
        for (SaveFiles.Item item : items) paths.add(item.path);
        return paths;
    }

    private static void unpackedByTheFirstPause() {
        List<String> exe = Collections.singletonList("a.exe");
        long start = 1000 * MINUTE;
        // A minute for 200 MB, half a second for a small file, and then the player had already started the game
        List<SaveFiles.Item> files = Arrays.asList(new SaveFiles.Item("music", 200_000_000, start + MINUTE + 500),
                at("a.exe", start), at("data", start + 500), at("options", start + MINUTE + 2500),
                at("save", start + 60 * MINUTE), at("old", start - MINUTE));
        // The time that was kept, if there is one
        same(start + 3 * MINUTE, SaveFiles.unpackedBy(files, exe, start + 3 * MINUTE));
        // Without it, the files' own times tell
        same(start + MINUTE + 500, SaveFiles.unpackedBy(files, exe, 0));
        // The exe came out of a self-extracting one later
        same(start + MINUTE + 500, SaveFiles.unpackedBy(files, exe, start - 10 * MINUTE));
        // No exe, nothing known: nothing is a save
        same(Long.MAX_VALUE, SaveFiles.unpackedBy(files, Collections.emptyList(), 0));
    }

    private static void savesByTimeAndPlace() {
        List<SaveFiles.Item> files = Arrays.asList(at("a.exe", 1), at("save1", 10), at("readme.txt", 1), at("b.EXE", 10),
                at("sub/bgm.Ogg", 10), at("AppData/Local/game/save.ini", 0), at("x/AppData/Local/save", 0),
                at("imported", 0), at("no.dot/file", 10));
        same(Arrays.asList("save1", "AppData/Local/game/save.ini", "x/AppData/Local/save", "imported", "no.dot/file"),
                paths(SaveFiles.saves(new File("nowhere"), files, 5, Collections.singleton("imported"))));
        same(true, SaveFiles.canBeSave("folder.mp3/save", 1 << 30));
        same(false, SaveFiles.canBeSave("folder/bgm.mp3", 1 << 30));
    }

    /** Some games give their saves the names of sounds */
    private static void savesWithOddNames() throws IOException {
        String[][] saves = {{"save1.mp3", " 94\r\n 1912\r\n"}, {"a.dll", ""}, {"unicode.ogg", "\u00ff\u00fe1\0"}, {"bm.wav", "BMI: 22.5"}};
        String[][] others = {{"game.exe", "MZ\u0090"}, {"tagged.mp3", "ID3\3"}, {"plain.mp3", "\u00ff\u00fb\u0090d"},
                {"old.mp3", "\u00ff\u00f3\u0084"}, {"data.WIN", "FORM\1\2\3\4GEN8"}, {"wrong name.mp3", "OggS"},
                {"song.mod", new String(new char[1080]) + "M.K."}, {"song.s3m", new String(new char[44]) + "SCRM"},
                {"film.mp4", "\0\0\0\30ftypmp42"}, {"old.lzh", "\"\u00a0-lh5-"}, {"large.ogg", new String(new char[300_000])}};
        for (String[][] files : new String[][][] {saves, others}) {
            for (String[] file : files) {
                File at = temp(file[0]);
                Files.write(at.toPath(), file[1].getBytes(StandardCharsets.ISO_8859_1));
                checks++;
                if (SaveFiles.canBeSave(at) != (files == saves)) throw new AssertionError(file[0]);
                same(true, at.delete());
            }
        }
        // What isn't there isn't a save
        same(false, SaveFiles.canBeSave(new File("nowhere", "save1.mp3")));
    }

    private static void paths() {
        for (String good : new String[] {"save1", "Data/save 1.sav", "あ/い", "...", "a..b/c"}) same(true, SaveFiles.isSafePath(good));
        for (String bad : new String[] {"", "/save", "a//b", "../save", "a/../../b", "a/..", ".", "a\\b", "a/", "a\0"}) {
            same(false, SaveFiles.isSafePath(bad));
        }
        same(false, SaveFiles.isSafeName("a/b"));
        // The game is in a folder more, or in one less, on the other device
        same("Game/save", SaveFiles.moved("save", "game.exe", "Game/game.exe"));
        same("Data/save", SaveFiles.moved("Game/Data/save", "Game/game.exe", "game.exe"));
        same("elsewhere/save", SaveFiles.moved("elsewhere/save", "Game/game.exe", "game.exe"));
        same("Game/save", SaveFiles.moved("Game/save", "Game/game.exe", "Game/game.exe"));
    }

    private static void placesForLooseFiles() {
        List<SaveFiles.Item> saves = Collections.singletonList(at("Game/Data/SAVE1", 10));
        List<SaveFiles.Item> files = Arrays.asList(at("Game/backup/save1", 1), at("Game/config.ini", 1),
                at("Game/other/deeper/config.ini", 1), saves.get(0));
        same("Game/Data/SAVE1", SaveFiles.placeFor("save1", files, saves, "Game/game.exe"));
        same("Game/config.ini", SaveFiles.placeFor("config.ini", files, saves, "Game/game.exe"));
        same("Game/save2", SaveFiles.placeFor("save2", files, saves, "Game/game.exe"));
        same("save2", SaveFiles.placeFor("save2", files, saves, "game.exe"));
    }

    private static File temp(String name) throws IOException {
        File folder = Files.createTempDirectory("iwannaopen").toFile();
        folder.deleteOnExit();
        File file = new File(folder, name);
        file.deleteOnExit();
        return file;
    }

    private static void identities() throws IOException {
        File exe = temp("game.exe");
        Files.write(exe.toPath(), "abc".getBytes(StandardCharsets.US_ASCII));
        // FNV-1a of "abcabc": a small file's first and last megabyte are both all of it (as in report.rs)
        long sum = 0xCBF29CE484222325L;
        for (char c : "abcabc".toCharArray()) sum = (sum ^ c) * 0x100000001B3L;
        String expected = String.format("3-%016x", sum);
        same(expected, SaveFiles.identity(exe));
        File data = new File(exe.getParentFile(), "data.win");
        data.deleteOnExit();
        Files.write(data.toPath(), "abc".getBytes(StandardCharsets.US_ASCII));
        same(expected + "+" + expected, SaveFiles.identity(exe));
        same(0x352441C2L, SaveFiles.crc(exe));
    }

    private static void folders() throws IOException {
        File file = temp("Sub").toPath().resolve("file").toFile();
        File top = file.getParentFile().getParentFile();
        File empty = new File(top, "Empty");
        same(true, file.getParentFile().mkdirs() && empty.mkdirs());
        Files.write(file.toPath(), new byte[5]);
        Files.write(new File(top, "a").toPath(), new byte[2]);
        SaveFiles.Contents contents = SaveFiles.contents(top);
        same(Arrays.asList("Sub/file", "a"), paths(contents.files));
        same(Collections.singletonList("Empty"), contents.emptyFolders);
        same(7L, contents.size());
        for (File f : new File[] {file, file.getParentFile(), empty, new File(top, "a")}) same(true, f.delete());
    }

    private static RegistryFile registry(String... lines) {
        return RegistryFile.parse(String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
    }

    private static List<String> lines(RegistryFile registry) {
        String text = new String(registry.toBytes(), StandardCharsets.UTF_8);
        return text.isEmpty() ? Collections.emptyList() : Arrays.asList(text.split("\n"));
    }

    private static void registry() throws IOException {
        String high = "HKCU\tSoftware\\\\A\thigh\t4\t1", name = "HKCU\tSoftware\\\\A\tname\t1\tあ";
        String deeper = "HKCU\tSoftware\\\\A\\\\B\tname\t4\t2", other = "HKCU\tSoftware\\\\C\tname\t4\t3";
        String usesA = "used\thkcu\tsoftware\\\\a\tゲーム1", usesC = "used\thkcu\tsoftware\\\\c\tゲーム2";
        RegistryFile all = registry(name, high, deeper, other, usesC, usesA);
        // Values first, both parts in order, and exactly as they were
        same(Arrays.asList(high, name, deeper, other, usesA, usesC), lines(all));
        same(Collections.singleton("hkcu\tsoftware\\\\a"), all.keys("ゲーム1"));
        same(Collections.emptySet(), all.keys("ゲーム3"));
        // A key's values don't include those of the keys below it
        same(2, all.count(all.keys("ゲーム1")));

        // Taking a game's part along, under the name of its folder on the other device
        RegistryFile here = registry("HKCU\tSoftware\\\\A\tHIGH\t4\t9", "HKCU\tSoftware\\\\A\tmore\t4\t9", other);
        same(true, here.differs(all, "ゲーム1"));
        here.take(all, "ゲーム1", "ゲーム1 (2)");
        same(false, here.differs(all, "ゲーム1"));
        same(Arrays.asList(high, name, other, usesA + " (2)"), lines(here));

        // Going back: the part from before replaces what came, even if that was nothing
        RegistryFile before = new RegistryFile().part(all.keys("ゲーム1"), "ゲーム1 (2)");
        here.take(before, "ゲーム1 (2)", "ゲーム1 (2)");
        same(Arrays.asList(other, usesA + " (2)"), lines(here));

        // Values that no game is known to have used only fill gaps
        RegistryFile there = registry("HKCU\tSoftware\\\\C\tname\t4\t7", deeper, high, usesA);
        here.addUnclaimed(there);
        same(Arrays.asList(deeper, other, usesA + " (2)"), lines(here));

        // Deleting a game deletes what only that used
        RegistryFile shared = registry(high, other, usesA, usesC, "used\thkcu\tsoftware\\\\c\tゲーム1");
        same(true, shared.remove("ゲーム1"));
        same(false, shared.remove("ゲーム1"));
        same(Arrays.asList(other, usesC), lines(shared));

        // Names with letters that are escaped, and bytes that aren't UTF-8 (a value in the game's own encoding)
        byte[] raw = "HKCU\tk\tn\t1\t\u0082\u00a0\\t\nused\thkcu\tk\ta\\\\b\\tc\n".getBytes(StandardCharsets.ISO_8859_1);
        RegistryFile odd = RegistryFile.parse(raw);
        same(Collections.singleton("hkcu\tk"), odd.keys("a\\b\tc"));
        same(true, Arrays.equals(raw, odd.toBytes()));
    }

    /** What's in a bug report for everyone to see, and above all what isn't */
    private static void publicReports() throws IOException {
        File report = temp("2026-12-31 23.59.59 game");
        String[][] files = {{"report.txt", "game: game"}, {"inputs.txt", "H os android"}, {"memo.txt", "変"},
                {"log.txt", "f1 starts\nf2 [game] secret\nf3 [pc] [game] message box: secret\nf4 a [game] b\n"},
                {"screen.png", "picture"}, {"recent/000001.png", "picture"}, {"sound.wav", "sound"},
                {"state.txt", "secret"}, {"something new.txt", "?"}, {"start/save1", "1"}, {"start/Data/a.sav", ""},
                {"start/save2.mp3", " 94"}, {"start/thumbnail", "\u0089PNG\r\n"}, {"start/bgm.ogg", "OggS"},
                {"start/Data/song", "OggS"},
                {"start/large", new String(new char[300_000])}};
        for (String[] file : files) {
            File at = new File(report, file[0]);
            at.getParentFile().mkdirs();
            Files.write(at.toPath(), file[1].getBytes(file[1].startsWith("\u0089") ? StandardCharsets.ISO_8859_1
                    : StandardCharsets.UTF_8));
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PublicReport.export(report, out);
        Map<String, String> found = new TreeMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(out.toByteArray()), StandardCharsets.UTF_8)) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                ByteArrayOutputStream text = new ByteArrayOutputStream();
                for (int b; (b = zip.read()) >= 0; ) text.write(b);
                same(true, entry.getName().startsWith(report.getName() + "/"));
                found.put(entry.getName().substring(report.getName().length() + 1), text.toString("UTF-8"));
            }
        }
        same(Arrays.asList("inputs.txt", "log.txt", "memo.txt", "public.txt", "report.txt", "start/Data/a.sav",
                "start/save1", "start/save2.mp3"), new ArrayList<>(found.keySet()));
        same("f1 starts\nf2 [game] (left out)\nf3 [pc] [game] (left out)\nf4 a [game] b\n", found.get("log.txt"));
        same("変", found.get("memo.txt"));
        String about = found.get("public.txt");
        same("- recent\n- screen.png\n- something new.txt\n- sound.wav\n- start/Data/song\n- start/bgm.ogg\n- start/large\n"
                + "- start/thumbnail\n- state.txt\n", about.substring(about.indexOf("- ")));
        delete(report);
    }

    private static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        same(true, file.delete());
    }
}
