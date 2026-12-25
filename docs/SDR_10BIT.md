# 10 位 SDR 视频协商 V1

在视频设置中选择自动、HEVC 或 AV1，关闭 HDR 后勾选「启用 10 位视频编码」。重新连接后，性能面板中应显示 10-bit SDR。在默认 HUD 中长按解码器区域可查看客户端配置的色彩空间，单击会切换信息密度。使用经典样式时，点击解码器即可查看详情。此处显示协商和解码配置，无法判断屏幕面板的物理位深。

## 兼容性

旧客户端、普通 SDR、HDR 和 PyroWave 保留原有流程。扩展只用于 HEVC Main10 或 AV1 Main 10 位的 4:2:0 SDR 视频。客户端保留独立的 SDR 偏好，开启 HDR 时临时锁定 10 位选项。选择 H.264 或 PyroWave 时不发送扩展。

## 会话流程

1. 客户端启动或恢复 SDR 会话，不通过 HTTP 请求开启主机 HDR。
2. Foundation Sunshine 在 DESCRIBE 的 SDP 中声明 `a=x-ss-video[0].bitDepthVersion:1`。仅接受一条明确的 V1 声明。版本缺失、未知或重复时，客户端移除 Main10 候选，沿用普通 8 位 SDR 协商。
3. 编解码双方都支持所选格式的 Main10 时，ANNOUNCE 包含以下两行。

```sdp
a=x-nv-video[0].dynamicRangeMode:0
a=x-ss-video[0].bitDepth:10
```

4. 主机在成功响应中返回 `X-SS-Video-Bit-Depth: 10` 或 `8`。降级时附带 `X-SS-Video-Bit-Depth-Fallback`，值为 `codec-unsupported`、`encoder-unsupported` 或 `pipeline-unsupported`。相同会话重发相同 ANNOUNCE 会返回原决定。缺少请求字段时主机不发送确认头。V1 接受显式 8 位请求。重复请求字段、非法值、与非零动态范围或 PyroWave 组合时返回 400。
5. 客户端收到 8 位确认后用同一编码格式的 8 位配置启动解码。确认缺失、重复或非法时中止握手，以普通 SDR 新建会话，最多重试一次。重试禁用 HDR 和 10 位请求。主机在 /launch 或 /resume 成功时返回 appInstance。客户端将原应用 ID 和该实例标识作为 appid 和 resumeInstance 传给 /resume。主机在空闲启动之前检查两者，应用已退出、切换或重启时返回 409。客户端也核对响应中的实例标识。没有实例标识时不自动重试。回退不覆盖设置。

## 验证

- 新旧端交叉连接，检查默认 SDR、开启 HDR 及关闭 HDR 三种情况。
- 分别使用 HEVC 和 AV1，检查主机编码日志的位深、Rec.709、SDR 传递函数及客户端性能面板。切换 Windows HDR 后重复检查，使用灰阶图检查高光和暗部。
- 测试不支持 Main10 的设备、缺失或非法确认头、重复 ANNOUNCE，以及单主机设置和全局配置的导入导出。
- 核对 HDR10、HLG、HDR10+、Dolby Vision、PyroWave 和插帧原有路径。
