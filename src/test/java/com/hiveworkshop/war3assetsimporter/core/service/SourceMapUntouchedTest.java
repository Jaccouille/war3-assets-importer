package com.hiveworkshop.war3assetsimporter.core.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static com.hiveworkshop.war3assetsimporter.core.service.MapTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

/** Opening a map to show it in the UI must never rewrite the user's file. */
class SourceMapUntouchedTest {

    @TempDir
    Path tmp;

    private Path copy() throws Exception {
        Path map = tmp.resolve("map.w3m");
        Files.copy(ONE_UNIT_MAP, map);
        return map;
    }

    @Test
    void loadMetadataDoesNotModifyTheMap() throws Exception {
        Path map = copy();
        byte[] original = Files.readAllBytes(map);
        new MapMetadataService().loadMetadata(map.toFile());
        assertArrayEquals(original, Files.readAllBytes(map));
    }

    @Test
    void loadMapUnitsDoesNotModifyTheMap() throws Exception {
        Path map = copy();
        byte[] original = Files.readAllBytes(map);
        new MapMetadataService().loadMapUnits(map.toFile());
        assertArrayEquals(original, Files.readAllBytes(map));
    }

    @Test
    void loadExistingUnitPlacementsDoesNotModifyTheMap() throws Exception {
        Path map = copy();
        MapMetadataService service = new MapMetadataService();
        service.loadMetadata(map.toFile());
        byte[] original = Files.readAllBytes(map);
        service.loadExistingUnitPlacements(map.toFile());
        assertArrayEquals(original, Files.readAllBytes(map));
    }

    @Test
    void testHelperReadDoesNotModifyTheMap() throws Exception {
        Path map = copy();
        byte[] original = Files.readAllBytes(map);
        read(map);
        hasFile(map, "war3map.w3i");
        assertArrayEquals(original, Files.readAllBytes(map));
    }
}
