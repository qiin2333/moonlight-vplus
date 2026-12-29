# Moonlight V+ XR

XR 功能在独立的 `xr` 分支上维护。目前提供两种独立的 ARM64 调试包，要求 Android 10 及以上。默认 Android 构建仍从 API 22 起，不加载 XR 模块。手机预览支持在平面屏上检查布局、触控射线、立体重投影和副屏。头显跟踪、透视质量、实际双流与端到端时延仍需设备联测。

[升级与恢复](P8.md) · [手机操作](P6.md) · [双流验收](P7.md) · [性能采样](P5.md) · [头显工具栏](P1.md)

## 下载验收包

Preview 1 用户请先阅读[迁移说明](P8.md#安装与迁移)。从 Preview 2 起，CI 使用持久 XR 签名。本地构建默认使用开发机调试证书。

登录 GitHub，打开 [XR 分支构建记录](https://github.com/qiin2333/moonlight-vplus/actions?query=workflow%3A%22XR+checks%22+branch%3Axr+event%3Apush)，选择最近一次成功的运行。在 Summary 中点击「头显版 APK」或「手机预览版 APK」。两份调试包分别上传，保留 14 天。普通 Android 包只参与隔离检查。

## 构建和验证

使用仓库现有的 JDK 17、Android SDK、NDK 28.2.13676358、CMake 3.22.1、子模块和音频触觉 SDK。未在 local.properties 配置音频 SDK 时，先导出环境变量 `AUDIO_HAPTICS_SDK_DIR`。主机测试还需要 Python 3、C++17 编译器和 glslangValidator。

```sh
bash xr/build.sh all
bash gradlew :app:assembleNonRootDebug :app:testNonRootDebugUnitTest
python3 xr/verify.py --preview
```

| 构建参数 | 输出文件 | 入口 |
| --- | --- | --- |
| `preview` | `output/xr/Moonlight-VPlus-XR-Preview-debug.apk` | 连接后进入手机预览，使用本地 EGL 窗口 |
| `headset` | `output/xr/Moonlight-VPlus-XR-debug.apk` | 由支持头部追踪的设备启动 OpenXR 会话 |
| `all` | 上述两份安装包 | 依次构建，两种包各用自己的配对数据 |

只验证渲染逻辑时可执行 `python3 xr/verify.py --renderer-only --openxr-include /path/to/include`，路径下应有 `openxr/openxr.h`。完整验证会额外检查清单、DEX、JNI、模型摘要、许可证和普通版隔离。XR 检查工作流在推送到 `xr`、向 `xr` 提交 PR 或手动运行时执行。

## 工程边界

| 目录 | 职责 |
| --- | --- |
| [app/src/main](../../app/src/main/java/com/limelight) | Game 保留主连接、输入和解码生命周期。ServerHelper 按编译开关选择入口。普通版使用原来的 SurfaceHolder |
| [app/src/xr](../../app/src/xr/java/com/limelight) | SpatialGame 对接 Game 和 JNI。xr/ui 绘制空间面板、场景并采集手机输入。xr/stream 管理独立副屏服务、IPC 和 AVC 解码 |
| [app/src/xrPreview](../../app/src/xrPreview) | 手机清单，移除头显权限。与头显共用空间逻辑和原生库 |
| [xr/src/main](../../xr/src/main) | 可选 Android 库，包含 OpenXR、GLES、LiteRT、深度模型与许可证。库不引用 app 类型 |
| [xr/src/test](../../xr/src/test) | 主机 C++ 测试，覆盖定位、输入归属、时序、投影和独立双流 |
| [xr/phone](../../xr/phone) | 离线诊断工具，独立安装和清理，无主机连接 |

### 线程和资源

- 主路沿用 NvConnection 与 MediaCodecDecoderRenderer。SpatialGame 的渲染线程持有 EGL 和 SurfaceTexture，解码器接管后须等待停止通知再释放。手机与头显共用同一套命中测试和合成顺序。
- [Screen.cpp](../../xr/src/main/cpp/Screen.cpp) 调度帧循环。[ImageTarget.h](../../xr/src/main/cpp/ImageTarget.h) 封装 OpenXR 交换链及手机纹理。[SideLayer.h](../../xr/src/main/cpp/SideLayer.h) 仅在开启独立双流后分配副屏资源。
- [DepthEngine](../../xr/src/main/java/com/limelight/xr/DepthEngine.java) 在单独工作线程推理，忙时只保留最新待处理图像。关闭立体时取消旧结果。模型来源、转换文件和许可见 [P2](P2.md#模型来源)。
- MoonBridge 的原生回调为进程全局状态。副屏使用非导出的 `:xr_screen` 进程，独立连接同一主机、同一应用实例的另一显示器。Binder 传递 Surface 和控制消息。主屏保留音频及实体手柄。副屏限帧发生在解码输出端。

## 评审与联测

1. 普通 Android 版检查连接、退出、外接显示、断线恢复和解码器重建。对比安装包，确认没有 XR 服务、模型或原生库。
2. 手机按 [P7](P7.md) 连接支持并发采集的主机，核对两条 RTSP 会话及显示器 ID，验证跨屏松键、反复开关与副屏断线。模拟器上的两段本地视频只覆盖解码、合成与交互。
3. 头显分别检查控制器、追踪丢失、透视回退、重定位和图层限制。对比单流、双流和 AI 模式的帧时间、发热及实际输入延迟。手机数据不等于头显数据。

## 设计与阶段记录

[最初设计提案](proposal.md) 和 [交互原型](index.html) 用于回顾设计选择。下面的记录保留各阶段测试条件。当前构建以本页为准。

- [P0 输出](P0.md)、[P1 交互](P1.md)、[P2 立体](P2.md)、[P3 手势与透视](P3.md)
- [P4 空间设计](P4.md)、[P5 性能](P5.md)、[P6 手机预览](P6.md)、[P7 独立双流](P7.md)
