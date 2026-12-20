/*
 * Copyright (c) 2017-2021 jMonkeyEngine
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
package com.jme3.app;

import com.jme3.app.state.BaseAppState;
import com.jme3.font.BitmapFont;
import com.jme3.font.BitmapText;
import com.jme3.font.LineWrapMode;
import com.jme3.font.Rectangle;
import com.jme3.input.*;
import com.jme3.input.controls.*;
import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.math.*;
import com.jme3.profile.AppStep;
import com.jme3.scene.*;
import com.jme3.scene.shape.Quad;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.*;

/**
 * Created by Nehon on 25/01/2017.
 * FrameGraph passes appear automatically below their viewport while enabled.
 * The right-aligned panel uses up to 640 pixels. Long names stay on one
 * line so both timing columns remain readable. Hovering with a visible cursor
 * highlights the entire row without changing the selection or its totals.
 * 第一步：在 simpleInitApp 中 stateManager.attach(new DetailedProfilerState())。
 * 第二步：按 F6 切换面板；展开 FrameGraph/Passes 查看各 Pass 的 CPU/GPU 时间。
 * 第三步：鼠标悬停在名称或耗时上可高亮整行，移出列表取消高亮。滚轮浏览，点击名称折叠子树。
 * 第四步：上报 {@link com.jme3.profile.AppProfiler#metric} 后，点击列表顶部的指标组名可折叠该组。
 * Metrics show the latest sample at each refresh. They have no timing
 * checkboxes and never contribute to CPU, GPU or selection totals.
 * CPU values measure render-thread submission; GPU queries are asynchronous and
 * require GpuTimerQuery support. Profiling adds overhead; disable for benchmarks.
 */
public class DetailedProfilerState extends BaseAppState {

    private static final int MAX_PANEL_WIDTH = 640;
    private static final int MIN_LABEL_WIDTH = 56;
    private static final int PADDING = 10;
    private static final int LINE_HEIGHT = 12;
    private static final int HEADER_HEIGHT = 100;
    private static final float REFRESH_TIME = 1.0f;
    private static final String TOGGLE_KEY = "Toggle_Detailed_Profiler";
    private static final String CLICK_KEY = "Click_Detailed_Profiler";
    private static final String INSIGNIFICANT = "Hide insignificant stat";
    private static final String SCROLL_UP = "DetailedProfiler_ScrollUp";
    private static final String SCROLL_DOWN = "DetailedProfiler_ScrollDown";
    private int scrollRows;
    private int viewWidth;
    private int viewHeight;
    private int panelWidth;
    private int headerHeight = HEADER_HEIGHT;
    private int visibleRows;
    private final AnalogListener scrollListener = (name, value, tpf) -> {
        if (!isEnabled() || this.rootLine == null) {
            return;
        }
        Vector2f cursor = getApplication().getInputManager().getCursorPosition();
        if (cursor.x < this.ui.getLocalTranslation().x || cursor.y > viewHeight - headerHeight) {
            return;
        }
        scrollRows = Math.max(0, Math.min(Math.max(0, this.height - visibleRows),
                scrollRows + (SCROLL_DOWN.equals(name) ? 3 : -3)));
        layout();
    };
    private final DetailedProfiler prof = new DetailedProfiler();

    private float time = 0;
    private BitmapFont font;
    private BitmapFont bigFont;
    private final Node ui = new Node("Stats ui");
    private final Map<String, StatLineView> lines = new HashMap<>();
    private final List<MetricRow> metricRows = new ArrayList<>();
    private final Set<String> collapsedGroups = new HashSet<>();
    private double totalTimeCpu;
    private double totalTimeGpu;
    private float gpuColumnWidth;
    private Geometry darkenStats;
    private Geometry rowHighlight;
    // One slot per visible row. Metric rows have no timings to brighten.
    private final List<StatLineView> visibleTimings = new ArrayList<>();
    private StatLineView hoveredTiming;

