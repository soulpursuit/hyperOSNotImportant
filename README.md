# 澎湃OS-不重要通知（HyperOS 4 / OS4）

在 Xiaomi 17 Pro Max（`popsicle`，OS4.0.8.0.XPBCNXM，Android 17）上，用 LSPosed 恢复 MIUI 经典「不重要通知」体验的模块。

当前交付：**0.5.0（默认直接生效，无需 adb）**。安装并在 LSPosed 中启用作用域、重启后即可使用；总开关、高级参数和逐应用规则都在系统设置里。

> 0.2.1 修复：`contentView == null` 的普通推送（mipush 等）之前被保守策略提前排除，导致显式「不重要」规则不生效；现在显式规则/原生命令仍会折叠，只有自动打分继续保守跳过。
>
> 0.2.2 修复：OS4 实际入口是「通知与状态栏」（`NotificationStatusBarSettings`），总开关已注入该页面。
>
> 0.3.0 新增：设置页完整参数组（自动分类、首批保护、学习期、收纳阈值、尊重系统折叠、详细日志、立即重新分类、清除学习数据、恢复默认）；长按通知菜单新增「设为不重要 / 设为重要」按钮，即使通知没有 `contentView` 也可用。
>
> 0.4.0 调整：应用名改为「澎湃OS-不重要通知」；设置一级入口只保留「不重要通知」，所有参数移入二级页面并补充说明；长按菜单合并为一个按当前状态切换的按钮。
>
> 0.4.1 修复：OS4 上 `scheduleHistoryNotification` 会被 ART 内联，按方法 hook 实际不触发；改为直接 hook `FoldCoordinator` 的 collection listener（`onEntryAdded` / `onEntryUpdated`）。SystemUI 重启后系统重新灌入的存量通知、以及之后的新通知/更新都会重新分类；若 `attach` 时列表仍为空，首次打开通知栏会自动补一次全量分类，不会再出现「重启后全部跑出来、更多通知消失」。
>
> 0.4.2 新增：「更多通知」内部按应用分组的组头。hook `FoldCoordinator$foldFilter$1.shouldFilterOut`，折叠视图打开时只放行「同组内确有折叠子通知」的 group summary，交给系统原生 `GroupEntry` 继续当组头；点击展开、组内按时间排序、应用组之间按最新通知重排全部沿用系统行为。同时补上 `FoldCoordinator.shouldShow` 恢复钩子：SystemUI 重启后即使 `attach` 时列表为空，通知栏第一次重建时也会自动补分类，不需要长按或等新通知才恢复。
>
> 0.4.3 诊断：0.4.2 实测「更多通知」里仍未出现组头。本版在折叠视图打开时输出 `foldFilter summary ...` 和 `fold group attach ...` 等日志，用于确认 summary 是否被放行、group key 是否与折叠子通知一致、MIUI 的 SummaryFilter 是否在最终阶段又把它过滤掉；判定逻辑暂未改变，行为与 0.4.2 相同。
>
> 0.4.4 修复：「更多通知」里 group summary 已被保留并挂进原生 `GroupEntry`，但随后被 MIUI 的 `MiuiNotifCoordinator$notifPromoter$1.shouldPromoteToTopLevel` 拆散——该 promoter 对 `mIsFold` 子通知一律返回 true，`ShadeListBuilder` 把它们提升到顶层，组头因没有子通知被 prune 成普通行。本版在折叠视图打开时压制这次提升，组头得以保留，点击展开、按时间排序、组间按最新通知重排仍沿用系统原生行为；退出折叠视图后恢复原逻辑，不重要通知在外面照旧平铺。
>
> 0.5.0 新增：按「通知类别」（NotificationChannel）单独设置重要/不重要。长按菜单原生按钮下方新增类别操作条（第一行类别名称，过长自动滚动；第二行设为重要/不重要；无类别时显示「类别：无 / 无法单独设置」），优先级为类别规则 > 应用规则 > 系统/自动规则。应用通知设置 → 通知类别 → 具体类别页底部新增「类别过滤规则」（自动 / 重要 / 不重要），只对当前类别生效；修改后立即重新分类。
>
> 0.4.5 发布：项目定名 `hyperOSNotImportant`，包名调整为 `io.github.soulpursuit.notimportant`（满足 LSPosed 新模块的 applicationId 归属规则），配置键前缀同步改为 `hyperos_notimportant_`，并改用发布专用签名密钥。由于包名和配置键都发生变化，需要先卸载旧版再安装，逐应用规则需要重新设置一次。

```
APK:  hyperOSNotImportant-0.5.0.apk（另有同名 -apk.zip 封装）
源码: https://github.com/soulpursuit/hyperOSNotImportant
LSPosed: https://modules.lsposed.org/module/io.github.soulpursuit.notimportant/
包名: io.github.soulpursuit.notimportant
许可: GPL-3.0
```

