package com.hiveworkshop.war3assetsimporter.core.service;

import com.hiveworkshop.war3assetsimporter.core.model.ImportOptions;
import com.hiveworkshop.war3assetsimporter.core.model.ImportResult;
import net.moonlightflower.wc3libs.bin.ObjMod;
import net.moonlightflower.wc3libs.bin.app.DOO_UNITS;
import net.moonlightflower.wc3libs.bin.app.IMP;
import net.moonlightflower.wc3libs.dataTypes.app.Coords3DF;
import net.moonlightflower.wc3libs.misc.MetaFieldId;
import net.moonlightflower.wc3libs.misc.ObjId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.hiveworkshop.war3assetsimporter.core.service.MapTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end tests of {@link ImportService}: import real sample assets into a copy of a map,
 * then re-open the output and check what was written.
 */
class ImportServiceTest {

    private static final Path MODEL_FOLDER = MODEL_DIR.resolve("American additional units")
            .resolve("Amercian SMG (Thompson)");
    private static final Path MODEL = MODEL_FOLDER.resolve("AmericanSMG2.mdx");
    private static final Path TEXTURE = MODEL_FOLDER.resolve("InfantryAmerican.blp");

    /** 3.0-format map data from wc3libs' fixtures; see src/test/resources/wc3-3.0/README.md. */
    private static final Map<String, String> V3_FILES = new LinkedHashMap<>();
    static {
        V3_FILES.put("war3map.w3i", "/wc3-3.0/war3map_v3_filled.w3i");
        V3_FILES.put("war3map.wts", "/wc3-3.0/war3map_v3_filled.wts");
        V3_FILES.put("war3mapUnits.doo", "/wc3-3.0/war3mapUnits_v3_filled.doo");
        V3_FILES.put("war3map.w3u", "/wc3-3.0/war3map_v3_lumber_bounty.w3u");
        V3_FILES.put("war3map.imp", "/wc3-3.0/war3map_v3_filled.imp");
    }

    @TempDir
    Path tmp;

    static Stream<Path> sampleMaps() {
        return Stream.of(EMPTY_MAP, ONE_UNIT_MAP);
    }

    private static ImportOptions placingOptions() {
        return new ImportOptions(true, true, false, false, 1.0, 270, 64, 64, "hfoo",
                false, "Space Separated", false, false, ImportOptions.PlacingOrder.ROWS,
                new ImportOptions.PlacementBounds(-512, -512, 512, 512, 128, 128), false);
    }

    private ImportResult runImport(Path map, Path output, ImportOptions options) {
        Set<Path> selected = new HashSet<>(List.of(MODEL.toAbsolutePath(), TEXTURE.toAbsolutePath()));
        return new ImportService().process(map.toFile(), output.toFile(), selected,
                MODEL_FOLDER.toAbsolutePath().toFile(), options, null, null);
    }

    private Path v3Map() throws Exception {
        return withReplacedFiles(EMPTY_MAP, tmp.resolve("v3-source.w3m"), V3_FILES);
    }

    @ParameterizedTest
    @MethodSource("sampleMaps")
    void importsModelTextureUnitAndPlacement(Path map) throws Exception {
        MapContents before = read(map);
        Path output = tmp.resolve("out.w3m");

        ImportResult result = runImport(map, output, placingOptions());

        assertTrue(result.success(), () -> String.join("\n", result.logs()));
        assertImported(before, read(output));
    }

    @Test
    void importsIntoMapWithWarcraft3v3Formats() throws Exception {
        Path map = v3Map();
        MapContents before = read(map);
        assertTrue(before.dooUnits().isOpaque(), "wc3libs reads 3.0 war3mapUnits.doo as opaque bytes");
        Path output = tmp.resolve("out.w3m");

        ImportResult result = runImport(map, output, placingOptions());

        assertTrue(result.success(), () -> String.join("\n", result.logs()));
        assertFalse(result.logs().stream().anyMatch(l -> l.startsWith("Warning")),
                () -> String.join("\n", result.logs()));
        MapContents after = read(output);
        assertImported(before, after);
        byte[] old = before.dooUnits().getOpaqueData();
        byte[] now = after.dooUnits().getOpaqueData();
        assertEquals(old.length + 115, now.length);
        assertArrayEquals(Arrays.copyOfRange(old, 16, old.length),
                Arrays.copyOfRange(now, 16, old.length), "existing records must be untouched");
    }

