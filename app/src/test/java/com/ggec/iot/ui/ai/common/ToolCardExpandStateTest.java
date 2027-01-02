package com.ggec.iot.ui.ai.common;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Map;

public final class ToolCardExpandStateTest {

    @Test
    public void isolatesExpandStatePerAdapterInstanceWithNoCrossScreenLeakage() {
        ToolCardExpandState chatAdapterStore = new ToolCardExpandState();
        ToolCardExpandState subtitleAdapterStore = new ToolCardExpandState();

        String sharedCardKey = "tool_summary:t_1";
        assertFalse(chatAdapterStore.isExpanded(sharedCardKey));
        assertFalse(subtitleAdapterStore.isExpanded(sharedCardKey));

        assertTrue(chatAdapterStore.toggle(sharedCardKey));
        assertTrue(chatAdapterStore.isExpanded(sharedCardKey));
        assertFalse("Expanding a card in one adapter must never leak into another adapter",
                subtitleAdapterStore.isExpanded(sharedCardKey));

        subtitleAdapterStore.setExpanded(sharedCardKey, true);
        chatAdapterStore.clear();
        assertFalse(chatAdapterStore.isExpanded(sharedCardKey));
        assertTrue(subtitleAdapterStore.isExpanded(sharedCardKey));
    }

    @Test
    public void evictsLeastRecentlyUsedEntriesWhenCapacityExceeded() {
        ToolCardExpandState store = new ToolCardExpandState(2);
        store.setExpanded("k1", true);
        store.setExpanded("k2", true);
        assertTrue(store.isExpanded("k1")); // touches k1 so k2 becomes eldest
        store.setExpanded("k3", true);

        assertEquals(2, store.size());
        assertTrue(store.isExpanded("k1"));
        assertFalse("Eldest untouched entry should be evicted", store.isExpanded("k2"));
        assertTrue(store.isExpanded("k3"));
    }

    @Test
    public void toolStepCardViewHasNoProcessGlobalStaticMapCache() {
        for (Field field : AiToolStepCardView.class.getDeclaredFields()) {
            boolean isStatic = Modifier.isStatic(field.getModifiers());
            boolean isMap = Map.class.isAssignableFrom(field.getType())
                    || ToolCardExpandState.class.isAssignableFrom(field.getType());
            assertFalse("AiToolStepCardView must not hold static expand state cache: " + field.getName(),
                    isStatic && isMap);
        }
    }
}
