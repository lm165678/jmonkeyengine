/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.input.lwjgl;

import com.jme3.input.JoyInput;
import com.jme3.math.Vector2f;
import com.jme3.system.AppSettings;

/**
 * Internal native-window adapter shared by SDL input implementations. It does
 * not require an OpenGL context. Hosts dispatch events on their owning thread;
 * applications continue to use InputManager rather than implementing this SPI.
 */
public interface SdlInputHost {
    long getWindowHandle();
    int getWindowId();
    boolean isRenderable();
    AppSettings getSettings();
    JoyInput getJoyInput();
    Vector2f getMouseInputScale(Vector2f store);
}
