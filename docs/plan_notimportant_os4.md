# HyperOS 4「不重要通知」LSPosed 模块实施方案

> 目标设备：Xiaomi 17 Pro Max（`popsicle`）  
> 目标系统：HyperOS 4 / OS4，Android 17，构建 `OS4.0.8.0.XPBCNXM`  
> 目标：通过 LSPosed 模块，在 OS4 上恢复旧版 MIUI「不重要通知」的核心体验，而不是修改系统 APK。  
> 本文中的类名、方法名、字段名均来自该构建的 `MiuiSystemUI.apk`、`Settings.apk`、`services.jar` 反编译/反汇编结果。

---

## 0. 结论摘要

推荐采用 **“SystemUI 内分类 + 原生折叠子系统承载 UI”** 的方案：

1. 在 `FoldCoordinator.scheduleHistoryNotification(NotificationEntry)` 执行后介入，对通知做分类，然后直接调用 `NotificationUtil.setFold(entry, true/false)`。
2. 对分类为“不重要”的通知，立即折叠并取消原生 6 小时折叠闹钟；对“重要”的通知，取消闹钟并保持展开。
3. 拦截原生 `FoldCoordinator.transferNotifications(...)`。该原生方法在当前构建中语义不可用：
   - `mode == 1` 会把匹配到的条目逐条**取反**（折叠的展开、展开的折叠）；
   - `mode != 1` 会把所有非 group summary **展开**，只保留已经折叠的 summary；
   - 全局开关的 `enable_fold` 和 `disable_fold` 都调用 `mode = 0`，所以原生全局开关实际上只能“全部展开”，不能“全部折叠”。
   因此模块必须自己实现规则变更后的迁移，并阻止原生观察者把状态改坏。
4. 复用 OS4 原生折叠 UI：
   - `FoldNotifControllerImpl` 的「更多通知」入口通知；
   - `FoldNotifManagerImpl` 的折叠页；
   - `FoldCoordinator.foldFilter` 的列表过滤；
   - 点击入口进入折叠页的原生逻辑。
   这样不需要重写列表 UI，风险最低。
5. 在提醒链路上补三处：
   - `MiuiAlertManager.buzzBeepBlink(entry)`：阻止不重要通知的声音/振动；
   - `VisualInterruptionDecisionProviderImpl.makeUnloggedHeadsUpDecision` / `makeAndLogHeadsUpDecision`：阻止 heads-up；
   - `KeyguardNotificationVisibilityProviderImpl.shouldHideNotification`：锁屏时强制隐藏。
   同时处理 group summary 的“所有子通知都已折叠”情况。
6. 规则存储使用 `Settings.Secure` 的模块私有键，而不是 `content://statusbar.notification`：
   - Settings 的清单没有 `com.android.systemui.permission.NOTIFICATION`，调用 provider 会失败；
   - 原生 provider 的 `setFoldImportance` 只写 SharedPreferences，不主动 `notifyChange`，观察者不一定触发；
   - `Settings.Secure` 两个进程都可读写（双方都有 `WRITE_SECURE_SETTINGS`），跨进程、跨 UID 最稳。
7. Settings 侧做两个入口：
   - `MiuiStatusBarSettings` 的「通知过滤」行改为模块总开关；
   - `AppNotificationSettings` 注入「不重要通知」规则（自动/重要/不重要）。
8. 长按通知菜单复用原生“收纳/不收纳”项，但把写入目标改为模块规则，避免原生 `_customFold` 与模块规则冲突。

建议先做 **Phase 0 只读 dry-run**，在本机验证分类分布、原生 `mShouldCustomFold` 比例、原生折叠是否已经存在，再开启实际折叠。当前构建的 `shouldSuppressFold()` 为 `MiuiConfigs.IS_INTERNATIONAL_BUILD || MIUI_LITE_V2`，中国版为 `false`，原生折叠链路是启用的，这一点是方案成立的前提。

---

## 1. 目标与范围

### 1.1 要恢复的行为

旧版 MIUI「不重要通知」的核心语义：

- 系统自动判断哪些通知“不重要”；
- 不重要通知不响铃、不振动、不弹 heads-up、不显示在锁屏；
- 被收纳到「不重要通知 / 更多通知」入口，用户点开后才看到；
- 支持单应用手动设置“重要 / 不重要 / 自动”；
- 有学习期和首批通知保护：
  - 新应用/新安装应用先学习约一周；
  - 每个应用前若干条（默认 3 条）通知默认重要；
  - 30 天无活跃的应用重新按新应用处理；
- 全局开关；
- 判断依据包括通知文本、应用历史点击率、通知量、频道/分组等。

### 1.2 不在 MVP 范围

- 重写通知中心列表 UI；
- 修改系统 APK、资源或签名；
- 在 `system_server` 内做完整分类；
- 云控/联网学习；
- 多设备同步规则；
- 对 Android 17 之前版本或其他 OEM ROM 的兼容。

### 1.3 设计原则

- **反射优先**：模块代码不直接 `import` SystemUI/MIUI/AndroidX 类，避免模块 ClassLoader 看不到目标类。
- **失败开放**：任何 hook 内部异常只记录日志，不抛出到目标进程；类/方法不存在时跳过而不是崩溃。
- **单一事实来源**：用户规则只存 `Settings.Secure`；原生 `_importance`/`_customFold` 只作为旧数据兼容读取。
- **原生优先**：折叠状态、入口通知、折叠页、列表过滤尽量复用 OS4 原生实现。
- **可回滚**：关模块/重启 SystemUI 即恢复原生行为，不写系统分区。

---

## 2. OS4 现状与逆向结论

### 2.1 原生折叠链路

已确认的关键类：

| 类 | 作用 |
|---|---|
| `com.android.systemui.statusbar.notification.collection.coordinator.FoldCoordinator` | 折叠协调器：监听通知、调度折叠、维护入口、过滤列表 |
| `com.android.systemui.statusbar.notification.history.FoldNotifControllerImpl` | 发送/取消「更多通知」入口通知 |
| `com.android.systemui.statusbar.notification.history.FoldNotifManagerImpl` | 折叠页状态、返回普通通知栏 |
| `com.android.systemui.controlcenter.shade.FoldNotificationHeaderController` | 折叠页顶部标题/返回/设置按钮 |
| `com.android.systemui.statusbar.notification.utils.NotificationUtil` | `setFold`、`shouldIgnoreEntry`、`canCustomFold` 等 |
| `com.android.systemui.statusbar.notification.policy.MiuiAlertManager` | MIUI 声音/振动/亮屏提醒入口 |
| `com.android.systemui.statusbar.notification.interruption.VisualInterruptionDecisionProviderImpl` | heads-up 决策 |
| `com.android.systemui.statusbar.notification.interruption.KeyguardNotificationVisibilityProviderImpl` | 锁屏可见性 |
| `com.miui.systemui.notification.MiuiBaseNotifUtil` | `shouldSuppressFold`、`isFoldEntrance`、用户判断等 |

核心字段/方法（均已在该构建中确认）：

```java
// FoldCoordinator
public final void scheduleHistoryNotification(NotificationEntry entry);
public final void transferNotifications(int mode, String tag, String reason);
public final void cancelScheduledTask(NotificationEntry entry);
public final void markEntryInfoWhenConfigChanged(NotificationEntry entry, boolean fold);
public final void invalidateListWithFold(String reason);
public final boolean shouldShow();

// NotificationUtil
public static void setFold(NotificationEntry entry, boolean fold);
public static boolean shouldIgnoreEntry(NotificationEntry entry);
public static boolean canCustomFold(NotificationEntry entry);
public static boolean isEmptySummary(NotificationEntry entry);

// MiuiAlertManager
public final void buzzBeepBlink(NotificationEntry entry);

// Keyguard
public final boolean shouldHideNotification(NotificationEntry entry, boolean lockedOrLocking);
public final boolean shouldHideNotification(NotificationEntry entry);
public final boolean isLockedOrLocking();

// HUN
public final DecisionImpl makeUnloggedHeadsUpDecision(NotificationEntry entry);
public final DecisionImpl makeAndLogHeadsUpDecision(NotificationEntry entry);
```

### 2.2 关键结论（带证据）

#### 结论 A：原生折叠过滤器和入口在 OS4 中国版是启用的

`MiuiBaseNotifUtil.shouldSuppressFold()` 的实现是：

```java
public static boolean shouldSuppressFold() {
    return MiuiConfigs.IS_INTERNATIONAL_BUILD || MiuiConfigs.MIUI_LITE_V2;
}
```

目标构建 `XPBCNXM` 是中国版，`IS_INTERNATIONAL_BUILD = false`；旗舰机 `MIUI_LITE_V2 = false`。  
因此 `FoldCoordinator` 的折叠监听、`foldFilter`、`FoldNotifControllerImpl` 入口通知、折叠页都处于可用状态。

`shouldSuppressFold()` **不是**“折叠页打开时”的动态判断，而是构建/机型开关。不要把它当成“当前是否正在折叠页”的状态。

#### 结论 B：`FoldCoordinator.scheduleHistoryNotification` 是理想的分类注入点

原生实现大致为：

```java
public final void scheduleHistoryNotification(NotificationEntry entry) {
    if (highPriorityHelper.isHighPriority(entry)) {
        cancelScheduledTask(entry);
        return;
    }
    boolean force = NotificationSettingsManager.sINSTANCE
            .mCustomFoldingWhiteListForce.contains(entry.mSbn.mPkgName);
    Notification n = entry.mSbn.getNotification();
    if (!MiuiBaseNotifUtil.shouldSuppressFold()
            && !force
            && n != null
            && n.contentView != null) {
        cancelScheduledTask(entry);
        if (!entry.mSbn.mIsFocusNotification && entry.mSbn.mShouldCustomFold) {
            NotificationUtil.setFold(entry, true);
        }
        return;
    }
    // 否则按 miui.fold.timeout / 历史超时（默认约 6 小时）安排闹钟
    ...
}
```

它在通知收集阶段（`NotifCollectionListener.onEntryAdded`）被调用，早于列表构建、行 inflate、提醒和 HUN。  
因此在这个方法之后设置 `mIsFold`，可以让后续的 `foldFilter`、`MiuiAlertManager`、HUN、锁屏路径都看到最终状态。

注意：原生方法可能已经因为 `mShouldCustomFold` 把通知折叠了；after hook 必须能**展开**它，而不是只做“折叠”。