    private BitmapText frameLabel;
    private BitmapText cpuLabel;
    private BitmapText gpuLabel;
    private BitmapText frameTimeValue;
    private BitmapText frameCpuTimeValue;
    private BitmapText frameGpuTimeValue;
    private BitmapText hideInsignificantField;

    private BitmapText selectedField;
    private double selectedValueCpu = 0;
    private double selectedValueGpu = 0;
    private boolean hideInsignificant = false;

    private StatLineView rootLine;
    private int height = 0;
    private final DecimalFormat df = new DecimalFormat("##0.00", new DecimalFormatSymbols(Locale.US));

    private final ColorRGBA dimmedWhite = ColorRGBA.White.mult(0.7f);
    private final ColorRGBA dimmedGreen = ColorRGBA.Green.mult(0.7f);
    private final ColorRGBA dimmedOrange = ColorRGBA.Orange.mult(0.7f);
    private final ColorRGBA dimmedRed = ColorRGBA.Red.mult(0.7f);

    private final ProfilerInputListener inputListener = new ProfilerInputListener();

    public DetailedProfilerState() {

    }

    @Override
    protected void initialize(Application app) {
        Material mat = new Material(app.getAssetManager(), "Common/MatDefs/Misc/Unshaded.j3md");
        mat.setColor("Color", new ColorRGBA(0, 0, 0, 0.5f));
        mat.getAdditionalRenderState().setBlendMode(RenderState.BlendMode.Alpha);
        darkenStats = new Geometry("StatsDarken", new Quad(1, 1));
        darkenStats.setMaterial(mat);

        ui.attachChild(darkenStats);
        Material highlight = mat.clone();
        highlight.setColor("Color", new ColorRGBA(0.025f, 0.20f, 0.52f, 0.82f));
        rowHighlight = new Geometry("ProfilerRowHighlight", new Quad(1, LINE_HEIGHT));
        rowHighlight.setMaterial(highlight);
        rowHighlight.setCullHint(Spatial.CullHint.Always);
        ui.attachChild(rowHighlight);

        font = app.getAssetManager().loadFont("Interface/Fonts/Console.j3o");
        bigFont = app.getAssetManager().loadFont("Interface/Fonts/Default.j3o");
        gpuColumnWidth = font.getLineWidth("000.00ms") + PADDING;
        prof.setRenderer(app.getRenderer());
        rootLine = new StatLineView("Frame");
        rootLine.attachTo(ui);

        frameLabel = new BitmapText(bigFont);
        frameLabel.setText("Total Frame Time: ");
        ui.attachChild(frameLabel);

        cpuLabel = new BitmapText(bigFont);
        cpuLabel.setText("CPU");
        ui.attachChild(cpuLabel);

        gpuLabel = new BitmapText(bigFont);
        gpuLabel.setText("GPU");
        ui.attachChild(gpuLabel);

        frameTimeValue = new BitmapText(bigFont);
        frameCpuTimeValue = new BitmapText(bigFont);
        frameGpuTimeValue = new BitmapText(bigFont);

        selectedField = new BitmapText(font);
        selectedField.setColor(ColorRGBA.Yellow);


        ui.attachChild(frameTimeValue);
        ui.attachChild(frameCpuTimeValue);
        ui.attachChild(frameGpuTimeValue);
        ui.attachChild(selectedField);

        hideInsignificantField = new BitmapText(font);
        hideInsignificantField.setText("O " + INSIGNIFICANT);
        hideInsignificantField.setLocalTranslation(PADDING, -PADDING - 75, 0);
        ui.attachChild(hideInsignificantField);
        resizePanel();

        final InputManager inputManager = app.getInputManager();
        if (inputManager != null) {
            inputManager.addMapping(TOGGLE_KEY, new KeyTrigger(KeyInput.KEY_F6));
            inputManager.addMapping(CLICK_KEY, new MouseButtonTrigger(MouseInput.BUTTON_LEFT));
            inputManager.addListener(inputListener, TOGGLE_KEY, CLICK_KEY);
            inputManager.addMapping(SCROLL_UP, new MouseAxisTrigger(MouseInput.AXIS_WHEEL, false));
            inputManager.addMapping(SCROLL_DOWN, new MouseAxisTrigger(MouseInput.AXIS_WHEEL, true));
            inputManager.addListener(scrollListener, SCROLL_UP, SCROLL_DOWN);
        }
    }

