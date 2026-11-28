/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.export.binary;

import com.jme3.export.InputCapsule;
import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.export.OutputCapsule;
import com.jme3.export.Savable;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Random;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

public class BinaryOutputCapsuleArrayEncodingTest {
    private static final int[] INTEGERS = {0, 1, 127, 128, 255, 256, 65535, 65536,
        16777215, 16777216, Integer.MAX_VALUE, Integer.MIN_VALUE, -3, -256, -65536, -2, -1};
    private static final int[] FLOAT_BITS = {0, 0x80000000, 0x3f800000, 0xbf800000,
        1, 0x80000001, 0x00800000, 0x7f7fffff, 0xff7fffff, 0x7f800000, 0xff800000,
        0x7fc00000, 0x7fc01234, 0xffc01234, 0x7f800001, 0xff800001};

    @Test
    public void integerArraysMatchScalarDeflateAtBoundariesAndChunkEdges() throws IOException {
        Random random = new Random(0x564a334f);
        for (int length : new int[]{0, 1, 2, 3, 17, 1637, 1638, 1639, 1640, 8191, 8192, 8193, 32771}) {
            int[] values = new int[length];
            for (int index = 0; index < length; index++) {
                values[index] = index % 3 == 0 ? random.nextInt() : INTEGERS[index % INTEGERS.length];
            }
            int[] before = values.clone();
            BinaryOutputCapsule legacy = capsule();
            legacyInts(legacy, values);
            BinaryOutputCapsule actual = capsule();
            actual.write(values);
            assertBytes(legacy, actual);
            assertArrayEquals(before, values);
        }
        BinaryOutputCapsule legacy = capsule();
        legacyInts(legacy, null);
        BinaryOutputCapsule actual = capsule();
        actual.write((int[]) null);
        assertBytes(legacy, actual);
    }

    @Test
    public void floatArraysMatchScalarBytesIncludingCanonicalNaNs() throws IOException {
        Random random = new Random(0x464c4f4154L);
        for (int length : new int[]{0, 1, 2, 3, 16, 2047, 2048, 2049, 8191, 8192, 8193, 32771}) {
            float[] values = new float[length];
            int[] before = new int[length];
            for (int index = 0; index < length; index++) {
                int bits = index % 3 == 0 ? random.nextInt() : FLOAT_BITS[index % FLOAT_BITS.length];
                values[index] = Float.intBitsToFloat(bits);
                before[index] = Float.floatToRawIntBits(values[index]);
            }
            BinaryOutputCapsule legacy = capsule();
            legacyFloats(legacy, values);
            BinaryOutputCapsule actual = capsule();
            actual.write(values);
            assertBytes(legacy, actual);
            for (int index = 0; index < length; index++) {
                assertEquals(before[index], Float.floatToRawIntBits(values[index]));
            }
        }
        BinaryOutputCapsule legacy = capsule();
        legacyFloats(legacy, null);
        BinaryOutputCapsule actual = capsule();
        actual.write((float[]) null);
        assertBytes(legacy, actual);
    }

    @Test
    public void mixedAndNestedArraysKeepScalarFraming() throws IOException {
        int[][] ints = {null, {}, {-1, -2, 0}, INTEGERS, new int[4097]};
        float[][] floats = {null, {}, specialFloats(), new float[4097]};
        BinaryOutputCapsule legacy = capsule();
        BinaryOutputCapsule actual = capsule();
        // Odd integer payload sizes exercise reuse before fixed-width floats.
        for (int count : new int[]{1, 3, 5, 17, 1639, 2049, 7}) {
            int[] integerValues = new int[count];
            float[] floatValues = new float[count];
            legacyInts(legacy, integerValues);
            legacyFloats(legacy, floatValues);
            actual.write(integerValues);
            actual.write(floatValues);
        }
        legacy.write(ints.length);
        for (int[] row : ints) {
            legacyInts(legacy, row);
        }
        legacy.write(floats.length);
        for (float[] row : floats) {
            legacyFloats(legacy, row);
        }
        actual.write(ints);
        actual.write(floats);
        legacy.write(BinaryOutputCapsule.NULL_OBJECT);
        legacy.write(BinaryOutputCapsule.NULL_OBJECT);
        actual.write((int[][]) null);
        actual.write((float[][]) null);
        assertBytes(legacy, actual);
    }

    @Test
    public void arraysRoundTripWithExistingImporter() throws IOException {
        ArraySavable source = new ArraySavable();
        source.integers = new int[][]{INTEGERS.clone(), null, {}, new int[8193]};
        source.floats = new float[][]{specialFloats(), null, {}, new float[8193]};
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        new BinaryExporter().save(source, output);
        ArraySavable copy = (ArraySavable) new BinaryImporter().load(new ByteArrayInputStream(output.toByteArray()));
        assertEquals(source.integers.length, copy.integers.length);
        assertEquals(source.floats.length, copy.floats.length);
        for (int row = 0; row < source.integers.length; row++) {
            assertArrayEquals(source.integers[row], copy.integers[row]);
            if (source.floats[row] == null) {
                assertNull(copy.floats[row]);
            } else {
                assertEquals(source.floats[row].length, copy.floats[row].length);
                for (int index = 0; index < source.floats[row].length; index++) {
                    assertEquals(Float.floatToIntBits(source.floats[row][index]),
                            Float.floatToRawIntBits(copy.floats[row][index]));
                }
            }
        }
    }

    private static BinaryOutputCapsule capsule() {
        return new BinaryOutputCapsule(new BinaryExporter(), new BinaryClassObject());
    }

    private static void legacyInts(BinaryOutputCapsule output, int[] values) throws IOException {
        if (values == null) {
            output.write(BinaryOutputCapsule.NULL_OBJECT);
            return;
        }
        output.write(values.length);
        for (int value : values) {
            output.write(value);
        }
    }

    private static void legacyFloats(BinaryOutputCapsule output, float[] values) throws IOException {
        if (values == null) {
            output.write(BinaryOutputCapsule.NULL_OBJECT);
            return;
        }
        output.write(values.length);
        for (float value : values) {
            output.write(value);
        }
    }

    private static void assertBytes(BinaryOutputCapsule legacy, BinaryOutputCapsule actual) {
        legacy.finish();
        actual.finish();
        assertArrayEquals(legacy.bytes, actual.bytes);
    }

    private static float[] specialFloats() {
        float[] values = new float[FLOAT_BITS.length];
        for (int index = 0; index < values.length; index++) {
            values[index] = Float.intBitsToFloat(FLOAT_BITS[index]);
        }
        return values;
    }

    public static final class ArraySavable implements Savable {
        private int[][] integers;
        private float[][] floats;

        @Override
        public void write(JmeExporter exporter) throws IOException {
            OutputCapsule capsule = exporter.getCapsule(this);
            capsule.write(integers, "integers", null);
            capsule.write(floats, "floats", null);
        }

        @Override
        public void read(JmeImporter importer) throws IOException {
            InputCapsule capsule = importer.getCapsule(this);
            integers = capsule.readIntArray2D("integers", null);
            floats = capsule.readFloatArray2D("floats", null);
        }
    }
}