#### 结论 C：原生 `transferNotifications` 不可直接复用

通过 baksmali 反汇编确认：

```java
// mode == 1
boolean target = !entry.mSbn.mIsFold;   // 折叠的展开，展开的折叠
markEntryInfoWhenConfigChanged(entry, target);

// mode != 1
// 非 group summary：target = false（展开）
// group summary：如果已经折叠则保持 true，否则 false
```

原生调用点只有两类：

1. `FoldCoordinator$registerNotifFoldListener$1.onChanged(boolean)`：
   - `enabled` 和 `disabled` 都调用 `transferNotifications(0, "UNIMPORTANT", "enable_fold"/"disable_fold")`；
   - 因为 `mode != 1`，实际效果是**把所有非 summary 通知展开**，并不能“全部折叠”。
2. `FoldCoordinator$customFoldObserver$1`：
   - `_importance == 1` → `transferNotifications(1, pkg, "recoverPkg")`；
   - `_importance == -1` → `transferNotifications(-1, pkg, "foldPkg")`；
   - 其他 → `transferNotifications(0, pkg, "fold_sys_commend")`；
   - 由于 `mode == 1` 是逐条取反，`recoverPkg` 会把未折叠的也折叠，语义错误；`foldPkg` 则只能展开，不能折叠。

因此：**模块必须拦截 `transferNotifications`，自己实现规则迁移；不能调用原生方法做批量折叠/展开。**

#### 结论 D：原生逐应用折叠 UI 是“被刻意关掉”的

Settings 中：

```java
com.android.settings.utils.StatusBarUtils.isUserFold(Context context) {
    return false;   // smali 中为 const/4 p0, 0x0; return p0
}
```

因此 `AppNotificationSettings.setupFold()` 永远走：

```java
removePreference("fold_category");
```

原生「通知过滤规则」入口不显示。

原生逐应用规则页面在：

```
com.miui.notification/miui.notification.management.activity.settings.AppNotificationRuleActivity
```

即 `com.miui.notification` APK。该 APK 未在已解包的 `system` / `system_ext` 中出现，可能位于 `product` 或 `mi_ext`，但模块不应依赖它存在。

#### 结论 E：Settings 调用原生 provider 会失败

`NotificationProvider` 清单声明：

```xml
<provider
    android:name="com.android.systemui.statusbar.notification.NotificationProvider"
    android:authorities="keyguard.notification;statusbar.notification;com.miui.notification.notificationUsage"
    android:exported="true"
    android:permission="com.android.systemui.permission.NOTIFICATION" />
```

Settings 清单没有声明 `com.android.systemui.permission.NOTIFICATION`，只有 `WRITE_SECURE_SETTINGS`。  
`NotificationSettingsHelper.call(...)` 内部 `catch (Exception)` 后返回 `null`，所以原生 `getFoldImportance` / `setFoldImportance` 在 Settings 中会静默失败。

另外，provider 的 `setFoldImportance` 只执行：

```java
Prefs.getNotif(context).edit().putInt(pkg + "_importance", value).apply();
```

没有 `notifyChange`，因此即使写入成功，`FoldCoordinator` 的 `URI_FOLD_IMPORTANCE` ContentObserver 也不一定收到。

**结论：模块规则不能存 `_importance` 并依赖原生观察者，必须用模块自己的存储和迁移逻辑。**

#### 结论 F：原生逐应用 `_customFold` 是另一条可用路径

`MiuiNotificationMenuRow.saveCustomFold(ExpandedNotification, int)`：

- 写 `<targetPackage>_customFold`；
- `-1` 表示折叠，`1` 表示不折叠；
- 然后 `notifyChange(URI_CUSTOM_FOLD, ...)`；
- `FoldCoordinator$customFoldObserver$1` 收到后：
  - `-1`：对未折叠的非 summary 条目 `setFold(true)`，并设置 `mShouldCustomFold = true`；
  - `1`：对已折叠条目 `setFold(false)`，并设置 `mShouldCustomFold = false`。

这条路径本身是工作的。模块可以复用它做“长按菜单”的逐应用开关，但为了避免和 `Settings.Secure` 规则冲突，建议**拦截 `saveCustomFold`，改为写模块规则**。

#### 结论 G：提醒链路有多个入口，需要逐个补

- `MiuiAlertManager.buzzBeepBlink(entry)` 会先检查 `entry.mSbn.mIsFold`；折叠的条目直接 return，所以提前折叠可以抑制声音/振动。
- 但 **group summary** 自己的 `mIsFold` 可能为 `false`，而它的子通知都已经折叠；它仍可能触发提醒。需要在 `buzzBeepBlink` 前补“summary 的所有子通知都已折叠”判断。
- HUN 走 `VisualInterruptionDecisionProviderImpl`，与折叠状态无关，需要单独 hook。
- 锁屏走 `KeyguardNotificationVisibilityProviderImpl.shouldHideNotification`，需要单独 hook。
- 重要通知的 full-screen intent 可能不经过 HUN 决策，需要后续验证。

#### 结论 H：原生入口/折叠页不依赖 `user_fold`

`FoldCoordinator`、`FoldNotifControllerImpl`、`NotificationClicker` 的折叠页打开逻辑都没有检查 `Settings.Global "user_fold"`。  
`StatusBarUtils.isUserFold` 只是 Settings 侧 UI 的桩。  
所以模块不需要改 `user_fold` 就能使用原生入口/折叠页。

---

## 3. 总体架构

```
应用发通知
   │
   ▼
NotificationManagerService
   │  (system_server)
   ▼
SystemUI NotifCollection / NotifPipeline
   │
   ├─ FoldCoordinator.collectionListener.onEntryAdded
   │      ├─ NotificationUtil.setFold(entry, false)
   │      └─ scheduleHistoryNotification(entry)
   │             │
   │             ▼
   │      [模块 after hook]
   │             ├─ 读取 Settings.Secure 规则
   │             ├─ 读取模块统计（发送/点击/首次/最后）
   │             ├─ 读取原生 mShouldCustomFold / _customFold / _importance
   │             ├─ 分类：IMPORTANT / UNIMPORTANT
   │             ├─ NotificationUtil.setFold(entry, fold)
   │             └─ FoldCoordinator.cancelScheduledTask(entry)
   │
   ├─ FoldCoordinator.foldFilter
   │      └─ 普通通知栏隐藏 folded 非 summary；折叠页只显示 folded
   │
   ├─ FoldNotifControllerImpl.checkFoldEntrance(shouldShow())
   │      └─ 发送/取消「更多通知」入口通知
   │
   ├─ MiuiAlertManager.buzzBeepBlink
   │      └─ [模块 before hook] 不重要 → 跳过
   │
   ├─ VisualInterruptionDecisionProviderImpl
   │      └─ [模块 after hook] 不重要 → shouldInterrupt=false
   │
   └─ KeyguardNotificationVisibilityProviderImpl
          └─ [模块 after hook] 锁屏时不重要 → 隐藏
```

规则变更（Settings 或长按菜单）：

```
Settings / 长按菜单
   │ 写 Settings.Secure
   ▼
SystemUI ContentObserver
   │
   ▼
模块重新分类该包/全部条目
   ├─ markEntryInfoWhenConfigChanged(entry, fold)
   ├─ cancelScheduledTask(entry)
   ├─ invalidateListWithFold(reason)
   └─ checkFoldEntrance(shouldShow(), user)
```

### 3.1 模块职责边界

模块负责：

- 判断每条通知是否“不重要”；
- 设置/清除 `mIsFold`；
- 取消原生延迟折叠闹钟；
- 规则变更后的状态迁移；
- 提醒/HUN/锁屏抑制；
- Settings UI 注入；
- 统计学习。

模块不负责：

- 发送入口通知（原生 `FoldNotifControllerImpl` 负责）；
- 折叠页布局/点击进入（原生负责）；
- 列表过滤（原生 `foldFilter` 负责）；
- 修改通知 Row 布局；
- 拦截通知的发布/删除。

---

## 4. Hook 清单

> 所有 hook 都必须先检查：模块已启用、非 dry-run、目标构建匹配、`MiuiBaseNotifUtil.shouldSuppressFold() == false`。  
> 任何异常只记录日志，不向外抛。

### 4.1 核心折叠

| # | 类#方法 | 时机 | 作用 |
|---|---|---|---|
| 1 | `FoldCoordinator#scheduleHistoryNotification(NotificationEntry)` | after | **核心入口**：分类、`setFold`、取消闹钟 |
| 2 | `FoldCoordinator#transferNotifications(int, String, String)` | before | 拦截原生全局/逐应用迁移，执行模块语义，`setResult(null)` |
| 3 | `FoldCoordinator#attach(NotifPipeline)` | after | 注册 `Settings.Secure` ContentObserver，保存 coordinator 引用 |

#### Hook 1 细节

```java
XposedHelpers.findAndHookMethod(
    "com.android.systemui.statusbar.notification.collection.coordinator.FoldCoordinator",
    lpparam.classLoader,
    "scheduleHistoryNotification",
    entryClass,
    new XC_MethodHook() {
        @Override protected void afterHookedMethod(MethodHookParam param) {
            if (!Config.enabled() || Config.dryRun()) return;
            Object coordinator = param.thisObject;
            Object entry = param.args[0];
            try {
                Classifier.classifyAndApply(coordinator, entry);
            } catch (Throwable t) {
                Log.e(TAG, "schedule hook", t);
            }
        }
    });
```

`classifyAndApply` 的关键步骤：

```java
if (!Eligibility.canManage(coordinator, entry)) return;

Decision d = Classifier.decide(coordinator, entry);
boolean current = XposedHelpers.getBooleanField(entrySbn, "mIsFold");

// 原生可能已经因 mShouldCustomFold 折叠；这里允许展开
if (d.fold != current) {
    XposedHelpers.callMethod(coordinator, "markEntryInfoWhenConfigChanged", entry, d.fold);
    // 或 NotificationUtil.setFold(entry, d.fold)
}

// 无论重要/不重要，都取消原生延迟折叠闹钟
XposedHelpers.callMethod(coordinator, "cancelScheduledTask", entry);

// 记录模块折叠集合，供总开关关闭时恢复
ModuleState.onDecision(entry, d.fold);
```

注意：

