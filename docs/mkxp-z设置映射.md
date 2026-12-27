# mkxp-z 设置键映射记录

> 状态：第 1 项（设置拆分）过渡期记录。Web 页（RPG Maker MV / MZ）已与 mkxp-z（RGSS）页分离；
> 第 6 项接入新内核后更新「新键 / 生效参数」列并精简旧外置模块专用项。行为基线见
> [SPEC.md](../SPEC.md)、[ARCHITECTURE.md](../ARCHITECTURE.md)，接入方案见
> [mkxp-z 内置引擎接入方案](mkxp-z内置引擎接入方案.md)。

## MV / MZ（Web）页

来源：`EngineSettingsStore.RpgMakerWeb`（`loadRpgMakerWeb` / `saveRpgMakerWeb`）。
保存只写下表键；不写旧 RGSS `rpg_*` 节，也不写图形设置。`tyrano_*` 两键与 Tyrano 共享，保持既有语义。

| 旧键 | 新键（第 1 项） | 默认值 | 生效参数 |
| --- | --- | --- | --- |
| `tyrano_external_network` | 同左 | `false` | `LaunchContract.WEB_EXTERNAL_NETWORK` |
| `tyrano_scoped_save_dir` | 同左 | `true` | `LaunchContract.SCOPED_SAVE_DIR` / `SCOPED_SAVE_ROOT` |
| `rpg_maker_mod_enabled` | 同左 | `true` | `LaunchContract.RPG_MAKER_MOD_ENABLED` |
| `rpg_legacy_renderer` | 同左 | `false` | `LaunchContract.RPG_LEGACY_RENDERER`（仅 v1/v2 会话） |
| `rpg_save_interop` | 同左 | `false` | MV/MZ 标准侧与 Tyranor 侧存档互通（`RpgSaveSync`） |
| `rpg_mv_engine_version` | 同左 | `v2`（`TynMV-0.2`） | `LaunchContract.RPG_MAKER_VERSION` 与 Web 宿主选择 |
| `rpg_mz_engine_version` | 同左 | `v2`（`TynMZ-0.2`） | `LaunchContract.RPG_MAKER_VERSION` 与 Web 宿主选择 |
| `rpg_effekseer_mode` | 同左 | `auto` | `LaunchContract.RPG_EFFEKSEER_MODE`（仅 MZ v2） |
| `rpg_audio_streaming` | 同左 | `true` | `LaunchContract.RPG_AUDIO_STREAMING`（仅 MZ v2） |
| `rpg_steam_compat` | 同左 | `false` | `LaunchContract.RPG_STEAM_COMPAT`（仅 v2 会话） |

## mkxp-z（RGSS）页

来源：`EngineSettingsStore.RpgMaker`（`loadRpgMaker` / `saveRpgMaker`）。
第 1 项保留原 RGSS 设置卡与全部旧字段，确保旧外置链路仍可运行；第 6 项验证新内核映射后
改名 `MkxpSettingsCard.kt`，只保留能映射到新内核的项，删除仅为生成外置配置存在的控件。

| 旧键 | 新键（第 6 项待定） | 默认值 | 当前生效参数（过渡期） |
| --- | --- | --- | --- |
| `rpg_use_ruby18` | 待新内核映射 | `true` | `RpgMakerExternalEngineModule.flatSettings` / `configuration.json` |
| `rpg_debug` | 待新内核映射 | `false` | 同上 |
| `rpg_smooth_scaling` | 待新内核映射 | `true` | 同上 |
| `rpg_vsync` | 待新内核映射 | `false` | 同上 |
| `rpg_frame_skip` | 待新内核映射 | `false` | 同上 |
| `rpg_solid_fonts` | 待新内核映射 | `false` | 同上 |
| `rpg_path_cache` | 待新内核映射 | `false` | 同上 |
| `rpg_prebuilt_path_cache` | 待新内核映射 | `true` | 同上 |
| `rpg_fast_path_enum` | 待新内核映射 | `true` | 同上 |
| `rpg_copy_text` | 待新内核映射 | `false` | 同上 |
| `rpg_cheats` | 待新内核映射 | `true` | 同上（外置配置 `app.cheats`） |
| `rpg_use_cjk_font` | 待新内核映射 | `false` | 同上 |
| `rpg_enable_postload_scripts` | 待新内核映射 | `false` | 同上 |
| `rpg_custom_font` | 待新内核映射 | `""`（默认字体） | 同上 |
| `rpg_vertical_screen_align` | 待新内核映射 | `top-center` | 同上 |
| `rpg_window_size` | 待新内核映射 | `640x480` | 同上 |
| `rpg_speed_up` | 待新内核映射 | `1` | 同上 |
| `rpg_font_scale` | 待新内核映射 | `0.75` | 同上 |

RTP 资源不在 prefs 中：过渡期仍由 `RpgMakerRuntimeEnvironment` 管理
`JoiPlay/RTP/<RPGXP|RPGVX|RPGVXACE>/app`；第 6 项迁到 `core/engine/mkxp/` 并改由新内核挂载。
重置只改本页草稿（`RpgMakerWeb()` 或 `RpgMaker()`），保存前不落盘；不删除 RTP、存档或单游戏覆盖。
