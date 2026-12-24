# Fur PBR 第一版

基于 dev_feature_common_mats 的 82c7164d5 工作树。修改和示例限于本模块，SDK 不需要改动。参考 [fur-threejs](https://github.com/piellardj/fur-threejs) 的壳层与边缘鳍片方法。独立的 FurPBRLighting.j3md、Fur.vert、Fur.frag 从引擎 PBR 派生，后续修改核心 PBR 时也需检查本模块。共享 PBR 光照库和 GBuffer 解码，使用毛丝截面裁剪与深度写入。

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

运行 `.\gradlew.bat :jme3-common-mats:furSkinDemo` 查看三节骨骼尾巴。H 切换软硬件蒙皮，F 切换鳍片，空格切换毛发。自动测试 `furSkinSmoke` 用 AnimComposer 播放同一个动作，在四条渲染路径对比两种蒙皮及开关前后的像素。结果见 build/fur-skin.png。测试资产由代码生成，未验证用户角色文件、骨骼逐顶点运动矢量或动态网格参与 RayFlux 体素化。

## 验证

```powershell
.\gradlew.bat :jme3-common-mats:furDemo
.\gradlew.bat :jme3-common-mats:test :jme3-common-mats:jar :jme3-common-mats:furSkinSmoke :jme3-common-mats:furSmoke :jme3-common-mats:furGiSmoke
```

交互示例用空格开关毛层，F 开关鳍片，G 切换绿色测试光场，Esc 退出。离屏测试要求 OpenGL 4.3。Windows RTX 5060 Ti 上验证了 Forward、Deferred、TiledDeferredCPU、TiledDeferredGPU 的轮廓、受控 RayFlux 光场和烘焙 GI 切换。furGiSmoke 还在 Forward 下用屏幕外绿色自发光几何体验证实际 RayFlux。输出保存在模块 build/fur-comparison.png 和 build/fur-gi.png。未验证 Vulkan、移动端、方向性 Lightmap、实际场景流送与帧耗。旧式 Glow 和 PostShadow 沿用原 PBR 表面。