    @ParameterizedTest
    @CsvSource({"9,115,war3mapUnits_v3_filled.doo,hpea", "11,131,war3mapUnits_v3.doo,Hblm"})
    void v13RecordMatchesWhatTheWorldEditorWrites(int sub, int size, String file, String type) throws Exception {
        byte[] data = resource("/wc3-3.0/" + file);
        List<String> types = PlacedUnitsV13.parse(data).typeIds();
        int start = 16 + types.indexOf(type) * size;
        byte[] expected = Arrays.copyOfRange(data, start, start + size);
        ByteBuffer rec = ByteBuffer.wrap(expected).order(ByteOrder.LITTLE_ENDIAN);
        DOO_UNITS.Obj obj = new DOO_UNITS().addObj();
        obj.setTypeId(ObjId.valueOf(type));
        obj.setPos(new Coords3DF(rec.getFloat(8), rec.getFloat(12), rec.getFloat(16)));
        obj.setAngle(rec.getFloat(20));
        obj.setLifePerc(-1);
        obj.setManaPerc(-1);
        // Same record as the editor's, apart from the editor id (an empty file starts at 0)
        rec.putInt(size - 16, 0);

        byte[] written = PlacedUnitsV13.emptyLike(data).append(List.of(obj));

        assertEquals(sub, written[8]);
        assertArrayEquals(expected, Arrays.copyOfRange(written, 16, written.length));
        byte[] appended = PlacedUnitsV13.parse(data).append(List.of(obj));
        assertEquals(types.size() + 1, PlacedUnitsV13.parse(appended).typeIds().size());
    }

    @Test
    void createsUnitsInMapsWithoutCreateAllUnits() throws Exception {
        Path map = withReplacedFiles(EMPTY_MAP, tmp.resolve("nounits.w3m"),
                Map.of("war3map.j", "/scripts/no-units.j"));
        Path output = tmp.resolve("out.w3m");

        ImportResult result = runImport(map, output, placingOptions());

        assertFalse(result.logs().stream().anyMatch(l -> l.startsWith("Warning")),
                () -> String.join("\n", result.logs()));
        String script = read(output).script();
        assertTrue(script.contains("\n    call CreateImportedAssetUnits()\n    call InitBlizzard("), script);
    }

    @Test
    void clearUnitsKeepsThe3v0FileVersion() throws Exception {
        Path output = tmp.resolve("out.w3m");
        assertTrue(runImport(v3Map(), output, new ImportOptions(false, false, true, false, "hfoo")).success());
        assertTrue(PlacedUnitsV13.parse(read(output).dooUnits().getOpaqueData()).typeIds().isEmpty());
    }

    @Test
    void luaMapsGetUnitDefinitionsButNoPlacements() throws Exception {
        Map<String, String> lua = new LinkedHashMap<>();
        lua.put("war3map.j", null);
        lua.put("war3map.lua", "/scripts/war3map.lua");
        Path map = withReplacedFiles(EMPTY_MAP, tmp.resolve("lua.w3m"), lua);
        MapContents before = read(map);
        Path output = tmp.resolve("out.w3m");

        ImportResult result = runImport(map, output, placingOptions());

        assertTrue(result.success(), () -> String.join("\n", result.logs()));
        assertTrue(result.logs().stream().anyMatch(l -> l.contains("uses a Lua script")),
                () -> String.join("\n", result.logs()));
        MapContents after = read(output);
        assertFalse(after.fileNames().contains("war3map.j"), "a Lua map must not get a JASS script");
        assertEquals(before.script(), after.script(), "the Lua script must not be modified");
        assertImported(before, after);
    }

    @Test
    void reimportKeepsUnitsCreatedByEarlierImports() throws Exception {
        Path otherFolder = MODEL_DIR.resolve("American additional units").resolve("Amercian SMG (M3 Grease gun)");
        Path first = tmp.resolve("first.w3m");
        Path second = tmp.resolve("second.w3m");
        assertTrue(runImport(EMPTY_MAP, first, placingOptions()).success());
        List<String> firstIds = placedTypes(read(first).dooUnits());

        ImportResult result = new ImportService().process(first.toFile(), second.toFile(),
                Set.of(otherFolder.resolve("AmericanSMG3.mdx").toAbsolutePath()),
                otherFolder.toAbsolutePath().toFile(), placingOptions(), null, null);

        assertTrue(result.success(), () -> String.join("\n", result.logs()));
        String script = read(second).script();
        List<String> placed = placedTypes(read(second).dooUnits());
        assertEquals(firstIds.size() + 1, placed.size());
        for (String id : placed) {
            if (id.equals("sloc")) continue;
            assertEquals(1, count(script, "BlzCreateUnitWithSkin( p, '" + id + "'"),
                    "every placed unit must be created exactly once in game: " + id);
        }

        // Clearing units drops them from the script too
        Path cleared = tmp.resolve("cleared.w3m");
        assertTrue(runImport(second, cleared, new ImportOptions(false, false, true, false, "hfoo")).success());
        assertFalse(read(cleared).script().contains("BlzCreateUnitWithSkin( p, 'x"));
    }

