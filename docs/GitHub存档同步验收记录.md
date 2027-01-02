# GitHub 私有仓库存档同步验收记录

本记录对应 [Issue #323](https://github.com/SIRENA-Core/Tyranor-Next/issues/323) 和[实施计划](GitHub私有仓库存档同步实施计划.md)。基线为计划提交 `5c9286a1` 后的开发工作区。下列验证分开记录网络传输、Android 本地状态和 UI，避免把单机结果计作双设备验收。

## 真实 GitHub 仓库

仅使用维护者指定的 [savedata-test](https://github.com/Weiss-UltimateSavior/savedata-test)，核对数字 ID 为 `1519072286`。没有上传商业游戏或玩家存档。

| 步骤 | 观察到的结果 |
| --- | --- |
| 仓库尚为公开、无分支 | `GitHubSaveSyncTransportTest.publicRepositoryIsRejectedBeforeAnyWrite` 对仓库元数据发起匿名 GET，返回 `GITHUB_PRIVATE`，没有发出写请求 |
| 初始化 | 经授权改为私有，重新确认可见性后写入 README。默认分支 `main` 的提交为 [3242d839](https://github.com/Weiss-UltimateSavior/savedata-test/commit/3242d839aaf4004874265603923d460fe0e4aee5) |
| 首次上传 | 客户端先只读检查，再建立 `tyranor-saves` 分支。上传仅含随机合成数据的单条目 ZIP 并重新下载核验，提交 `aa0f08f7` |
| 第二个客户端读取 | 独立客户端读取远端目录、下载 ZIP，校验存档内容指纹与初始文件一致 |
| 恢复发布 | 使用同一 Blob 生成带原时间的恢复版本，提交 `25e696e5`。再次读取并验证，确认两个文件名指向相同对象 |
| 清理与复查 | 只删除本次创建的原始版本，提交 [3d5cd08a](https://github.com/Weiss-UltimateSavior/savedata-test/commit/3d5cd08a967f1997e131f13e89ead624f535bac6)。第一个客户端复核恢复版本、原时间及内容。分支领先 main 3 个提交，差异仅有一个恢复 ZIP，main 未变 |

[GitHubPrivateRepositoryTest](../app/src/test/java/com/tyranor/next/core/game/save/sync/GitHubPrivateRepositoryTest.kt) 由 JUnitCore 独立执行，1 项通过。使用本机 GitHub CLI 已登录账号的授权，通过标准输入传入测试进程，未将凭据写入项目、测试报告或命令参数。此次未验证仅有 Contents 权限的细粒度令牌。

### 复测边界

普通 Gradle 测试默认跳过外部仓库请求。公开拒绝用例仅在 `TYRANOR_PUBLIC_REPO` 指向公开仓库时执行。指定仓库已转为私有，后续无需为复测公开仓库。

私有写入用例应在获准写入的隔离测试环境中单独运行。使用当前 App Debug JVM 测试编译输出及依赖作为 JUnitCore 类路径，设置 `TYRANOR_PRIVATE_TEST_REPO`、`TYRANOR_PRIVATE_TEST_ID` 和 `TYRANOR_TEST_WRITE=yes`，由安全凭据来源向标准输入提供一行令牌。不要把令牌放进 Gradle 属性、Shell 历史或测试截图。每次执行会新增提交并保留一个恢复后的合成 ZIP。复测前后都要核对默认分支提交与专用分支差异。

## 本地和 Android 验证

本地构建与回归命令如下。两个联网用例独立执行，普通离线回归不需要令牌。

```sh
./gradlew testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest \
  -PwebdavDeviceProbe=true -PTYRANOR_APPLICATION_ID=com.tyranor.next.webdavacceptance323 \
  --offline --max-workers=3 --continue
python3 tools/check-hardcoded-ui-strings.py
python3 tools/check-motion-boundaries.py
python3 tools/check-shelf-book-boundaries.py
python3 tools/check-dialog-actions.py
```

- JVM 回归共 4,865 项，4,858 项通过，7 项跳过，无失败。跳过项包含两个单独执行的联网测试、四个需要区分文件名大小写的测试和一个依赖合并清单的测试。四个 Python 检查均通过。

- 本地模拟协议覆盖旧载荷迁移、地址校验、私有状态、同名换仓、空仓库、分支初始化、限流、冲突重试、短读与内容错误、恢复时复用对象、条件清理和超限拒绝。会话测试覆盖服务往返切换后旧任务不得打开客户端。
- Android 使用只读 Pixel 10a 模拟器，API 37、arm64，专用包名 `com.tyranor.next.webdavacceptance323`。按 [WebDAV 隔离测试流程](WebDAV-device-acceptance.md) 启用 `webdavDeviceProbe` 与 `webdav_device_acceptance`。模拟器中使用合成凭据和本地测试服务。
- `SaveSyncDeviceTest` 通过两项，覆盖加密保存、令牌轮换、切换后手动模式、保留 WebDAV 凭据，以及原 WebDAV 上传、拉取和用户选择后激活。
- `WebDavUiDeviceTest` 首次与构建同时运行，密码框测试等待界面空闲超过 60 秒，下一项因测试 Looper 已占用失败。改在 600 × 1280、240 dpi、系统动画关闭的模拟器上分别启动仪器测试，GitHub 令牌掩码与取消草稿、WebDAV 密码掩码两项均通过。
- 最新隔离 APK 复测上述四项均通过。两张自动截图均为黑屏，只采信测试断言，页面视觉效果仍待人工确认。
- App Android lint 通过。Engine Android lint 报告 24 个错误，位于未修改的 `org/libsdl/app32` 目录，其中 23 项为 `MissingPermission`，1 项为 `UnspecifiedRegisterReceiverFlag`。本次没有更改引擎或调整 lint 基线。

## 联想 TB375FC 首轮真机测试

Android 16（API 36），横屏 2944 × 1840，340 dpi。使用上述隔离包、合成凭据和本地 HTTP 服务，未向平板传入真实 GitHub 令牌。测试后移除本轮安装的两个包。

- `SaveSyncDeviceTest` 共 9 项，8 项通过，包括 GitHub 加密配置、切换隔离、保留 WebDAV 凭据、存档恢复和后台任务按内容变化上传。
- `failedUploadRetriesAndEvictedCloudHeadDownloadsAgain` 首轮及单独复测均失败。注入 PUT 500 时，`WebDavClient.kt:111` 抛出的 `SaveSyncException(SERVER)` 逸出，未能验证后续重试和缓存淘汰后重拉。修复后的结果见下节。
- 原系统动画倍率 1.5 倍下，三项 UI 测试均在等待 Compose 空闲时超时。加 `am instrument --no-window-animation` 后，GitHub 令牌掩码及取消草稿、WebDAV 密码语义、多主题页面加载三项均通过。结束后确认三项动画倍率均恢复至 1.5 倍。
- 获取 9 张有效截图。横屏 GitHub 弹窗的仓库、掩码、测试连接与取消按钮可见。默认浅色、默认深色与复古玻璃三组截图外观近似，页面加载断言无法证明主题已切换。

## 联想 TB375FC 上传重试修复复测

- 将发布与损坏存档修复放到独立挂起函数中，单游戏同步统一处理发布失败。保留原有取消传播和待发布记录。真机复测确认异常不再逸出，未确定此前逸出的底层原因。
- 在同一台平板上运行 `failedUploadRetriesAndEvictedCloudHeadDownloadsAgain`，单独运行两次均通过，再随 `SaveSyncDeviceTest` 整组运行通过，整组 9 项无失败、无跳过。
- 本地服务器首次 PUT 返回 500，报告为 `SERVER`、上传计数为零，服务器无文件，本地内容不变。第二次同步成功，两轮合计两次 PUT，云端仅一个版本且摘要一致。删除本地历史 ZIP 后再次拉取，确实发起 GET、缓存校验通过，活动存档保持不变。
- 隔离 Debug APK 与仪器测试 APK 构建成功。同步包 JVM 回归共 417 项，415 项通过，2 项 GitHub 联网测试未启用。此次未写入 GitHub 测试仓库。
- 补充 UI 回归使用 `--no-window-animation`。GitHub 令牌与 WebDAV 密码两项通过。多主题测试在 `ActivityScenario.close()` 等待时超过 90 秒，清空隔离包数据后单独复测未找到 Compose 层级，同时报告测试 Activity 不可用。此次多主题回归未通过。三项动画倍率均已恢复为 1.5 倍，两个隔离包已卸载。

## 荣耀 MAA-AN10 多主题验证

Android 17（API 37），竖屏 1224 × 2700，530 dpi。使用隔离包和合成数据，临时关闭测试窗口动画。原版 `webDavPageRendersInAllThemeFamilies` 两次因 `UiAutomationService` 已注册而无法截图。

临时测试探针保留页面操作与断言，用 ADB 截图并记录运行时主题。未完成引导时，当前构建的启动展示策略使七个截图点均为 `GAME_FRAME`。只标记完成引导时，首组浅色仍被首次版本展示覆盖。先完成引导并调用 `initUpdateShowcase`，再依次设置主题后，用例通过（30.951 秒）。

核对七张截图，存档同步（WebDAV）和存档管理均正确呈现默认浅色、默认深色及复古玻璃，浅色版本下拉列表可见。未覆盖 GitHub 弹窗。测试探针已撤回并重新构建原测试包，设备设置已恢复，隔离包已卸载。此结果仅确认上述条件下的页面表现，原版自动测试仍需调整。

## 尚未验证

尚未完成两台真实 Android 设备同时运行游戏的自动同步、真实 GitHub 多设备竞争、受保护分支及最小权限令牌、大档峰值内存与流量、覆盖安装迁移、平板竖屏及全主题无障碍验收。两客户端传输测试使用同一台机器，模拟器上的存档测试没有加载真实游戏运行库。
