/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.material.plugins;

import com.jme3.shader.ShaderNodeVariable;
import com.jme3.util.blockparser.BlockLanguageParser;
import com.jme3.util.blockparser.Statement;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ShaderNodeVariableParsingTest {
    private Statement statement(String text) throws IOException {
        return BlockLanguageParser.parse(new ByteArrayInputStream(
                (text + "\n").getBytes(StandardCharsets.UTF_8))).get(0);
    }

    @Test
    void preservesSpacedDefaultExpression() throws IOException {
        ShaderNodeVariable variable = new ShaderNodeLoaderDelegate().readVariable(
                statement("vec4   ambientColor\t vec4(0.2, 0.2, 0.2, 1.0)"));
        assertEquals("vec4", variable.getType());
        assertEquals("ambientColor", variable.getName());
        assertEquals("vec4(0.2, 0.2, 0.2, 1.0)", variable.getDefaultValue());
    }

    @Test
    void retainsArrayDeclarationsAndRejectsDuplicateNames() throws IOException {
        ShaderNodeLoaderDelegate loader = new ShaderNodeLoaderDelegate();
        ShaderNodeVariable variable = loader.readVariable(statement("mat4 bones [32]"));
        assertEquals("bones", variable.getName());
        assertEquals("32", variable.getMultiplicity());
        assertNull(variable.getDefaultValue());
        assertThrows(MatParseException.class, () -> loader.readVariable(statement("mat4 bones[16]")));
    }

    @Test
    void reportsMissingNameAsParseError() {
        assertThrows(MatParseException.class,
                () -> new ShaderNodeLoaderDelegate().readVariable(statement("vec4")));
    }
}
