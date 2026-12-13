/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.ToLongFunction;
import java.util.function.Function;
import com.jme3.util.ChangeTracker;

/** Owner-thread source identity cache. Values must not strongly reference their source. */
final class VulkanDrawCache<S, R> implements AutoCloseable {
    static final class Group<R> {
        final ArrayList<R> records = new ArrayList<>();
        boolean active = true;
        Object firstBinding;
        Object secondBinding;
        private Object soleTarget;
        private java.util.IdentityHashMap<Object, ArrayList<R>> targets;

        java.util.List<R> recordsFor(Object target) {
            if (targets == null) {
                return soleTarget == target ? records : java.util.Collections.emptyList();
            }
            ArrayList<R> selected = targets.get(target);
            return selected == null ? java.util.Collections.emptyList() : selected;
        }

        /** Called only when selecting a different cached variant or capturing one. */
        void prefer(Object target, R record) {
            ArrayList<R> selected = targets == null ? records : targets.get(target);
            if (selected == null || selected.isEmpty() || selected.get(0) == record) {
                return;
            }
            int index = selected.indexOf(record);
            if (index > 0) {
                selected.remove(index);
                selected.add(0, record);
            }
        }

        private void index(R record, Object target) {
            if (records.isEmpty()) {
                soleTarget = target;
            } else if (targets == null && soleTarget != target) {
                targets = new java.util.IdentityHashMap<>(4);
                targets.put(soleTarget, new ArrayList<>(records));
            }
            if (targets != null) {
                targets.computeIfAbsent(target, ignored -> new ArrayList<>()).add(record);
            }
        }

        private void removeIndex(R record, Object target) {
            if (targets != null) {
                ArrayList<R> bucket = targets.get(target);
                bucket.remove(record);
                if (bucket.isEmpty()) {
                    targets.remove(target);
                }
            }
        }
    }

    private static final class Key<S, R> extends WeakReference<S> {
        final int hash;
        Group<R> group = new Group<>();
        final ArrayList<Group<R>> variants = new ArrayList<>();
        Key<S, R> previous;
        Key<S, R> next;
        int slot;
        ChangeTracker changes;
        Runnable invalidated;

        Key(S source, ReferenceQueue<S> queue) {
            super(source, queue);
            hash = System.identityHashCode(source);
        }
    }

    private final Key<S, R>[] table;
    private final ReferenceQueue<S> collected = new ReferenceQueue<>();
    private Key<S, R> oldest;
    private Key<S, R> newest;
    private int groups;
    private final Consumer<R> retire;
    private final ToLongFunction<R> weight;
    private final int maximumRecords;
    private final long maximumBytes;
    private final Function<S, ChangeTracker> sourceChanges;
    private final Function<S, Object> firstBinding;
    private final Function<S, Object> secondBinding;
    private final Function<R, Object> recordTarget;
    private int records;
    private long bytes;

    @SuppressWarnings("unchecked")
    VulkanDrawCache(int maximumRecords, long maximumBytes, ToLongFunction<R> weight, Consumer<R> retire) {
        this(maximumRecords, maximumBytes, weight, retire, null);
    }

    @SuppressWarnings("unchecked")
    VulkanDrawCache(int maximumRecords, long maximumBytes, ToLongFunction<R> weight, Consumer<R> retire,
            Function<S, ChangeTracker> sourceChanges) {
        this(maximumRecords, maximumBytes, weight, retire, sourceChanges, null, null);
    }

    @SuppressWarnings("unchecked")
    VulkanDrawCache(int maximumRecords, long maximumBytes, ToLongFunction<R> weight, Consumer<R> retire,
            Function<S, ChangeTracker> sourceChanges, Function<S, Object> firstBinding,
            Function<S, Object> secondBinding) {
        this(maximumRecords, maximumBytes, weight, retire, sourceChanges, firstBinding, secondBinding, null);
    }

    @SuppressWarnings("unchecked")
    VulkanDrawCache(int maximumRecords, long maximumBytes, ToLongFunction<R> weight, Consumer<R> retire,
            Function<S, ChangeTracker> sourceChanges, Function<S, Object> firstBinding,
            Function<S, Object> secondBinding, Function<R, Object> recordTarget) {
        if (maximumRecords < 1 || maximumRecords > 1 << 28 || maximumBytes < 1) {
            throw new IllegalArgumentException("Prepared draw budgets must be positive");
        }
        this.maximumRecords = maximumRecords;
        this.maximumBytes = maximumBytes;
        this.weight = weight;
        this.retire = retire;
        this.sourceChanges = sourceChanges;
        this.firstBinding = firstBinding;
        this.secondBinding = secondBinding;
        this.recordTarget = recordTarget;
        int capacity = 2;
        while (capacity < maximumRecords * 2) {
            capacity <<= 1;
        }
        table = (Key<S, R>[]) new Key<?, ?>[capacity];
    }