- 不要调用 `NotificationUtil.shouldIgnoreEntry(entry)` 来做二次判断。它内部包含 `mIsFold`，对已经折叠的条目会返回 `true`，导致无法展开。
- eligibility 要自己实现，见 4.1.1。
- `markEntryInfoWhenConfigChanged` 会同时更新 `mIsFold`、`miui.unimportant` extras，并刷新已存在的菜单行；新通知行通常为 null，也没有问题。

##### 4.1.1 Eligibility

```java
static boolean canManage(FoldCoordinator c, NotificationEntry e) {
    ExpandedNotification sbn = e.mSbn;
    if (sbn == null) return false;

    Notification n = sbn.getNotification();
    String pkg = sbn.getPackageName();
    if (n == null || pkg == null) return false;
    if (MiuiBaseNotifUtil.isFoldEntrance(n)) return false;
    if ("android".equals(pkg) || "com.android.systemui".equals(pkg)) return false;
    if (sbn.mIsFocusNotification) return false;
    if (n.isMediaNotification()) return false;
    if (n.isGroupSummary()) return false;
    if (coordinator.highPriorityHelper.isHighPriority(e)) return false;
    if (!MiuiBaseNotifUtil.isSameUser(sbn, userTracker.getUserId())) return false;

    // 保守策略：没有 contentView 的通知不做自动折叠。
    // 用户显式设“不重要”时可以另行允许。
    if (n.contentView == null) return false;

    return true;
}
```

补充：

- `mCustomFoldingWhiteListForce` 的包：原生不立即折叠，但会安排 6 小时闹钟。模块是否管理？
  - MVP 建议：如果包在 force 白名单中，也按普通条目分类并取消闹钟，避免 6 小时后突然折叠。
  - 如果希望完全尊重原生，可在 Phase 0 观察后再决定。
- group summary 不管理；它的子通知逐个管理。summary 的提醒抑制由 4.2 处理。

#### Hook 2 细节

```java
XposedHelpers.findAndHookMethod(
    CLS_FOLD_COORDINATOR, cl,
    "transferNotifications",
    int.class, String.class, String.class,
    new XC_MethodHook() {
        @Override protected void beforeHookedMethod(MethodHookParam param) {
            if (!Config.enabled() || Config.dryRun()) return;

            int mode = (Integer) param.args[0];
            String tag = (String) param.args[1];
            String reason = (String) param.args[2];

            // 原生全局开关：把“通知过滤”开/关都变成“全部展开”，模块不采用
            if ("enable_fold".equals(reason) || "disable_fold".equals(reason)) {
                param.setResult(null);
                return;
            }

            // 原生逐应用 _importance 观察者
            if ("recoverPkg".equals(reason)
                    || "foldPkg".equals(reason)
                    || "fold_sys_commend".equals(reason)) {
                Rule rule = "recoverPkg".equals(reason) ? Rule.IMPORTANT
                          : "foldPkg".equals(reason) ? Rule.UNIMPORTANT
                          : Rule.AUTO;
                Rules.applyPackageRule((FoldCoordinatorRef) param.thisObject, tag, rule, reason);
                param.setResult(null);
                return;
            }

            // 未知调用：记录后放行，保证未来兼容
            Log.w(TAG, "unknown transfer: mode=" + mode + " tag=" + tag + " reason=" + reason);
        }
    });
```

`Rules.applyPackageRule(coordinator, pkg, rule, reason)`：

```java
List<NotificationEntry> entries = pipeline.getAllNotifs();
for (NotificationEntry e : entries) {
    if (!e.mSbn.getPackageName().equals(pkg)) continue;
    if (!sameUser(e)) continue;
    if (!Eligibility.canManage(coordinator, e)) continue;

    Decision d = decideWithRule(e, rule);
    if (d.fold != e.mSbn.mIsFold) {
        markEntryInfoWhenConfigChanged(e, d.fold);
    }
    cancelScheduledTask(e);
}
invalidateListWithFold(reason);
checkFoldEntrance(shouldShow(), userHandle);
if (foldManager.isShowingFold && !shouldShow()) {
    foldManager.back2Shade(true);
}
```

注意：

- `transferNotifications` 是 `void`，`param.setResult(null)` 可阻止原方法。
- 如果 `tag` 为 `null`/空，直接放行或忽略，避免空指针。
- 原生 `transferNotifications` 开头还有 `shouldSuppressFold()` 检查；模块中国版为 false，不影响。
- 不要递归调用 `transferNotifications`。

#### Hook 3 细节：Secure 观察者

```java
XposedHelpers.findAndHookMethod(
    CLS_FOLD_COORDINATOR, cl, "attach",
    pipelineClass,
    new XC_MethodHook() {
        @Override protected void afterHookedMethod(MethodHookParam param) {
            Object coordinator = param.thisObject;
            ModuleState.installObserver(coordinator);
        }
    });
```

`installObserver`：

```java
ContentResolver cr = coordinator.context.getContentResolver();
ContentObserver observer = new ContentObserver(coordinator.handler) {
    @Override public void onChange(boolean selfChange, Uri uri) {
        String key = uri == null ? null : uri.getLastPathSegment();
        if (key == null) return;
        if (key.startsWith(RULE_PREFIX)) {
            String pkg = key.substring(RULE_PREFIX.length());
            Rules.applyPackageRule(coordinator, pkg, Rules.readRule(pkg), "secure_rule");
        } else if (key.equals(KEY_ENABLED)) {
            Rules.onEnabledChanged(coordinator);
        } else if (key.equals(KEY_DRY_RUN)
                || key.equals(KEY_FIRST_COUNT)
                || key.equals(KEY_LEARNING_DAYS)
                || key.equals(KEY_THRESHOLD)) {
            Config.reload();
            Rules.reclassifyAll(coordinator, "secure_config");
        }
    }
};
cr.registerContentObserver(Settings.Secure.CONTENT_URI, true, observer);
```

注意：

- `Settings.Secure.CONTENT_URI` + `notifyForDescendants=true` 会收到所有 Secure 变更，回调里先快速过滤前缀。
- 观察者只注册一次；`attach` 可能因进程重建多次，用 `Map<Object, ContentObserver>` 或 coordinator 字段去重。
- 规则变更可能连续触发多次，用 `handler.postDelayed(..., 100ms)` 合并。
- 刚 attach 时 pipeline 里可能还没有条目；新条目会走 `scheduleHistoryNotification`。如果需要在 attach 后处理已有条目，可延迟 1 秒执行一次 `reclassifyAll`，但要避免与启动流程竞争。

### 4.2 提醒抑制

| # | 类#方法 | 时机 | 作用 |
|---|---|---|---|
| 4 | `MiuiAlertManager#buzzBeepBlink(NotificationEntry)` | before | 不重要/子通知全折叠的 summary → 跳过原始方法 |
| 5 | `VisualInterruptionDecisionProviderImpl#makeUnloggedHeadsUpDecision(NotificationEntry)` | after | 返回 `shouldInterrupt=false` 的新 DecisionImpl |
| 6 | `VisualInterruptionDecisionProviderImpl#makeAndLogHeadsUpDecision(NotificationEntry)` | after | 同上 |
| 7 | `KeyguardNotificationVisibilityProviderImpl#shouldHideNotification(NotificationEntry, boolean)` | after | 锁屏时强制 `true` |
| 8 | `KeyguardNotificationVisibilityProviderImpl#shouldHideNotification(NotificationEntry)` | after | 锁屏时强制 `true` |

#### Hook 4

```java
if (!Config.enabled() || Config.dryRun()) return;
if (isEffectivelyUnimportant(entry)) {
    param.setResult(null);
}
```

`isEffectivelyUnimportant(entry)`：

```java
if (entry == null) return false;
if (entry.mSbn.mIsFold) return true;

if (entry.isSummaryWithChildren()) {
    List<NotificationEntry> children = entry.getAttachedNotifChildren();
    if (children != null && !children.isEmpty()) {
        for (NotificationEntry child : children) {
            if (!child.mSbn.mIsFold) return false;
        }
        return true;
    }
}

// 可选：如果决策缓存里是 UNIMPORTANT，但还没 setFold，也返回 true
return ModuleState.isCachedUnimportant(entry.key);
```

注意：

- `entry.getAttachedNotifChildren()` 可能为 null 或空；要保护。
- 不要对 `mIsFold` 的 summary 重复处理；原生已经会 return。
- 如果 summary 有重要子通知，不要跳过，让原生按组提醒。

#### Hook 5/6

`DecisionImpl` 是 `VisualInterruptionDecisionProviderImpl` 的非静态内部类，字段为 `final`：

```java
public final class DecisionImpl {
    public final String logReason;
    public final boolean shouldInterrupt;
}
```

不要用反射改 final 字段。直接在 after hook 里构造一个新的：

```java
Class<?> decisionCls = XposedHelpers.findClass(
    "com.android.systemui.statusbar.notification.interruption."
        + "VisualInterruptionDecisionProviderImpl$DecisionImpl",
    cl);

Object suppressed = XposedHelpers.newInstance(
    decisionCls,
    param.thisObject,              // 非静态内部类的 outer 实例
    "module: unimportant",
    false);

param.setResult(suppressed);
```

如果构造函数签名在不同构建中变化，先枚举 `decisionCls.getDeclaredConstructors()`，选择第一个参数为 outer 类型、后续为 `String, boolean` 的构造器。

`makeAndLogHeadsUpDecision` 的原始方法可能在返回前已经记录了“会打断”的日志；after hook 替换返回值后，实际行为被抑制，但日志仍可能显示原决策。MVP 可接受；Phase 4 可改为 hook `makeLoggablePeekDecision` 或 `logDecision` 让日志一致。

#### Hook 7/8

两参数版本：

```java
NotificationEntry entry = (NotificationEntry) param.args[0];
boolean lockedOrLocking = (Boolean) param.args[1];
if (Config.enabled() && !Config.dryRun()
        && lockedOrLocking
        && isEffectivelyUnimportant(entry)) {
    param.setResult(true);
}
```

单参数版本：

```java
NotificationEntry entry = (NotificationEntry) param.args[0];
boolean locked = (Boolean) XposedHelpers.callMethod(param.thisObject, "isLockedOrLocking");
if (Config.enabled() && !Config.dryRun()
        && locked
        && isEffectivelyUnimportant(entry)) {
    param.setResult(true);
}
```

如果单参数版本内部调用两参数版本，两个 hook 会叠加；结果一致，不会出错。

### 4.3 统计

