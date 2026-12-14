package com.jme3.vt;

import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Map;
import java.util.NavigableMap;

/**
 * Immutable virtual address ranges, captured after the stack layout is sealed.
 * Only the single feedback worker touches the dedup set. It never observes
 * renderer-owned residency, mutable terrain focus, or page-source handles.
 */
final class FeedbackDecoder {
    @FunctionalInterface
    interface Request {
        void accept(int page, PageCache.Asset asset, boolean repeated);
    }

    private final int pages;
    private final int[] bases;
    private final PageCache.Asset[][] layers;
    // Two four-phase miss cycles. Use only a priority hint: an invisible
    // slot may have been reassigned before this batch is consumed.
    private BitSet previous = new BitSet();
    private BitSet current = new BitSet();
    private int phase;
    private final PageLayout[] layouts;
    private final BitSet seen = new BitSet();
    private final int levels;

    FeedbackDecoder(int pages, NavigableMap<Integer, PageCache.Asset> assets,
            NavigableMap<Integer, PageCache.Asset[]> stacks) {
        this.pages = pages;
        bases = new int[assets.size() + stacks.size() + 1];
        layers = new PageCache.Asset[bases.length - 1][];
        layouts = new PageLayout[layers.length];
        int i = 0;
        int maximum = 1;
        for (PageCache.Asset asset : assets.values()) {
            bases[i] = asset.base;
            layers[i] = new PageCache.Asset[]{asset};
            layouts[i++] = asset.layout;
            maximum = Math.max(maximum, asset.layout.levels);
        }
        for (Map.Entry<Integer, PageCache.Asset[]> entry : stacks.entrySet()) {
            bases[i] = entry.getKey();
            layers[i] = entry.getValue().clone();
            layouts[i++] = entry.getValue()[0].layout;
        }
        bases[i] = pages;
        levels = maximum;
    }

    /** One bounded handoff. Writes to its contents precede volatile publication. */
    final class Batch implements Runnable {
        final ByteBuffer input;
        private final boolean packed;
        private final int[][] ids = new int[levels][];
        private final PageCache.Asset[][] owners = new PageCache.Asset[levels][];
        private final int[] counts = new int[levels];
        private int cursor;
        private int level;
        private int next;
        private Throwable error;
        volatile boolean complete;

        Batch(int bytes, boolean packed) {
            input = BufferUtils.createByteBuffer(bytes);
            this.packed = packed;
            for (int i = 0; i < levels; i++) {
                ids[i] = new int[32];
                owners[i] = new PageCache.Asset[32];
            }
        }

        @Override
        public void run() {
            try {
                if (phase == 4) {
                    BitSet expired = previous;
                    previous = current;
                    current = expired;
                    current.clear();
                    phase = 0;
                }
                phase++;
                seen.clear();
                Arrays.fill(counts, 0);
                cursor = 0;
                level = levels - 1;
                next = 0;
                for (int index = 0; index < input.capacity() / 4; index++) {
                    int bits = input.getInt(index * 4);
                    if (bits == 0) {
                        continue;
                    }
                    if (packed) {
                        while (bits != 0) {
                            expand(32 * index + Integer.numberOfTrailingZeros(bits));
                            bits &= bits - 1;
                        }
                    } else {
                        expand(index);
                    }
                }
            } catch (Throwable failure) {
                error = failure;
            } finally {
                complete = true;
            }
        }

        private void expand(int id) {
            if (id >= pages) {
                return;
            }
            // Both the raw flags and the bitset are visited in increasing order.
            while (bases[cursor + 1] <= id) {
                cursor++;
            }
            int local = id - bases[cursor];
            int mip = layouts[cursor].level(local);
            for (PageCache.Asset owner : layers[cursor]) {
                int page = owner.base + local;
                if (!seen.get(page)) {
                    seen.set(page);
                    if (counts[mip] == ids[mip].length) {
                        ids[mip] = Arrays.copyOf(ids[mip], counts[mip] * 2);
                        owners[mip] = Arrays.copyOf(owners[mip], ids[mip].length);
                    }
                    owners[mip][counts[mip]] = owner;
                    boolean repeated = previous.get(page) || current.get(page);
                    current.set(page);
                    ids[mip][counts[mip]++] = repeated ? ~page : page;
                }
            }
        }

        // Coarser requests restore coverage first. Leave unconsumed requests
        // in the slot if a camera jump exceeds the per-frame CPU budget.
        int drain(Request consumer, int budget) {
            if (error != null) {
                throw new IllegalStateException("VT feedback decoding failed", error);
            }
            while (level >= 0) {
                while (next < counts[level]) {
                    if (budget == 0) {
                        return 0;
                    }
                    int value = ids[level][next];
                    consumer.accept(value < 0 ? ~value : value, owners[level][next], value < 0);
                    next++;
                    budget--;
                }
                next = 0;
                level--;
            }
            complete = false;
            return budget;
        }
    }
}