## 1. 功能

- 复用 OS4 原生折叠子系统（`FoldCoordinator` / `FoldNotifControllerImpl` / `FoldNotifManagerImpl`），不自己实现通知页。
- 在通知收集阶段判定「重要 / 不重要」，不重要的通知：
  - 折叠进「更多通知」入口；
  - 不响铃、不振动；
  - 不弹 Heads-up；
  - 锁屏不显示。
- 「更多通知」内部沿用原生分组：同一个应用组保留组头，点击展开后按时间排列；组内有新通知时该应用组整体按最新时间前移。
- 逐应用规则：自动 / 重要 / 不重要，写入 `Settings.Secure`，Settings 与 SystemUI 跨进程共享。
- 逐类别规则：在应用规则之上再按通知类别细化，同样写入 `Settings.Secure`；类别规则优先于应用规则。
- 长按通知菜单只有一个状态按钮：已折叠时显示「设为重要」，未折叠时显示「设为不重要」，不依赖通知是否有 `contentView`。
- 设置页一级入口「不重要通知」进入二级页面，可调：智能自动分类、首批 N 条保护、新应用学习期、收纳阈值、沿用系统折叠、详细日志；另有立即重新分类、清除学习数据、恢复默认。
- 支持「首批 N 条保护」「新应用学习期」「30 天无活动重置」「CTR / 关键词 / 渠道」评分。

## 2. 安装

1. 安装 `hyperOSNotImportant-0.5.0.apk`（可直接覆盖 0.4.x；从更早的旧包名升级需先卸载）。
2. 在 LSPosed 管理器中启用模块，作用域勾选：
   - `com.android.systemui`
   - `com.android.settings`
3. 重启手机（或至少重启 SystemUI / Settings）。
4. 打开系统设置 → 通知与状态栏，点击页面底部「不重要通知」，进入二级页面确认「启用不重要通知」已打开。
5. 打开 LSPosed 日志，确认出现 `hyperOSNotImportant: loaded in com.android.systemui`。

> 模块本身不需要系统签名；hook 运行在 SystemUI/Settings 进程内，使用宿主已有的 `WRITE_SECURE_SETTINGS` 权限。普通用户全程不需要 adb。

## 3. 使用方式（无需 adb）

### 3.1 总开关与参数

设置 → 通知与状态栏 → 页面底部「不重要通知」→ 进入二级设置页。

旧版 MIUI 状态栏页里的「通知折叠」行也会被接管，点击可切换开关（如果该页仍存在）。

### 3.2 逐应用规则

设置 → 应用通知管理 → 选择应用 → 通知页底部：

```
不重要通知
  通知过滤规则   自动（智能判断） / 重要（始终提醒） / 不重要（收纳到「更多通知」）
```

选择「不重要」后，该应用现有通知会立即重新判定，新通知也会在进入列表前收纳。

### 3.3 通知类别规则

两种入口，效果相同：

- 长按通知 → 菜单原生按钮下方的类别操作条：`类别：聊天通知` + `设为重要 / 设为不重要`；无类别时显示「类别：无 / 无法单独设置」。
- 设置 → 应用通知管理 → 选择应用 → 点进某个通知类别 → 页面底部「不重要通知 → 类别过滤规则」：自动 / 重要 / 不重要。

类别规则只影响该类别，优先级高于应用规则；选「自动」即移除该类别规则、回落到应用规则。

### 3.4 调试：dry-run（可选，仅排查用）

正式版默认 `hyperos_notimportant_dry_run = 0`。只有在想先看判定、不实际改变通知时，才需要手动打开：

```bash
adb shell settings put secure hyperos_notimportant_dry_run 1
```

此时日志只输出 `DRY ...`，不修改 `mIsFold`、不拦截提醒。确认后关闭：

```bash
adb shell settings put secure hyperos_notimportant_dry_run 0
```

查看配置：

```bash
adb shell settings get secure hyperos_notimportant_enabled
adb shell settings get secure hyperos_notimportant_dry_run
adb shell settings get secure hyperos_notimportant_threshold
```

关闭/回滚：

```bash
# 关闭模块逻辑，并展开模块折叠的条目
adb shell settings put secure hyperos_notimportant_enabled 0

# 或在 LSPosed 中禁用模块后重启
```

> 日常使用不需要这些命令；`enabled=0` 也可以在设置页的开关里完成。

## 4. Settings 内的入口

### 4.1 逐应用规则

设置 → 应用通知管理 → 选择应用 → 通知页底部新增：

```
不重要通知
  通知过滤规则   自动（智能判断） / 重要（始终提醒） / 不重要（收纳到「更多通知」）
```

写入键：`hyperos_notimportant_rule_<pkg>`，值 `0/1/-1`。

类别页底部同样新增：