| # | 类#方法 | 时机 | 作用 |
|---|---|---|---|
| 9 | `NotificationStatImpl#onClick(ExpandableNotificationRow, String)` | after | 记录点击，用于 CTR |

发送计数不需要单独 hook `onArrive`；在 `scheduleHistoryNotification` after hook 里按 `(key, postTime)` 去重记录，更可靠。

`onClick` 获取 entry：

```java
Object row = param.args[0];
Object entry = null;
try {
    entry = XposedHelpers.callMethod(row, "getEntry");
} catch (Throwable ignored) {
    entry = XposedHelpers.getObjectField(row, "mEntry");
}
if (entry != null) {
    Stats.recordClick(entry);
}
```

注意：

- `ExpandableNotificationRow` 可能没有公开 `getEntry()`，用字段兜底。
- 点击来源 `source` 为 `"item"`；折叠页来源在 `NotificationStatImpl` 内部会映射为 `"UNIMPORTANT"`，但 `onClick` 的入参仍是 `"item"`。模块不需要区分，点击都算兴趣。
- 不记录系统通知和 fold entrance 的点击。

### 4.4 Settings hook

| # | 类#方法 | 时机 | 作用 |
|---|---|---|---|
| 10 | `com.android.settings.notification.app.AppNotificationSettings#onResume()` | after | 注入逐应用“不重要通知”规则 |
| 11 | `com.android.settings.MiuiStatusBarSettings#updateNotificationFold()` | after | 把「通知过滤」值显示为模块开关 |
| 12 | `com.android.settings.MiuiStatusBarSettings#onPreferenceTreeClick(PreferenceScreen, Preference)` | before | 拦截「通知过滤」点击，写模块总开关，阻止跳转缺失的 `FoldSettingsFragment` |
| 13 | `MiuiNotificationMenuRow#saveCustomFold(ExpandedNotification, int)` | before | 长按菜单写入模块规则，阻止原生 `_customFold`（Phase 3） |
| 14 | `MiuiNotificationMenuRow#createMenuViews(boolean)` | after | 可选：更新菜单文案/图标（Phase 3/4） |

#### 逐应用规则 UI

在 `AppNotificationSettings.onResume` after hook 中：

```java
String pkg = (String) XposedHelpers.getObjectField(thisObject, "mPkg");
if (TextUtils.isEmpty(pkg)) return;
if (XposedHelpers.callMethod(thisObject, "findPreference", "hyperos_fold_rule") != null) {
    updateRulePreference(pref, pkg);
    return;
}

Context ctx = (Context) XposedHelpers.callMethod(thisObject, "getContext");
PreferenceScreen screen = (PreferenceScreen)
        XposedHelpers.callMethod(thisObject, "getPreferenceScreen");

Class<?> categoryCls = XposedHelpers.findClass(
        "androidx.preference.PreferenceCategory", cl);
Class<?> listPrefCls = XposedHelpers.findClass(
        "androidx.preference.ListPreference", cl);

Object category = XposedHelpers.newInstance(categoryCls, ctx);
XposedHelpers.callMethod(category, "setKey", "hyperos_fold_category");
XposedHelpers.callMethod(category, "setTitle", "不重要通知");
XposedHelpers.callMethod(category, "setOrder", 1000);
XposedHelpers.callMethod(screen, "addPreference", category);

Object list = XposedHelpers.newInstance(listPrefCls, ctx);
XposedHelpers.callMethod(list, "setKey", "hyperos_fold_rule");
XposedHelpers.callMethod(list, "setTitle", "通知过滤规则");
XposedHelpers.callMethod(list, "setEntries", new CharSequence[]{
        "自动（智能判断）", "重要（始终提醒）", "不重要（收纳）"
});
XposedHelpers.callMethod(list, "setEntryValues", new CharSequence[]{
        "0", "1", "-1"
});
XposedHelpers.callMethod(list, "setPersistent", false);
XposedHelpers.callMethod(list, "setDefaultValue", "0");
XposedHelpers.callMethod(list, "setValue", Rules.readRuleString(pkg));
XposedHelpers.callMethod(list, "setSummary", "%s");

Object listener = Proxy.newProxyInstance(
        cl,
        new Class[]{ XposedHelpers.findClass(
                "androidx.preference.Preference$OnPreferenceChangeListener", cl) },
        (proxy, method, args) -> {
            String value = String.valueOf(args[1]);
            Rules.writeRule(pkg, value);   // Settings.Secure
            return true;
        });

XposedHelpers.callMethod(list, "setOnPreferenceChangeListener", listener);
XposedHelpers.callMethod(category, "addPreference", list);
```

要点：

- `PreferenceCategory` / `ListPreference` 必须从 Settings 的 ClassLoader 加载，不能直接 `import`。
- 用动态代理实现 `Preference.OnPreferenceChangeListener`，避免模块 ClassLoader 与 Settings 的 AndroidX 类不一致。
- `setPersistent(false)` 避免 AndroidX 自己再写一份 SharedPreferences。
- 当前值读取 `Settings.Secure`；如果键不存在，可尝试读原生 `miui.util.NotificationFilterHelper.getImportance(context, pkg)`，失败则按 `0` 显示。
- 如果 `NotificationSettingsHelper.isFoldable(context, pkg)` 为 false（系统不可折叠包），可以隐藏该分类；MVP 可先都显示，分类器会跳过系统包。
- 多次 `onResume` 不能重复添加；用 `findPreference("hyperos_fold_rule")` 去重。
- 规则值写 `"0"` 也要落库（不要删除键），表示“自动并覆盖原生旧规则”。

#### 全局开关 UI

`MiuiStatusBarSettings` 中：

```java
private void updateNotificationFold() {
    if (mNotificationFold != null) {
        mNotificationFold.setValue(StatusBarUtils.isUserFold(...) ? R.string.on : R.string.off);
    }
}
```

after hook：

```java
Object pref = XposedHelpers.getObjectField(thisObject, "mNotificationFold");
if (pref != null) {
    boolean on = Config.enabled();
    // ValuePreference.setValue(CharSequence) 或 setValue(int)
    XposedHelpers.callMethod(pref, "setValue", on ? "开启" : "关闭");
    XposedHelpers.callMethod(pref, "setSummary", "智能收纳不重要通知");
}
```

`onPreferenceTreeClick` before hook：

```java
Object pref = param.args[1];
String key = (String) XposedHelpers.callMethod(pref, "getKey");
if ("notification_fold".equals(key)) {
    boolean next = !Config.enabled();
    Settings.Secure.putString(resolver, KEY_ENABLED, next ? "1" : "0");
    Toast.makeText(ctx, next ? "不重要通知已开启" : "不重要通知已关闭",
            Toast.LENGTH_SHORT).show();
    param.setResult(true);   // 阻止跳转 com.miui.notification...FoldSettingsFragment
}
```

注意：

- 该行在国际版会被 `setupNotificationFold()` 移除；目标中国版存在。
- 如果某些构建中该行不存在，模块仍可通过 adb 写 `Settings.Secure`；Phase 4 可考虑在 `MiuiStatusBarSettings` 中动态添加一行。
- 原生点击会 `startFragment(... "com.miui.notification.management.fragment.FoldSettingsFragment")`；该 APK 不在 system/system_ext，必须拦截，否则可能报 `ActivityNotFoundException` 或无反应。

#### 长按菜单（Phase 3）

原生 `MiuiNotificationMenuRow.createMenuViews` 在 `shouldSuppressFold() == false && NotificationUtil.canCustomFold(entry)` 时添加一项：

- 当前折叠：`miui_notification_menu_custom_unfold`（不收纳）
- 当前展开：`miui_notification_menu_custom_fold`（收纳到“更多通知”）
- 点击调用 `saveCustomFold(sbn, -1/1)`。

模块 hook `saveCustomFold` before：

```java
if (!Config.enabled() || Config.dryRun()) return;

ExpandedNotification sbn = (ExpandedNotification) param.args[0];
int nativeValue = (Integer) param.args[1];   // -1 fold, 1 unfold
String pkg = sbn.getTargetPackageName();

Rules.writeRule(pkg, nativeValue == -1 ? "-1" : "1");
param.setResult(null);   // 阻止原生 _customFold 写入和 URI_CUSTOM_FOLD 通知
```

这样长按菜单和 Settings 页面共用 `Settings.Secure` 规则；`Settings.Secure` 观察者会自动重新分类该包。

可选：hook `createMenuViews` after，把标题从“收纳到‘更多通知’”改为“收纳到‘不重要通知’”；不改也能用。

---

## 5. 分类器设计

### 5.1 输入

从 `NotificationEntry` 反射获取：

```java
ExpandedNotification sbn = entry.mSbn;
Notification n = sbn.getNotification();
String pkg = sbn.getPackageName();
String key = sbn.getKey();
long postTime = sbn.getPostTime();
int userId = sbn.getUserId();

Bundle extras = n.extras;
String category = n.category;
int flags = n.flags;
int visibility = n.visibility;
CharSequence title = extras.getCharSequence(Notification.EXTRA_TITLE);
CharSequence text = extras.getCharSequence(Notification.EXTRA_TEXT);
CharSequence bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
CharSequence subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT);
CharSequence ticker = n.tickerText;
boolean focus = sbn.mIsFocusNotification;
boolean nativeWantsFold = sbn.mShouldCustomFold;
boolean nativeFolded = sbn.mIsFold;
```

频道信息：

```java
Object ranking = entry.mRanking;          // android.service.notification.Ranking (hidden)
Object channel = call(ranking, "getChannel");
int channelImportance = channel == null ? 0 : callInt(channel, "getImportance");
boolean importantConversation = channel != null && callBool(channel, "isImportantConversation");
String channelId = channel == null ? null : callString(channel, "getId");
```

服务/高优先级：

```java
boolean nativeHighPriority = coordinator.highPriorityHelper.isHighPriority(entry);
```

### 5.2 规则优先级

从高到低：

1. **不可管理条目**：fold entrance、`android`、`com.android.systemui`、focus、media、group summary、原生高优先级、不同用户、无 `contentView`（自动策略）。
2. **模块 `Settings.Secure` 显式规则**：
   - `"1"` → 重要
   - `"-1"` → 不重要
   - `"0"` → 自动（并忽略原生旧规则）
3. **原生旧规则兼容**（仅当模块规则键不存在）：
   - `<pkg>_customFold` 存在且为 `-1` → 不重要
   - `<pkg>_customFold` 存在且为 `1` → 重要
   - `<pkg>_importance` 存在且为 `-1/1` → 不重要/重要