    @Override
    protected void cleanup(Application app) {
        ui.detachAllChildren();
        InputManager manager = getApplication().getInputManager();
        if (manager == null) {
            return;
        }
        manager.deleteMapping(TOGGLE_KEY);
        manager.deleteMapping(CLICK_KEY);
        manager.removeListener(inputListener);
        manager.deleteMapping(SCROLL_UP);
        manager.deleteMapping(SCROLL_DOWN);
        manager.removeListener(scrollListener);
    }

    @Override
    public void update(float tpf) {
        time += tpf;
        if (viewWidth != getApplication().getCamera().getWidth()
                || viewHeight != getApplication().getCamera().getHeight()) {
            resizePanel();
            layout();
        }
        updateHover();
    }

    private void updateHover() {
        InputManager input = getApplication().getInputManager();
        if (input != null && input.isCursorVisible()) {
            Vector2f cursor = input.getCursorPosition();
            // Both metrics and timings use consecutive slots starting below the header.
            float offset = viewHeight - headerHeight - cursor.y;
            int row = (int) (offset / LINE_HEIGHT);
            if (cursor.x >= ui.getLocalTranslation().x && cursor.x < viewWidth
                    && offset >= 0 && row < visibleTimings.size()) {
                int bottom = -headerHeight - (row + 1) * LINE_HEIGHT;
                if (rowHighlight.getLocalTranslation().y != bottom) {
                    // Draw above the panel (-1) and below its text (0).
                    rowHighlight.setLocalTranslation(0, bottom, -0.5f);
                }
                setHoveredTiming(visibleTimings.get(row));
                rowHighlight.setCullHint(Spatial.CullHint.Inherit);
                return;
            }
        }
        setHoveredTiming(null);
        rowHighlight.setCullHint(Spatial.CullHint.Always);
    }

    private void setHoveredTiming(StatLineView timing) {
        if (hoveredTiming == timing) {
            return;
        }
        if (hoveredTiming != null) {
            hoveredTiming.setHovered(false);
        }
        hoveredTiming = timing;
        if (timing != null) {
            timing.setHovered(true);
        }
    }

    private void resizePanel() {
        viewWidth = getApplication().getCamera().getWidth();
        viewHeight = getApplication().getCamera().getHeight();
        panelWidth = Math.min(MAX_PANEL_WIDTH, viewWidth);
        ui.setLocalTranslation(viewWidth - panelWidth, viewHeight, 0);
        darkenStats.setLocalScale(panelWidth, viewHeight, 1);
        darkenStats.setLocalTranslation(0, -viewHeight, -1);
        rowHighlight.setLocalScale(panelWidth, 1, 1);
        frameLabel.setLocalTranslation(panelWidth / 2 - bigFont.getLineWidth(frameLabel.getText()), -PADDING, 0);
        cpuLabel.setLocalTranslation(panelWidth / 4 - bigFont.getLineWidth(cpuLabel.getText()) / 2,
                -PADDING - 30, 0);
        gpuLabel.setLocalTranslation(3 * panelWidth / 4 - bigFont.getLineWidth(gpuLabel.getText()) / 2,
                -PADDING - 30, 0);
        float summaryWidth = font.getLineWidth(hideInsignificantField.getText())
                + font.getLineWidth("Selected: 000.00ms / 000.00ms");
        headerHeight = panelWidth < summaryWidth + 3 * PADDING ? HEADER_HEIGHT + LINE_HEIGHT : HEADER_HEIGHT;
        visibleRows = Math.max(1, (viewHeight - headerHeight) / LINE_HEIGHT);
    }