    @Test
    void repeatedEditorIdsAreRenumberedKeepingTheFirstHolder() {
        DOO_UNITS doo = new DOO_UNITS();
        int[] ids = {0, 1, 0, 0, 3};
        for (int id : ids) {
            DOO_UNITS.Obj o = doo.addObj();
            o.setTypeId(ObjId.valueOf("hfoo"));
            o.setEditorId(id);
        }
        List<String> logs = new java.util.ArrayList<>();

        int next = ImportService.renumberDuplicateEditorIds(doo, logs::add);

        List<Integer> after = doo.getObjs().stream().map(DOO_UNITS.Obj::getEditorId).toList();
        assertEquals(List.of(0, 1, 4, 5, 3), after);
        assertEquals(6, next);
        assertTrue(logs.stream().anyMatch(l -> l.startsWith("Fixed 2 placed unit(s)")), logs::toString);
    }

    @Test
    void scriptNumbersIgnoreTheSystemLocale() throws Exception {
        java.util.Locale original = java.util.Locale.getDefault();
        java.util.Locale.setDefault(java.util.Locale.FRANCE);
        try {
            Path output = tmp.resolve("out.w3m");
            assertTrue(runImport(EMPTY_MAP, output, placingOptions()).success());
            String script = read(output).script();
            String call = script.lines().filter(l -> l.contains("BlzCreateUnitWithSkin( p,")).findFirst().orElseThrow();
            assertTrue(call.matches(".*'[a-z]\\d{3}', -?\\d+\\.\\d{3}, -?\\d+\\.\\d{3}, -?\\d+\\.\\d{3}, '[a-z]\\d{3}' \\)"),
                    "decimal points expected, got: " + call);
        } finally {
            java.util.Locale.setDefault(original);
        }
    }

    @Test
    void reimportingTheSameModelDoesNotDuplicateTheUnit() throws Exception {
        Path first = tmp.resolve("first.w3m");
        Path second = tmp.resolve("second.w3m");
        assertTrue(runImport(EMPTY_MAP, first, placingOptions()).success());
        MapContents afterFirst = read(first);

        assertTrue(runImport(first, second, placingOptions()).success());
        MapContents afterSecond = read(second);

        assertEquals(afterFirst.w3u().getObjsList().size(), afterSecond.w3u().getObjsList().size());
        assertEquals(afterFirst.imp().getObjs().size(), afterSecond.imp().getObjs().size());
        assertEquals(1, count(afterSecond.script(), "// === War3AssetsImporter BEGIN ==="),
                "JASS block should be replaced, not added");
    }

    @Test
    void clearUnitsRemovesPlacedUnits() throws Exception {
        assertFalse(read(ONE_UNIT_MAP).dooUnits().getObjs().isEmpty());
        Path output = tmp.resolve("out.w3m");
        ImportOptions clear = new ImportOptions(false, false, true, false, "hfoo");

        assertTrue(runImport(ONE_UNIT_MAP, output, clear).success());

        assertTrue(read(output).dooUnits().getObjs().isEmpty());
    }

    @Test
    void sourceMapIsNotModified() throws Exception {
        Path source = tmp.resolve("source.w3m");
        Files.copy(ONE_UNIT_MAP, source);
        byte[] original = Files.readAllBytes(source);

        assertTrue(runImport(source, tmp.resolve("out.w3m"), placingOptions()).success());

        assertArrayEquals(original, Files.readAllBytes(source));
    }

    @Test
    void reportsFailureWhenNothingIsSelected() {
        ImportResult result = new ImportService().process(EMPTY_MAP.toFile(), tmp.resolve("o.w3m").toFile(),
                Set.of(), MODEL_FOLDER.toFile(), placingOptions(), null, null);
        assertFalse(result.success());
    }

    // -------------------------------------------------------------------------

