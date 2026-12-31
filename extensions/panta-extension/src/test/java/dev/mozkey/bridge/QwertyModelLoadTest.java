// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import java.lang.reflect.Field;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;

public class QwertyModelLoadTest {
    private static void available(String name, String fieldName) throws Exception {
        Class<?> cls = Class.forName("dev.mozkey.bridge." + name);
        Field field = cls.getDeclaredField(fieldName);
        field.setAccessible(true);
        assertNotNull(name, field.get(null));
    }

    @Test public void everyPackagedRankerLoadsAcrossChunkBoundaries() throws Exception {
        for (String name : new String[]{"Holder", "Wide", "Joint", "Reserve"})
            available("RomanRank$" + name, "MODEL");
        available("RomanRank$Missing", "NET");
        available("RomanRank$Drift", "NET");
        available("NumberRecovery$Scorer", "NET");
        available("GlideAlternatives$Holder", "NET");
        available("BriefPaths", "INDEX");
        available("BriefPaths$Network", "MODEL");
    }
}