    private void displayData(Map<String, DetailedProfiler.StatLine> data) {
        if (data == null || data.isEmpty()) {
            return;
        }

        refreshMetrics();
        for (StatLineView statLine : lines.values()) {
            statLine.reset();
            statLine.removeFromParent();
        }
        rootLine.reset();
        for (String path : data.keySet()) {
            if (path.equals("EndFrame")) {
                continue;
            }
            StatLineView line = getStatLineView(path);
            DetailedProfiler.StatLine statLine = data.get(path);
            line.updateValues(statLine.getAverageCpu(), statLine.getAverageGpu());
            String parent = getParent(path);
            while (parent != null) {
                StatLineView parentView = getStatLineView(parent);
                parentView.updateValues(statLine.getAverageCpu(), statLine.getAverageGpu());
                parentView.children.add(line);
                line.attachTo(ui);
                line = parentView;
                parent = getParent(parent);
            }
            rootLine.children.add(line);
            line.attachTo(ui);
            rootLine.updateValues(statLine.getAverageCpu(), statLine.getAverageGpu());
        }

        totalTimeCpu = rootLine.cpuValue;
        totalTimeGpu = rootLine.gpuValue + data.get("EndFrame").getAverageGpu();

        layout();

    }

    private void refreshMetrics() {
        int index = 0;
        collapsedGroups.retainAll(prof.getMetrics().keySet());
        for (var group : prof.getMetrics().entrySet()) {
            metricRow(index++).set(group.getKey(), null, null);
            for (var entry : group.getValue().entrySet()) {
                DetailedProfiler.Metric sample = entry.getValue();
                String unit = sample.unit;
                String space = unit.isEmpty() || unit.startsWith("/") || unit.startsWith("%") ? "" : " ";
                metricRow(index++).set(group.getKey(), entry.getKey(), df.format(sample.value) + space + unit);
            }
        }
        while (metricRows.size() > index) {
            MetricRow row = metricRows.remove(metricRows.size() - 1);
            row.label.removeFromParent();
            row.value.removeFromParent();
        }
    }

    private MetricRow metricRow(int index) {
        if (metricRows.size() == index) {
            metricRows.add(new MetricRow());
        }
        return metricRows.get(index);
    }

    private int nextRowY(StatLineView timing) {
        int y = -((height - scrollRows) * LINE_HEIGHT + headerHeight);
        if (rowVisibility(y) != Spatial.CullHint.Always) {
            visibleTimings.add(timing);
        }
        height++;
        return y;
    }

    private Spatial.CullHint rowVisibility(int y) {
        return y > -headerHeight || y < -viewHeight + LINE_HEIGHT
                ? Spatial.CullHint.Always : Spatial.CullHint.Inherit;
    }

    private void layout() {
        if (prof.getStats() == null) {
            return;
        }
        setHoveredTiming(null);
        visibleTimings.clear();
        height = 0;
        selectedValueCpu = 0;
        selectedValueGpu = 0;
        for (MetricRow row : metricRows) {
            row.layout();
        }
        rootLine.layout(0);
        int maximum = Math.max(0, height - visibleRows);
        if (scrollRows > maximum) {
            scrollRows = maximum;
            layout();
            return;
        }

        frameTimeValue.setText(df.format(getMsFromNs(prof.getAverageFrameTime())) + "ms");
        frameTimeValue.setLocalTranslation(panelWidth / 2, -PADDING, 0);
        setColor(frameTimeValue, prof.getAverageFrameTime(), totalTimeCpu, false, false);

        frameCpuTimeValue.setText(df.format(getMsFromNs(totalTimeCpu)) + "ms");
        frameCpuTimeValue.setLocalTranslation(panelWidth / 4 - bigFont.getLineWidth(frameCpuTimeValue.getText()) / 2,
                -PADDING - 50, 0);
        setColor(frameCpuTimeValue, totalTimeCpu, totalTimeCpu, false, false);

        frameGpuTimeValue.setText(df.format(getMsFromNs(totalTimeGpu)) + "ms");
        frameGpuTimeValue.setLocalTranslation(3 * panelWidth / 4 - bigFont.getLineWidth(frameGpuTimeValue.getText()) / 2,
                -PADDING - 50, 0);
        setColor(frameGpuTimeValue, totalTimeGpu, totalTimeGpu, false, false);

        selectedField.setText("Selected: " + df.format(getMsFromNs(selectedValueCpu)) + "ms / "
                + df.format(getMsFromNs(selectedValueGpu)) + "ms");

        float selectedWidth = font.getLineWidth(selectedField.getText());
        float selectedX = headerHeight > HEADER_HEIGHT ? PADDING
                : Math.min(3 * panelWidth / 4 - selectedWidth / 2, panelWidth - PADDING - selectedWidth);
        selectedField.setLocalTranslation(selectedX, -headerHeight + 15, 0);
    }

