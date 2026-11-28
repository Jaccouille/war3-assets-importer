package com.hiveworkshop.war3assetsimporter.core.service;

import com.hiveworkshop.war3assetsimporter.core.model.MapMetadata;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Stream;

import static com.hiveworkshop.war3assetsimporter.core.service.MapTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class MapMetadataServiceTest {

    @TempDir
    Path tmp;

    static Stream<Path> sampleMaps() {
        return Stream.of(EMPTY_MAP, ONE_UNIT_MAP);
    }

    @ParameterizedTest
    @MethodSource("sampleMaps")
    void loadsMetadataOfSampleMaps(Path map) throws Exception {
        MapMetadata meta = new MapMetadataService().loadMetadata(map.toFile());

        assertNull(meta.loadWarning(), meta::loadWarning);
        assertFalse(meta.name().isBlank());
        assertNotNull(meta.gameVersion());
        assertTrue(meta.cameraBounds().isInitialized());
    }

    @Test
    void loadsMetadataOfWarcraft3v3W3i() throws Exception {
        Path map = withReplacedFiles(EMPTY_MAP, tmp.resolve("v3.w3m"), Map.of(
                "war3map.w3i", "/wc3-3.0/war3map_v3_filled.w3i",
                "war3map.wts", "/wc3-3.0/war3map_v3_filled.wts"));

        MapMetadata meta = new MapMetadataService().loadMetadata(map.toFile());

        assertNull(meta.loadWarning(), meta::loadWarning);
        assertFalse(meta.name().isBlank());
        assertFalse(meta.name().startsWith("TRIGSTR_"), "map name should be resolved from war3map.wts");
    }

    /** 3.0 placed-unit files are opaque to wc3libs: no overlay, but no failure either. */
    @Test
    void toleratesWarcraft3v3UnitPlacements() throws Exception {
        Path map = withReplacedFiles(EMPTY_MAP, tmp.resolve("v3.w3m"), Map.of(
                "war3mapUnits.doo", "/wc3-3.0/war3mapUnits_v3_filled.doo"));
        MapMetadataService service = new MapMetadataService();
        service.loadMetadata(map.toFile()); // populates camera bounds

        assertTrue(service.loadExistingUnitPlacements(map.toFile()).isEmpty());
    }

    @Test
    void loadsCustomUnitsOfWarcraft3v3W3u() throws Exception {
        Path map = withReplacedFiles(EMPTY_MAP, tmp.resolve("v3.w3m"), Map.of(
                "war3map.w3u", "/wc3-3.0/war3map_v3_lumber_bounty.w3u"));

        assertFalse(new MapMetadataService().loadMapUnits(map.toFile()).isEmpty());
    }
}
