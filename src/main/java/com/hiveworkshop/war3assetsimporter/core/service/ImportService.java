package com.hiveworkshop.war3assetsimporter.core.service;

import com.hiveworkshop.war3assetsimporter.core.model.ImportOptions;
import com.hiveworkshop.war3assetsimporter.core.model.ImportResult;
import com.hiveworkshop.war3assetsimporter.core.util.CameraBounds;
import com.hiveworkshop.war3assetsimporter.core.util.UnitIDGenerator;
import com.hiveworkshop.war3assetsimporter.core.util.UnitPlacementGrid;
import com.hiveworkshop.war3assetsimporter.gui.NameFormatter;
import net.moonlightflower.wc3libs.bin.ObjMod;
import net.moonlightflower.wc3libs.bin.Wc3BinInputStream;
import net.moonlightflower.wc3libs.bin.Wc3BinOutputStream;
import net.moonlightflower.wc3libs.bin.app.DOO_UNITS;
import net.moonlightflower.wc3libs.bin.app.IMP;
import net.moonlightflower.wc3libs.bin.app.objMod.W3U;
import net.moonlightflower.wc3libs.dataTypes.app.Coords2DF;
import net.moonlightflower.wc3libs.dataTypes.app.Coords3DF;
import net.moonlightflower.wc3libs.dataTypes.app.War3Real;
import net.moonlightflower.wc3libs.dataTypes.app.War3String;
import net.moonlightflower.wc3libs.misc.MetaFieldId;
import net.moonlightflower.wc3libs.misc.ObjId;
import systems.crigges.jmpq3.JMpqEditor;
import systems.crigges.jmpq3.MPQOpenOption;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Core service that copies a Warcraft 3 map and inserts selected MDX/BLP assets into it.
 * This class contains no UI code and is shared by both the GUI and the CLI.
 *
 * <p>Responsibilities:
 * <ul>
 *   <li>Copy the source map to the caller-specified output file</li>
 *   <li>Open the copy with JMPQ3</li>
 *   <li>Insert BLP textures into the MPQ import table</li>
 *   <li>For MDX files: generate a unique unit ID, add a W3U entry, place a DOO_UNITS instance</li>
 *   <li>Write all modified structures back to the MPQ</li>
 * </ul>
 */
public class ImportService {

    private static final Logger LOG = Logger.getLogger(ImportService.class.getName());

    /** Maps alternate-animation sequence keyword → the value to write into the {@code uani} field. */
    private static final Map<String, String> ALTERNATE_ANIM_UANI = new LinkedHashMap<>();
    static {
        ALTERNATE_ANIM_UANI.put("Alternate",      "alternate");
        ALTERNATE_ANIM_UANI.put("Upgrade First",  "upgrade,first");
        ALTERNATE_ANIM_UANI.put("Upgrade Second", "upgrade,second");
        ALTERNATE_ANIM_UANI.put("Upgrade Third",  "upgrade,third");
    }

    // Markers used to bracket the generated JASS block so re-imports replace it in place
    private static final String JASS_SECTION_BEGIN = "// === War3AssetsImporter BEGIN ===";
    private static final String JASS_SECTION_END = "// === War3AssetsImporter END ===";
    private static final String JASS_FUNCTION_NAME = "CreateImportedAssetUnits";
    private static final String JASS_FUNCTION_CALL = "call " + JASS_FUNCTION_NAME + "()";
    private static final java.util.Set<String> TEXTURE_EXTENSIONS = new java.util.HashSet<>(
            java.util.Arrays.asList(".blp", ".dds", ".tga", ".png", ".jpg", ".jpeg", ".bmp", ".gif"));

    // -------------------------------------------------------------------------
    // Private implementation
    // -------------------------------------------------------------------------

    private static boolean isTextureFile(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot >= 0 && TEXTURE_EXTENSIONS.contains(filename.substring(dot).toLowerCase());
    }

