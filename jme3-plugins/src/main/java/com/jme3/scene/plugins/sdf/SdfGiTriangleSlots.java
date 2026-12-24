package com.jme3.scene.plugins.sdf;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/**
 * Page-local free spans in one logical triangle address space. Live addresses
 * never move. Adjacent holes coalesce, but no span crosses a buffer binding.
 */
final class SdfGiTriangleSlots {
    static final class Span {
        final int page;
        final int offset;
        final int length;

        Span(int page, int offset, int length) {
            this.page = page;
            this.offset = offset;
            this.length = length;
        }
    }

    private final int pageSize;
    private final TreeMap<Long, Integer> holes = new TreeMap<>();
    private long end;

    SdfGiTriangleSlots(int pageSize, long used) {
        if (pageSize < 1 || used < 0) {
            throw new IllegalArgumentException();
        }
        this.pageSize = pageSize;
        end = used;
    }

    long end() {
        return end;
    }

    // A simultaneous addition may have claimed some or all of this interval.
    // Clear only the remainder so the scatter dispatch has disjoint writes.
    void eraseUnused(Span span, SdfGiTriangleInputs edits) {
        long start = (long) span.page * pageSize + span.offset;
        long limit = start + span.length;
        var hole = holes.lowerEntry(limit);
        if (hole != null) {
            long from = Math.max(start, hole.getKey());
            long to = Math.min(limit, hole.getKey() + hole.getValue());
            if (from < to) {
                edits.erase((int) (from % pageSize), (int) (to - from));
            }
        }
    }

    List<Span> spans(long address, int count) {
        List<Span> result = new ArrayList<>();
        while (count > 0) {
            int offset = (int) (address % pageSize);
            int length = Math.min(pageSize - offset, count);
            result.add(new Span((int) (address / pageSize), offset, length));
            address += length;
            count -= length;
        }
        return result;
    }

    void release(Span span) {
        long first = (long) span.page * pageSize + span.offset;
        long limit = first + span.length;
        var left = holes.floorEntry(first);
        var right = holes.ceilingEntry(first);
        if (span.length <= 0 || span.offset < 0 || span.offset + span.length > pageSize
                || first < 0 || limit > end || left != null && left.getKey() + left.getValue() > first
                || right != null && right.getKey() < limit) {
            throw new IllegalArgumentException("Invalid or already released triangle range");
        }
        if (span.offset != 0 && left != null && left.getKey() + left.getValue() == first) {
            first = left.getKey();
            holes.remove(first);
        }
        if (limit % pageSize != 0 && right != null && right.getKey() == limit) {
            limit += right.getValue();
            holes.remove(right.getKey());
        }
        holes.put(first, (int) (limit - first));
    }

    List<Span> allocate(int count) {
        List<Span> result = new ArrayList<>();
        while (count > 0 && !holes.isEmpty()) {
            var hole = holes.pollFirstEntry();
            long first = hole.getKey();
            int length = Math.min(count, hole.getValue());
            result.add(new Span((int) (first / pageSize), (int) (first % pageSize), length));
            if (length < hole.getValue()) {
                holes.put(first + length, hole.getValue() - length);
            }
            count -= length;
        }
        if (count > 0) {
            result.addAll(spans(end, count));
            end += count;
        }
        return result;
    }
}
