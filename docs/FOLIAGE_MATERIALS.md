# 独立植被材质库

入口为可选模块 `jme3-foliage-materials`，材质路径
`Common/MatDefs/Foliage/FoliagePBRLighting.j3md`。主顶点、片元 shader 分别为
`foliagePBRLighting.vert`、`foliagePBRLighting.frag`，辅助 pass 也使用模块内的独立 shader。
没有替换原来的 PBRLighting 材质、shader、Probe GI 或 Lightmap 实现；
只调用它们原有的公共库函数与绑定 API。

## 游戏中使用

```java
// 第一步：添加与引擎版本匹配的 jme3-foliage-materials 运行时依赖。
Material leaves = FoliageMaterials.create(assetManager, FoliageMaterials.Kind.LEAF);
leaves.setTexture("BaseColorMap", assetManager.loadTexture("Textures/Leaves.png"));
leaves.setFloat("AlphaDiscardThreshold", 0.5f);
leaves.setFloat("WindHeight", 2f);
geometry.setMaterial(leaves);

// 第二步：注册真正用于几何体/实例集合的共享材质。
FoliageWindState wind = new FoliageWindState();
stateManager.attach(wind);
wind.add(leaves);
wind.setWind(new Vector3f(1, 0, 0), 0.1f, 1f, 0.35f);

// 第三步：暂停/恢复；移除会冻结该材质的最后姿态。
wind.setEnabled(false);
wind.setEnabled(true);
wind.remove(leaves);
// 恢复无风静态姿态：
leaves.setFloat("WindStrength", 0f);
```

在应用更新线程创建、绑定、修改、注册材质。普通 `new Material(assetManager,
FoliageMaterials.DEFINITION)` 也有效；J3MD 是 shader 声明入口，不需要手动注册 shader ID。
材质保存为 J3M/J3O 后会保留参数；`FoliageWindState` 是应用生命周期对象，
不会随模型保存，加载模型后需要注册实际共享材质。自动风动使用原有 Time/Tpf 绑定，
不需要每帧修改材质时间参数。

| 预设 | 主要默认值 |
| --- | --- |
| LEAF | 双面、裁剪 0.5、非金属、粗糙度 0.65、透光 0.4 |
| GRASS | 同叶片，根部权重使用 UV.y，UV.y=0 固定 |
| BARK | 同一独立材质，粗糙度 0.9、透光 0，按本地高度控制弯曲 |

默认风幅为 0、距离淡出基本关闭；开启新材质不会自动替换任何旧材质。
叶片/树皮默认高度权重为 `(localY-WindRootHeight)/WindHeight`，夹到 0～1 后平方。
风向使用世界坐标，考虑实例旋转和缩放；阵风、细节抖动、实例位置种子共享到所有 pass。
实际网格的包围体必须预留最大风动范围，shader 不能自动扩大 CPU 包围体。

## 参数与边界

| 参数 | 用途 |
| --- | --- |
| WindDirection / WindStrength / WindSpeed / WindGust | 世界风向、位移幅度、频率、阵风比例 |
| WindFlutter / FoliageSeed | 高频细节和附加随机种子 |
| WindRootHeight / WindHeight / FoliageRootFromUV | 本地根部/高度，或改用 UV.y 权重 |
| WindHeightAxis | 网格本地高度轴，默认 `(0,1,0)`；Z-up 模型设为 `(0,0,1)`。非零向量自动归一化，零向量回退 Y 轴 |
| FoliageTransmission | 薄片背面直接光透射，0 关闭；不是体积散射模型 |
| FoliageNormalBlend | 将着色法线向几何法线混合，0 保留原着色法线 |
| FoliageVariation | 按实例种子在白色与该颜色间变化 |
| FoliageFadeStart / FoliageFadeEnd | 到主视点的距离淡出区间 |
| FoliageFadeCamera | 统一淡出参考点，不使用阴影相机的位置 |
| FoliageManualTime / FoliageTime / FoliagePreviousTime | 受控截图或离线步进使用的当前/前帧时间 |
| FoliageTimeOffset | 自动时钟的暂停/恢复偏移 |

淡出使用同一世界位置散列裁剪，颜色、阴影、深度、运动 pass 共用。

### 导入模型的缩放与高度轴

风向的退化判断使用归一化基向量的夹角，不使用会随缩放立方变化的原始行列式。
因此 `1e-4` 级累计缩放以及镜像、非均匀缩放仍能得到正确的世界风向和幅度。
零缩放或接近线性相关的变换基仍返回零位移，避免无效逆变换。