    private StatLineView getStatLineView(String path) {
        StatLineView line = lines.get(path);

        if (line == null) {
            line = new StatLineView(getLeaf(path));
            lines.put(path, line);
            line.attachTo(ui);
        }
        return line;
    }

    private String getLeaf(String path) {
        int idx = path.lastIndexOf("/");
        return idx >= 0 ? path.substring(idx + 1) : path;
    }

    private String getParent(String path) {
        int idx = path.lastIndexOf("/");
        return idx >= 0 ? path.substring(0, idx) : null;
    }


    @Override
    public void postRender() {
        if (time > REFRESH_TIME) {
            prof.appStep(AppStep.EndFrame);
            Map<String, DetailedProfiler.StatLine> data = prof.getStats();
            displayData(data);
            time = 0;
        }
    }

    public Node getUiNode() {
        return ui;
    }

    private double getMsFromNs(double time) {
        return time / 1000000.0;
    }

    @Override
    protected void onEnable() {
        getApplication().setAppProfiler(prof);
        ((SimpleApplication) getApplication()).getGuiNode().attachChild(ui);
    }

    @Override
    protected void onDisable() {
        getApplication().setAppProfiler(null);
        setHoveredTiming(null);
        rowHighlight.setCullHint(Spatial.CullHint.Always);
        ui.removeFromParent();
        prof.getMetrics().clear();
        if (!metricRows.isEmpty()) {
            refreshMetrics();
            layout();
        }
        time = 0;
    }

    public boolean setColor(BitmapText t, double value, double totalTime, boolean isParent,
            boolean expended) {

        boolean dimmed = isParent && expended;
        boolean insignificant = false;

        if (value > 1000000000.0 / 30.0) {
            t.setColor(dimmed ? dimmedRed : ColorRGBA.Red);
        } else if (value > 1000000000.0 / 60.0) {
            t.setColor(dimmed ? dimmedOrange : ColorRGBA.Orange);
        } else if (value > totalTime / 3) {
            t.setColor(dimmed ? dimmedGreen : ColorRGBA.Green);
        } else if (value < 30000) {
            t.setColor(ColorRGBA.DarkGray);
            insignificant = true;
        } else {
            t.setColor(dimmed ? dimmedWhite : ColorRGBA.White);
        }
        return insignificant;
    }

    private void handleClick(Vector2f pos) {

        for (MetricRow row : metricRows) {
            if (row.header && row.label.getCullHint() != Spatial.CullHint.Always) {
                Vector3f point = row.label.getWorldTranslation();
                if (pos.x >= point.x && pos.y <= point.y && pos.y > point.y - LINE_HEIGHT) {
                    if (!collapsedGroups.add(row.group)) {
                        collapsedGroups.remove(row.group);
                    }
                    layout();
                    return;
                }
            }
        }

        Vector3f lp = hideInsignificantField.getWorldTranslation();
        float width = font.getLineWidth(hideInsignificantField.getText());
        if (pos.x > lp.x && pos.x < (lp.x + width)
                && pos.y < lp.y && pos.y > lp.y - LINE_HEIGHT) {
            hideInsignificant = !hideInsignificant;
            hideInsignificantField.setText((hideInsignificant ? "X " : "O ") + INSIGNIFICANT);
            if (!hideInsignificant) {
                rootLine.setExpended(true);
            }
        }

        rootLine.onClick(pos);
        for (StatLineView statLineView : lines.values()) {
            statLineView.onClick(pos);
        }
        layout();
    }

