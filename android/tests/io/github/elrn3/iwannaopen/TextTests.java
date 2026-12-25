package io.github.elrn3.iwannaopen;

import static io.github.elrn3.iwannaopen.DataTests.check;
import static io.github.elrn3.iwannaopen.DataTests.same;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * Tests of the app's texts in all its languages (res/values and the folders beside it), for what's easily missed in a
 * translation. {@link DataTests} runs them.
 */
final class TextTests {
    /** The forms that nouns have after numbers, by language */
    private static final Map<String, List<String>> FORMS = new HashMap<>();
    static {
        for (String language : new String[] {"ja", "ko", "zh-Hans", "zh-Hant"}) FORMS.put(language, Arrays.asList("other"));
        for (String language : new String[] {"en", "es", "pt"}) FORMS.put(language, Arrays.asList("one", "other"));
        FORMS.put("ru", Arrays.asList("few", "many", "one", "other"));
    }

    /** Texts that name buttons in quotes: the text first, then the buttons */
    private static final String[][] QUOTES = {{"no_games", "add_game", "transfer"}, {"not_our_file", "add_game"},
            {"import_missing", "saves", "import_button"}, {"saves_replaced", "saves"},
            {"current_saves_kept", "undo_import"}, {"no_tags_yet", "new_tag"}, {"pad_first_time", "controller"},
            {"pad_no_key", "controller"}};
    /** Texts that name Android's permission for controllers, which has to be the same in all of them */
    private static final String[] PERMISSION = {"awake_no_permission", "awake_text", "awake_needs_permission"};
    private static final Pattern QUOTED = Pattern.compile("[“「«‘]([^”」»’]+)[”」»’]");

    /** What's in one menu, where no two may have the same name */
    private static final String[][] MENUS = {
            {"back_to_game", "press_key", "edit_buttons", "controller", "zoom", "clock", "save_report", "quit_game"},
            {"controllers", "transfer", "app_language", "about"},
            {"read_readme", "set_tags", "saves", "bug_reports", "delete"}};

    /** A language's file: the texts by name, and those that depend on a number by name and form ("games_added/one") */
    private static final class Texts {
        final Map<String, String> all = new TreeMap<>();
        final Set<String> strings = new TreeSet<>(), plurals = new TreeSet<>(), fixed = new TreeSet<>();
    }

    static void run(File res) {
        Texts english = read(new File(res, "values/strings.xml"));
        Set<String> languages = new TreeSet<>();
        for (File folder : res.listFiles()) {
            File file = new File(folder, "strings.xml");
            if (!folder.getName().startsWith("values") || !file.isFile()) continue;
            Texts texts = read(file);
            String language = texts.all.get("language");
            // values is English, values-ja Japanese and values-b+zh+Hans simplified Chinese
            String of = folder.getName().replace("values-b+", "").replace("values-", "").replace('+', '-');
            same(of.equals("values") ? "en" : of, language);
            languages.add(language);
            try {
                compare(english, texts, language);
            } catch (AssertionError e) {
                throw new AssertionError(file + ": " + e.getMessage());
            }
        }
        // The same ones are in the phone's settings
        Set<String> offered = new TreeSet<>();
        NodeList locales = parse(new File(res, "xml/locales_config.xml")).getElementsByTagName("locale");
        for (int i = 0; i < locales.getLength(); i++) offered.add(((Element) locales.item(i)).getAttribute("android:name"));
        same(languages, offered);
    }

