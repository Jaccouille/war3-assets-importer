package com.hiveworkshop.war3assetsimporter.core.util;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class UnitIDGeneratorTest {

    @Test
    void generatesFourCharacterIds() {
        String id = UnitIDGenerator.generateNextId(new HashSet<>());
        assertTrue(id.matches("[a-z][0-9]{3}"), id);
    }

    @Test
    void neverReturnsAnExistingId() {
        Set<String> existing = new HashSet<>();
        for (int i = 0; i < 2000; i++) {
            String id = UnitIDGenerator.generateNextId(existing);
            assertTrue(existing.add(id), "duplicate id " + id);
        }
    }
}
