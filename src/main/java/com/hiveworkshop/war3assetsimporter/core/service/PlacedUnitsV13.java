package com.hiveworkshop.war3assetsimporter.core.service;

import net.moonlightflower.wc3libs.bin.app.DOO_UNITS;
import net.moonlightflower.wc3libs.misc.ObjId;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Appends units to a Warcraft III 3.0 (version 13) {@code war3mapUnits.doo}, which wc3libs
 * only preserves as opaque bytes.
 *
 * <p>Existing records are walked to validate the file and find the highest editor id, but
 * their bytes are copied through unchanged. Compared with version 8, every record has a skin
 * id followed by a dword (-1) before the flags, and after the editor id two dwords (0) and a
 * counted list of nine-dword blocks.
 */
final class PlacedUnitsV13 {

    static final int VERSION = 13;
    private static final int HEADER_SIZE = 16;

    private final byte[] original;
    private final int subVersion;
    private final int count;
    private final List<String> typeIds = new ArrayList<>();
    private int maxEditorId = -1;

    private PlacedUnitsV13(byte[] data) {
        original = data;
        ByteBuffer in = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if (!isV13(data)) throw new IllegalArgumentException("not a version 13 war3mapUnits.doo");
        in.position(8);
        subVersion = in.getInt();
        if (subVersion != 9 && subVersion != 11) {
            throw new IllegalArgumentException("unsupported subversion " + subVersion);
        }
        count = in.getInt();
        for (int i = 0; i < count; i++) readRecord(in);
        if (in.hasRemaining()) throw new IllegalArgumentException(in.remaining() + " unexpected trailing byte(s)");
    }

    static boolean isV13(byte[] data) {
        return data.length >= HEADER_SIZE
                && new String(data, 0, 4, StandardCharsets.ISO_8859_1).equals("W3do")
                && ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getInt(4) == VERSION;
    }

    /** @throws RuntimeException if the data does not match the known layout exactly */
    static PlacedUnitsV13 parse(byte[] data) {
        return new PlacedUnitsV13(data);
    }

    /** An empty file with the same version and subversion as {@code data}. */
    static PlacedUnitsV13 emptyLike(byte[] data) {
        byte[] header = Arrays.copyOf(data, HEADER_SIZE);
        ByteBuffer.wrap(header).putInt(12, 0);
        return new PlacedUnitsV13(header);
    }

    /** Type ids of the existing records, in file order. */
    List<String> typeIds() {
        return typeIds;
    }

    private void readRecord(ByteBuffer in) {
        byte[] id = new byte[4];
        in.get(id);
        typeIds.add(new String(id, StandardCharsets.ISO_8859_1));
        skip(in, 4 + 12 + 4 + 12 + 4 + 4);       // variation, position, angle, scale, skin id, pre-flags
        skip(in, 1 + 4 + 2 + 8);                 // flags, player, unknown, hp/mana
        if (subVersion >= 11) skip(in, 4);       // item table
        int itemSets = readCount(in);
        for (int i = 0; i < itemSets; i++) skip(in, 8L * readCount(in));
        skip(in, 4 + 4 + 4);                     // gold, target acquisition, hero level
        if (subVersion >= 11) skip(in, 12);      // hero attributes
        skip(in, 8L * readCount(in));            // inventory
        skip(in, 12L * readCount(in));           // abilities
        int randomType = in.getInt();
        switch (randomType) {
            case 0 -> skip(in, 4);
            case 1 -> skip(in, 8);
            case 2 -> skip(in, 8L * readCount(in));
            default -> throw new IllegalArgumentException("unknown random type " + randomType);
        }
        skip(in, 4 + 4);                         // color, waygate
        maxEditorId = Math.max(maxEditorId, in.getInt());
        skip(in, 8);
        skip(in, 36L * readCount(in));
    }

    private static int readCount(ByteBuffer in) {
        int n = in.getInt();
        if (n < 0) throw new IllegalArgumentException("negative count");
        return n;
    }

    private static void skip(ByteBuffer in, long bytes) {
        if (bytes > in.remaining()) throw new IllegalArgumentException("record runs past the end of the file");
        in.position(in.position() + (int) bytes);
    }

    /** The file's bytes with {@code added} appended as plain units. */
    byte[] append(List<DOO_UNITS.Obj> added) {
        int recordSize = subVersion >= 11 ? 131 : 115;
        ByteBuffer out = ByteBuffer.allocate(original.length + added.size() * recordSize)
                .order(ByteOrder.LITTLE_ENDIAN);
        out.put(original).putInt(12, count + added.size());
        int editorId = maxEditorId;
        for (DOO_UNITS.Obj obj : added) {
            ObjId skin = obj.getSkinId() != null ? obj.getSkinId() : obj.getTypeId();
            putId(out, obj.getTypeId());
            out.putInt(obj.getVariation());
            out.putFloat(obj.getPos().getX().getVal()).putFloat(obj.getPos().getY().getVal())
                    .putFloat(obj.getPos().getZ().getVal());
            out.putFloat(obj.getAngle());
            out.putFloat(1F).putFloat(1F).putFloat(1F);
            putId(out, skin);
            out.putInt(-1);
            out.put((byte) 2);                   // flags the World Editor writes for ordinary units
            out.putInt(obj.getOwnerIndex());
            out.putShort((short) 0);
            out.putInt(obj.getLifePerc()).putInt(obj.getManaPerc());
            if (subVersion >= 11) out.putInt(-1); // no item table
            out.putInt(0);                       // no item sets
            out.putInt(12500);                   // gold: the editor's default
            out.putFloat(-1F);                   // normal target acquisition
            out.putInt(1);                       // hero level
            if (subVersion >= 11) out.putInt(0).putInt(0).putInt(0);
            out.putInt(0).putInt(0);             // inventory, abilities
            out.putInt(0).putInt(1);             // not random
            out.putInt(-1).putInt(-1);           // color, waygate
            out.putInt(++editorId);
            out.putInt(0).putInt(0).putInt(0);
        }
        return out.array();
    }

    private static void putId(ByteBuffer out, ObjId id) {
        out.put(Arrays.copyOf(id.toString().getBytes(StandardCharsets.ISO_8859_1), 4));
    }
}
