package com.hiveworkshop.war3assetsimporter.core.service;

import com.hiveworkshop.war3assetsimporter.core.model.ImportOptions;
import com.hiveworkshop.war3assetsimporter.core.model.ImportResult;
import com.hiveworkshop.war3assetsimporter.core.model.MapMetadata;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Opt-in check against your own maps (they are copied, never modified):
 * <pre>
 *   ./gradlew test -Dwar3.testMaps="C:/Users/me/Documents/Warcraft III/Maps/Download"
 * </pre>
 * Every .w3x/.w3m under that folder must load and accept an import whose output
 * re-opens with the new unit in it.
 */
@EnabledIfSystemProperty(named = "war3.testMaps", matches = ".+")
class RealMapsTest {

    private static final Path MODEL_FOLDER = MapTestSupport.MODEL_DIR.resolve("American additional units")
            .resolve("Amercian SMG (Thompson)");

    @TempDir
    Path tmp;

    @TestFactory
    Stream<DynamicTest> importIntoEachMap() throws IOException {
        Path root = Path.of(System.getProperty("war3.testMaps"));
        List<Path> maps;
        try (Stream<Path> files = Files.walk(root)) {
            maps = files.filter(p -> {
                String n = p.getFileName().toString().toLowerCase();
                return n.endsWith(".w3x") || n.endsWith(".w3m");
            }).sorted().toList();
        }
        assertFalse(maps.isEmpty(), "no maps found under " + root);
        return maps.stream().map(map -> DynamicTest.dynamicTest(root.relativize(map).toString(), () -> check(map)));
    }

    private void check(Path original) throws Exception {
        // Work on a copy: nothing in this test may touch the user's own files
        Path map = tmp.resolve("source-" + System.nanoTime() + "-" + original.getFileName());
        Files.copy(original, map);
        MapMetadata meta = new MapMetadataService().loadMetadata(map.toFile());
        assertNull(meta.loadWarning(), meta::loadWarning);

        MapTestSupport.MapContents before = MapTestSupport.read(map);
        Path output = tmp.resolve("out-" + System.nanoTime() + ".w3x");
        Set<Path> selected = Set.of(MODEL_FOLDER.resolve("AmericanSMG2.mdx").toAbsolutePath(),
                MODEL_FOLDER.resolve("InfantryAmerican.blp").toAbsolutePath());
        ImportResult result = new ImportService().process(map.toFile(), output.toFile(), selected,
                MODEL_FOLDER.toAbsolutePath().toFile(), ImportOptions.defaults(), null, null);
        assertTrue(result.success(), () -> String.join("\n", result.logs()));
        // Lua maps are expected to warn that their script is left alone; nothing else may
        assertFalse(result.logs().stream()
                        .anyMatch(l -> l.startsWith("Warning") && !l.contains("uses a Lua script")),
                () -> String.join("\n", result.logs()));

        MapTestSupport.MapContents after = MapTestSupport.read(output);
        // A map whose model path is already defined gets no new unit; check the archive only.
        if (result.logs().stream().anyMatch(l -> l.startsWith("Unit already defined"))) {
            List<String> lost = before.fileNames().stream()
                    .filter(n -> after.fileNames().stream().noneMatch(n::equalsIgnoreCase)).toList();
            assertTrue(lost.isEmpty(), () -> "archive members lost: " + lost);
        } else {
            ImportServiceTest.assertImported(before, after);
        }
        Files.deleteIfExists(output);
        Files.deleteIfExists(map);
    }
}
