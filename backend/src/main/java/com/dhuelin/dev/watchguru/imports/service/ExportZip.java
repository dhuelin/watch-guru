package com.dhuelin.dev.watchguru.imports.service;

import com.dhuelin.dev.watchguru.common.Words;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The files of an export that arrives as one ZIP: Letterboxd's, and TV
 * Time's own.
 *
 * <p>Only the files an import reads are kept. An account's whole data export
 * holds far more than a viewing history, and none of the rest is anybody's
 * business here: it is unpacked to nowhere, only to get past it.
 */
final class ExportZip {

    /** Bytes kept at most, so a crafted archive cannot fill the heap. */
    static final long MAX_KEPT = 30L * 1024 * 1024;

    /**
     * Bytes unpacked at most, kept or not, so a crafted archive cannot keep a
     * processor busy either. Ten times what is kept: a real export is mostly
     * the files that are read.
     */
    static final long MAX_UNPACKED = 300L * 1024 * 1024;

    private ExportZip() {
    }

    /**
     * @param wanted which files to keep, asked with the path in lower case
     *               and forward slashes
     * @return the kept files as text, by that path
     * @throws IllegalArgumentException when the archive unpacks to more than
     *                                  is read; the message says how much
     */
    static Map<String, String> read(byte[] zip, Predicate<String> wanted) throws IOException {
        return read(zip, wanted, MAX_KEPT, MAX_UNPACKED);
    }

    static Map<String, String> read(byte[] zip, Predicate<String> wanted, long maxKept, long maxUnpacked)
            throws IOException {
        Map<String, String> files = new HashMap<>();
        long kept = 0;
        long unpacked = 0;
        byte[] buffer = new byte[8192];
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                String path = entry.getName().replace('\\', '/').toLowerCase(Locale.ROOT);
                boolean keep = !entry.isDirectory() && !path.startsWith("__macosx/") && wanted.test(path);
                ByteArrayOutputStream out = keep ? new ByteArrayOutputStream() : null;
                int n;
                while ((n = in.read(buffer)) > 0) {
                    unpacked += n;
                    if (unpacked > maxUnpacked) {
                        throw new IllegalArgumentException(
                                Words.say("import.zip.unpacks_to", megabytes(maxUnpacked)));
                    }
                    if (out != null) {
                        kept += n;
                        if (kept > maxKept) {
                            throw new IllegalArgumentException(
                                    Words.say("import.zip.files_unpack_to", megabytes(maxKept)));
                        }
                        out.write(buffer, 0, n);
                    }
                }
                if (out != null) {
                    files.put(path, out.toString(StandardCharsets.UTF_8));
                }
            }
        }
        return files;
    }

    private static String megabytes(long bytes) {
        long megabytes = bytes / (1024 * 1024);
        return megabytes > 0 ? Words.say("import.size.megabytes", megabytes) : Words.say("import.size.bytes", bytes);
    }

    /** "watched.csv" from "letterboxd-me/watched.csv". */
    static String baseName(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }
}
