# mkxp-z 第二阶段：合并工作分支、交付可回退的内核更新

**目标**：用一次真实的原生修复验证：开发分支推送 → Actions 生成可追踪产物 → 不重装 APK 切换测试内核 → 旧存档能继续读取 → 还原内置内核。完成后再集中修游戏兼容性。启动崩溃、丢档、输入失效不等下一阶段。

**范围**：两仓独立迭代；不改分支保护，不自动合入正式分支，不把 `latest` 作为普通 Gradle 输入。沿用 [接入设计](../../mkxp-z内置引擎接入方案.md)、[设置映射](../../mkxp-z设置映射.md)；[第一阶段清单](2026-12-26-mkxp-z.md) 保留历史证据，未验项不视为完成。以下 Git 引用是 2026-12-28 快照，执行前重新 fetch。

## 1. 两个同名功能分支分别归位（P0）

| 仓库 | 已有兼容版本提交 | 目标工作分支 | 核实结果 |
| --- | --- | --- | --- |
| `point-zip/Tyranor-Next` | `origin/feat/mkxp-kernel-compat-v1` · `3597c169d` | 本地 `mkxp-z` → 远端 `origin/mkxp-z` | 本地已包含；远端 `a25a93e86` 尚未包含，不可强推 |
| `SIRENA-Core/Tyranor-Next-mkxp` | `public/feat/mkxp-kernel-compat-v1` · `a37f9b70` | `public/tyn-dev` | 已快进并随 `fe09dfd7` 推送；无需重复 cherry-pick。`tyn` 不动 |

- [x] 引擎仓用 `git merge-base --is-ancestor a37f9b70 public/tyn-dev` 检查祖先关系；主仓本地 `git merge --ff-only origin/feat/mkxp-kernel-compat-v1` 已是最新。两份功能分支先留作恢复点。
- [ ] 主仓执行以下只读检查。`merge-tree` 返回 1 表示有冲突，不能当成已合并。若远端工作分支不再是组织主线祖先，先评估新提交，不套用下面的单次合并路径。

```bash
git status --short --branch
git fetch origin mkxp-z feat/mkxp-kernel-compat-v1
git fetch sirena main
git merge-base --is-ancestor origin/mkxp-z sirena/main
git merge-tree --write-tree --name-only --no-messages mkxp-z sirena/main
```

- [ ] 本次 `origin/mkxp-z` 已包含于 `sirena/main@e2a57553c`，本地直接合前者冲突 18 个文件，合后者 24 个。**只做一次集成**：在独立工作树从最新本地 `mkxp-z` 创建 `integration/mkxp-main`，合入固定 `sirena/main`，保留两边历史。不在用户当前工作区留冲突状态。

```bash
git worktree add -b integration/mkxp-main ../Tyranor-Next-mkxp-integration mkxp-z
git -C ../Tyranor-Next-mkxp-integration merge --no-ff --no-commit sirena/main
git -C ../Tyranor-Next-mkxp-integration diff --name-only --diff-filter=U
```

- [ ] 按职责解决，不整文件选 ours/theirs。构建与 `NativeRuntimePack.kt` 保留组织版 krkrwgpu3 下载优先、OCS2 和其他分片，再加入 mkxp 三库、运行数据生成与来源校验。CI 不丢组织新增检查。检查 `libc++_shared.so` 归属，不覆盖其他宿主依赖。
- [ ] `EngineLauncher`、`LaunchDiagnostics`、`GamePlaytimeRuntime`、`GameSaveManager`、`GameLibraryRepository`、`GameOverridePartitions` 合并新增引擎的穷尽分支，保留旧 `RPGMAKER` 解码、按 URI 原地迁移和 `MKXP_Z` 内置分流；删除冲突的旧外置实现前，核对组织新增功能是否需迁入内置侧。不得恢复外置 RPGM 启动、包查询或安装提示。
- [ ] `EngineScreen`、`GameScreen`、`EngineSettingsKind`、`PerGameSettingsScreen`、`RpgMakerSettingsCard` 保留 MV/MZ、mkxp-z 独立页面和 EasyRPG 原行为；核对 UI/Core 滤镜族、Manifest 查询测试及三语文案。同步合并文档、许可和真实验收边界。按集成后的 `AGENTS.md` 检查全部适用规则。
- [ ] 通过第 5 节后提交集成分支，重新 fetch，确认 `origin/mkxp-z`、`3597c169d`、选定组织基线均是集成提交的祖先。经授权将集成分支推到个人仓，PR 目标 **`point-zip:mkxp-z`**，保留 merge 历史；不要误投组织 `main`。合入后本地 `mkxp-z` 只快进 `origin/mkxp-z`。两仓远端分别验祖先关系后才考虑清理临时分支。