4. **硬重要规则** → 重要。
5. **首批保护 / 学习期** → 重要。
6. **原生运行时折叠意图（默认尊重）**：若 `hyperos_notimportant_respect_native_fold = 1` 且 `entry.mSbn.mShouldCustomFold == true` → 不重要（reason `native_runtime_fold`）。
   - 用户手动“重要”、硬重要、首批/学习保护都在前面，所以不会被它压过；
   - 这样可以保留 OS4 原生已经判定的折叠，模块只“补充”折叠，而不是把原生折叠全部展开。
7. **打分模型** → 不重要/重要。

### 5.3 硬重要规则

以下任意一条直接判为重要（不再打分）：

- `sbn.isOngoing()` 为 true；
- `flags & Notification.FLAG_ONGOING_EVENT`；
- `flags & Notification.FLAG_FOREGROUND_SERVICE`；
- `flags & Notification.FLAG_NO_CLEAR`；
- `n.fullScreenIntent != null`；
- `n.isMediaNotification()`（已在 eligibility 排除，双保险）；
- `category` 为：
  - `Notification.CATEGORY_CALL`
  - `Notification.CATEGORY_ALARM`
  - `Notification.CATEGORY_REMINDER`
  - `Notification.CATEGORY_EVENT`
  - `CATEGORY_MISSED_CALL`（如果常量存在）
- `extras.getBoolean("miui.isPersistent")`；
- `extras.getBoolean("miui.focus.enableAlert") == false` 并不直接判重要，但说明不会提醒，可作为弱信号；
- 原生 `highPriorityHelper.isHighPriority(entry)`（已在 eligibility 排除）。

注意：`CATEGORY_MESSAGE` **不**设为硬重要，否则推广短信也不会被收纳。它作为重要信号参与打分。

### 5.4 打分模型（v1）

用 `score` 表示“不重要倾向”，越大越可能不重要：

```java
int score = 0;

// 注意：native mShouldCustomFold 默认已在 5.2 第 6 步作为“直接不重要”处理。
// 只有把 hyperos_notimportant_respect_native_fold 设为 0 时，才把下面这行作为弱信号：
// if (nativeWantsFold) score += 35;

// 类别
if (CATEGORY_PROMO / CATEGORY_RECOMMENDATION / CATEGORY_SOCIAL) score += 30;
if (CATEGORY_MESSAGE) score -= 20;
if (CATEGORY_EMAIL) score -= 10;

// 频道
if (channelImportance >= NotificationManager.IMPORTANCE_HIGH) score -= 25;
if (importantConversation) score -= 40;
if (channelId contains "promo"/"marketing"/"ad"/"coupon") score += 15;

// 文本关键词
if (containsAny(text, PROMO_KEYWORDS)) score += 30;
if (containsAny(text, IMPORTANT_KEYWORDS)) score -= 30;

// 行为
if (sentCount >= 20 && ctr < 0.02) score += 30;
if (sentCount >= 30 && clicks == 0) score += 10;
if (dailyVolume > 10 && ctr < 0.05) score += 15;
if (clicks >= 3 && ctr > 0.15) score -= 30;
if (lastClickWithin7Days) score -= 20;

// 判定
boolean unimportant = score >= 40;
```

阈值 `40` 可配置（`hyperos_notimportant_threshold`）。  
默认 `hyperos_notimportant_respect_native_fold = 1`：原生 `mShouldCustomFold` 直接保留，不参与打分；只有关闭该开关时，才把它当作 +35 的弱信号，并与推广类别/关键词/低 CTR 叠加。

关键词建议（可后续调整）：

```text
PROMO_KEYWORDS:
优惠, 促销, 折扣, 秒杀, 抢购, 领券, 红包, 抽奖, 直播, 上新,
限时, 特惠, 免费领取, 会员日, 活动, 推荐, 广告, 下载, 更新,
升级, 积分, 签到, 福利, 专享, 首单, 满减, 包邮, 试用, 开奖

IMPORTANT_KEYWORDS:
验证码, 校验码, 动态码, 取件码, 取货码, 提货码, 快递, 派送,
签收, 还款, 账单, 逾期, 扣款, 到账, 转账, 收款, 退款, 订单,
发货, 航班, 车次, 登机, 检票, 会议, 日程, 预约成功, 挂号,
就诊, 报告, 报警, 安全, 异常登录, 密码
```

文本来源：`EXTRA_TITLE`、`EXTRA_TEXT`、`EXTRA_BIG_TEXT`、`EXTRA_SUB_TEXT`、`tickerText`。截断到 512 字符，避免正则/拼接开销。

### 5.5 学习、首批保护、30 天重置

统计键（按用户）：

```text
<userId>:<pkg>:sent
<userId>:<pkg>:clicks
<userId>:<pkg>:firstSeen
<userId>:<pkg>:lastSeen
<userId>:<pkg>:lastClick
<userId>:<pkg>:lastCountedKey
<userId>:<pkg>:lastCountedPostTime
```

规则：

- **首批保护**：`sentCount < firstCount`（默认 3）→ 重要。
- **学习期**：`now - firstSeen < learningDays`（默认 7 天）→ 重要。
  - `firstSeen` 初始值优先取 `PackageManager.getPackageInfo(pkg, 0).firstInstallTime`；
  - 取不到则用当前时间；
  - 这样老应用不会被强制重新学习一周；新装应用仍受保护。
- **30 天不活跃重置**：分类时如果 `now - lastSeen > 30 天`：
  - 清零 `sent/clicks`；
  - `firstSeen = now`；
  - 重新进入学习期/首批保护。
- **发送计数**：在 `scheduleHistoryNotification` after hook 中记录；用 `(key, postTime)` 去重，避免更新/系统重启重复计数。
- **点击计数**：`NotificationStatImpl.onClick` 成功后记录。
- **CTR**：`clicks / max(1, sent)`；`sent < 10` 时 CTR 信号不生效，避免小样本误判。
- **日发送量**：可以用简单的“当天计数”键，或指数滑动平均；MVP 可先不做 `dailyVolume`，只保留总 CTR。

用户规则（`1/-1`）优先于学习/首批保护，这样用户手动设“不重要”会立即生效；用户手动设“重要”也不会被后续自动化改掉。

### 5.6 伪代码

```java
Decision decide(FoldCoordinator c, NotificationEntry e) {
    String pkg = e.mSbn.getPackageName();

    // 1. 模块规则
    Rule rule = Rules.readRule(pkg);           // IMPORTANT / AUTO / UNIMPORTANT / null
    if (rule == Rule.IMPORTANT)   return Decision.important("user_rule");
    if (rule == Rule.UNIMPORTANT) return Decision.unimportant("user_rule");
    if (rule == null) {
        // 2. 原生旧规则兼容
        Integer customFold = NativeRules.readCustomFold(pkg);
        if (customFold != null) {
            return customFold == -1
                    ? Decision.unimportant("native_custom_fold")
                    : Decision.important("native_custom_fold");
        }
        Integer importance = NativeRules.readImportance(pkg);
        if (importance != null) {
            return importance == -1
                    ? Decision.unimportant("native_importance")
                    : Decision.important("native_importance");
        }
    }

    // 3. 硬重要
    if (HardRules.isImportant(e)) return Decision.important("hard_important");

    // 4. 首批/学习
    Stats s = Stats.get(pkg);
    s.maybeResetAfterInactivity();
    if (s.sent < Config.firstCount()) return Decision.important("first_n");
    if (System.currentTimeMillis() - s.firstSeen < Config.learningDays() * DAY)
        return Decision.important("learning");

    // 5. 原生运行时折叠意图（默认尊重）
    if (Config.respectNativeFold() && e.mSbn.mShouldCustomFold)
        return Decision.unimportant("native_runtime_fold");

    // 6. 打分
    int score = Score.compute(c, e, s);
    return score >= Config.threshold()
            ? Decision.unimportant("score=" + score)
            : Decision.important("score=" + score);
}
```

`Rule` 需要区分“键不存在”和“显式 0”：

```java
enum Rule { IMPORTANT, AUTO, UNIMPORTANT }

static Rule readRule(String pkg) {
    String v = Settings.Secure.getString(cr, RULE_PREFIX + pkg);
    if (v == null) return null;        // 没有模块规则，走原生兼容
    if ("1".equals(v)) return IMPORTANT;
    if ("-1".equals(v)) return UNIMPORTANT;
    return AUTO;                       // "0" 或非法值
}
```

---

## 6. 存储与配置

### 6.1 `Settings.Secure` 键

使用 `Settings.Secure`（按用户），而不是 `Settings.Global`：

| 键 | 值 | 默认 | 说明 |
|---|---|---|---|
| `hyperos_notimportant_enabled` | `"1"` / `"0"` | `"1"` | 模块总开关 |
| `hyperos_notimportant_dry_run` | `"1"` / `"0"` | 生产 `"0"`；Phase 0 为 `"1"` | 只记录，不改变折叠/提醒 |
| `hyperos_notimportant_verbose` | `"1"` / `"0"` | `"0"` | 详细日志 |
| `hyperos_notimportant_first_count` | 整数 | `"3"` | 首批保护条数 |
| `hyperos_notimportant_learning_days` | 整数 | `"7"` | 学习期天数 |
| `hyperos_notimportant_threshold` | 整数 | `"40"` | 不重要分数阈值 |
| `hyperos_notimportant_respect_native_fold` | `"1"` / `"0"` | `"1"` | 尊重原生运行时折叠意图（`mShouldCustomFold`）；`"0"` 时仅作为打分弱信号 |
| `hyperos_notimportant_rule_<pkg>` | `"1"` / `"0"` / `"-1"` | 无 | 逐应用规则；`"0"` 表示显式自动 |

优点：

- Settings 和 SystemUI 都有 `WRITE_SECURE_SETTINGS`；
- 跨 UID 可读，不依赖 provider 权限；
- 可用 `adb shell settings` 调试；
- 按用户存储，适合多用户/工作资料。

注意：

- 键名可能被其他模块/用户修改；模块应校验值范围。
- `Settings.Secure` 的写入可能触发其他系统观察者；使用带前缀的键，影响面小。
- 读取时使用当前用户；SystemUI 可用 `UserTracker.getUserId()`，Settings 用 `UserHandle.myUserId()`。
- 若某些 ROM 限制自定义 Secure 键，fallback 到 `Settings.Global` 或模块 prefs + 广播；目标构建未见限制。