    static void assertImported(MapContents before, MapContents after) {
        // Nothing already in the archive may be lost when JMPQ3 rebuilds it
        Set<String> afterNames = after.fileNames().stream().map(String::toLowerCase).collect(Collectors.toSet());
        List<String> lost = before.fileNames().stream()
                .filter(n -> !afterNames.contains(n.toLowerCase())).toList();
        assertTrue(lost.isEmpty(), () -> "archive members lost: " + lost);

        // Files were inserted and registered in the import table
        assertTrue(afterNames.contains("americansmg2.mdx"), "model should be in the archive");
        assertTrue(afterNames.contains("infantryamerican.blp"), "texture should be in the archive");
        Set<String> impPaths = after.imp().getObjs().stream().map(IMP.Obj::getPath).collect(Collectors.toSet());
        assertTrue(impPaths.containsAll(Set.of("AmericanSMG2.mdx", "InfantryAmerican.blp")), impPaths::toString);
        if (before.imp() != null) {
            Set<String> beforePaths = before.imp().getObjs().stream().map(IMP.Obj::getPath).collect(Collectors.toSet());
            assertTrue(impPaths.containsAll(beforePaths), "existing import entries must be kept");
        }

        // Exactly one new unit, derived from hfoo, pointing at the model
        Set<String> beforeIds = before.w3u() == null ? Set.of()
                : before.w3u().getObjsList().stream().map(o -> o.getId().toString()).collect(Collectors.toSet());
        List<? extends ObjMod.Obj> added = after.w3u().getObjsList().stream()
                .filter(o -> !beforeIds.contains(o.getId().toString())).toList();
        assertEquals(1, added.size(), "one unit definition should be added");
        ObjMod.Obj unit = added.get(0);
        assertEquals(ObjId.valueOf("hfoo"), unit.getBaseId());
        assertEquals("AmericanSMG2.mdx", String.valueOf(unit.get(MetaFieldId.valueOf("umdl"))));
        assertEquals(beforeIds.size() + 1, after.w3u().getObjsList().size(),
                "existing unit definitions must be kept");

        // One new placed instance of that unit, existing placements kept. Lua maps get none:
        // units placed there would never appear in game.
        List<String> placedBefore = placedTypes(before.dooUnits());
        List<String> placedAfter = placedTypes(after.dooUnits());
        if (!after.fileNames().contains("war3map.j") && after.fileNames().contains("war3map.lua")) {
            assertEquals(placedBefore, placedAfter, "units must not be placed in a Lua map");
            return;
        }
        assertEquals(placedBefore.size() + 1, placedAfter.size());
        assertEquals(placedBefore, placedAfter.subList(0, placedBefore.size()));
        assertEquals(unit.getId().toString(), placedAfter.get(placedAfter.size() - 1));
        if (before.dooUnits() != null && !before.dooUnits().isOpaque()) {
            assertEquals(before.dooUnits().getSubVersion(), after.dooUnits().getSubVersion(),
                    "war3mapUnits.doo subversion must be preserved");
        }
        if (!after.dooUnits().isOpaque()) {
            List<DOO_UNITS.Obj> objs = after.dooUnits().getObjs();
            assertEquals(objs.size(), objs.stream().map(DOO_UNITS.Obj::getEditorId).distinct().count(),
                    "every placed object needs its own editor id");
            DOO_UNITS.Obj newest = objs.get(objs.size() - 1);
            assertEquals(2, newest.getFlags(), "flags as the World Editor writes them");
            assertEquals(-1, newest.getCustomColor(), "owner's colour");
            assertEquals(-1, newest.getWaygateTargetRectIndex(), "no waygate");
        }

        // A JASS script creates the unit (Lua maps are left alone)
        if (after.fileNames().contains("war3map.j")) {
            assertTrue(after.script().contains("BlzCreateUnitWithSkin( p, '" + unit.getId() + "'"),
                    "map script should create the unit");
        }
    }

    private static List<String> placedTypes(DOO_UNITS doo) {
        if (doo == null) return List.of();
        if (doo.isOpaque()) return PlacedUnitsV13.parse(doo.getOpaqueData()).typeIds();
        return doo.getObjs().stream().map(o -> o.getTypeId().toString()).toList();
    }

    private static int count(String haystack, String needle) {
        int n = 0;
        for (int i = haystack.indexOf(needle); i >= 0; i = haystack.indexOf(needle, i + 1)) n++;
        return n;
    }
}
