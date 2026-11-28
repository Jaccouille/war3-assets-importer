package com.hiveworkshop.war3assetsimporter.core.service;

import net.moonlightflower.wc3libs.bin.Wc3BinInputStream;
import net.moonlightflower.wc3libs.bin.app.DOO_UNITS;
import net.moonlightflower.wc3libs.bin.app.IMP;
import net.moonlightflower.wc3libs.bin.app.objMod.W3U;
import systems.crigges.jmpq3.JMpqEditor;
import systems.crigges.jmpq3.MPQOpenOption;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;

/** Shared helpers for tests that read and build map archives. */
@SuppressWarnings("deprecation") // JMpqEditor: the importer itself still uses it
final class MapTestSupport {

    static final Path SAMPLE_DIR = Path.of("src", "test-sample");
    static final Path EMPTY_MAP = SAMPLE_DIR.resolve("test-empty-map.w3m");
    static final Path ONE_UNIT_MAP = SAMPLE_DIR.resolve("test-1-unit-map.w3m");
    static final Path MODEL_DIR = SAMPLE_DIR.resolve("model-sample");

    private MapTestSupport() {
    }

    /** A parsed snapshot of the files the importer writes. */
    record MapContents(W3U w3u, IMP imp, DOO_UNITS dooUnits, String script, java.util.List<String> fileNames) {
    }

    static MapContents read(Path map) throws Exception {
        try (JMpqEditor mpq = new JMpqEditor(map, MPQOpenOption.FORCE_V0, MPQOpenOption.READ_ONLY)) {
            W3U w3u = mpq.hasFile("war3map.w3u")
                    ? new W3U(stream(mpq.extractFileAsBytes("war3map.w3u"))) : null;
            IMP imp = mpq.hasFile(IMP.GAME_PATH)
                    ? new IMP(stream(mpq.extractFileAsBytes(IMP.GAME_PATH))) : null;
            String dooPath = DOO_UNITS.GAME_PATH.getName();
            DOO_UNITS doo = mpq.hasFile(dooPath)
                    ? new DOO_UNITS(stream(mpq.extractFileAsBytes(dooPath))) : null;
            String scriptPath = mpq.hasFile("war3map.j") ? "war3map.j"
                    : mpq.hasFile("war3map.lua") ? "war3map.lua" : null; // to check Lua maps stay untouched
            String script = scriptPath == null ? null
                    : new String(mpq.extractFileAsBytes(scriptPath), java.nio.charset.StandardCharsets.UTF_8);
            java.util.List<String> names = java.util.List.copyOf(mpq.getFileNames());
            return new MapContents(w3u, imp, doo, script, names);
        }
    }

    static boolean hasFile(Path map, String name) throws Exception {
        try (JMpqEditor mpq = new JMpqEditor(map, MPQOpenOption.FORCE_V0, MPQOpenOption.READ_ONLY)) {
            boolean has = mpq.hasFile(name);
            return has;
        }
    }

    /**
     * Copies {@code base} to {@code target} and replaces the named archive files with
     * classpath resources, e.g. to turn an old sample map into one with 3.0-format data.
     * A {@code null} resource removes that archive file.
     */
    static Path withReplacedFiles(Path base, Path target, Map<String, String> archiveToResource)
            throws Exception {
        Files.copy(base, target, StandardCopyOption.REPLACE_EXISTING);
        try (JMpqEditor mpq = new JMpqEditor(target, MPQOpenOption.FORCE_V0)) {
            for (Map.Entry<String, String> e : archiveToResource.entrySet()) {
                mpq.deleteFile(e.getKey());
                if (e.getValue() != null) mpq.insertByteArray(e.getKey(), resource(e.getValue()));
            }
        }
        return target;
    }

    static byte[] resource(String name) throws IOException {
        try (InputStream in = MapTestSupport.class.getResourceAsStream(name)) {
            if (in == null) throw new IOException("Missing test resource: " + name);
            return in.readAllBytes();
        }
    }

    private static Wc3BinInputStream stream(byte[] bytes) throws IOException {
        return new Wc3BinInputStream(new ByteArrayInputStream(bytes));
    }
}