    private class MetricRow {
        private final BitmapText label = new BitmapText(font);
        private final BitmapText value = new BitmapText(font);
        private String group;
        private boolean header;

        MetricRow() {
            label.setLineWrapMode(LineWrapMode.NoWrap);
            label.setEllipsisChar('.');
            value.setLineWrapMode(LineWrapMode.NoWrap);
            value.setEllipsisChar('.');
            ui.attachChild(label);
            ui.attachChild(value);
        }

        void set(String group, String name, String reading) {
            this.group = group;
            header = name == null;
            label.setColor(header ? ColorRGBA.Cyan : ColorRGBA.White);
            if (!header) {
                label.setText(name);
            }
            value.setText(header ? "" : reading);
        }

        void layout() {
            boolean collapsed = collapsedGroups.contains(group);
            if (header) {
                label.setText((collapsed ? "+ " : "- ") + group);
            } else if (collapsed) {
                label.setCullHint(Spatial.CullHint.Always);
                value.setCullHint(Spatial.CullHint.Always);
                return;
            }
            int y = nextRowY(null);
            label.setCullHint(rowVisibility(y));
            value.setCullHint(header ? Spatial.CullHint.Always : rowVisibility(y));
            int left = header ? PADDING : 2 * PADDING;
            float available = Math.max(0, panelWidth - left - PADDING);
            float valueWidth = Math.min(available * 0.6f, font.getLineWidth(value.getText()));
            float labelWidth = header ? available : Math.max(0, available - valueWidth - PADDING);
            label.setBox(new Rectangle(0, 0, labelWidth, LINE_HEIGHT));
            label.setLocalTranslation(left, y, 0);
            value.setBox(new Rectangle(0, 0, valueWidth, LINE_HEIGHT));
            value.setLocalTranslation(panelWidth - PADDING - valueWidth, y, 0);
        }
    }

    private class StatLineView {
        BitmapText label;
        BitmapText cpuText;
        BitmapText gpuText;
        BitmapText checkBox;
        private float labelWidth = -1;
        double cpuValue;
        double gpuValue;
        private boolean expended = true;
        private boolean visible = true;
        private boolean selected = false;
        private boolean dimCpu;
        private boolean dimGpu;
        String text;

        Set<StatLineView> children = new LinkedHashSet<>();

        public StatLineView(String label) {
            this.text = label;
            this.label = new BitmapText(font);
            this.label.setLineWrapMode(LineWrapMode.NoWrap);
            this.label.setEllipsisChar('.');
            this.checkBox = new BitmapText(font);
            this.checkBox.setText("O");
            this.label.setText("- " + label);
            this.cpuText = new BitmapText(font);
            this.gpuText = new BitmapText(font);
        }

        public void onClick(Vector2f pos) {

            if (!visible || label.getParent() == null || label.getCullHint() == Spatial.CullHint.Always) {
                return;
            }

            Vector3f lp = label.getWorldTranslation();
            Vector3f cp = checkBox.getWorldTranslation();
            if (pos.x > cp.x
                    && pos.y < lp.y && pos.y > lp.y - LINE_HEIGHT) {

                float width = font.getLineWidth(checkBox.getText());
                if (pos.x >= cp.x && pos.x <= (cp.x + width)) {
                    selected = !selected;
                    if (selected) {
                        checkBox.setText("X");
                    } else {
                        checkBox.setText("O");
                    }
                } else {
                    setExpended(!expended);
                }
            }
        }

        public void setExpended(boolean expended) {
            this.expended = expended;
            if (expended) {
                label.setText("- " + text);
            } else {
                label.setText("+ " + text);
            }
            for (StatLineView child : children) {
                child.setVisible(expended);
            }
        }

        void setHovered(boolean hovered) {
            // Preserve warning colors. Only dark gray timings lose contrast on blue.
            ColorRGBA color = hovered ? ColorRGBA.White : ColorRGBA.DarkGray;
            if (dimCpu) {
                cpuText.setColor(color);
            }
            if (dimGpu) {
                gpuText.setColor(color);
            }
        }