`WindRootHeight` 和 `WindHeight` 沿 `WindHeightAxis` 使用网格本地单位；
`WindStrength` 使用世界单位。父节点旋转不会自动改写网格的高度轴。
例如 Linden FBX 的本地 Z 是世界向上方向，叶片本地 Z 约为 20206..127222，
累计缩放约为 0.000122857。其参数可设为：

```java
// 第一步：保留模型原有材质、父节点和缩放，只配置实际叶片材质。
Material leaves = leaf.getMaterial();
leaves.setBoolean("FoliageRootFromUV", false);
leaves.setVector3("WindHeightAxis", Vector3f.UNIT_Z.clone());
// 第二步：以树根本地 Z=0、树冠最高点约 127222 设置弯曲范围。
leaves.setFloat("WindRootHeight", 0f);
leaves.setFloat("WindHeight", 127221.68f);
// 第三步：沿用原来的注册和 setWind 调用。
wind.add(leaves);
wind.setWind(Vector3f.UNIT_X, 0.1f, 1f, 0.35f);
// 第四步：恢复旧模型的权重约定时，将高度轴设回 UNIT_Y。
```

草材质启用 `FoliageRootFromUV` 时仍使用 UV.y 权重，不受高度轴影响。
本次不自动修改导入模型或保存的 J3M，也不把树皮自动替换为植被材质。
把 FadeStart/End 设置到有效距离并注册 WindState 后，它会跟随主相机更新参考点。
这个可选的材质相机参数更新可能触发 GPU Scene 批次重建；高实例量场景可保持默认关闭。
实时风动应使用自动时钟；逐帧写入手动时间也可能使 GPU Scene 材质监测失效，
因此手动模式主要用于普通几何体的可重复诊断。不要同时让多个 WindState 管理同一材质。

## 光照、时序与节点

支持 Forward、Deferred、TiledDeferredCPU、TiledDeferredGPU。
普通 LightMap、动态 Probe GI、静态 GI Lightmap 使用原有参数/API；
静态 Lightmap 对风动叶片仍是静态烘焙结果，不会自动重新烘焙。
动态接收体按现有规则设置 Mobility.Dynamic。
延迟路径自动分配独立 shading ID，由植被自己的解码器处理薄片透光和 RayFlux。
当视口提供有效的 RayFlux 场时，符合条件的材质在 Forward 或延迟光照阶段接收间接光。
已驻留的静态 GI Lightmap 和动态接收体已绑定的 Probe GI 优先，避免重复叠加。
关闭 RayFlux 或移除视口绑定即可恢复原有光照。风动不会触发静态贴图重烘焙。

SDK 烘焙按材质定义中声明的参数类型筛选，项目无需安装植被库即可识别其他自定义材质。
静态刚性网格需有法线，着色器需使用 UV2 读取双分区图集，并声明
`Texture2D GiStaticLightmap` 和 `Float GiLightmapAtlasInset`。
直射数据还需要 `Texture2D GiBakedDirect`。方向数据还需要
`Texture2D GiDirectionalLightmap`、已绑定的 `Texture2D NormalMap`、UV0 和切线。
仅在定义中声明参数不会替着色器实现采样。

颜色、PreShadow、PostShadow、PreNormalPass、Glow、SurfaceCapture 共用风动与 Alpha 裁剪。
TAA 基础 pass 输出与独立 DeformationVelocity 都使用当前/前帧姿态；
TemporalScene 只对声明该可选技术的材质启用独立绘制。
普通材质保持原来的 velocity 材质及参数绑定，快速检查为默认 false。

节点库位于 `Common/MatDefs/ShaderNodes/Foliage/`：Wind、LeafNormal、Transmission、
DistanceFade、Variation、AlphaClip。它们是显式输入的可组合节点，不是完整照明模型，
Wind 节点为基础根部弯曲算子，完整材质还包含阵风、实例种子与时序处理。
SDK 检测到可选模块后加入节点列表；未安装模块不会出现无效节点。
随包提供 White、FlatNormal、WindMask、Noise 四张原创小型基础纹理，不包含外部模型。

## 植被虚拟纹理

FoliagePBRLighting 的前向、GBuffer 和表面捕获路径可读取 BaseColorMap、
NormalMap 和 MetallicRoughnessMap 的虚拟页。J3M 保留普通 DDS 路径，
不保存临时 VT 参数。深度、阴影和运动通道继续使用常驻裁切遮罩。
启用植被 VT 时需要同时更新材质定义和片段着色器。