    /**
     * Resolves the in-MPQ path for a file being imported.
     *
     * <ul>
     *   <li>BTN* textures  → {@code ReplaceableTextures\CommandButtons\<filename>}</li>
     *   <li>DISBTN* textures → {@code ReplaceableTextures\CommandButtonsDisabled\<filename>}</li>
     *   <li>Other textures  → flat namespace ({@code <filename>} only)</li>
     *   <li>Non-textures with flattenPaths → {@code <filename>} only</li>
     *   <li>Non-textures otherwise → {@code relativePath} (folder structure preserved)</li>
     * </ul>
     *
     * @param filename     file name only (e.g. {@code BTNMyUnit.blp})
     * @param relativePath relative path from the assets root (used for non-texture files);
     *                     may be {@code null} when only the icon path is needed
     * @param options      current import options
     */
    private static String resolveInsertedPath(String filename, String relativePath,
                                              ImportOptions options) {
        if (isTextureFile(filename)) {
            String lower = filename.toLowerCase();
            if (lower.startsWith("disbtn")) {
                return "ReplaceableTextures\\CommandButtonsDisabled\\" + filename;
            }
            if (lower.startsWith("btn")) {
                return "ReplaceableTextures\\CommandButtons\\" + filename;
            }
            return filename; // other textures: flat namespace
        }
        return (options.getFlattenPaths() || relativePath == null) ? filename : relativePath;
    }

    private static final String SCRIPT_PATH = "war3map.j";
    /** A unit-creation line written by an earlier import. */
    private static final Pattern CREATE_UNIT_LINE =
            Pattern.compile("(?m)^[ \\t]*set[ \\t]+u[ \\t]*=[ \\t]*BlzCreateUnitWithSkin\\(.*$");