        public void layout(int indent) {
            cpuText.setText(df.format(getMsFromNs(cpuValue)) + "ms /");
            dimCpu = setColor(cpuText, cpuValue, totalTimeCpu, !children.isEmpty(), expended);
            gpuText.setText(df.format(getMsFromNs(gpuValue)) + "ms");
            dimGpu = setColor(gpuText, gpuValue, totalTimeGpu, !children.isEmpty(), expended);

            if (dimCpu && dimGpu && hideInsignificant) {
                setVisible(false);
            }

            if (!visible) {
                return;
            }

            if (selected) {
                label.setColor(ColorRGBA.Yellow);
                selectedValueCpu += cpuValue;
                selectedValueGpu += gpuValue;
            } else {
                label.setColor(ColorRGBA.White);
            }

            int y = nextRowY(this);
            Spatial.CullHint hint = rowVisibility(y);
            label.setCullHint(hint);
            cpuText.setCullHint(hint);
            gpuText.setCullHint(hint);
            checkBox.setCullHint(hint);

            // Only names are indented. Reserve space for the timings before fitting the label.
            float gpuPos = panelWidth - PADDING - font.getLineWidth(gpuText.getText());
            float cpuPos = Math.min(panelWidth - PADDING - gpuColumnWidth, gpuPos - PADDING)
                    - font.getLineWidth(cpuText.getText());
            float maxIndent = Math.max(2 * PADDING, cpuPos - PADDING - MIN_LABEL_WIDTH);
            float labelPos = Math.min((indent + 2) * PADDING, maxIndent);
            float available = Math.max(0, cpuPos - PADDING - labelPos);
            if (available != labelWidth) {
                labelWidth = available;
                label.setBox(new Rectangle(0, 0, labelWidth, LINE_HEIGHT));
            }
            label.setLocalTranslation(labelPos, y, 0);
            cpuText.setLocalTranslation(cpuPos, y, 0);
            gpuText.setLocalTranslation(gpuPos, y, 0);

            checkBox.setLocalTranslation(3, y, 0);
            for (StatLineView child : children) {
                child.layout(indent + 1);
            }
        }

        public void updateValues(double cpu, double gpu) {
            cpuValue += cpu;
            gpuValue += gpu;
        }

        public void attachTo(Node node) {
            node.attachChild(label);
            node.attachChild(cpuText);
            node.attachChild(gpuText);
            node.attachChild(checkBox);
        }

        public void removeFromParent() {
            label.removeFromParent();
            cpuText.removeFromParent();
            gpuText.removeFromParent();
            checkBox.removeFromParent();
        }

        public void reset() {
            children.clear();
            cpuValue = 0;
            gpuValue = 0;
        }

        public void setVisible(boolean visible) {
            this.visible = visible;
            label.setCullHint(visible ? Spatial.CullHint.Dynamic : Spatial.CullHint.Always);
            cpuText.setCullHint(visible ? Spatial.CullHint.Dynamic : Spatial.CullHint.Always);
            gpuText.setCullHint(visible ? Spatial.CullHint.Dynamic : Spatial.CullHint.Always);
            checkBox.setCullHint(visible ? Spatial.CullHint.Dynamic : Spatial.CullHint.Always);


            for (StatLineView child : children) {
                child.setVisible(visible && expended);
            }

        }


        @Override
        public String toString() {
            return label.getText() + " - " + df.format(getMsFromNs(cpuValue)) + "ms / "
                    + df.format(getMsFromNs(gpuValue)) + "ms";
        }
    }

    private class ProfilerInputListener implements ActionListener {
        @Override
        public void onAction(String name, boolean isPressed, float tpf) {
            if (name.equals(TOGGLE_KEY) && isPressed) {
                setEnabled(!isEnabled());
            }
            if (isEnabled() && name.equals(CLICK_KEY) && isPressed) {
                handleClick(getApplication().getInputManager().getCursorPosition());
            }
        }
    }
}