    Group<R> source(S source) {
        java.util.Objects.requireNonNull(source, "source");
        int mask = table.length - 1;
        int slot = System.identityHashCode(source) & mask;
        for (Key<S, R> key; (key = table[slot]) != null; slot = (slot + 1) & mask) {
            if (key.get() == source) {
                touch(key);
                return key.group;
            }
        }
        collect();
        while (groups >= maximumRecords) {
            evict(null);
        }
        Key<S, R> key = new Key<>(source, collected);
        slot = key.hash & mask;
        while (table[slot] != null) {
            slot = (slot + 1) & mask;
        }
        table[slot] = key;
        key.slot = slot;
        groups++;
        append(key);
        if (firstBinding != null) {
            key.group.firstBinding = firstBinding.apply(source);
            key.group.secondBinding = secondBinding.apply(source);
        }
        key.variants.add(key.group);
        if (sourceChanges != null) {
            // Select the binding variant only on publication. Stable lookup
            // reads the already selected group without comparing source fields.
            key.changes = sourceChanges.apply(source);
            key.invalidated = () -> sourceChanged(key);
            key.changes.addListener(key.invalidated);
        }
        return key.group;
    }

    private void sourceChanged(Key<S, R> key) {
        S source = key.get();
        if (firstBinding == null || source == null) {
            remove(key);
            return;
        }
        Object first = firstBinding.apply(source);
        Object second = secondBinding.apply(source);
        for (Group<R> variant : key.variants) {
            if (variant.firstBinding == first && variant.secondBinding == second) {
                key.group = variant;
                return;
            }
        }
        // Do not retain empty variants produced by edits before the next draw.
        key.variants.removeIf(variant -> {
            if (variant.records.isEmpty()) {
                variant.active = false;
                return true;
            }
            return false;
        });
        Group<R> variant = new Group<>();
        variant.firstBinding = first;
        variant.secondBinding = second;
        key.variants.add(variant);
        key.group = variant;
    }

    private void touch(Key<S, R> key) {
        if (key != newest) {
            unlink(key);
            append(key);
        }
    }

    private void append(Key<S, R> key) {
        key.previous = newest;
        key.next = null;
        if (newest == null) {
            oldest = key;
        } else {
            newest.next = key;
        }
        newest = key;
    }

    private void unlink(Key<S, R> key) {
        if (key.previous == null) {
            oldest = key.next;
        } else {
            key.previous.next = key.next;
        }
        if (key.next == null) {
            newest = key.previous;
        } else {
            key.next.previous = key.previous;
        }
        key.previous = null;
        key.next = null;
    }

    private void remove(Key<S, R> key) {
        if (!key.group.active) {
            return;
        }
        if (key.changes != null) {
            key.changes.removeListener(key.invalidated);
            key.changes = null;
            key.invalidated = null;
        }
        unlink(key);
        groups--;
        // Backshift the probe cluster. Tombstones would accumulate when sources
        // unload and would make steady-state lookup slower over a long session.
        int mask = table.length - 1;
        int hole = key.slot;
        int slot = (hole + 1) & mask;
        for (Key<S, R> moved; (moved = table[slot]) != null; slot = (slot + 1) & mask) {
            int home = moved.hash & mask;
            if (((slot - home) & mask) >= ((slot - hole) & mask)) {
                table[hole] = moved;
                moved.slot = hole;
                hole = slot;
            }
        }
        table[hole] = null;
        for (Group<R> variant : key.variants) {
            discard(variant);
        }
        key.variants.clear();
    }

    boolean add(Group<R> group, R record) {
        long charge = weight.applyAsLong(record);
        if (!group.active || charge < 0 || charge > maximumBytes) {
            return false;
        }
        while (records >= maximumRecords || charge > maximumBytes - bytes) {
            if (!evict(group)) {
                return false;
            }
        }
        group.index(record, recordTarget == null ? null : recordTarget.apply(record));
        group.records.add(record);
        records++;
        bytes += charge;
        return true;
    }

    private boolean evict(Group<R> protectedGroup) {
        for (Key<S, R> key = oldest; key != null; key = key.next) {
            if (!key.variants.contains(protectedGroup)) {
                remove(key);
                return true;
            }
        }
        return false;
    }

    void removeIf(Predicate<R> predicate) {
        for (Key<S, R> key = oldest; key != null; key = key.next) {
            for (Group<R> group : key.variants) {
                java.util.Iterator<R> iterator = group.records.iterator();
                while (iterator.hasNext()) {
                    R record = iterator.next();
                    if (predicate.test(record)) {
                        group.removeIndex(record, recordTarget == null ? null : recordTarget.apply(record));
                        iterator.remove();
                        records--;
                        bytes -= weight.applyAsLong(record);
                        retire.accept(record);
                    }
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    void collect() {
        for (Key<S, R> key; (key = (Key<S, R>) collected.poll()) != null;) {
            remove(key);
        }
    }

    /** Evict least-recent sources until external native-page ownership fits its budget. */
    void trim(java.util.function.LongSupplier externalBytes, long limit) {
        collect();
        while (externalBytes.getAsLong() > limit && evict(null)) {
            // Retirement drops cache ownership now; GPU storage retires separately.
        }
    }

    private void discard(Group<R> group) {
        group.active = false;
        for (R record : group.records) {
            records--;
            bytes -= weight.applyAsLong(record);
            retire.accept(record);
        }
        group.records.clear();
        if (group.targets != null) {
            group.targets.clear();
        }
    }

    int size() {
        return records;
    }

    @Override
    public void close() {
        while (oldest != null) {
            remove(oldest);
        }
    }
}