1. 在离线转换线程对每张 DDS 调用 `ProjectPagePacks.build(assetRoot, dds)`，
   保留同目录的 `.dds.vt` 和 DDS 时间戳。用项目的 VT 设置决定是否自动启用。
2. 在渲染线程把场景挂到根节点。由项目服务接管时无需额外创建 VT 会话。
   手动预览的发现、挂载与关闭示例见 `TestVirtualTextures`。
3. 未启用 VT 或没有匹配的页包时仍可使用普通纹理。手动会话可调用
   `park()` 暂停、`resume()` 恢复，结束时在渲染线程调用 `close()`。

## 编译与验证

用户负责 SDK 构建。本功能只增加可选导出项和 corelibs 依赖，
旧导出清单缺少该模块时仍兼容；用户重新导出引擎并构建 SDK 后才包含新资源。
所有源文件必须使用相匹配的引擎与 SDK 分支，不能只拷贝 J3MD。
本模块使用当前 fork 的自定义延迟材质和时序 API，不是原版上游版本的独立替换包。

```powershell
# 第一步：编译引擎模块与示例，不构建 SDK。
.\gradlew.bat :jme3-foliage-materials:test :jme3-foliage-materials:jar :jme3-examples:compileJava
# 第二步：交互示例；去掉 --args 可自由查看。
.\gradlew.bat :jme3-examples:runExamples -Pexample=jme3test.light.TestFoliageMaterials --args=--verify
# 第三步：使用 Vulkan 后端做离屏检查，需要支持计算着色器和存储缓冲区。
.\gradlew.bat :jme3-examples:foliageVulkanSmoke
# 第四步：使用已有运行库做原生离屏检查，JDK 21+。
.\tools\verify-foliage.ps1 -JdkHome $env:JAVA_HOME
```

示例默认使用 OpenGL 4.3。Vulkan 任务会加载可选后端并传入 --verify 和 --vulkan。
验证模式使用角直径为 0.53° 的方向光，依次检查前向、延迟、CPU 分块和 GPU 分块渲染。
植被前向着色器与核心 PBR 共用直接光照函数。引擎更新光源尺寸参数后，
需同步更新 jme3-foliage-materials，已有 J3M 无需增加参数。

PowerShell 验证脚本只编译隔离诊断类、启动引擎离屏 OpenGL，不构建或启动 SDK。
默认复用同级 SDK 已构建的 libs/native-libs，也可传 LibraryDirectory、NativeDirectory。
当前脚本的原生库默认目录针对 Windows x86_64，其他平台没有原生验收。
日志写入 `build/foliage-verification/`。光照诊断比较有能量的实际 GPU 图像，
涵盖关闭植被附加效果时的 PBR、LightMap、Probe GI、Alpha 裁剪、静态 GI Lightmap；
运动诊断实际读取 velocity 纹理，同时验证冻结后速度归零。
这些检查不替代复杂真实植被模型的艺术效果、长距离包围体或完整编辑器交互验收。

## 本机验收记录（2026-12-04）

源码基线：引擎 `39b97778647cb146b8cfdd7381fa6ac9f3013e75`、SDK
`2b480a634895b571f8c621154af21aa26deb2ded`，再加本次未提交的植被改动。
其他会话的地形、World、Cinematics 改动保留，没有纳入植被功能或宣称在此验收。

- 3 项模块测试通过：材质参数与实际 GI/LightMap 纹理序列化、6 个节点定义加载、
  自动时钟更新不改变共享材质批次身份；引擎模块与示例编译通过。
- 原生 OpenGL 4.3：18 个辅助技术预加载、4 条渲染路径输出通过。
  PBR/LightMap/动态 Probe GI/Alpha/静态 GI Lightmap 共 20 组对照最大通道差为 0，
  且要求存在非零光照能量；透光、风动、切回原 PBR 的恢复也通过。
- 原生正反面 PreShadow/PreNormalPass/Glow 的实际深度覆盖完全一致，6 组各 3042 像素。
  继续验证完全淡出（3 组均为 0）、部分淡出（3 组均为 1904）、风动（3 组均为 3015），
  合计 15 组；要求风动覆盖区别于静态覆盖。
  继续验证完全淡出（3 组均为 0）、部分淡出（3 组均为 1904）、风动（3 组均为 3015），
  合计 15 组；要求风动覆盖区别于静态覆盖。
  检查曾发现并修正法线 pass 的双重纹理宏映射，以及辅助 pass 的双面剔除设置。
  PreShadow 本来关闭颜色写入，因此这项检查读取深度，保留其真实渲染状态。