### 6.2 模块统计 prefs

SystemUI 进程内：

```java
SharedPreferences stats = context.getSharedPreferences(
        "hyperos_notimportant_stats", Context.MODE_PRIVATE);
```

只由 SystemUI 写；Settings 不直接读。键按用户和包名分组。使用内存缓存 + `apply()` 异步写入，避免每条通知都阻塞。

### 6.3 原生数据兼容

SystemUI 内部可直接读：

```java
SharedPreferences notif = context.getSharedPreferences("app_notification", Context.MODE_MULTI_PROCESS);
// 或 NotificationSettingsManager.Prefs.getNotif(context)
Integer customFold = notif.contains(pkg + "_customFold")
        ? notif.getInt(pkg + "_customFold", 0) : null;
Integer importance = notif.contains(pkg + "_importance")
        ? notif.getInt(pkg + "_importance", 0) : null;
```

只在模块规则键不存在时使用；一旦用户在模块 UI 设置规则（包括 `"0"`），原生旧规则被覆盖。

不要主动写 `app_notification`：

- 避免与原生 provider/观察者竞争；
- 避免 Settings 跨 UID 写失败；
- 原生入口/折叠页不使用 `_importance` 决定显示，写不写不影响模块。

### 6.4 总开关关闭时的恢复

模块维护：

```java
Set<String> mModuleFoldedKeys = ConcurrentHashMap.newKeySet();
```

- `setFold(entry, true)` 且决策来自模块时，加入集合；
- `setFold(entry, false)` 时移除；
- 总开关关闭：
  - 遍历当前 pipeline 中仍在集合里的 key，`setFold(false)`；
  - 清空集合；
  - 不主动调用原生 `scheduleHistoryNotification` 恢复 6 小时闹钟（避免立刻又折叠）；
  - 新通知交给原生；
  - 已有条目的原生延迟折叠在本次 SystemUI 生命周期内不会恢复，重启后原生重新调度。
- 总开关开启：
  - 对当前 pipeline 中所有可管理条目重新分类；
  - 立即折叠已有的“不重要”通知。

这个恢复策略不完美但安全；Phase 4 可以改为重新调用原生 `scheduleHistoryNotification` 并临时跳过模块 after hook，以完整恢复原生闹钟。

---

## 7. Settings UI 设计

### 7.1 全局开关

位置：设置 → 通知与控制中心 → 状态栏 → 「通知过滤」行。

- 原生标题：`notification_fold_title` = “通知过滤”
- 原生摘要：`notification_fold_summary` = “系统自动收纳不重要通知”
- 原生值：开/关（由 `StatusBarUtils.isUserFold` 决定，当前恒为关）

模块改造：

- hook `MiuiStatusBarSettings.updateNotificationFold()` after：
  - 把值显示为模块总开关状态；
  - 摘要改为“智能收纳不重要通知”。
- hook `onPreferenceTreeClick` before：
  - 点击时切换 `hyperos_notimportant_enabled`；
  - 显示 Toast；
  - 返回 `true`，阻止启动缺失的 `com.miui.notification...FoldSettingsFragment`。
- 可选：点击时弹出 `AlertDialog`，提供“开启/关闭/逐应用规则说明”，避免误触。MVP 可直接切换。

如果该行在某些构建中被移除（国际版），模块仍可通过 adb 配置；Phase 4 可在 `MiuiStatusBarSettings.onCreate` 后动态加一行。

### 7.2 逐应用规则

位置：设置 → 应用通知 → 某个应用 → 「不重要通知」分类。

模块注入：

- `PreferenceCategory` 标题“不重要通知”；
- `ListPreference` 标题“通知过滤规则”；
- 选项：
  - 自动（智能判断） → `0`
  - 重要（始终提醒） → `1`
  - 不重要（收纳） → `-1`
- 当前值从 `Settings.Secure` 读；没有则尝试原生 `NotificationFilterHelper.getImportance`，失败按自动显示。
- 选择后写 `Settings.Secure`，SystemUI 观察者立即迁移该包已有通知。

为什么不复用原生 `fold_category`：

- `StatusBarUtils.isUserFold` 被硬编码为 false，`setupFold()` 会删除 `fold_category`；
- 原生 `AppNotificationRuleActivity` 在 `com.miui.notification`，未必存在；
- 原生 provider 权限不足，写入会静默失败；
- 自建一个 `ListPreference` 更可控，且不依赖 AndroidX 资源 ID 变化。

### 7.3 长按菜单

原生长按菜单已有“收纳到‘更多通知’ / 不收纳”项，但写入的是 `_customFold`。  
模块接管：

- hook `MiuiNotificationMenuRow.saveCustomFold(ExpandedNotification, int)` before：
  - `-1` → 写模块规则 `-1`；
  - `1` → 写模块规则 `1`；
  - 阻止原生 `_customFold` 写入和 `URI_CUSTOM_FOLD` 通知。
- 这样长按菜单和 Settings 页面共用一套规则。
- 可选：hook `createMenuViews` after，把“更多通知”文案改为“不重要通知”；不改也能用。

### 7.4 入口文案与折叠页

原生：

- 入口通知标题：`R.string.miui_unimportant_notifications` = “更多通知”
- 折叠页顶部标题同源；
- 长按菜单：`miui_notification_menu_custom_fold` = “收纳到‘更多通知’”

如果希望完全恢复旧版叫法，Phase 4 可选：

1. hook SystemUI `NotificationManager.notifyAsUser(String tag, int id, Notification n, UserHandle user)`：
   - 如果 `tag == "UNIMPORTANT"` 且 `extras.getBoolean("miui_unimportant")`：
     - 把 `EXTRA_TITLE` 替换为“不重要通知”；
     - 可选替换 `EXTRA_TITLE_BIG`。
2. 折叠页顶部标题在 `FoldNotificationHeaderController` 中设置；可 hook 其更新方法，找到 `R.id.unimportant_title` 的 `TextView` 并 `setText("不重要通知")`。
3. 长按菜单在 `createMenuViews` after 中改 `TextView` 文案。

不建议全局 hook `Resources.getString(int)`，影响面太大；用“只改 fold entrance / 折叠页标题”的定点 hook。

---

## 8. 工程结构

### 8.1 Gradle / Manifest

建议模块包名：`io.github.soulpursuit.notimportant`。

`app/build.gradle` 关键点：

```gradle
android {
    namespace "io.github.soulpursuit.notimportant"
    compileSdk 37

    defaultConfig {
        minSdk 34
        targetSdk 37
        versionCode 1
        versionName "1.0"
    }

    compileOptions {
        sourceCompatibility JavaVersion.VERSION_17
        targetCompatibility JavaVersion.VERSION_17
    }
}

dependencies {
    compileOnly "de.robv.android.xposed:api:82"
}
```

根 `build.gradle` 仓库：

```gradle
repositories {
    google()
    mavenCentral()
    maven { url "https://api.xposed.info/" }
}
```

`AndroidManifest.xml`：

```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="io.github.soulpursuit.notimportant">

    <application android:label="澎湃OS-不重要通知">
        <meta-data android:name="xposedmodule" android:value="true" />
        <meta-data android:name="xposeddescription"
            android:value="在 HyperOS 4 上恢复 MIUI 不重要通知" />
        <meta-data android:name="xposedminversion" android:value="93" />
        <meta-data android:name="xposedscope" android:resource="@array/xposed_scope" />
    </application>
</manifest>
```

`res/values/arrays.xml`：

```xml
<resources>
    <string-array name="xposed_scope">
        <item>com.android.systemui</item>
        <item>com.android.settings</item>
    </string-array>
</resources>
```

`assets/xposed_init`：

```text
io.github.soulpursuit.notimportant.NotImportantEntry
```

不要添加 `system_server` scope；MVP 不需要，也降低 bootloop 风险。

### 8.2 类结构

```text
io.github.soulpursuit.notimportant
├── NotImportantEntry              // IXposedHookLoadPackage
├── Config                         // Secure 配置读取/缓存
├── Rules                          // 规则读写、批量迁移
├── Classifier                     // 分类器
├── Decision                       // fold + reason + score
├── Eligibility                    // 可管理性判断
├── HardRules                      // 硬重要
├── Score                          // 打分
├── Stats                          // 发送/点击/学习统计
├── NativeRules                    // 原生 _importance/_customFold 兼容读
├── ModuleState                    // coordinator 注册、折叠集合、观察者
├── SystemUiHooks                  // SystemUI 所有 hook
├── SettingsHooks                  // Settings 所有 hook
├── Ref                            // 反射封装
└── Log                            // 统一日志
```

### 8.3 反射封装

```java
final class Ref {
    static Object get(Object o, String field) {
        return XposedHelpers.getObjectField(o, field);
    }
    static boolean getBool(Object o, String field) {
        return XposedHelpers.getBooleanField(o, field);
    }
    static Object call(Object o, String method, Object... args) {
        return XposedHelpers.callMethod(o, method, args);
    }
    static int callInt(Object o, String method, Object... args) {
        return (Integer) XposedHelpers.callMethod(o, method, args);
    }
    static boolean callBool(Object o, String method, Object... args) {
        return (Boolean) XposedHelpers.callMethod(o, method, args);
    }
    static String callString(Object o, String method, Object... args) {
        return (String) XposedHelpers.callMethod(o, method, args);
    }
}
```

### 8.4 入口骨架

```java
public final class NotImportantEntry
        implements IXposedHookLoadPackage, IXposedHookZygoteInit {

    @Override public void initZygote(StartupParam p) {
        // 无需 zygote hook；保留空实现
    }

    @Override public void handleLoadPackage(LoadPackageParam lp) {
        if (!BuildCheck.isTarget(lp)) return;

        try {
            if ("com.android.systemui".equals(lp.packageName)) {
                new SystemUiHooks(lp).install();
            } else if ("com.android.settings".equals(lp.packageName)) {
                new SettingsHooks(lp).install();
            }
        } catch (Throwable t) {
            XposedBridge.log("[hyperOSNotImportant] install failed: " + t);
        }
    }
}
```

`BuildCheck`：

