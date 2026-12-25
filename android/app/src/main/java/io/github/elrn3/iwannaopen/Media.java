package io.github.elrn3.iwannaopen;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Tells pictures, sounds, films, fonts, archives, programs and GameMaker's own data by how they start, whatever they're
 * called: a game may well name its saves "save1.mp3".
 */
final class Media {
    private Media() {}

    /** How much of a file has to be looked at */
    private static final int START = 1084;

    /**
     * PNG, JPEG, GIF, DDS and TIFF (twice); WAV, MIDI and films in RIFF, Ogg, MP3 with a tag, MIDI, FLAC, WMA and WMV,
     * MPEG (twice), and the trackers' IT and XM; ZIP, 7z, RAR, CAB and gzip; exe and DLL; data.win; fonts (three).
     */
    private static final String[] STARTS = {"\u0089PNG", "\u00ff\u00d8\u00ff", "GIF8", "DDS ", "II*\0", "MM\0*",
            "RIFF", "OggS", "ID3", "MThd", "fLaC", "0&\u00b2u", "\0\0\1\u00ba", "\0\0\1\u00b3", "IMPM", "Extended Module:",
            "PK\3\4", "7z\u00bc\u00af", "Rar!", "MSCF", "\u001f\u008b", "MZ", "FORM", "\0\1\0\0", "OTTO", "ttcf"};
    /** What tells a MOD file, which starts with the song's name */
    private static final String[] MODS = {"M.K.", "M!K!", "FLT4", "4CHN", "6CHN", "8CHN"};

    /** Whether that's what is in a file. Closes {@code in}. */
    static boolean is(InputStream in) throws IOException {
        byte[] bytes = new byte[START];
        int length = 0;
        try (InputStream file = in) {
            for (int n; length < START && (n = file.read(bytes, length, START - length)) > 0; ) length += n;
        }
        String start = new String(bytes, 0, length, StandardCharsets.ISO_8859_1);
        for (String known : STARTS) {
            if (start.startsWith(known)) return true;
        }
        for (String known : MODS) {
            if (start.startsWith(known, 1080)) return true;
        }
        // A BMP file, whose reserved bytes are 0; MP4; S3M; LZH; an MP3 without a tag (the "sync word", and layer III)
        return (start.startsWith("BM") && start.startsWith("\0\0\0\0", 6)) || start.startsWith("ftyp", 4)
                || start.startsWith("SCRM", 44) || (start.startsWith("-l", 2) && start.startsWith("-", 6))
                || (length > 1 && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xe6) == 0xe2);
    }
}