```
不重要通知
  类别过滤规则   自动（跟随应用规则） / 重要（始终提醒） / 不重要（收纳到「更多通知」）
```

写入键：`hyperos_notimportant_channels_<pkg>`，值为 JSON（如 `{"mipush|com.ss.android.ugc.aweme|100681":-1}`），未出现的类别即自动。选择「自动」会移除对应条目。

### 4.2 模块设置二级页

OS4 的「通知与状态栏」页面（`NotificationStatusBarSettings`）底部新增一级入口「不重要通知」；点击后进入独立的二级页面：

```
常规
  启用不重要通知            总开关；关闭后系统恢复原生行为
  智能自动分类              按类别/关键词/点击历史判断；关闭后只执行逐应用规则
  沿用系统折叠设置          保留系统或旧版 MIUI 的逐应用折叠状态
分类参数
  首次通知保护              新应用前 N 条始终重要，默认 3 条
  新应用学习期              安装后 N 天内不自动收纳，默认 7 天
  收纳阈值                  分数低于该值才收纳；调高→少收纳，调低→多收纳
维护与诊断
  立即重新分类              对现有通知重新套用规则
  清除学习数据              清空发送/点击统计，重新开始学习
  详细日志                  在 LSPosed 日志中输出判定细节
  恢复默认设置              只重置开关与参数，不清除逐应用规则
说明
  澎湃OS-不重要通知 0.5.0   模块不会拦截通知，只调用系统原生折叠/静音能力
```

| 设置项 | 键 | 默认 | 说明 |
|---|---|---|---|
| 启用不重要通知 | `hyperos_notimportant_enabled` | 开 | 模块总开关 |
| 智能自动分类 | `hyperos_notimportant_auto` | 开 | 关闭后只执行逐应用规则/原生规则，不做自动打分 |
| 首次通知保护 | `hyperos_notimportant_first_count` | 3 | 每个应用前 N 条始终重要，防新应用误收 |
| 新应用学习期 | `hyperos_notimportant_learning_days` | 7 天 | 学习期内不自动收纳 |
| 收纳阈值 | `hyperos_notimportant_threshold` | 40 | 分数达到阈值才收纳；调高→少收纳，调低→多收纳 |
| 沿用系统折叠设置 | `hyperos_notimportant_respect_native_fold` | 开 | 沿用原生/旧版 MIUI 的逐应用折叠设置 |
| 详细日志 | `hyperos_notimportant_verbose` | 关 | 输出更多判定细节 |
| 立即重新分类 | `hyperos_notimportant_reclassify` | - | 对当前所有通知重新套用规则（时间戳触发器） |
| 清除学习数据 | `hyperos_notimportant_clear_stats` | - | 清空发送/点击统计，并重新开始学习 |
| 恢复默认设置 | - | - | 只重置上方参数，不清除逐应用规则 |

旧版 `MiuiStatusBarSettings` 页面的「通知折叠」行也会被接管（若设备仍使用该页面）：

- 显示模块当前状态：`开启` / `开启（试运行）` / `关闭`
- 点击切换 `hyperos_notimportant_enabled`
- 不再跳转缺失的 `com.miui.notification...FoldSettingsFragment`

### 4.3 长按通知菜单

长按通知（或展开悬浮菜单）后，原有「收纳到更多通知 / 不收纳」项会替换为一个状态按钮；按钮行下方另有一条类别操作条：

- 应用按钮：当前未折叠显示「设为不重要」，写入 `hyperos_notimportant_rule_<pkg> = -1`；已折叠显示「设为重要」，写入 `1`
- 类别操作条：第一行显示 `类别：<名称>`（过长自动滚动），第二行按该类别当前状态显示「设为重要 / 设为不重要」，写入 `hyperos_notimportant_channels_<pkg>`；无类别时禁用
- 类别规则优先于应用按钮与自动判定；显式「重要」规则优先于系统折叠标记，避免状态显示错误

按钮不依赖原生 `canCustomFold`（它要求 `contentView != null`），因此第三方推送、无 `contentView` 的通知也能直接设置。媒体、通话、闹钟、前台服务、系统通知等硬重要类型不显示该按钮。

## 5. 配置键（Settings.Secure）

| 键 | 默认 | 说明 |
|---|---|---|
| `hyperos_notimportant_enabled` | `1` | 模块总开关 |
| `hyperos_notimportant_auto` | `1` | 智能自动分类开关 |
| `hyperos_notimportant_dry_run` | `0` | 只记录，不改变状态（调试用） |
| `hyperos_notimportant_verbose` | `0` | 详细日志 |
| `hyperos_notimportant_first_count` | `3` | 新应用首批保护条数 |
| `hyperos_notimportant_learning_days` | `7` | 新应用学习期 |
| `hyperos_notimportant_threshold` | `40` | 判定为不重要的分数阈值 |
| `hyperos_notimportant_respect_native_fold` | `1` | 尊重原生 `mShouldCustomFold` |
| `hyperos_notimportant_reclassify` | 无 | 写入时间戳触发一次全量重新分类 |
| `hyperos_notimportant_clear_stats` | 无 | 写入时间戳触发清空学习数据 |
| `hyperos_notimportant_rule_<pkg>` | 无 | `1` 重要 / `0` 自动 / `-1` 不重要 |
| `hyperos_notimportant_channels_<pkg>` | 无 | JSON，类别 ID → `1` 重要 / `-1` 不重要；无条目即自动 |

