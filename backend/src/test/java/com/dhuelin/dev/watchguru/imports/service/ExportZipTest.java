package com.dhuelin.dev.watchguru.imports.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * An account's whole data export is mostly files no import reads. They are
 * passed over without being kept, and both what is kept and what is unpacked
 * have an end.
 */
class ExportZipTest {

    private static byte[] zip(Map<String, String> files) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new ZipOutputStream(bytes)) {
            for (var file : files.entrySet()) {
                out.putNextEntry(new ZipEntry(file.getKey()));
                out.write(file.getValue().getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static Map<String, String> files(String... namesAndTexts) {
        Map<String, String> files = new LinkedHashMap<>();
        for (int i = 0; i < namesAndTexts.length; i += 2) {
            files.put(namesAndTexts[i], namesAndTexts[i + 1]);
        }
        return files;
    }

    @Test
    @DisplayName("only the files asked for are kept, by path in lower case")
    void keepsWhatIsWanted() throws Exception {
        byte[] zip = zip(files(
                "Export\\Diary.CSV", "a,b\n",
                "export/profile.csv", "email\nsomebody@example.com\n",
                "__MACOSX/export/diary.csv", "junk",
                "export/photos/", ""));

        Map<String, String> read = ExportZip.read(zip, path -> path.endsWith("diary.csv"));

        assertThat(read).containsExactly(Map.entry("export/diary.csv", "a,b\n"));
    }

    @Test
    @DisplayName("a file that is passed over does not count against what may be kept")
    void passedOverIsNotKept() throws Exception {
        byte[] zip = zip(files("big.csv", "x".repeat(5_000), "small.csv", "a,b\n"));

        Map<String, String> read = ExportZip.read(zip, path -> path.equals("small.csv"), 100, 10_000);

        assertThat(read).containsOnlyKeys("small.csv");
    }

    @Test
    @DisplayName("more than may be kept is refused, and says how much that is")
    void tooMuchToKeep() throws Exception {
        byte[] zip = zip(files("one.csv", "x".repeat(60), "two.csv", "x".repeat(60)));

        assertThatThrownBy(() -> ExportZip.read(zip, path -> true, 100, 10_000))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the files read from it unpack to more than 100 bytes");
    }

    @Test
    @DisplayName("an archive that unpacks to more than is worth passing over is refused too")
    void tooMuchToUnpack() throws Exception {
        byte[] zip = zip(files("big.bin", "x".repeat(20_000), "small.csv", "a,b\n"));

        assertThatThrownBy(() -> ExportZip.read(zip, path -> path.equals("small.csv"), 100, 10_000))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("it unpacks to more than 10,000 bytes");
    }

    @Test
    @DisplayName("the limits in megabytes, as a person reads them")
    void limitsAsText() {
        assertThat(ExportZip.MAX_KEPT).isEqualTo(30L * 1024 * 1024);
        assertThat(ExportZip.MAX_UNPACKED).isGreaterThan(ExportZip.MAX_KEPT);
    }
}
