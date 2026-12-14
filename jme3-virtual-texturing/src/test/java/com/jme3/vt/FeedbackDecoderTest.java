package com.jme3.vt;

import com.jme3.texture.Image;
import com.jme3.texture.image.ColorSpace;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FeedbackDecoderTest {
    private static PageSource source() {
        return new PageSource() {
            @Override
            public PageLayout layout() {
                return new PageLayout(256, 256, Image.Format.DXT1);
            }

            @Override
            public void read(int index, ByteBuffer destination) {
                fail("Decoding feedback must not touch disk");
            }
        };
    }

    @Test
    void packedAndRawHonorStackOverlapMipPriorityBudgetAndReuse() {
        PageCache cache = new PageCache(4, 1);
        try {
            PageCache.Asset a = cache.register(source(), ColorSpace.Linear);
            PageCache.Asset b = cache.register(source(), ColorSpace.Linear);
            int stack = cache.stack(List.of(a, b));
            FeedbackDecoder decoder = cache.decoder();
            for (boolean packed : new boolean[]{true, false}) {
                FeedbackDecoder.Batch batch = decoder.new Batch(packed ? 4 : 128, packed);
                for (int id : new int[]{0, stack, stack + 4, 31}) {
                    if (packed) {
                        batch.input.putInt(0, batch.input.getInt(0) | 1 << id);
                    } else {
                        batch.input.putInt(id * 4, 1);
                    }
                }
                List<Integer> actual = new ArrayList<>();
                batch.run();
                assertEquals(0, batch.drain(actual::add, 2));
                assertTrue(batch.complete);
                assertEquals(List.of(4, 9), actual);
                assertEquals(1, batch.drain(actual::add, 3));
                assertFalse(batch.complete);
                assertEquals(List.of(4, 9, 0, 5), actual);
                for (int i = 0; i < batch.input.capacity(); i += 4) {
                    batch.input.putInt(i, 0);
                }
                batch.run();
                assertEquals(2, batch.drain(actual::add, 2));
                assertEquals(4, actual.size());
            }
        } finally {
            cache.close(null);
        }
    }
}