推荐先用默认值；误收多时提高「收纳阈值」（例如 50/60），漏收多时降低（例如 30）。

## 6. 判定顺序

1. 模块逐类别规则（`hyperos_notimportant_channels_<pkg>`）；
2. 模块逐应用规则（`1` / `-1`）；
3. 模块无规则时兼容原生 `_customFold` / `_importance`；
4. 硬重要：前台服务、ongoing、`FLAG_NO_CLEAR`、全屏 Intent、来电/闹钟/提醒/日程、媒体、`miui.isPersistent`；
5. 若「智能自动分类」关闭，直接按重要处理；
6. 首批 N 条保护；
7. 新应用学习期（按 `PackageInfo.firstInstallTime`，清除学习数据后从清除时刻重新计时）；
8. 原生运行时折叠意图 `mShouldCustomFold`（可关）；
9. 打分：类别、关键词、渠道重要度、重要会话、CTR、最近点击、发送量。

详细设计见 `docs/plan_notimportant_os4.md`。

## 7. 日志

LSPosed 日志中过滤：

```
hyperOSNotImportant
```

关键行：

```
DRY pkg=com.x key=... fold=true reason=score=70 nativeFold=false nativeWantFold=false cat=promo sent=12 clicks=0 ctr=0.00
APPLY ...
suppress alert key=...
suppress HUN key=...
hide keyguard key=...
injected rule ui for com.x
menu button injected pkg=com.x channel=聊天通知 folded=false label=设为不重要
menu rule com.x -> -1
channel rule com.x / mipush|com.x|100681 -> -1
menu channel rule com.x / mipush|com.x|100681 -> -1
```

也可用 logcat 观察（LSPosed 会把模块日志写入自身日志）：

```bash
adb logcat -s LSPosed
```

## 8. 构建

沙箱/本地需要：

- JDK 17+
- Android SDK Platform 37、Build-Tools 37.0.0
- Xposed API 82 jar（`libs/api-82.jar`）

```bash
export ANDROID_HOME=/opt/android-sdk
./build_apk.sh
# 输出 hyperOSNotImportant-<version>.apk 和 hyperOSNotImportant-<version>-apk.zip
```

发布签名：把 `release.keystore` 和 `release.properties` 放到 `keystore/`（已在 `.gitignore` 中排除），脚本会自动使用发布密钥；没有该文件时退回 debug 签名并给出警告。`release.properties` 格式：

```properties
storeFile=release.keystore
keyAlias=notimportant
storePassword=***
keyPassword=***
```

也可以直接用 Android Studio 打开本工程（AGP 8.13.x / Gradle 8.13，`compileSdk 37`）。

## 9. 发布

- GitHub 源码与 Release：<https://github.com/soulpursuit/hyperOSNotImportant>
- LSPosed 模块仓库：<https://github.com/Xposed-Modules-Repo/io.github.soulpursuit.notimportant>
- 发布 APK 使用 `keystore/release.keystore` 签名（密钥与密码不随源码分发，请自行备份）。

## 10. 已知限制 / 后续

- 通知内容更新（`onEntryUpdated`）已接入 collection listener：更新后会重新分类，显式规则变化时也会展开/折叠。
- 长按菜单按钮在菜单创建时注入；更新模块后需重启 SystemUI（或手机）才生效。
- 无 `contentView` 的通知不参与自动打分（避免误收），但显式「不重要」规则、长按菜单按钮、原生 `_customFold` / `_importance` 仍会折叠。
- group summary 本身不折叠；只抑制“所有子通知均已折叠”的 summary 提醒。
- 「更多通知」内的分组只对系统中本来就按组收发的通知生效（同一 `groupKey`，如聊天应用的多条消息、同一应用的自动分组）。原本没有分组的孤立通知仍是单行，不会强行按包名合成组。
- 暂不处理状态栏图标、角标、气泡的隐藏。
- 暂不支持工作资料/多用户独立规则（当前以 `Settings.Secure` 当前用户为准）。
- 不 hook `system_server`；声音/振动抑制依赖 SystemUI 的 `MiuiAlertManager` 早期折叠。
- 国际版/Lite 版 `shouldSuppressFold() == true` 时模块自动跳过 SystemUI hook。
