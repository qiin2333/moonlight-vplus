# 待发布：触控操作与平移缩放

- **三种操作方式：触屏｜点触｜指针。** 触屏直接操作远端触控，点触在手指位置操作鼠标，指针通过滑动移动鼠标。三种模式均以双指同时轻点一次触发右键，关闭“平移与缩放”后仍可使用。
- **放大桌面，按模式平移。** 开启“平移与缩放”后，双指捏合在 1～10 倍之间缩放。点触用单指拖动画面；触屏和指针先将双指静止长按约半秒，再拖动。提前滑动后停顿不会误触平移。
- **点触长按可拖动主机窗口。** 开启“平移与缩放”时，单指直接拖动平移画面，先静止长按约半秒再拖动则按住左键操作窗口、文件或选区，抬手释放。已经开始平移后停顿不会改为远端拖动。关闭开关后仍可直接拖动主机；单指长按不再切为右键，右键统一使用双指轻点。
- **箭头控件可摆放并记住位置。** 直接拖动箭头平移画面，长按后拖动可移动图标。箭头与指针共用“指针灵敏度”，默认 200%，保留已有自定义值；直接拖动画面及移动图标按 1:1 跟手。
- **双轴滚动更自然。** 点触和指针保留双指上下、左右滚动；横向改为内容跟手：左滑查看右侧，右滑查看左侧。纵向方向不变，“平移与缩放”开关不影响滚动。
- **缩放后的点击与手势切换更可靠。** 按当前画面映射触屏、点触和手写笔坐标，黑边不触发远端点击；平移或缩放接管时取消远端触点与拖动，并等待全部抬手后恢复操作。提供“适应屏幕（重置缩放）”，保留操作模式和光标设置。

操作步骤见[功能介绍](../../../docs/VPLUS_FEATURES.md#放大桌面并用手势操作)和[手势指南](../../../docs/USER_GUIDE.md#缩放画面并操作桌面)。

**主机兼容说明：** 已测的一台 Windows 主机在 Sunshine 虚拟鼠标模式下没有产生横向滚轮事件；将 Desktop 单独设为 SendInput 后，点触与指针、开关两态、左／右／上滑共 12 项主机实测通过。恢复原配置后，横向滚动仍受该主机输入路径限制。客户端修复的是横向方向，不会补齐主机缺失的横滚事件，具体驱动原因尚未定位。

# Unreleased: touch controls and pan/zoom

- **Three input modes: Touch | Point | Pointer.** Touch sends remote touch input, Point operates the mouse at your finger, and Pointer moves the mouse as you swipe. Tap two fingers together once to right-click in any mode, including with Pan and Zoom off.
- **Enlarge the desktop and pan by mode.** Enable Pan and Zoom to pinch between 1× and 10×. Drag one finger to pan in Point; hold two fingers still for about half a second before dragging in Touch and Pointer. Moving early and then pausing does not start a pan.
- **Hold to drag host windows in Point.** With Pan and Zoom enabled, drag one finger immediately to pan, or hold it still for about half a second before dragging host windows, files, or selections with the left button; lift to release. Pausing during a pan never starts a host drag. Direct host dragging remains available with the toggle off. A single-finger hold no longer switches to the right button; use a two-finger tap to right-click.
- **Place the arrow handle where you need it.** Drag the arrow to pan, or hold it before dragging to reposition the icon. Its position is saved. The arrow shares Pointer sensitivity, defaults to 200%, and retains existing custom values. Direct view dragging and icon repositioning follow your finger at 1:1.
- **Natural scrolling on both axes.** Point and Pointer retain two-finger horizontal and vertical scrolling. Swipe left to see the right side, or right to see the left side. Vertical direction is unchanged, and scrolling works with Pan and Zoom on or off.
- **Reliable targeting and gesture transitions.** Map Touch, Point, and pen coordinates to the displayed image; ignore presses on black borders. A recognized pan or pinch cancels remote contacts or dragging until all fingers lift. Reset view to fit restores the initial view while retaining input mode and cursor settings.

See the [feature overview](../../../docs/VPLUS_FEATURES_EN.md#enlarge-the-desktop-and-use-gestures) and [gesture guide](../../../docs/USER_GUIDE_EN.md#zooming-and-operating-the-desktop).

**Host compatibility:** One tested Windows host produced no horizontal wheel events through Sunshine's virtual mouse mode. With only Desktop set to SendInput, all 12 host checks passed across Point/Pointer, Pan and Zoom on/off, and left/right/up swipes. Restoring the original configuration restored that host limitation. The client change corrects horizontal direction and cannot supply missing host wheel events; the underlying driver cause remains unconfirmed.
