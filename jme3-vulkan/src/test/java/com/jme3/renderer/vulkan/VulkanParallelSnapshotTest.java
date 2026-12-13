/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Tests immutable v67 snapshots without widening their private native API. */
class VulkanParallelSnapshotTest {
    private static Object construct(Class<?> type, Class<?>[] types, Object... args) throws Exception {
        Constructor<?> constructor = type.getDeclaredConstructor(types);
        constructor.setAccessible(true);
        return constructor.newInstance(args);
    }

    private static Field field(Object target, String name) throws Exception {
        Field result = target.getClass().getDeclaredField(name);
        result.setAccessible(true);
        return result;
    }

    private static Object call(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = target.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(target, args);
    }

    @Test
    void snapshotsOwnIndependentCommandsUploadsAndGeneration() throws Exception {
        Class<?> batchType = Class.forName(VulkanParallelRecorder.class.getName() + "$Batch");
        Class<?> snapshotType = Class.forName(VulkanParallelRecorder.class.getName() + "$Snapshot");
        Object batch = construct(batchType, new Class<?>[0]);
        long[] words = (long[]) field(batch, "words").get(batch);
        words[0] = 7;
        words[1] = 11;
        field(batch, "size").setInt(batch, 11);
        ByteBuffer upload = ByteBuffer.allocateDirect(8);
        upload.putLong(0, 15);
        upload.position(5);
        field(batch, "uploads").set(batch, upload);
        field(batch, "uploadBytes").setInt(batch, 8);
        Object snapshot = construct(snapshotType, new Class<?>[]{batchType}, batch);
        try {
            assertEquals(true, call(snapshot, "matches", new Class<?>[]{batchType}, batch));
            assertEquals(5, upload.position());
            words[1]++;
            assertEquals(false, call(snapshot, "matches", new Class<?>[]{batchType}, batch));
            words[1]--;
            upload.putLong(0, 16);
            assertEquals(false, call(snapshot, "matches", new Class<?>[]{batchType}, batch));
            upload.putLong(0, 15);
            assertEquals(true, call(snapshot, "matches", new Class<?>[]{batchType}, batch));
            field(batch, "resourceGeneration").setLong(batch, 1);
            assertEquals(false, call(snapshot, "matches", new Class<?>[]{batchType}, batch));
            Object replacement = construct(snapshotType, new Class<?>[]{batchType}, batch);
            try {
                assertEquals(true, call(replacement, "matches", new Class<?>[]{batchType}, batch));
                assertNotSame(field(snapshot, "words").get(snapshot), field(replacement, "words").get(replacement));
                assertNotSame(field(snapshot, "uploads").get(snapshot), field(replacement, "uploads").get(replacement));
            } finally {
                call(replacement, "close", new Class<?>[0]);
            }
        } finally {
            call(snapshot, "close", new Class<?>[0]);
            field(batch, "uploads").set(batch, null);
            call(batch, "close", new Class<?>[0]);
        }
    }
}
