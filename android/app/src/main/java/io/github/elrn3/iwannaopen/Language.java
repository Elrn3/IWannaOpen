package io.github.elrn3.iwannaopen;

import android.content.Context;
import android.text.format.DateFormat;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** What depends on the language the app is in besides its texts: how dates are written and names are sorted. */
final class Language {
    private Language() {}

    /** The language of the app's texts, as it's used in the player's country. It's English if theirs isn't there. */
    static Locale locale(Context context) {
        Locale player = context.getResources().getConfiguration().getLocales().get(0);
        Locale texts = Locale.forLanguageTag(context.getString(R.string.language));
        return player.getLanguage().equals(texts.getLanguage()) ? player : texts;
    }

    /** The texts with these numbers, each one of {@code R.string} */
    static String[] texts(Context context, int... ids) {
        String[] texts = new String[ids.length];
        for (int i = 0; i < ids.length; i++) texts[i] = context.getString(ids[i]);
        return texts;
    }

    /** A day, in numbers: "2026/12/31" */
    static String day(Context context, long time) {
        return date(context, time, "yyyyMMdd");
    }

    /** A day and the time: "Dec 31, 2026, 23:59" */
    static String dayAndTime(Context context, long time) {
        return date(context, time, "yyyyMMMd" + clock(context));
    }

    /** The same without the year */
    static String shortDayAndTime(Context context, long time) {
        return date(context, time, "MMMd" + clock(context));
    }

    /** Hours up to 12 or up to 24, whichever the phone is set to */
    private static String clock(Context context) {
        return DateFormat.is24HourFormat(context) ? "Hm" : "hm";
    }

    private static String date(Context context, long time, String parts) {
        Locale locale = locale(context);
        return new SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, parts), locale).format(new Date(time));
    }
}
