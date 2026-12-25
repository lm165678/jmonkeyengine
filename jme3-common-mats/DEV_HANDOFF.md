# Common Materials 与 Fur PBR

从 `dev_feature_common_mats` 的 `abcdf8f02` 迁移到 `dev_feature_rendering_mats` 的 `f10cec70f` 工作树。源码、示例和测试均在本模块。根 settings.gradle 已注册本模块，运行 Gradle 不再需要附加初始化脚本。示例 TestCommonMaterials 保留了原包名，移到本模块的测试源码中。使用 CommonMaterials.MATTE 和 CommonMaterials.POLISHED_METAL 加载两种预设。

参考 [fur-threejs](https://github.com/piellardj/fur-threejs) 的壳层与边缘鳍片方法。与目标分支核对过 PBRLighting.j3md、PBRLighting.vert、PBRLighting.frag，两个分支的这三个文件相同。直接引用当前引擎的 SdfGi、PBR 光照库、GBuffer 解码与体素化及表面捕获片元着色器。FurPbrCompatibilityTest 检查 PBR 参数类型、默认值、纹理颜色空间及主要通道的宏和世界参数。Fur 默认 Metallic 为 0，实例数据流留给毛层。

FurDeformation.glsllib 在蒙皮后计算位移，颜色和专用深度、阴影、法线顶点着色器使用同一函数。启用主通道运动矢量时，TemporalScene 保存的前帧顶点只含底面位置，需要补毛层位移。由于缺少上一帧法线，这里复用当前的模型空间偏移量。法线随骨骼变化、毛长动画、独立速度通道和鳍片的运动矢量仍需单独验证。

## SDK 接入

2026-12-25 配合 SDK master 的 ce82203e 工作树。修改本模块后，先关闭 SDK，再在 SDK 目录运行 `build-local-engine-sdk.bat run` 以导出、构建和启动。只构建不启动时省略 run。`build-and-run-sdk.bat` 复用已有导出，不会更新材质库。只在引擎运行下方测试时无需导出。首次使用时，在 SDK 的 Ant 项目中通过 Libraries → Add Library 添加 jme3-common-mats。已有项目引用同名库即可复用新版本，避免同时手动引用旧 JAR。显示毛层仍需给 Geometry 添加 FurControl。

直接注册后的 Gradle 模块测试、JAR 任务和导出任务 dry-run 成功。隔离测试用已有模块 JAR 验证了 SDK 的库描述、源码条目和资源校验，旧引擎清单未包含该模块时跳过注册。未执行完整导出、SDK 构建或交互验证。

## 接入

在应用线程上给有法线、UV 和空闲 TexCoord8 的刚性或骨骼蒙皮三角网格添加一个 FurControl。导入纹理时按材质需要重新指定 BaseColorMap 等原材质参数。普通物体实例化、已合批网格和 Morph 暂不支持。鳍片需要分离的顶点缓冲。

```java
Material original = geometry.getMaterial();
Material coat = new Material(assetManager, FurControl.DEFINITION);
coat.setFloat("FurLength", 0.08f);
coat.setFloat("FurDensity", 160f);
geometry.setMaterial(coat);
FurControl fur = new FurControl(24);
geometry.addControl(fur);
fur.setLodDistance(8f);
```

- 默认底面和 24 层毛发共用一次实例绘制，每个渲染通道分别提交。近景默认多一份边缘网格，可用 `fur.setFinsEnabled(false)` 关闭。高面数模型优先检查鳍片成本。层数为 1 到 128，默认不开距离 LOD。单相机开启后，距包围体 1、2、4 倍阈值逐档减半，下一次逻辑更新生效。
- FurLength 为模型空间长度。FurDirection 控制模型空间弯曲。FurDensity 为每个 UV 单位的网格数。FurThickness 默认 0.35，FurRootAO 默认 0.45。可选 FurNoise 使用 Repeat、线性数据，红通道控制长度，绿通道控制亮度。
- Static 在开启毛层前对原表面生成 UV2 并烘焙。保留 ProbeLightmapControl，壳层和鳍片沿用原表面的 Lightmap。缺图不回退到烘焙探针。Dynamic 按场景服务读取 GiProbeVolume。RayFlux 遵循 PBR 的接收条件，体素化和表面捕获以原表面为代理。
- `fur.setEnabled(false)` 恢复原网格，重新启用在下一次逻辑更新生效。彻底恢复请用 `geometry.removeControl(fur)` 和 `geometry.setMaterial(original)`。

## 骨骼动画

保留角色原有 AnimComposer 和 SkinningControl，在需要毛发的 Geometry 上分别设置材质和控制器。控制器挂在同一节点时，按 AnimComposer、SkinningControl、FurControl 的顺序添加。蒙皮网格需要绑定姿势和每顶点四个骨骼槽位。活动角色应使用 Dynamic。

壳层沿用原网格的蒙皮数据。鳍片为根部和末端各复制一次骨骼索引与权重。GPU 先蒙皮再沿变形后的法线扩张。CPU 蒙皮仅在原位置缓冲更新后向鳍片复制位置、法线和可选切线。每份毛发网格预计算各骨骼影响的局部包围盒，逻辑更新时按骨骼矩阵合并并保留原模型范围和毛长余量。

运行下方的 `furSkinDemo` 查看三节骨骼尾巴。H 切换软硬件蒙皮，F 切换鳍片，空格切换毛发。自动测试 `furSkinSmoke` 用 AnimComposer 播放同一个动作，在四条渲染路径对比两种蒙皮及开关前后的像素。结果见 build/fur-skin.png。测试资产由代码生成，未验证用户角色文件、骨骼逐顶点运动矢量或动态网格参与 RayFlux 体素化。

## 验证

```powershell
.\gradlew.bat :jme3-common-mats:materialsDemo
.\gradlew.bat :jme3-common-mats:furDemo
.\gradlew.bat :jme3-common-mats:furSkinDemo
.\gradlew.bat :jme3-common-mats:test :jme3-common-mats:jar :jme3-common-mats:materialsSmoke :jme3-common-mats:furSmoke :jme3-common-mats:furSkinSmoke :jme3-common-mats:furGiSmoke :jme3-common-mats:furVelocitySmoke
```

2026-12-25 使用 JDK 25 完成 JAR 打包、10 项单元测试及上述 5 项离屏验证。furVelocitySmoke 检查 Forward 和 TiledDeferredGPU 的静止和水平平移毛层，四次采样各有 8200 以上有效像素，均无超出阈值的像素。

交互示例用空格开关毛层，F 开关鳍片，G 切换绿色测试光场，Esc 退出。离屏测试要求 OpenGL 4.3。Windows RTX 5060 Ti 上验证了 Forward、Deferred、TiledDeferredCPU、TiledDeferredGPU 的轮廓、受控 RayFlux 光场和烘焙 GI 切换。furGiSmoke 还在 Forward 下用屏幕外绿色自发光几何体验证实际 RayFlux。输出保存在模块 build/fur-comparison.png 和 build/fur-gi.png。未验证 Vulkan、移动端、方向性 Lightmap、实际场景流送与帧耗。旧式 Glow 和 PostShadow 沿用原 PBR 表面。