```java
static boolean isTarget(LoadPackageParam lp) {
    if (Build.VERSION.SDK_INT != 37) return false;
    // 可选：严格匹配 ro.mi.os.version.incremental
    // String inc = SystemProperties.get("ro.mi.os.version.incremental");
    // if (!inc.startsWith("OS4.0.8.0.XPBCNXM")) return false;
    return "com.android.systemui".equals(lp.packageName)
        || "com.android.settings".equals(lp.packageName);
}
```

建议严格匹配目标构建，同时在日志中打印实际 `SDK_INT`、`ro.mi.os.version.incremental`、`ro.product.device`，便于适配其他 OS4 构建。

### 8.5 `classifyAndApply` 骨架

```java
static void classifyAndApply(Object coordinator, Object entry) {
    if (!Eligibility.canManage(coordinator, entry)) {
        return;
    }

    Decision d = Classifier.decide(coordinator, entry);

    Object sbn = Ref.get(entry, "mSbn");
    boolean current = Ref.getBool(sbn, "mIsFold");

    if (d.fold != current) {
        Ref.call(coordinator, "markEntryInfoWhenConfigChanged", entry, d.fold);
    }

    Ref.call(coordinator, "cancelScheduledTask", entry);
    ModuleState.record(entry, d);

    if (Config.verbose()) {
        Log.i(TAG, "pkg=" + Ref.call(sbn, "getPackageName")
                + " key=" + Ref.call(sbn, "getKey")
                + " fold=" + d.fold
                + " reason=" + d.reason
                + " nativeWantFold=" + Ref.getBool(sbn, "mShouldCustomFold")
                + " nativeFold=" + current);
    }
}
```

---

## 9. 分阶段实施

### Phase 0：只读 dry-run（必须先做）

目标：验证 hook 点、原生状态分布、分类器误判率。

- 搭建 Gradle 工程和 LSPosed 入口；
- 只 hook：
  - `FoldCoordinator.scheduleHistoryNotification` after（只读日志，不改状态）；
  - `FoldCoordinator.transferNotifications` before（只读日志，不拦截）；
  - `FoldCoordinator.attach` after（打印 pipeline 状态）。
- 日志字段：
  - pkg、key、category、flags、channel importance、conversation；
  - `mShouldCustomFold`、`mIsFold`、`mIsFocusNotification`；
  - `contentView != null`；
  - `shouldSuppressFold()`；
  - 模块规则、原生 `_customFold`/`_importance`；
  - 分类结果、score、命中的关键词/规则。
- 用 adb 设置 `hyperos_notimportant_dry_run=1`；
- 观察 1～2 天，统计：
  - 原生 `mShouldCustomFold` 为 true 的比例；
  - 原生实际折叠比例；
  - 自动分类误判（重要被分到不重要）的样本；
  - group summary、媒体、通话、闹钟、导航等边界。
- 验收：hook 不崩溃、日志可读、分类分布合理；再进入 Phase 1。

### Phase 1：核心折叠引擎

- 实现 `Config`、`Rules`、`Eligibility`、`HardRules`、`Classifier` v1（不含 CTR/点击统计）；
- hook `scheduleHistoryNotification` after：分类、`setFold`、`cancelScheduledTask`；
- hook `transferNotifications` before：拦截原生全局/逐应用迁移；
- hook `MiuiAlertManager.buzzBeepBlink`、HUN、Keyguard；
- 总开关先用 adb 配置；
- 测试：
  - 推广类应用被收纳；
  - 微信/短信/通话/闹钟/导航不被收纳；
  - 收纳后无声音/振动/HUN/锁屏；
  - 入口「更多通知」出现，点击进入折叠页；
  - 重要通知仍正常提醒；
  - 重启 SystemUI 后状态正确。
- 验收：核心行为稳定，无 ANR/崩溃；再进入 Phase 2。

### Phase 2：学习与统计

- 实现 `Stats`：发送计数、点击计数、firstSeen、lastSeen、30 天重置；
- hook `NotificationStatImpl.onClick`；
- 实现 CTR/频道/关键词/数量的完整打分；
- 用 `hyperos_notimportant_first_count`、`learning_days`、`threshold` 调参；
- 测试：
  - 新装应用前 3 条重要；
  - 7 天学习期内不自动折叠；
  - 30 天不活跃后重新保护；
  - 高点击率应用不会被误折叠；
  - 高频低点击推广应用被折叠。
- 验收：误折叠率可接受，规则可调。

### Phase 3：Settings UI

- `AppNotificationSettings` 注入逐应用规则；
- `MiuiStatusBarSettings` 全局开关；
- `MiuiNotificationMenuRow.saveCustomFold` 接管；
- Secure 观察者实时迁移；
- 测试：
  - 设置页切换规则后已有通知立即折叠/展开；
  - 长按菜单与设置页一致；
  - 总开关关闭后模块不再折叠，新通知按原生；
  - 总开关开启后已有不重要通知被收纳。
- 验收：用户可完全通过 UI 操作，无需 adb。

### Phase 4：体验与边界

- 入口/折叠页标题改为“不重要通知”（可选）；
- group summary 全折叠时隐藏/不提醒的进一步处理；
- full-screen intent、气泡、媒体、导航、通话边界；
- 状态栏图标/角标是否随折叠隐藏（先测再决定）；
- 通知更新时重新分类（可选：注册自己的 `NotifCollectionListener`）；
- 多用户/工作资料；
- 日志开关、诊断 dump；
- 其他 OS4 构建适配。

### Phase 5：可选 system_server 兜底

- 如果发现某些提醒路径绕过 SystemUI hook：
  - hook `NotificationManagerServiceImpl.isDeniedPlaySound` / `isDeniedPlayVibration`；
  - 需要在 system_server 侧知道“不重要”状态；
  - 可用 `Settings.Secure` + 最近通知 key 缓存，或让 SystemUI 通过 `INotificationManager` 传递标记；
  - 复杂度高，非 MVP。

---

## 10. 测试矩阵

### 10.1 设备/构建

| 项 | 值 |
|---|---|
| 设备 | Xiaomi 17 Pro Max `popsicle` |
| 系统 | HyperOS 4 / Android 17 |
| 构建 | `OS4.0.8.0.XPBCNXM` |
| LSPosed | 最新稳定版，作用域 `com.android.systemui`、`com.android.settings` |
| 模块 | 先 dry-run，再启用 |

### 10.2 应用样本

| 类型 | 示例 | 期望 |
|---|---|---|
| 即时通讯 | 微信、QQ、短信 | 默认重要；推广/低点击可收纳 |
| 通话/闹钟 | 拨号、时钟、日历 | 硬重要，永不折叠 |
| 导航/出行 | 高德、百度地图、航旅 | ongoing/FSI 重要 |
| 媒体 | 网易云音乐、Spotify | 媒体通知不折叠 |
| 电商/推广 | 淘宝、京东、拼多多、美团 | 大概率收纳 |
| 内容/社区 | 抖音、B站、小红书、微博 | 按点击率/关键词 |
| 系统 | 设置、安装器、下载、更新 | 系统包默认跳过；其他观察 |
| 自定义 View | 音乐、下载进度、打车 | `contentView != null` 才自动折叠 |
| 群组 | 微信/QQ 群汇总 | 子通知逐个分类；summary 提醒需抑制 |
| 工作资料 | 工作微信/邮件 | 多用户规则与隔离 |

### 10.3 场景

1. 新装应用前 3 条通知：必须重要。
2. 新装应用 7 天内：不自动折叠（用户手动不重要除外）。
3. 30 天不活跃应用：重新保护。
4. 用户设“重要”：已有折叠条目立即展开，后续不再折叠。
5. 用户设“不重要”：已有条目立即折叠，后续直接折叠。
6. 用户设“自动”：恢复分类器判断。
7. 总开关关闭：不再折叠；已有模块折叠条目展开；重要通知正常。
8. 总开关开启：已有不重要条目收纳。
9. 折叠页打开时新通知到达：不崩溃，状态一致。
10. 折叠页只剩 0 条：自动返回普通通知栏。
11. 锁屏：不重要不显示；重要显示。
12. DND：折叠仍生效，提醒由 DND 决定。
13. 媒体播放/导航中：不被折叠。
14. 通话/闹钟/日历提醒：不被折叠。
15. group summary：所有子通知折叠时不响；有重要子通知时正常。
16. 重启 SystemUI：折叠入口/状态恢复。
17. 重启手机：规则/统计持久化，分类恢复。
18. 多用户/工作资料：规则按用户隔离。
19. 语言切换：模块 UI 文案不崩溃；原生文案正常。
20. 无网络：分类不依赖网络，正常工作。

### 10.4 诊断命令

```bash
# 构建/设备
adb shell getprop ro.build.version.sdk
adb shell getprop ro.mi.os.version.incremental
adb shell getprop ro.product.device

# 模块配置
adb shell settings put secure hyperos_notimportant_enabled 1
adb shell settings put secure hyperos_notimportant_dry_run 1
adb shell settings put secure hyperos_notimportant_verbose 1
adb shell settings get secure hyperos_notimportant_enabled
adb shell settings list secure | grep hyperos_notimportant

# 逐应用规则
adb shell settings put secure hyperos_notimportant_rule_com.taobao.taobao -1
adb shell settings get secure hyperos_notimportant_rule_com.taobao.taobao

# 日志
adb logcat -s hyperOSNotImportant

# 通知 dump
adb shell dumpsys notification --noredact | grep -A 20 -i <pkg>
```

测试时可临时把阈值调低/调高：

```bash
adb shell settings put secure hyperos_notimportant_threshold 20   # 更容易折叠
adb shell settings put secure hyperos_notimportant_threshold 60   # 更保守
```

---

## 11. 风险、回滚、兼容

### 11.1 风险

| 风险 | 影响 | 缓解 |
|---|---|---|
| OS4 更新改类名/字段 | hook 失效或崩溃 | 版本门禁、类/方法存在性检查、try/catch、fail-open |
| 原生 `shouldSuppressFold()` 为 true | 折叠链路被系统禁用 | 目标中国版为 false；日志提示不支持 |
| `transferNotifications` 语义误判 | 状态被改坏 | 已用 smali 确认；模块拦截，不调用原生批量迁移 |
| group summary 提醒泄漏 | 所有子通知折叠后仍响 | `buzzBeepBlink` 前检查 summary 子项 |
| HUN 决策对象 final 字段 | 无法修改 | 构造新的 `DecisionImpl`，不改 final |
| Settings provider 权限不足 | 规则写入失败 | 使用 `Settings.Secure`，不依赖 provider |
| Settings UI 重复注入 | 偏好重复 | `findPreference` 去重 |
| 原生 6 小时闹钟 | 重要通知后来被折叠 | 模块 after hook 总是 `cancelScheduledTask` |
| 通知更新不重新分类 | 折叠后内容变重要仍折叠 | MVP 已知限制；Phase 4 注册自己的 collection listener |
| 状态栏图标/角标未隐藏 | 与旧版体验不完全一致 | Phase 4 实测后决定是否 hook |
| 多用户规则串扰 | 工作资料规则错误 | Secure 按用户 + userId 统计键 + 同用户过滤 |
| 模块自身异常 | 目标进程崩溃 | 所有 hook 顶层 try/catch；只记录日志 |

