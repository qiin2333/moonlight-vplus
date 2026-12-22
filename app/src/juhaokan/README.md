# 应用商店合规渠道（juhaokan）

面向对隐私、自启动、更新方式有准入门禁的应用商店的渠道包。目前对接海信聚好看，依据是合作协议附件三
《第三方APP准入标准》（Critical 项是红线）。开源版（root / nonRoot）的功能和行为不变。

## 一个开关

渠道包与开源版的全部差异都挂在 `BuildConfig.STORE_CHANNEL` 上（开源版恒为 `false`，R8 会把相关分支折掉）。
需要替换实现的类，两个渠道各放一份同名类：

| 类 | 开源渠道 `src/openSource/java` | 渠道包 `src/juhaokan/java` |
|---|---|---|
| `com.limelight.distribution.DistributionChannel` | 初始化 Firebase | 同意检查、同意后的延迟初始化、设置页调整 |
| `com.limelight.utils.AnalyticsManager` | Firebase Analytics | 空实现 |

主代码里只调用 `DistributionChannel` 的方法，或者用 `BuildConfig.STORE_CHANNEL` 关掉渠道包不提供的功能，
不要判断具体渠道名。渠道包的 Manifest 覆盖、资源、法律文本和同名的渠道类都在 `app/src/juhaokan/` 下，
单元测试在 `app/src/testJuhaokan/`。

## 构建

```bash
./gradlew :app:assembleJuhaokanDebug                         # com.limelight.vplus_debug
./gradlew :app:assembleJuhaokanRelease                       # com.limelight.qiin，与开源版同包名
```

release 任务必须单独一次 Gradle 调用。`app/build.gradle` 只在这次调用的全部 release 任务都属于渠道包时
才不套用 Google Services / Crashlytics 插件；和开源版任务混在一起，渠道包会被要求匹配 Firebase 配置。
签名方式和开源版一样（`KEYSTORE_PATH` 等环境变量）。

## 同意之前不执行其他页面

安装或更新后的第一次启动，系统可能从最近任务直接恢复到串流页、手册页这类非入口页面，而不是走桌面图标。
渠道包分三层处理：

1. `StoreComponentFactory`（Android 9 及以上）：同意之前，除了同意页和协议全文页，所有 Activity 都被换成
   `ConsentPlaceholderActivity`。原页面的 `onCreate` 根本不会执行。
2. 入口页面（`PcView`、`ShortcutTrampoline`、`AppSelectionActivity`、`WidgetConfigurationActivity`）在
   `onCreate` 里检查同意，未同意就直接返回。
3. `DistributionChannel.ConsentGate` 监听所有 Activity 的创建，把前台交给同意页并清掉原来的任务栈。

**已知限制**：Android 8.1 及以下没有组件工厂。这时如果系统恢复的是非入口页面（例如串流页），该页面自己的
`onCreate` 会执行一次，随后被第 3 层接管并结束。

### 同意页（legal/ConsentActivity）

- 弹窗不能关闭：返回键、手柄 B、Esc 都算“不同意并退出”，否则遥控器用户出不去。
- 弹窗样式要在 `onShow` 里套（和应用里其它弹窗一致）：Android 5 上在显示之前动窗口装饰，
  系统弹窗随后装内容时会崩（requestFeature 异常）。按键处理接在样式之后，否则“返回”会被当成取消。
- 屏幕高度不够时（手机横屏加最大字号），正文在标题和按钮之间滚动；两个按钮被系统压掉一半时，
  正文区域会把按钮栏的完整高度设回去再排一次（见 `BodyView`）。屏幕够高时布局和系统默认一致。
- 遥控器初始焦点在两个协议标题上，向下只会在标题和“同意”之间移动，不会落到“不同意并退出”。
  触摸设备上，屏幕最近一次被触摸后窗口处于触摸模式，这时不设初始焦点（触摸用户不需要焦点）；
  电视上链接本身可聚焦，初始焦点始终生效。

### 协议阅读页（legal/LegalDocumentActivity）

- 《用户协议》《隐私政策》是两份独立文本，随 APK 打包（`assets/legal/*.md`，中英文各一套），
  阅读时不联网；中英文结构一致性有单测。
- 遥控器上下键、翻页键每次滚动约一屏，滚到头才把按键交还给焦点系统（焦点回到“返回”）。
  滚动直接跳到目标位置，不做动画：按键处理在 Compose 之外，没有帧时钟，动画滚动会抛异常。
- 页面内容放在一个普通 `FrameLayout` 里，`ComposeView` 是它的子视图；`ComposeView` 是 final，
  翻页容器不能继承它。

## 渠道包与开源版的差异