    private static void compare(Texts english, Texts texts, String language) {
        Set<String> strings = new TreeSet<>(english.strings);
        if (!language.equals("en")) strings.removeAll(english.fixed);
        compare(strings, texts.strings);
        compare(english.plurals, texts.plurals);
        for (String name : texts.plurals) {
            List<String> forms = new ArrayList<>();
            for (String key : texts.all.keySet()) {
                if (key.startsWith(name + "/")) forms.add(key.substring(name.length() + 1));
            }
            same(name + FORMS.get(language), name + forms);
        }
        for (Map.Entry<String, String> text : texts.all.entrySet()) {
            String name = text.getKey();
            int form = name.indexOf('/');
            String original = english.all.get(form < 0 ? name : name.substring(0, form) + "/other");
            same(name + places(original), name + places(text.getValue()));
            if (!english.fixed.contains(name)) check(!text.getValue().isEmpty(), name + " is empty");
        }
        for (String[] quote : QUOTES) {
            Set<String> quoted = quoted(texts.all.get(quote[0]));
            for (int i = 1; i < quote.length; i++) {
                // Without what's in brackets: "Add a game (ZIP, 7z, RAR)"
                String button = texts.all.get(quote[i]).split(" ?[(（]")[0];
                check(quoted.contains(button), quote[0] + " has to name the button " + quote[i] + " as it is: " + button);
            }
        }
        Set<String> permission = quoted(texts.all.get(PERMISSION[0]));
        same(1, permission.size());
        for (String name : PERMISSION) {
            check(quoted(texts.all.get(name)).containsAll(permission), name + " has to name the permission " + permission);
        }
        for (String[] menu : MENUS) {
            Set<String> names = new HashSet<>();
            for (String name : menu) check(names.add(texts.all.get(name)), name + " is called like another in its menu");
        }
    }

    private static void compare(Set<String> wanted, Set<String> there) {
        Set<String> missing = new TreeSet<>(wanted), unknown = new TreeSet<>(there);
        missing.removeAll(there);
        unknown.removeAll(wanted);
        check(missing.isEmpty() && unknown.isEmpty(), "missing: " + missing + ", not in English: " + unknown);
    }

    /** Where values go in a text: "%1$s" and so on. A percent sign of its own has to be doubled. */
    private static List<String> places(String text) {
        List<String> places = new ArrayList<>();
        Matcher matcher = Pattern.compile("%(\\d\\$[sd]|%|.?)").matcher(text);
        while (matcher.find()) places.add(matcher.group());
        Collections.sort(places);
        return places;
    }

    private static Set<String> quoted(String text) {
        Set<String> quoted = new TreeSet<>();
        Matcher matcher = QUOTED.matcher(text);
        while (matcher.find()) quoted.add(matcher.group(1));
        return quoted;
    }

    /** Gives the texts of one file, as the app would in that language */
    static Words words(File file) {
        Texts texts = read(file);
        Map<Integer, String> byNumber = new HashMap<>();
        try {
            for (Field field : R.string.class.getDeclaredFields()) {
                byNumber.put(field.getInt(null), texts.all.get(field.getName()));
            }
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        }
        return (id, values) -> String.format(byNumber.get(id), values);
    }

    private static Texts read(File file) {
        Texts texts = new Texts();
        Element root = parse(file);
        NodeList strings = root.getElementsByTagName("string"), plurals = root.getElementsByTagName("plurals");
        for (int i = 0; i < strings.getLength(); i++) {
            Element string = (Element) strings.item(i);
            String name = string.getAttribute("name");
            check(texts.strings.add(name), name + " is there twice");
            if (string.getAttribute("translatable").equals("false")) texts.fixed.add(name);
            texts.all.put(name, unescape(string.getTextContent()));
        }
        for (int i = 0; i < plurals.getLength(); i++) {
            Element plural = (Element) plurals.item(i);
            String name = plural.getAttribute("name");
            check(texts.plurals.add(name), name + " is there twice");
            NodeList items = plural.getElementsByTagName("item");
            for (int j = 0; j < items.getLength(); j++) {
                Element item = (Element) items.item(j);
                texts.all.put(name + "/" + item.getAttribute("quantity"), unescape(item.getTextContent()));
            }
        }
        return texts;
    }

    private static Element parse(File file) {
        try {
            return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getDocumentElement();
        } catch (Exception e) {
            throw new AssertionError(file + ": " + e);
        }
    }

    /** The text as Android has it: \n is a new line, and spaces only count in quotes */
    private static String unescape(String written) {
        StringBuilder text = new StringBuilder();
        for (String part : written.trim().replaceAll("\\s+", " ").split("(?<=\\\\.)|(?=\\\\)")) {
            if (part.startsWith("\\")) text.append(part.equals("\\n") ? "\n" : part.substring(1));
            else text.append(part.replace("\"", ""));
        }
        return text.toString();
    }
}
