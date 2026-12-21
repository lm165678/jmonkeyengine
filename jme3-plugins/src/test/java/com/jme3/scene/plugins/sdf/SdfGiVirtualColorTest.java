package com.jme3.scene.plugins.sdf;

import com.jme3.scene.VertexBuffer;
import com.jme3.scene.mesh.IndexBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import org.junit.Test;
import static org.junit.Assert.*;

public class SdfGiVirtualColorTest {
    @Test
    public void streamedIndicesPreserveInlineRgbAndPhongSign() {
        ByteBuffer data = BufferUtils.createByteBuffer(8);
        data.putInt(0).putInt(-1).flip();
        Texture2D view = new Texture2D(new Image(Image.Format.RGBA8, 2, 1, data, ColorSpace.Linear));
        VertexBuffer uv = new VertexBuffer(VertexBuffer.Type.TexCoord);
        uv.setupData(VertexBuffer.Usage.Static, 2, VertexBuffer.Format.Float,
                BufferUtils.createFloatBuffer(0f, 0f, 0.75f, 0f));
        IndexBuffer indices = IndexBuffer.wrapIndexBuffer(BufferUtils.createIntBuffer(0, 0, 0, 1, 1, 1));
        SdfGiAlbedo inline = SdfGiAlbedo.create(view, uv);
        SdfGiAlbedo streamed = SdfGiAlbedo.create(view, uv);
        SdfGiAlbedo.VirtualColors table = new SdfGiAlbedo.VirtualColors();
        for (int tint : new int[]{0xffffff, 0x123456, 0xffffff}) {
            table.register(view, tint, streamed);
            ByteBuffer colors = BufferUtils.createByteBuffer(table.bytes());
            table.write(colors);
            for (int triangle = 0; triangle < 6; triangle += 3) {
                float tag = streamed.triangle(indices, triangle, tint);
                assertTrue(tag > 0xffffff);
                int rgb = inline.triangle(indices, triangle, tint);
                for (float signed : new float[]{tag, -1f - tag}) {
                    int texel = (int) ((Math.abs(signed) - 33554432f) * 0.25f);
                    assertEquals(rgb, colors.asIntBuffer().get(texel));
                }
            }
        }
        assertEquals(16, table.bytes());
    }
}