| 附件三条目 | 渠道包的做法 |
|---|---|
| 4 首次启动、更新后首次启动提示同意 | `legal/ConsentActivity`。同意记录按 versionCode 和 `ConsentPolicy.LEGAL_REVISION` 存在本机，升级或法律文本修订后重新征求。不同意或按返回键直接退出。 |
| 5 同意前不收集 | `LimelightApplication.onCreate` 在渠道包里只恢复主题；崩溃记录、证书预热都等同意之后。同意前唯一的本机写入是系统组件自己的（ProfileInstaller 写档位文件）和 `UiHelper.setLocale` 顺手写下的三个默认设置项，都不是个人信息。 |
| 12、13 使用中之外不收集、关掉后不自启 | 移除 `.utils.ConfigurationSyncReceiver` 和 `RECEIVE_BOOT_COMPLETED`，`ConfigurationSyncScheduler` 不再设定时任务；设置备份不写用户选的外部目录，也不后台同步。 |
| 14 不与境外 IP 通信 | 不依赖 Firebase；GitHub 登录和接口不可达；壁纸去掉 Pipw、Picsum；STUN 关闭；使用手册只从 `www.alkaidlab.cn` 取；EasyTier 默认配置不带公共节点。 |
| 16 隐私政策单独成文 | 《隐私政策》和《用户协议》是两份独立的文本，各自一个页面。 |
| 17 4 次点击内可达 | 主界面进“设置”后，“隐私与法律”分类排在最前面，点“《隐私政策》”即打开，共 2 次点击。遥控器 6 次按键：左键、中键进设置，下两键越过搜索框到分类，右键进条目，中键打开。 |
| 24 法律文本修订后重新征求 | `ConsentPolicy.LEGAL_REVISION` 递增后，已同意的用户会重新看到同意页。 |
| 合同第三条（二）：不做应用内更新 | `UpdateManager` 的检查、下载、安装入口全部直接返回，设置里去掉“检查更新”，移除 `REQUEST_INSTALL_PACKAGES`、`INSTALL_PACKAGES` 和 `.utils.UpdateDownloadReceiver`。 |
| 合同第三条（二）：不提供其他应用分发入口、不热更新 | 见下面“还没有处理的项”。 |

与上面这些功能绑定的设置项由 `StoreSettingsPolicy.hiddenEntryKeys` 统一从设置树里移除；
王冠页去掉依赖 GitHub 登录的 Store 标签和投稿入口，页面说明也不再提投稿。

## 上架前要替换的内容

- `assets/legal/*_zh.md` 里的 `【联系邮箱】` 和 `*_en.md` 里的 `[contact email]`。仓库里故意留空。
- 两份法律文本的更新日期、生效日期，以及英文的开发者名称，请按实际情况核对。法律文本请法务过目。
- 法律文本有实质修改时递增 `ConsentPolicy.LEGAL_REVISION`，否则已同意的用户不会再次看到弹窗。

## 还没有处理的项

这些不影响本 PR 的合并，但上架前需要维护者逐项决定：

- 用浏览器打开的外链：关于页页脚的 GitHub 和“访问官网”（非中文语言环境指向 `.com`）、帮助里的
  “Moonlight V+ PC版下载”（GitHub）、王冠分享的“从链接导入”（用户自己贴的地址）、
  设置里的赞助入口。外链不属于“与境外 IP 通信”（App 不发请求），是否保留由上架要求决定。
- 设置备份用 Android ID 的哈希生成校验值，只在本地使用，隐私政策里已说明。
- 主 Manifest 里渠道包仍声明、但渠道包里用不到的权限：`WRITE_SECURE_SETTINGS`、
  `READ_PRIVATE_SETTINGS`、`READ_EPG_DATA`、`WRITE_EPG_DATA`、`MANAGE_EXTERNAL_STORAGE`、
  `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 等。
- 合同要求为渠道包设立单独、可识别的版本号，目前和开源版相同。

## 验证

- `:app:testJuhaokanDebugUnitTest`：同意判定、法律文本解析、中英文结构一致，以及渠道覆盖文件的约定。
- `scripts/ci/check-store-apk.sh`：检查产物的合并 Manifest、dex 和随包的法律文本；带 `--minified` 时断言境外
  接口的地址不在 release 包里。CI 在 lint 通过之后跑它。
- 设备上验证三条路径：首次启动同意、不同意退出、升级后再次征求，并确认同意前没有联网
  （抓包 + 内核每 uid 计数）；开源版首次启动的联网行为与主干一致（对照：开源版 release 包首启 1 秒内
  连接 Firebase）。遥控器路径、小屏加最大字号的排版、真实电视上的初始焦点，在模拟器之外需要过一遍真机。
