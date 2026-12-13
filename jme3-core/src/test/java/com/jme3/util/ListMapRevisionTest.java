/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.util;

import java.io.ObjectStreamClass;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class ListMapRevisionTest {
    @Test
    public void trackedBindingPublishesCurrentValueWithoutAnotherMapLookup() {
        ListMap<String, String> map = new ListMap<>();
        ListMap.InputBinding<String> binding = map.getInputBinding("key");
        assertSame(binding, map.getInputBinding("key"));
        assertSame(binding.getChanges(), map.getMappingChangeTracker("key"));
        assertFalse(binding.isPresent());
        java.util.List<String> observed = new java.util.ArrayList<>();
        binding.getChanges().addListener(() -> observed.add(binding.isPresent() + ":" + binding.getValue()));
        map.put("key", "first");
        map.put("key", null);
        map.remove("key");
        map.put("key", "last");
        map.clear();
        assertEquals(java.util.List.of("true:first", "true:null", "false:null", "true:last", "false:null"), observed);
        assertFalse(binding.isPresent());
        assertNull(binding.getValue());
        map.put("key", "restored");
        assertSame(binding, map.getInputBinding("key"));
        ListMap<String, String> clone = map.clone();
        assertNotSame(binding, clone.getInputBinding("key"));
        clone.put("key", "clone");
        assertEquals("restored", binding.getValue());
    }

    @Test
    public void trackedBindingReadsExistingEntriesAndPublishesValueEdits() {
        ListMap<String, StringBuilder> map = new ListMap<>();
        StringBuilder value = new StringBuilder("a");
        map.put("key", value);
        ListMap.InputBinding<StringBuilder> binding = map.getInputBinding("key");
        assertTrue(binding.isPresent());
        assertSame(value, binding.getValue());
        long before = binding.getChanges().getRevision();
        value.append("b");
        map.notifyValueChanged("key");
        assertTrue(binding.getChanges().getRevision() > before);
        assertEquals("ab", binding.getValue().toString());
        map.entrySet().iterator().next().setValue(new StringBuilder("escaped"));
        assertTrue(map.getContentRevision() < 0);
        assertEquals("escaped", map.get("key").toString());
    }

    @Test
    public void aggregateNotificationsIncludeViewEscapeAndCoalesceUntilConsumed() {
        ListMap<String, String> map = new ListMap<>();
        ChangeTracker changes = map.getInputChangeTracker();
        int[] callbacks = {0};
        changes.addListener(() -> callbacks[0]++);
        map.put("key", "first");
        map.put("key", "second");
        map.clear();
        assertEquals(1, callbacks[0]);
        changes.acknowledge();
        map.put("key", "second");
        assertEquals(2, callbacks[0]);
        changes.acknowledge();
        map.entrySet();
        assertEquals(3, callbacks[0]);
        assertTrue(map.getContentRevision() < 0);
        long revision = changes.getRevision();
        map.clone().put("key", "independent");
        assertEquals(revision, changes.getRevision());
    }

    @Test
    public void keyNotificationsIgnoreUnrelatedEditsButFollowReplacementRemovalAndClear() {
        ListMap<String, Object> map = new ListMap<>();
        Object color = new Object();
        map.put("Color", color);
        ChangeTracker tracked = map.getMappingChangeTracker("Color");
        int[] notifications = {0};
        Runnable listener = () -> notifications[0]++;
        tracked.addListener(listener);
        map.put("temporary", new Object());
        map.remove("temporary");
        map.put("Color", color);
        assertEquals(0, notifications[0]);
        map.put("Color", new Object());
        assertEquals(1, notifications[0]);
        map.remove("Color");
        assertEquals(2, notifications[0]);
        map.put("Color", null);
        assertEquals(3, notifications[0]);
        map.remove("Color");
        assertEquals(4, notifications[0]);
        assertEquals(0, map.size());
        map.put("Color", color);
        map.clear();
        assertEquals(6, notifications[0]);
        tracked.removeListener(listener);
        map.put("Color", color);
        assertEquals(6, notifications[0]);
    }

    @Test
    public void mappingSubscriptionsAreNotCopiedToClones() {
        ListMap<String, String> original = new ListMap<>();
        original.put("key", "old");
        ChangeTracker source = original.getMappingChangeTracker("key");
        long version = source.getRevision();
        ListMap<String, String> copy = original.clone();
        copy.put("key", "new");
        assertEquals(version, source.getRevision());
        assertEquals("old", original.get("key"));
    }

    @Test
    public void mapChangesInvalidateButReadingAndValueChangesDoNot() {
        ListMap<String, StringBuilder> map = new ListMap<>();
        StringBuilder value = new StringBuilder("first");
        map.put("key", value);
        long revision = map.getContentRevision();
        assertSame(value, map.get("key"));
        assertSame(value, map.getValue(0));
        map.forEach((key, current) -> assertSame(value, current));
        value.append("second");
        assertEquals(revision, map.getContentRevision());
        map.compute("key", (key, previous) -> new StringBuilder("new"));
        assertNotEquals(revision, map.getContentRevision());
        revision = map.getContentRevision();
        map.remove("key");
        assertNotEquals(revision, map.getContentRevision());
        map.put("key", value);
        revision = map.getContentRevision();
        map.clear();
        assertNotEquals(revision, map.getContentRevision());
    }

    @Test
    public void mutableViewsDisableRevisionReusePermanently() {
        verifyEscaped(map -> map.keySet().clear());
        verifyEscaped(map -> map.values().clear());
        verifyEscaped(map -> map.entrySet().iterator().next().setValue("changed"));
    }

    private void verifyEscaped(Consumer<ListMap<String, String>> mutate) {
        ListMap<String, String> map = new ListMap<>();
        map.put("key", "value");
        assertTrue(map.getContentRevision() >= 0);
        mutate.accept(map);
        assertTrue(map.getContentRevision() < 0);
        map.put("new", "value");
        assertTrue(map.getContentRevision() < 0);
    }

    @Test
    public void preservesExistingJavaSerializationIdentifier() {
        assertEquals(4696182688754237293L, ObjectStreamClass.lookup(ListMap.class).getSerialVersionUID());
    }

    @Test
    public void deserializedMapRequiresOrdinaryLookup() throws Exception {
        ListMap<String, String> original = new ListMap<>();
        java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
        try (java.io.ObjectOutputStream output = new java.io.ObjectOutputStream(data)) {
            output.writeObject(original);
        }
        try (java.io.ObjectInputStream input = new java.io.ObjectInputStream(
                new java.io.ByteArrayInputStream(data.toByteArray()))) {
            ListMap<?, ?> copy = (ListMap<?, ?>) input.readObject();
            assertTrue(copy.isEmpty());
            assertTrue(copy.getContentRevision() < 0);
        }
    }
}
