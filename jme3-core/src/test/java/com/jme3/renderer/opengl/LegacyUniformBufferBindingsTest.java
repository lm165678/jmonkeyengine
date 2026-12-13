package com.jme3.renderer.opengl;

import com.jme3.shader.Shader;
import com.jme3.shader.ShaderBufferBlock.BufferType;
import com.jme3.shader.bufferobject.BufferObject;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyUniformBufferBindingsTest {
    private static BufferObject buffer(int bytes, int binding) {
        BufferObject buffer = new BufferObject();
        buffer.setData(ByteBuffer.allocate(bytes));
        buffer.setBinding(binding);
        return buffer;
    }

    private static LegacyUniformBufferBindings capture(Shader shader) {
        return LegacyUniformBufferBindings.capture(shader, source -> LegacyBufferObjectSnapshot.capture(source, 4096));
    }

    @Test
    void freezesSourceStorageAndBinding() {
        Shader shader = new Shader();
        BufferObject source = buffer(32, 3);
        shader.getBufferBlock("m_A").setBufferObject(BufferType.UniformBufferObject, source);
        LegacyUniformBufferBindings frozen = capture(shader);
        source.setBinding(5);
        source.setData(ByteBuffer.allocate(16));
        shader.getBufferBlockMap().clear();
        assertEquals(1, frozen.entries().size());
        assertEquals("m_A", frozen.entries().get(0).name);
        assertEquals(3, frozen.entries().get(0).binding);
        assertEquals(32, frozen.entries().get(0).storage.byteSize());
        assertThrows(UnsupportedOperationException.class, () -> frozen.entries().clear());
    }

    @Test
    void requiresCoverageAndRevalidatesSizeAndBindingWithoutRepeatedQueries() {
        MockGL mock = new MockGL();
        LegacyUniformBufferBindings.Layout layout = new LegacyUniformBufferBindings.Layout(mock.gl, 5);
        assertThrows(IllegalArgumentException.class, () -> layout.validate(LegacyUniformBufferBindings.EMPTY));
        Shader shader = new Shader();
        BufferObject source = buffer(32, 0);
        shader.getBufferBlock("m_A").setBufferObject(BufferType.UniformBufferObject, source);
        layout.validate(capture(shader));
        int queries = mock.queries;
        layout.validate(capture(shader));
        source.setData(ByteBuffer.allocate(4));
        assertThrows(IllegalArgumentException.class, () -> layout.validate(capture(shader)));
        source.setData(ByteBuffer.allocate(32));
        source.setBinding(8);
        assertThrows(IllegalArgumentException.class, () -> layout.validate(capture(shader)));
        assertEquals(queries, mock.queries);
    }

    @Test
    void sharedBindingUsesFinalLegacyStorageEvenFromInactiveBlock() {
        MockGL mock = new MockGL();
        LegacyUniformBufferBindings.Layout layout = new LegacyUniformBufferBindings.Layout(mock.gl, 5);
        Shader shader = new Shader();
        shader.getBufferBlock("m_A").setBufferObject(BufferType.UniformBufferObject, buffer(32, 0));
        BufferObject last = buffer(4, 0);
        shader.getBufferBlock("m_Inactive").setBufferObject(BufferType.UniformBufferObject, last);
        assertThrows(IllegalArgumentException.class, () -> layout.validate(capture(shader)));
        last.setData(ByteBuffer.allocate(32));
        layout.validate(capture(shader));
    }

    @Test
    void rejectsUnknownStorageStateAndInvalidNativeLayout() {
        Shader shader = new Shader();
        shader.getBufferBlock("m_A").setBufferObject(BufferType.UniformBufferObject, buffer(16, -1));
        assertThrows(IllegalArgumentException.class, () -> capture(shader));
        shader.getBufferBlock("m_A").setBufferObject(BufferType.ShaderStorageBufferObject, buffer(16, 0));
        assertThrows(UnsupportedOperationException.class, () -> capture(shader));
        MockGL mock = new MockGL();
        mock.storageBlocks = 1;
        assertThrows(UnsupportedOperationException.class, () -> new LegacyUniformBufferBindings.Layout(mock.gl, 5));
        mock.storageBlocks = 0;
        mock.uniformBlocks = -1;
        assertThrows(IllegalArgumentException.class, () -> new LegacyUniformBufferBindings.Layout(mock.gl, 5));
        mock.uniformBlocks = 1;
        mock.minimum = -1;
        LegacyUniformBufferBindings.Layout layout = new LegacyUniformBufferBindings.Layout(mock.gl, 5);
        shader.getBufferBlock("m_A").setBufferObject(BufferType.UniformBufferObject, buffer(32, 0));
        assertThrows(IllegalStateException.class, () -> layout.validate(capture(shader)));
    }

    private static final class MockGL {
        int queries;
        int uniformBlocks = 1;
        int storageBlocks;
        int minimum = 16;
        final GL4 gl = (GL4) Proxy.newProxyInstance(GL4.class.getClassLoader(), new Class<?>[]{GL4.class},
                (proxy, method, args) -> {
                    queries++;
                    switch (method.getName()) {
                        case "glGetProgramInterface":
                            ((IntBuffer) args[3]).put(0, (Integer) args[1] == GL4.GL_UNIFORM_BLOCK ? uniformBlocks : storageBlocks);
                            return null;
                        case "glGetInteger":
                            assertEquals(GL3.GL_MAX_UNIFORM_BUFFER_BINDINGS, args[0]);
                            ((IntBuffer) args[1]).put(0, 8);
                            return null;
                        case "glGetProgramResourceIndex":
                            return "m_A".equals(args[2]) ? 0 : -1;
                        case "glGetProgramResource":
                            assertEquals(GL4.GL_BUFFER_DATA_SIZE, ((IntBuffer) args[3]).get(0));
                            ((IntBuffer) args[4]).put(0, minimum);
                            return null;
                        default:
                            throw new AssertionError(method.getName());
                    }
                });
    }
}