- 实际 velocity 纹理验证：普通几何体、GPU Scene 和旧 PBR 均有有效运动，
  切换到独立 velocity pass 后仍有效，冻结时运动能量归零。
- SDK 只做定向 javac 和节点目录检查：可选模块不存在时 0 个新增节点，存在时 6 个；
  没有导出、构建、安装或启动 SDK。

旧路径使用用户的 `TestScene6.j3o`，只读加载。有 103 个 Lightmap 控件、205 个
完整引用文件；`TestScene8.j3o` 的 7 个几何体没有这类 Lightmap 控件。
对照版只用 HEAD 的 MaterialDef/TemporalScene 替换新增的可选技术入口，
其余依赖、资源、场景、相机和渲染设置相同。场景不包含植被材质。

按路线图 P0 将 CPU 提交、GPU 渲染、应用回调之外的帧尾时间分别记录。
RTX 5080/NVIDIA 621.01、JDK 25、原生 OpenGL、VSync/限帧关闭。
全屏实际输出 2560×1440，线性组合缓冲 RGBA16F、窗口 RGB8。
每路径按旧/新/新/旧运行；每轮预热 3000 帧、采样 2400 帧。
表中将同版两轮原始帧时间合并取中位数后换算 FPS，没有选择最快一轮。

| 路径 | 旧 FPS | 新 FPS | 差值 | 旧/新 GPU ms | 四张原始 RGBA |
| --- | ---: | ---: | ---: | ---: | --- |
| Forward | 673.08 | 673.31 | +0.23 | 1.324448 / 1.324320 | 逐字节一致 |
| Deferred | 580.70 | 581.87 | +1.17 | 1.568576 / 1.569504 | 逐字节一致 |
| TiledDeferredCPU | 545.44 | 563.35 | +17.91 | 1.610816 / 1.610176 | 逐字节一致 |
| TiledDeferredGPU | 575.74 | 575.66 | -0.08 | 1.590944 / 1.590368 | 逐字节一致 |

**FPS 不能全部宣称通过 ±5 帧标准。** CPU tiled 的旧版自身两轮为 525.49/558.94 FPS。
延长到预热 12000、采样 6000 帧后，同一修改版两轮又为 473.73/570.03 FPS，
旧版为 530.90/564.27 FPS；合并差为 -41.64 FPS，但 GPU 中位数为
旧 1.617216、新 1.611648 ms。当前仍有明显 CPU/呈现环境波动，
不能用这些总帧率可靠归因该入口的开销，也不能据 GPU 接近就保证总 FPS。
关闭其他图形程序后仍有这项限制，保留待稳定环境复验。

离屏 1920×1080 对照也完整保存，但总帧率波动更大；第一张 Forward 图像还与后续
截图不一致，所以没有把该组作为图像或 FPS 通过依据。没有为使结果过关改动 GI、
Lightmap、旧材质或增加场景负载。完整原始数据位于忽略的 `build/foliage/legacy-parity/`，
汇总为 `build/foliage/final-results.json`，参数文件、日志、CSV、PNG 和原始 RGBA 均保留。
最终模块测试/打包日志为 `build/foliage/gradle-module-final.log`，六项原生检查为
`build/foliage/verify-complete.log`，扩展的 15 组覆盖为 `build/foliage/coverage-full.log`。
SDK 目录验证为 `build/foliage/sdk-catalog.log`。曾有测试 JVM 以 0xC0000005 在启动时
退出，重试成功；没有为绕过它修改运行时代码。
最后只清理新增文本资源的行尾空白，再以 `build/foliage/gradle-package-final.log`
更新模块 JAR；逐文件核对全部打包资源与源码一致（0 项差异）。
最终模块测试/打包日志为 `build/foliage/gradle-module-final.log`，六项原生检查为
`build/foliage/verify-complete.log`，扩展的 15 组覆盖为 `build/foliage/coverage-full.log`。
SDK 目录验证为 `build/foliage/sdk-catalog.log`。曾有测试 JVM 以 0xC0000005 在启动时
退出，重试成功；没有为绕过它修改运行时代码。

本轮只在 Windows x86_64/NVIDIA 上原生验收。复杂模型阴影艺术效果、AMD/Intel、
其他操作系统和完整 SDK 交互流程仍未验收；不要将上述局部检查扩大为全部平台保证。
