# Advanced terrain 与黑条纹修复文件清单

本清单对应“默认提供 AdvancedPBRTerrain 选项”和“定位修复地形黑条纹、光照异常”两项。
`SDK/` 表示相邻的 `jmesdk` 仓库；不包含此前已存在的其他未提交修改。

## 行为与根因

- 创建地形默认勾选 `Use AdvancedPBRTerrain`。取消勾选使用普通 PBRTerrain；勾选遗留材质时优先使用 TerrainLighting。
- Advanced 的图层底色、法线、Surface map 通过数组接入原有编辑界面。数组内图像必须有相同尺寸、格式和 mip 布局，不兼容时报告错误并保持原材质。
- 黑条纹的直接原因是内置 DDS 的 2×2 mip 带有黑色填充行。CPU 解码、GPU 读回以及实际地形渲染均已复现。修复了 21 张 DDS 的末级压缩块，并更新哈希；没有重压缩 2K 主图。
- 另外修复了地形 UV 法线的负 Z 退化，以及三平面法线未按投影面重新定向的问题。三平面坐标改为连续世界空间，因此缩放不为 1 的旧材质可能需要调整 Tiling。
- 没有修改 PBRLighting、公共 PBR/Tangent/TriPlanar shader 库或渲染器。没有新增 disp、视差或真实位移功能。

## 引擎文件

1. `jme3-terrain/src/main/java/com/jme3/terrain/TerrainTextureArray.java`：新增保留源 DDS 引用的地形数组，J3O 重载时重建，不重复嵌入数组像素。
2. `jme3-terrain/src/main/resources/Common/MatDefs/Terrain/Modular/TerrainNormal.glsllib`：新增地形专用 UV/三平面法线坐标系。
3. `jme3-terrain/src/main/resources/Common/MatDefs/Terrain/Modular/PBRTerrainUtils.glsllib`：使用新的投影与法线函数。
4. `jme3-examples/src/main/java/jme3test/terrain/TestTerrainMaterialParity.java`：新增与 PBRLighting 对照的可运行验证。
5. `jme3-examples/src/main/java/jme3test/terrain/TestTerrainIndirectLighting.java`：现有验证改用可持久化的地形数组，并补用法注释。
6. `jme3-examples/build.gradle`：添加 `terrainMaterialParitySmoke`。
7. `DEV_HANDOFF.md`：实现、验证和兼容源码版本。

## SDK 源码

均位于 `SDK/jme3-terrain-editor/src/com/jme3/gde/terraineditor/`：

1. `CreateTerrainVisualPanel1.java`：默认 Advanced 复选框、遗留材质优先关系和说明。
2. `CreateTerrainWizardPanel1.java`：保存材质选择。
3. `AddTerrainAction.java`：创建时应用选择，空白地形直接复制默认 DDS。
4. `TerrainEditorController.java`：数组图层的读取、替换、删除及容量计算。
5. `TerrainEditorTopComponent.java`：传递创建选项，报告不兼容的数组图层输入。
6. `TerrainMaterialSupport.java`：统一普通 PBR、Advanced 数组及遗留材质的纹理访问。
7. `TerrainTemplate.java`：使用 v2 工程资源目录，避免复用坏的 v1 DDS；提供默认 DDS 底图。

## SDK 资源

位于上述目录的 `templates/`：

- `materials-manifest.json`：更新 DDS SHA-256 和末级编码说明。
- `NOTICE.txt`：补充边缘填充的压缩块处理说明。
- `materials/` 中以下七组，每组各三张 `-color.dds`、`-normal.dds`、`-surface.dds`，共 21 张：
  - `aerial_sand`
  - `gravelly_sand`
  - `rock_face`
  - `dark_rock_02`
  - `red_sand`
  - `rocky_terrain_02`
  - `forest_ground_04`

高度图未修改，没有把源 JPG/EXR 加入分发。

## SDK 验证与文档

- `SDK/tools/tests/AdvancedTerrainSmoke.java`
- `SDK/tools/tests/TerrainTemplateMipSmoke.java`
- `SDK/tools/tests/TerrainTemplateUiSmoke.java`
- `SDK/tools/tests/TerrainWorkspaceNativeSmoke.java`：迁移旧的默认普通 PBR 断言。
- `SDK/tools/verify-terrain-templates.ps1`
- `SDK/tools/verify-terrain-workspace.ps1`：诊断时可编译本地新增的引擎地形类。
- `SDK/DEV_HANDOFF.md`
- 本文件。

## 本地工程修复

TestGame 的 `assets/Textures/TerrainTemplates/v1/` 中，以下五组的三种 DDS 共 15 张与旧模板校验和相同，因此先备份后修复；非匹配文件不覆盖：

- `dark_rock_02`
- `forest_ground_04`
- `gravelly_sand`
- `rock_face`
- `rocky_terrain_02`

原始字节保存在同目录的 `.before-terminal-mip-fix/` 中。重新打开场景或重启 SDK，才能丢弃 GPU 上缓存的旧贴图。
这不恢复早先已被误转换删除的权重 PNG；丢失的权重仍需原始备份或重建模板。

## 验证与使用

- JDK 25 独立编译及 EDT 默认选项、遗留优先/恢复、图层选择与模板预览通过。
- 所有 21 张 DDS 的 2×2、1×1 压缩块通过黑填充检查。
- 空白 Advanced 默认 DDS、四套 Advanced 模板渲染、数组图层增删、线性颜色空间和 J3O 引用恢复通过。
- 36 组直接光/环境光/叠加、水平/负 Z、UV/三平面、非均匀缩放对照，与 PBRLighting 的 8 位颜色通道误差不超过 2。
- 原有普通/Advanced 的 Forward、Deferred 环境光、GI、Lightmap 验证通过。

先更新引擎导出 JAR（需要包含新的 TerrainTextureArray），再由用户构建 SDK。
本轮没有构建、打包、安装或启动 SDK，也没有提交或 push。
源码基线为引擎 `d065de0b7`、SDK `080e210e`，加上述未提交修改；保留此前其他工作。

复测：SDK `tools/verify-terrain-templates.ps1`；引擎
`:jme3-examples:terrainMaterialParitySmoke` 和 `:jme3-examples:terrainIndirectLightingSmoke`。