## 2. 云端构建可复现（P0，可与主仓集成并行）

- [x] `tyn-dev` 已触发[首次开发构建](https://github.com/SIRENA-Core/Tyranor-Next-mkxp/actions/runs/52315933990)。宿主检查通过，原生构建因 `fluidsynth-android-pic.patch` 区块头行数错误失败。`b2e1586c` 修正后触发[第二轮](https://github.com/SIRENA-Core/Tyranor-Next-mkxp/actions/runs/52316810894)。第二轮宿主检查通过，原生配置在 `src/CMakeLists.txt:106` 对不存在的 `libfluidsynth-OBJ` 调用 `target_compile_options` 失败。`29d2d429` 按 FluidSynth 2.5.7 实际上下文重新定位 PIC 选项，并修正 SDL_ttf 补丁行数；[第三轮构建](https://github.com/SIRENA-Core/Tyranor-Next-mkxp/actions/runs/52320983691)须确认全新依赖解包后从补丁应用进入编译和链接，不以 87 份补丁语法通过代替构建。
- [x] [第三轮](https://github.com/SIRENA-Core/Tyranor-Next-mkxp/actions/runs/52320983691) 云端构建成功，已下载 [Artifact 18061706233](https://github.com/SIRENA-Core/Tyranor-Next-mkxp/actions/runs/52320983691/artifacts/18061706233)（临时保留 14 天），核对 GitHub 整包摘要、6 项 SHA256SUMS、提交和兼容版本 `1/1/1`。主库 21,395,416 字节、SDL 2,351,992 字节，均与主仓当前库哈希不同，仅 libc++ 一致。**本次不直接替换主仓 `.so`。**
- [ ] 清缓存重建一次并比较输出，确认差异来自源码、工具链或构建路径；保留实际构建命令和符号。
- [ ] 下载对应 SHA 的 Artifact，核对 `SHA256SUMS`、`manifest.json`、三库 SHA/大小、完整提交及兼容三元组。对照主仓实际依赖：本地 Meson 收集的 SDL 与现存 APK 库大小不同，不凭同名判定可互换。保留符号与 ELF 记录，核实源码包可重建。不要用引擎仓精简 manifest 直接替换主仓完整 provenance。
- [ ] 正式发布只经同仓 `tyn-dev → tyn` PR。合入会触发正式 Release，须明确授权并完成设备验收，不能为了试跑工作流提前合入。核对 Release 的 `sourceCommit` 为最终合并提交，不是 PR 测试提交；不同字节重新验证，正式标签不可覆盖。`dev` 保留上游用途。

## 3. 主仓先支持可回退的单库更新（P0）

- [ ] **先验证三库不会混用**。组织 `e2a57553c` 已加入 OCS2 双库更新。对照 `core/engine/ocs2/Ocs2KernelManager.kt`、`com/core/nativeplugin/Ocs2KernelStore.kt` 的锁、摘要、取消回滚和 `NativeRuntimePack` 的成组路径解析。OCS2 的 `libc++_shared.so` 从 `fetchOcs2Runtime` 取得；mkxp 使用自己的来源。解包两个分片分别验 SHA，交替启动两引擎；禁止全局按文件名去重或把其中一份替给另一份。
- [ ] **先本地测试，再在线**。参考组织主仓 `KrkrWgpu3KernelManager`、`KrkrWgpu3KernelStore`、`NativeRuntimePack.ensure/libraryPath`，只提取确认能共享的下载、校验和切换逻辑，不改 KRKR 现有产品语义。只更新 `libmkxp-z.so`，SDL、libc++、Ruby 数据仍随 APK；需更新其他组件的版本走新 APK。
- [ ] 构建身份与兼容版本分开。`hostApiVersion`、`runtimeDataVersion`、`overlayFormatVersion` 当前都必须是整数 `1`。版本相同仍要校验可信清单、主库摘要、ABI、最低 API、SONAME、JNI 导出、`DT_NEEDED` 和随包依赖兼容性。首次先要求依赖摘要匹配，差异经联调确认后才允许明确的兼容组合。缺可信来源的裸 `.so` 不作为正式入口，开发导入只在隔离调试包中试验。
- [ ] 修正 `MkxpRuntimeDataInstaller` 只接受内置主库哈希的限制：内置路径仍绑定随包摘要；候选库须匹配已验证的候选摘要和兼容声明。继续逐文件验证 APK 运行资源，不放宽现有哈希校验。用同版本不同 SHA、摘要错误、字符串版本、过新接口、覆盖层格式不兼容分别写回归。
- [ ] 下载至应用私有暂存区，校验完成才原子发布到不可变版本目录。一次启动固定一个版本，主进程与 `:mkxp` 核对同一个身份。正在运行不替换已加载库；退出后下次新会话生效。取消、断网、低空间、损坏不改变当前版本，恢复内置不联网、不动存档。首启失败要可恢复，不把用户正常退出当崩溃。
- [ ] 在 mkxp-z 全局设置、操作抽屉和书页显示来源、当前版本、最近三个兼容正式版本和还原入口。不展示开发 Artifact。完成 A 内置 → B 候选 → 还原 A，记录每次实际加载 SHA；B 运行中选择 A 不影响本次会话。发布前核查各分发渠道对动态代码更新的限制。

## 4. 存档与游戏兼容（P0 数据安全，P1 扩样本）

- [ ] XP、VX、VX Ace 各一份合法真实工程，逐项验证标题、地图、字体、RTP、音频、按键、前后台、保存、退出、重启读取。A 存档 → B 读档再保存 → A 恢复后读档；删除不复活、下层哈希不变、同名不同 URI 不串档。夹具只证明对应接口，不能替代真实工程。
- [ ] 旧版同签名隔离 APK 保留数据升级两次，重扫不重复、设置不串页、RTP 仍可读、外置应用私有档通过用户选择导入。测试覆盖冲突、取消、进程中断和空间不足，保证旧档可恢复。统一备份/恢复须保留删除标记语义，不能把整个缓存当作存档同步。
- [ ] 合格后扩到每代至少三个样本，按实际故障优先级修复 Ruby 语义、Win32API、图块和音频。普通渲染修复不改兼容版本；破坏 JNI、运行资源或持久格式的变更必须先改契约和迁移测试，再更新 APK。

## 5. 每次合入的证据

- [ ] 主仓先确认 `.glsl` 原始字节和仓库一致；此前 Windows CRLF 导致 `:engine:verifyGraphicsResources` 失败，不能将跳过此任务算作全量通过。按[第一阶段验证命令](2026-12-26-mkxp-z.md#8-m3验收交接与停止条件)执行 JVM、lint、四项 JS、四项 Python 边界检查、隔离 APK 和 `tools/mkxp/verify_provenance.py --apk`，记录未验项。核对 API 26、现代 Android、16 KB 页与 Release R8。
- [ ] 每次记录两仓完整提交、Actions URL、产物哈希、设备/系统、游戏代际、存读档与回退结果。至少两名独立审查者分别核对应用回归和原生/数据安全。出现旧记录变 UNKNOWN、误写原目录、丢档、错误库加载或外置回退，阻止发布，保留原始数据和恢复点。