### 11.2 回滚

- 在 LSPosed 中关闭模块并重启 SystemUI/手机；
- 模块所有行为在内存中，重启后消失；
- `Settings.Secure` 键可保留，不影响系统；清除：
  ```bash
  adb shell settings delete secure hyperos_notimportant_enabled
  adb shell settings delete secure hyperos_notimportant_rule_<pkg>
  ```
- 不修改系统分区、不 patch APK、不写 `app_notification`，回滚干净；
- 如果 SystemUI 异常，LSPosed 可禁用模块或进入安全模式。

### 11.3 兼容策略

- 严格目标：`SDK_INT == 37`，`ro.mi.os.version.incremental` 以 `OS4.0.8.0.XPBCNXM` 开头；
- 其他 OS4 构建：允许安装但日志警告；类/方法存在才 hook；
- 国际版/ Lite 版：`shouldSuppressFold()` 为 true，模块默认不生效，日志提示；
- Android 16 及以下：不安装 hook；
- 未来 OS 更新：优先适配 `FoldCoordinator` 的方法签名和字段名，保持反射封装。

---

## 12. 未决问题

1. 目标构建原生 `mShouldCustomFold` 的实际分布：是否大量应用默认 true？Phase 0 dry-run 统计后再决定它在打分中的权重。
2. `com.miui.notification` 是否存在于 `product`/`mi_ext`？如果存在，原生逐应用规则页是否可用？即使可用，provider 权限问题仍需绕过，模块自己的 UI 更稳。
3. `CATEGORY_MESSAGE` 是否应设为硬重要？当前方案是重要信号但不硬保护，需用真实样本调参。
4. group summary 在所有子通知折叠时是否应完全隐藏？原生 `foldFilter` 不隐藏 summary；当前只抑制提醒，summary 可能仍显示。Phase 4 再决定。
5. 折叠后状态栏图标/角标是否应消失？旧版 MIUI 行为需实测确认。
6. 通知更新（同一 key 内容变化）是否要重新分类？当前只在新条目到达时分类；Phase 4 可注册自己的 `NotifCollectionListener`。
7. 是否需要 system_server 的 `isDeniedPlaySound`/`isDeniedPlayVibration` 兜底？先测 SystemUI hook 是否覆盖所有提醒路径。
8. 是否把入口标题从“更多通知”改为“不重要通知”？涉及资源 hook，Phase 4 做。
9. 多用户/工作资料的支持优先级；当前设计按用户隔离，但需真机验证 SystemUI 多用户行为。
10. 学习期/首批条数/阈值默认值是否适合中国用户；需要 dry-run 样本调参。

---

## 13. 附录

### 13.1 已确认类/方法/字段

```text
com.android.systemui.statusbar.notification.collection.coordinator.FoldCoordinator
  - scheduleHistoryNotification(NotificationEntry)
  - transferNotifications(int, String, String)
  - cancelScheduledTask(NotificationEntry)
  - markEntryInfoWhenConfigChanged(NotificationEntry, boolean)
  - invalidateListWithFold(String)
  - shouldShow()
  - fields: context, handler, mPipeline, foldEntranceController, foldManager,
            highPriorityHelper, userTracker, foldFilter, collectionListener

com.android.systemui.statusbar.notification.utils.NotificationUtil
  - setFold(NotificationEntry, boolean)
  - shouldIgnoreEntry(NotificationEntry)
  - canCustomFold(NotificationEntry)
  - isEmptySummary(NotificationEntry)

com.android.systemui.statusbar.notification.policy.MiuiAlertManager
  - buzzBeepBlink(NotificationEntry)

com.android.systemui.statusbar.notification.interruption.VisualInterruptionDecisionProviderImpl
  - makeUnloggedHeadsUpDecision(NotificationEntry)
  - makeAndLogHeadsUpDecision(NotificationEntry)
  - inner DecisionImpl(String, boolean)  // 实际字节码含 outer 参数

com.android.systemui.statusbar.notification.interruption.KeyguardNotificationVisibilityProviderImpl
  - shouldHideNotification(NotificationEntry)
  - shouldHideNotification(NotificationEntry, boolean)
  - isLockedOrLocking()

com.android.systemui.statusbar.notification.analytics.NotificationStatImpl
  - onArrive(NotificationEntry, boolean)
  - onClick(ExpandableNotificationRow, String)

com.android.systemui.statusbar.notification.row.MiuiNotificationMenuRow
  - createMenuViews(boolean)
  - saveCustomFold(ExpandedNotification, int)

com.android.systemui.statusbar.notification.history.FoldNotifControllerImpl
  - checkFoldEntrance(boolean, UserHandle)
  - sendFoldNotification(...)

com.android.systemui.statusbar.notification.history.FoldNotifManagerImpl
  - isShowingFold
  - back2Shade(boolean)

com.android.systemui.controlcenter.shade.FoldNotificationHeaderController
  - 折叠页标题/返回/设置按钮

com.miui.systemui.notification.MiuiBaseNotifUtil
  - shouldSuppressFold()          // IS_INTERNATIONAL_BUILD || MIUI_LITE_V2
  - isFoldEntrance(Notification)
  - isFoldEntrance(StatusBarNotification)
  - isSameUser(ExpandedNotification, int)
  - isSystemNotification(StatusBarNotification)

com.android.systemui.statusbar.notification.collection.NotificationEntry
  - key, mSbn, mRanking, row
  - isSummaryWithChildren()
  - getAttachedNotifChildren()

com.android.systemui.statusbar.notification.ExpandedNotification
  - mIsFold
  - mShouldCustomFold
  - mIsFocusNotification
  - mPkgName
  - mCanSound / mCanVibrate / mCanLights

com.android.settings.notification.app.AppNotificationSettings
  - onResume()
  - fields: mPkg, mTargetPkg, mUid, mFold

com.android.settings.MiuiStatusBarSettings
  - setupNotificationFold()
  - updateNotificationFold()
  - onPreferenceTreeClick(PreferenceScreen, Preference)

com.android.settings.utils.StatusBarUtils
  - isUserFold(Context) -> false   // 硬编码桩

com.android.systemui.statusbar.notification.NotificationProvider
  - call(String, String, Bundle)
  - URI_FOLD_IMPORTANCE: content://statusbar.notification/foldImportance
  - URI_CUSTOM_FOLD: content://statusbar.notification/customFold
  - manifest permission: com.android.systemui.permission.NOTIFICATION
```

### 13.2 Extras 键

| 键 | 含义 |
|---|---|
| `miui.unimportant` | 条目折叠状态；`NotificationUtil.setFold` 写入 |
| `miui_unimportant` | 入口通知标记；`MiuiBaseNotifUtil.isFoldEntrance` 读取 |
| `miui.fold.timeout` | 原生延迟折叠超时，默认约 6 小时 |
| `miui.showAtTail` | 入口通知置底 |
| `miui.isPersistent` | 常驻 |
| `miui.customHeight` | 自定义高度 |
| `miui.noCustomViewDecoration` | 入口通知样式 |
| `miui.showDivider` | 入口通知分割线 |
| `miui.enableKeyguard` | 是否允许锁屏显示 |
| `miui.focus.enableAlert` | 是否允许提醒 |
| `miui.targetPkg` | 目标包 |
| `isOnlyShowOnSubScreen` | 仅副屏显示 |

### 13.3 原生资源/文案

```text
miui_unimportant_notifications        = 更多通知
miui_notification_menu_custom_fold    = 收纳到“更多通知”
miui_notification_menu_custom_unfold  = 不收纳
fold_title                            = 通知过滤规则
notification_fold_title               = 通知过滤
notification_fold_summary             = 系统自动收纳不重要通知
```

模块 UI 文案：

```text
不重要通知
通知过滤规则
自动（智能判断）
重要（始终提醒）
不重要（收纳）
智能收纳不重要通知
不重要通知已开启 / 已关闭
```

### 13.4 原生 `transferNotifications` 语义表

| 调用场景 | mode | 实际效果 |
|---|---|---|
| 全局 `enable_fold` | 0 | 所有非 summary 展开；已折叠 summary 保持 |
| 全局 `disable_fold` | 0 | 所有非 summary 展开；已折叠 summary 保持 |
| `_importance == 1` (`recoverPkg`) | 1 | 逐条取反：折叠的展开，展开的折叠 |
| `_importance == -1` (`foldPkg`) | -1 | 所有非 summary 展开；不能折叠 |
| 其他 (`fold_sys_commend`) | 0 | 所有非 summary 展开；已折叠 summary 保持 |

结论：不要调用原生 `transferNotifications` 做业务迁移；模块自己遍历 pipeline。

### 13.5 `Settings.Secure` 键汇总

```text
hyperos_notimportant_enabled
hyperos_notimportant_dry_run
hyperos_notimportant_verbose
hyperos_notimportant_first_count
hyperos_notimportant_learning_days
hyperos_notimportant_threshold
hyperos_notimportant_respect_native_fold
hyperos_notimportant_rule_<pkg>
```

### 13.6 建议的默认值

```text
enabled          = 1
dry_run          = 0（Phase 0 用 1）
first_count      = 3
learning_days    = 7
threshold        = 40
respect_native_fold = 1
promo keyword +30
important keyword -30
native mShouldCustomFold +35（仅 respect_native_fold=0 时参与打分）
low CTR +30
high CTR -30
```

### 13.7 后续交付

在本文方案确认后，下一步可以生成：

1. 完整的 LSPosed Gradle 工程骨架；
2. `SystemUiHooks` / `SettingsHooks` / `Classifier` / `Rules` / `Stats` 的可编译 Java 实现；
3. Phase 0 dry-run 版本 APK；
4. 真机日志分析脚本和调参建议。

---

**最后更新：2026-12-01**