    /**
     * Reads {@code war3map.j} from the MPQ, writes the {@value #JASS_FUNCTION_NAME} block
     * delimited by the section markers, ensures the function is called from {@code main}, and
     * writes the result back.
     *
     * <p>Units created by an earlier import are kept unless {@code keepExisting} is false: the
     * game creates units from this script, so dropping a line removes that unit from the game
     * even though it is still placed in war3mapUnits.doo and shown by the World Editor.
     */
    private static void updateWarcraft3Script(JMpqEditor mpq,
                                              List<UnitPlacement> placements,
                                              boolean keepExisting,
                                              Consumer<String> log) {
        if (!mpq.hasFile(SCRIPT_PATH)) {
            // Lua maps were already warned about (and placement skipped) in insertAssets
            if (!mpq.hasFile("war3map.lua")) {
                log.accept("Warning: no war3map.j found in map — cannot inject unit creation calls.");
            }
            return;
        }
        try {
            String script = new String(mpq.extractFileAsBytes(SCRIPT_PATH), StandardCharsets.UTF_8);
            script = injectUnitCreation(script, placements, keepExisting, log);

            mpq.deleteFile(SCRIPT_PATH);
            mpq.insertByteArray(SCRIPT_PATH, script.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ex) {
            LOG.log(Level.WARNING, "Failed to update " + SCRIPT_PATH, ex);
            log.accept("Warning: could not update " + SCRIPT_PATH + " — " + ex.getMessage());
        }
    }

    private static String injectUnitCreation(String script, List<UnitPlacement> placements,
                                             boolean keepExisting, Consumer<String> log) {
        // Find the section an earlier import wrote, if any
        int start = script.indexOf(JASS_SECTION_BEGIN);
        int stop = start == -1 ? -1 : script.indexOf(JASS_SECTION_END, start);
        List<String> lines = new ArrayList<>();
        if (stop != -1 && keepExisting) {
            Matcher existing = CREATE_UNIT_LINE.matcher(script.substring(start, stop));
            while (existing.find()) lines.add(existing.group().strip());
        }
        int kept = lines.size();
        for (UnitPlacement pl : placements) {
            String line = String.format(Locale.ROOT,
                    "set u = BlzCreateUnitWithSkin( p, '%s', %.3f, %.3f, %.3f, '%s' )",
                    pl.id(), pl.x(), pl.y(), pl.angle(), pl.id());
            if (!lines.contains(line)) lines.add(line);
        }
        String block = buildFunctionBlock(lines);

        // Replace the existing section or inject before `function main`
        if (stop != -1) {
            stop += JASS_SECTION_END.length();
            if (stop < script.length() && script.charAt(stop) == '\n') stop++;
            script = script.substring(0, start) + block + script.substring(stop);
        } else {
            // First import: find `function main` and insert just before it
            int mainIdx = script.indexOf("\nfunction main ");
            if (mainIdx == -1) mainIdx = script.indexOf("\nfunction main\t");
            if (mainIdx != -1) {
                script = script.substring(0, mainIdx + 1) + block + "\n" + script.substring(mainIdx + 1);
            } else {
                script = script + "\n" + block;
            }
        }
        log.accept("Updated " + SCRIPT_PATH + ": " + lines.size() + " imported unit(s) created at map start ("
                + kept + " from earlier imports).");

        // Ensure the function is called — after `call CreateAllUnits`, or before
        // `call InitBlizzard` in maps without pre-placed units (they have no CreateAllUnits)
        if (!script.contains(JASS_FUNCTION_CALL)) {
            int idx = script.indexOf("call CreateAllUnits");
            int initIdx = script.indexOf("call InitBlizzard");
            if (idx != -1) {
                int lineEnd = script.indexOf('\n', idx);
                if (lineEnd == -1) lineEnd = script.length() - 1;
                script = script.substring(0, lineEnd + 1)
                        + "    " + JASS_FUNCTION_CALL + "\n"
                        + script.substring(lineEnd + 1);
            } else if (initIdx != -1) {
                int lineStart = script.lastIndexOf('\n', initIdx) + 1;
                script = script.substring(0, lineStart)
                        + "    " + JASS_FUNCTION_CALL + "\n"
                        + script.substring(lineStart);
            } else {
                log.accept("Warning: neither 'call CreateAllUnits' nor 'call InitBlizzard' found in war3map.j — "
                        + "add '" + JASS_FUNCTION_CALL + "' to main manually.");
            }
        }
        return script;
    }

    /**
     * Copies every field defined on {@code template} onto {@code target}.
     *
     * <p>Called before the per-asset overrides (model, name, icon, scale) are applied, so those
     * take precedence over whatever the template carried.  Does nothing when the selected base
     * unit is a stock unit rather than a custom template.
     *
     * @param template the custom unit acting as a template, or {@code null} for a stock base
     * @param target   the newly created unit definition to populate
     */
    private static void copyTemplateFields(ObjMod.Obj template, ObjMod.Obj target) {
        if (template == null) return;
        for (MetaFieldId field : template.getFields()) {
            target.set(field, template.get(field));
        }
    }

    /**
     * Generates the unit-creation function block, wrapped in section markers.
     * Lines are built with {@link Locale#ROOT}: a decimal comma (e.g. a French system
     * locale) would make the script invalid.
     */
    private static String buildFunctionBlock(List<String> createUnitLines) {
        StringBuilder sb = new StringBuilder();
        sb.append(JASS_SECTION_BEGIN).append("\n");
        sb.append("function ").append(JASS_FUNCTION_NAME).append(" takes nothing returns nothing\n");
        if (!createUnitLines.isEmpty()) {
            sb.append("    local player p = Player(0)\n");
            sb.append("    local unit u\n");
            for (String line : createUnitLines) sb.append("    ").append(line).append("\n");
        }
        sb.append("endfunction\n");
        sb.append(JASS_SECTION_END).append("\n");
        return sb.toString();
    }

    /**
     * Runs a full import operation.
     *
     * @param mapFile          source .w3x file (will NOT be modified — a copy is made)
     * @param outputFile       destination file to write; created/overwritten by this call
     * @param selectedFiles    set of absolute paths to the assets to import
     * @param assetsRootFolder root of the assets folder (used to relativize paths)
     * @param options          user-selected import options
     * @param progressCallback receives log lines during processing; may be {@code null}
     * @param percentCallback  receives progress as an integer 0–100; may be {@code null}
     * @return result containing success flag and all log messages
     */
    public ImportResult process(
            File mapFile,
            File outputFile,
            Set<Path> selectedFiles,
            File assetsRootFolder,
            ImportOptions options,
            Consumer<String> progressCallback,
            Consumer<Integer> percentCallback
    ) {
        LOG.info("Import started: map=" + (mapFile != null ? mapFile.getName() : "null")
                + " output=" + (outputFile != null ? outputFile.getName() : "null")
                + " assets=" + (selectedFiles != null ? selectedFiles.size() : 0));
        List<String> logs = new ArrayList<>();
        Consumer<String> log = msg -> {
            logs.add(msg);
            if (progressCallback != null) progressCallback.accept(msg);
        };

        if (mapFile == null || selectedFiles == null || selectedFiles.isEmpty()) {
            log.accept("Nothing to process: no map file or no selected assets.");
            return ImportResult.failure(logs);
        }

        try {
            if (percentCallback != null) percentCallback.accept(0);

            // 1. Copy the source map to the requested output path
            Files.copy(mapFile.toPath(), outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            log.accept("Copied map to: " + outputFile.getAbsolutePath());
            if (percentCallback != null) percentCallback.accept(10);

            // 2. Open the copy and run insertion
            try (JMpqEditor mpqEditor = new JMpqEditor(outputFile, MPQOpenOption.FORCE_V0)) {
                log.accept("Opened map: " + outputFile.getName());
                insertAssets(mpqEditor, selectedFiles, assetsRootFolder, options, log, percentCallback);
            }

            log.accept("Processing complete.");
            if (percentCallback != null) percentCallback.accept(100);
            LOG.info("Import finished successfully: " + outputFile.getAbsolutePath());
            return ImportResult.success(logs);

        } catch (Exception ex) {
            LOG.log(Level.SEVERE, "Import failed", ex);
            log.accept("Error during processing: " + ex.getMessage());
            return ImportResult.failure(logs);
        }
    }

    private void insertAssets(
            JMpqEditor mpq,
            Set<Path> selectedFiles,
            File rootFolder,
            ImportOptions options,
            Consumer<String> log,
            Consumer<Integer> percentCallback
    ) throws Exception {
        LOG.fine("insertAssets: " + selectedFiles.size() + " file(s), createUnits=" + options.getCreateUnits()
                + " placeUnits=" + options.getPlaceUnits() + " baseUnit=" + options.getUnitOriginId());

        // Placed units only reach the game through war3map.j, which Lua maps do not have:
        // placing them would show units in the World Editor that never appear in game.
        boolean placeUnits = options.getPlaceUnits();
        if (placeUnits && !mpq.hasFile(SCRIPT_PATH) && mpq.hasFile("war3map.lua")) {
            log.accept("Warning: this map uses a Lua script, which is not supported. Units are not placed; "
                    + "their definitions are still created and can be placed in the World Editor.");
            placeUnits = false;
        }

        // ---- Load or create DOO_UNITS ----
        // If parsing unexpectedly fails we skip writing DOO_UNITS back so the existing
        // terrain units are left untouched in the output MPQ.
        DOO_UNITS dooUnits;
        boolean dooUnitsParseFailed = false;
        // Set for Warcraft III 3.0 maps: dooUnits then only collects the units to append
        PlacedUnitsV13 dooUnitsV13 = null;
        if (options.getClearUnits()) {
            dooUnits = new DOO_UNITS();
            if (mpq.hasFile(DOO_UNITS.GAME_PATH.getName())) {
                byte[] dooBytes = mpq.extractFileAsBytes(DOO_UNITS.GAME_PATH.getName());
                if (PlacedUnitsV13.isV13(dooBytes)) dooUnitsV13 = PlacedUnitsV13.emptyLike(dooBytes);
            }
            log.accept("Cleared existing units from map.");
        } else {
            if (mpq.hasFile(DOO_UNITS.GAME_PATH.getName())) {
                try {
                    byte[] dooBytes = mpq.extractFileAsBytes(DOO_UNITS.GAME_PATH.getName());
                    if (PlacedUnitsV13.isV13(dooBytes)) {
                        // wc3libs preserves 3.0 files as opaque bytes and cannot extend them
                        dooUnitsV13 = PlacedUnitsV13.parse(dooBytes);
                        dooUnits = new DOO_UNITS();
                        log.accept("Loaded existing units from map (" + dooUnitsV13.typeIds().size() + " units).");
                    } else {
                        dooUnits = new DOO_UNITS(new Wc3BinInputStream(new ByteArrayInputStream(dooBytes)));
                        log.accept("Loaded existing units from map (" + dooUnits.getObjs().size() + " units).");
                    }
                } catch (Exception dooEx) {
                    LOG.log(Level.WARNING, "Could not parse war3mapUnits.doo — existing terrain units will be preserved unchanged.", dooEx);
                    log.accept("Warning: could not read existing terrain units. Existing terrain units will NOT be overwritten.");
                    dooUnits = new DOO_UNITS(); // placeholder — will not be written back
                    dooUnitsParseFailed = true;
                }
            } else {
                dooUnits = new DOO_UNITS();
            }
        }

        // ---- Determine the war3mapUnits.doo record layout ----
        // wc3libs emits the Reforged skin-id field per object (only when it is non-null) and
        // detects it on read from a discriminator byte, so it can round-trip a file whose
        // records disagree.  The World Editor cannot: it reads every record with one fixed
        // layout and desyncs on the first record that carries an unexpected skin id, which
        // makes the whole map unopenable.  New objects therefore have to follow whatever the
        // objects already present in the map use.
        boolean useSkinIds = false;
        for (DOO_UNITS.Obj existing : dooUnits.getObjs()) {
            if (existing.getSkinId() != null) {
                useSkinIds = true;
                break;
            }
        }

        // ---- Editor ids ----
        // Every placed object needs its own editor id: the World Editor identifies units by it
        // and can drop units sharing one when it regenerates the map script (Test Map, Save).
        // Earlier versions of this tool wrote 0 for every unit; renumber such repeats, keeping
        // the first holder's id so the editor's own objects are unchanged.
        int nextEditorId = renumberDuplicateEditorIds(dooUnits, log);

        // ---- Load or create IMP ----
        IMP importFile;
        if (options.getClearAssets()) {
            importFile = new IMP();
            log.accept("Cleared existing import entries from map.");
        } else {
            if (mpq.hasFile(IMP.GAME_PATH)) {
                importFile = new IMP(new Wc3BinInputStream(
                        new ByteArrayInputStream(mpq.extractFileAsBytes(IMP.GAME_PATH))));
                log.accept("Loaded existing import entries from map (" + importFile.getObjs().size() + " entries).");
            } else {
                importFile = new IMP();
            }
        }

        Set<String> existingImpPaths = importFile.getObjs().stream()
                .map(IMP.Obj::getPath)
                .collect(Collectors.toCollection(HashSet::new));

        W3U w3u = mpq.hasFile("war3map.w3u")
                ? new W3U(new Wc3BinInputStream(new ByteArrayInputStream(mpq.extractFileAsBytes("war3map.w3u"))))
                : new W3U();

        Set<String> existingIds = w3u.getObjsList().stream()
                .map(W3U.Obj::getId)
                .map(ObjId::toString)
                .collect(Collectors.toSet());

        Set<String> existingModelPaths = w3u.getObjsList().stream()
                .map(obj -> {
                    try {
                        // Check if the field exists to avoid exceptions for non-unit objects
                        Object val = obj.get(MetaFieldId.valueOf("umdl"));
                        return val != null ? val.toString() : null;
                    } catch (Exception ignored) {
                        return null;
                    }
                })
                .filter(s -> s != null)
                .collect(Collectors.toCollection(HashSet::new));

        String baseUnitId = options.getUnitOriginId() != null ? options.getUnitOriginId() : "hfoo";

        // ---- Resolve the base unit as a template ----
        // The chosen base may itself be a custom unit already defined in the map (a "template"
        // unit carrying custom abilities, stats and so on).  war3map.w3u resolves an object's
        // base id against the stock object table only — it does not follow custom-to-custom
        // chains — so a custom base has to be flattened: derive the new unit from the template's
        // own stock ancestor and copy the template's fields onto it.
        ObjMod.Obj templateUnit = w3u.getObj(ObjId.valueOf(baseUnitId));
        String effectiveBaseId = baseUnitId;
        if (templateUnit != null) {
            effectiveBaseId = templateUnit.getBaseId().toString();
            log.accept("Using custom unit " + baseUnitId + " as template (stock ancestor: "
                    + effectiveBaseId + ", " + templateUnit.getFields().size() + " field(s) copied).");
        }

        Path baseFolderPath = rootFolder.toPath().toAbsolutePath().normalize();
        HashMap<String, File> insertedTextures = new HashMap<>();

        // Build a lookup from model base name (lowercase) -> full MPQ path of the BTN icon.
        // Icons are texture files whose name starts with "BTN"; the rest of the name (minus extension)
        // is matched against the MDX filename (minus extension).
        Map<String, String> iconByModelName = new HashMap<>();
        if (options.getAutoAssignIcon()) {
            for (Path p : selectedFiles) {
                String name = p.toFile().getName();
                if (name.toLowerCase().startsWith("btn") && isTextureFile(name)) {
                    int dot = name.lastIndexOf('.');
                    String key = name.substring(3, dot).toLowerCase();
                    // Store the full MPQ path so uico points to where the icon actually lives
                    iconByModelName.put(key, resolveInsertedPath(name, null, options));
                }
            }
        }

        // Prefer the user-drawn shape bounds (world coords + world spacing already computed).
        // Fall back to full camera bounds with the raw screen-pixel spacing when no shape was drawn.
        ImportOptions.PlacementBounds pb = options.getPlacementBounds();
        ImportOptions.PlacingOrder placingOrder = options.getPlacingOrder();
        UnitPlacementGrid placer;
        if (pb != null) {
            placer = new UnitPlacementGrid(pb.minX(), pb.maxX(), pb.minY(), pb.maxY(),
                    pb.spacingX(), pb.spacingY(), placingOrder);
            log.accept(String.format("Using drawn placement area: (%.0f,%.0f)→(%.0f,%.0f), spacing=(%.1f,%.1f), order=%s",
                    pb.minX(), pb.minY(), pb.maxX(), pb.maxY(), pb.spacingX(), pb.spacingY(), placingOrder));
        } else {
            Coords2DF topLeft = CameraBounds.getInstance().getTopLeft();
            Coords2DF bottomRight = CameraBounds.getInstance().getBottomRight();
            float spacingX = (float) options.getUnitSpacingX();
            float spacingY = (float) options.getUnitSpacingY();
            placer = (topLeft != null && bottomRight != null)
                    ? new UnitPlacementGrid(topLeft, bottomRight, spacingX, spacingY, placingOrder)
                    : null;
            log.accept("No placement shape drawn — falling back to camera bounds.");
        }

        int total = selectedFiles.size();
        int[] done = {0};
        List<UnitPlacement> jassUnitPlacements = new ArrayList<>();

        for (Path absolutePath : selectedFiles) {
            File f = absolutePath.toFile();
            Path filePath = baseFolderPath.relativize(absolutePath.toAbsolutePath().normalize());
            log.accept("Processing file: " + filePath);
            done[0]++;
            if (percentCallback != null) {
                // Files occupy 10%→100% of the total progress range
                int pct = 10 + (int) (90.0 * done[0] / total);
                percentCallback.accept(Math.min(pct, 99)); // 100 is reserved for full success
            }

            String insertedFilePath = resolveInsertedPath(f.getName(), filePath.toString(), options);

            if (insertedTextures.containsKey(f.getName())) {
                log.accept("Skipping already inserted texture: " + filePath);
                continue;
            }

            if (!existingImpPaths.contains(insertedFilePath)) {
                IMP.Obj importObj = new IMP.Obj();
                importObj.setPath(insertedFilePath);
                importObj.setStdFlag(IMP.StdFlag.CUSTOM);
                importFile.addObj(importObj);
                existingImpPaths.add(insertedFilePath);
            } else {
                log.accept("Import entry already exists, skipping IMP: " + insertedFilePath);
            }

            mpq.deleteFile(insertedFilePath);
            mpq.insertFile(insertedFilePath, f, false);
            insertedTextures.put(f.getName(), f);

            // MDX files get a unit definition and a placed instance.
            // Portrait files (_Portrait.mdx) are skipped — they have no in-game unit.
            boolean isPortrait = f.getName().toLowerCase().endsWith("_portrait.mdx");
            if (f.getName().toLowerCase().endsWith(".mdx") && !isPortrait && options.getCreateUnits()) {
                String modelPath = options.getFlattenPaths() ? f.getName() : filePath.toString();
                if (existingModelPaths.contains(modelPath)) {
                    log.accept("Unit already defined for model: " + modelPath + ", skipping.");
                } else {
                    // Resolve display name once — shared by base and all alternate unit definitions
                    String unitName;
                    if (options.getAutoNameUnits()) {
                        String baseFilename = f.getName().replaceAll("(?i)\\.mdx$", "");
                        unitName = NameFormatter.format(baseFilename, options.getNameFormat());
                        log.accept("Formatted unit name: " + baseFilename + " -> " + unitName);
                    } else {
                        unitName = f.getName().replaceAll("(?i)\\.mdx$", "");
                    }

                    String modelBaseName = f.getName().replaceAll("(?i)\\.mdx$", "").toLowerCase();
                    String iconFilename = iconByModelName.get(modelBaseName);

                    // ---- Base unit definition ----
                    String idString = UnitIDGenerator.generateNextId(existingIds);
                    existingIds.add(idString);
                    ObjId newId = ObjId.valueOf(idString);
                    log.accept("Adding unit with ID: " + newId);

                    ObjMod.Obj unitObj = w3u.addObj(newId, ObjId.valueOf(effectiveBaseId));
                    copyTemplateFields(templateUnit, unitObj);
                    unitObj.set(MetaFieldId.valueOf("usca"), new War3Real((float) options.getUnitScaling()));
                    unitObj.set(MetaFieldId.valueOf("umdl"), new War3String(modelPath));
                    unitObj.set(MetaFieldId.valueOf("unam"), new War3String(unitName));
                    if (iconFilename != null) {
                        unitObj.set(MetaFieldId.valueOf("uico"), new War3String(iconFilename));
                        log.accept("Assigned icon: " + iconFilename);
                    }

                    existingModelPaths.add(modelPath);

                    if (placeUnits && placer != null) {
                        Coords2DF coords = placer.nextPosition();
                        if (coords != null) {
                            float cx = coords.getX().getVal();
                            float cy = coords.getY().getVal();
                            if (!dooUnitsParseFailed) {
                                addPlacedUnit(dooUnits, newId, useSkinIds, cx, cy,
                                        (float) Math.toRadians(options.getUnitAngle()), nextEditorId++);
                            }
                            jassUnitPlacements.add(new UnitPlacement(idString, cx, cy, options.getUnitAngle()));
                            log.accept("Placed unit at: " + cx + ", " + cy);
                        }
                    }

                    // ---- Alternate-animation unit definitions ----
                    // Scan the MDX file for alternate/upgrade animation sequences and create
                    // one additional unit definition per detected keyword, with uani set.
                    List<String> alternateAnims = options.getCreateAlternateUnits()
                            ? MdxAnimationScanner.scan(f) : List.of();
                    for (String keyword : alternateAnims) {
                        String uaniValue = ALTERNATE_ANIM_UANI.get(keyword);
                        if (uaniValue == null) continue;

                        String altIdString = UnitIDGenerator.generateNextId(existingIds);
                        existingIds.add(altIdString);
                        ObjId altId = ObjId.valueOf(altIdString);
                        log.accept("Adding alternate unit [" + keyword + "] with ID: " + altId);

                        ObjMod.Obj altObj = w3u.addObj(altId, ObjId.valueOf(effectiveBaseId));
                        copyTemplateFields(templateUnit, altObj);
                        altObj.set(MetaFieldId.valueOf("usca"), new War3Real((float) options.getUnitScaling()));
                        altObj.set(MetaFieldId.valueOf("umdl"), new War3String(modelPath));
                        altObj.set(MetaFieldId.valueOf("unam"), new War3String(unitName + " " + keyword));
                        altObj.set(MetaFieldId.valueOf("uani"), new War3String(uaniValue));
                        if (iconFilename != null) {
                            altObj.set(MetaFieldId.valueOf("uico"), new War3String(iconFilename));
                        }

                        if (placeUnits && placer != null) {
                            Coords2DF coords = placer.nextPosition();
                            if (coords != null) {
                                float cx = coords.getX().getVal();
                                float cy = coords.getY().getVal();
                                if (!dooUnitsParseFailed) {
                                    addPlacedUnit(dooUnits, altId, useSkinIds, cx, cy,
                                            (float) Math.toRadians(options.getUnitAngle()), nextEditorId++);
                                }
                                jassUnitPlacements.add(new UnitPlacement(altIdString, cx, cy, options.getUnitAngle()));
                                log.accept("Placed alternate unit [" + keyword + "] at: " + cx + ", " + cy);
                            }
                        }
                    }
                }
            }
        }

        // Update war3map.j with BlzCreateUnitWithSkin calls when units are placed;
        // clearUnits drops the units earlier imports created.
        if ((options.getCreateUnits() && placeUnits) || options.getClearUnits()) {
            updateWarcraft3Script(mpq, jassUnitPlacements, !options.getClearUnits(), log);
        }

        // Write all modified structures back to MPQ
        mpq.deleteFile(IMP.GAME_PATH);
        mpq.deleteFile("war3map.w3u");

        mpq.insertByteArray("war3map.w3u", serializeW3u(w3u));
        mpq.insertByteArray(IMP.GAME_PATH, serializeImp(importFile));

        // Only rewrite DOO_UNITS if we successfully read (or intentionally cleared) it.
        // If parsing failed, leave the existing binary untouched so the map's terrain units are preserved.
        if (!dooUnitsParseFailed) {
            mpq.deleteFile(DOO_UNITS.GAME_PATH.getName());
            mpq.insertByteArray(DOO_UNITS.GAME_PATH.getName(),
                    dooUnitsV13 != null ? dooUnitsV13.append(dooUnits.getObjs()) : serializeDooUnits(dooUnits));
        } else {
            LOG.fine("Skipping war3mapUnits.doo rewrite — preserving original binary in MPQ.");
            log.accept("Skipped war3mapUnits.doo rewrite — original terrain units preserved in output map.");
        }
    }

    /**
     * Adds a placed unit with the values the World Editor writes for one placed by hand:
     * flags 2, the owner's colour (-1), no waygate (-1) and a unique editor id.
     */
    private static void addPlacedUnit(DOO_UNITS dooUnits, ObjId typeId, boolean useSkinIds,
                                      float x, float y, float angleRad, int editorId) {
        DOO_UNITS.Obj obj = dooUnits.addObj();
        obj.setTypeId(typeId);
        if (useSkinIds) obj.setSkinId(typeId);
        obj.setPos(new Coords3DF(x, y, 0));
        obj.setAngle(angleRad);
        obj.setScale(new Coords3DF(1F, 1F, 1F));
        obj.setFlags(2);
        obj.setLifePerc(-1);
        obj.setManaPerc(-1);
        obj.setCustomColor(-1);
        obj.setWaygateTargetRectIndex(-1);
        obj.setEditorId(editorId);
    }

    /**
     * Gives every placed object whose editor id repeats an earlier one a fresh id.
     *
     * @return the next free editor id
     */
    static int renumberDuplicateEditorIds(DOO_UNITS dooUnits, Consumer<String> log) {
        int max = -1;
        for (DOO_UNITS.Obj obj : dooUnits.getObjs()) max = Math.max(max, obj.getEditorId());
        Set<Integer> seen = new HashSet<>();
        int renumbered = 0;
        for (DOO_UNITS.Obj obj : dooUnits.getObjs()) {
            if (!seen.add(obj.getEditorId())) {
                obj.setEditorId(++max);
                seen.add(max);
                renumbered++;
            }
        }
        if (renumbered > 0) {
            log.accept("Fixed " + renumbered + " placed unit(s) sharing an editor id (written by an earlier "
                    + "version of this tool); the World Editor could drop them from the game.");
        }
        return max + 1;
    }

    private byte[] serializeW3u(W3U obj) throws Exception {
        LOG.fine("Serializing W3U (" + obj.getObjsList().size() + " custom unit(s))");
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (Wc3BinOutputStream out = new Wc3BinOutputStream(baos)) {
            obj.write(out);
        }
        return baos.toByteArray();
    }

    // -------------------------------------------------------------------------
    // war3map.j injection
    // -------------------------------------------------------------------------

    private byte[] serializeImp(IMP obj) throws Exception {
        LOG.fine("Serializing IMP (" + obj.getObjs().size() + " import entry/entries)");
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (Wc3BinOutputStream out = new Wc3BinOutputStream(baos)) {
            obj.write(out);
        }
        return baos.toByteArray();
    }

    private byte[] serializeDooUnits(DOO_UNITS obj) throws Exception {
        LOG.fine("Serializing DOO_UNITS (" + obj.getObjs().size() + " placed unit(s))");
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (Wc3BinOutputStream out = new Wc3BinOutputStream(baos)) {
            obj.write(out);
        }
        return baos.toByteArray();
    }

    private record UnitPlacement(String id, float x, float y, float angle) {
    }
}
