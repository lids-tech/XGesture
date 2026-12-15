# BUILD_NOTES.md — 构建与协作效率流程（2026-12-15 与用户确认）

> 目标：小改动 **10–20 分钟**内交出可安装的 debug 包，release 只编一次。
> 本文件是流程约定，遇到与 AGENTS.md 冲突时以 AGENTS.md 的 Git 红线为准。

## 一、原则

1. **小改动不搭团队**：1–2 个文件的修复独自闭环；团队只用于可并行、互不依赖的验证/调研。
2. **先快编、后打包**：改完先 `:app:compileFullDebugKotlin`（约 1 分钟），通过再决定是否 assemble。
3. **debug 只编一次**：debug 包给用户真机验证，用户确认前不碰 release。
4. **改完即本地 commit（不 push）**：上下文丢失可恢复，出问题可回滚，方便跨会话接手。

## 二、构建环境固定化（最大的时间黑洞）

每次构建前执行（Git Bash）：

```bash
export TMP='C:\Users\qfbao\AppData\Local\Temp\kt-stable'
export TEMP="$TMP"
mkdir -p /c/Users/qfbao/AppData/Local/Temp/kt-stable
```

- **禁止**把 TMP 指向会话临时目录（`dsh-win-bash-*`）——该目录会被清掉，Kotlin 守护进程报
  `java.nio.file.NoSuchFileException: ...\kotlin-compiler-in-esture-*.alive` 直接挂。
- 构建失败且报 `Unable to delete directory` / `NoSuchFileException` 时，先 `./gradlew.bat --stop`，再重试；不要连续硬重试。
- 默认保留 configuration cache；只有缓存本身报错时才临时加 `--no-configuration-cache`，用完恢复。
- win_bash 单次调用默认 300s 上限；长构建必须 `run_in_background: true`，用 job_output 收尾。

## 三、标准闭环

1. **定位（≤10 分钟）**：只读关键调用链，确认根因再动手，禁止边猜边改。
2. **改（一次性改完）**：同一批问题一起改，不在“交包后”继续改源码。
3. **快编**：`./gradlew.bat :app:compileFullDebugKotlin --offline`，失败先看日志 `^e:` 行。
4. **打包**：`./gradlew.bat :app:assembleFullDebug --offline`
   - 产物：`app/build/outputs/apk/full/debug/app-full-debug.apk`
   - 记下时间戳与 SHA-256。
5. **交付验证**：给出包路径 + 改动点 + 验收清单，一次说清要测什么。
6. **用户确认后**：`./gradlew.bat :app:assembleFullRelease --offline`，只编这一次。
   - 产物：`app/build/outputs/apk/full/release/xgesture-1.95.0-full.apk`
7. **commit**：本地提交，等用户发话再 push（见 AGENTS.md 红线）。

## 四、防“装了旧包”误判

交付前必做：
- `ls -la --time-style=full-iso` 确认 APK 时间戳晚于最后一次源码修改；
- 必要时解包 dex 确认关键符号在包里；
- 交付说明明确写“这个包包含哪几处改动”。

## 五、协作规则（如果再用团队）

- 只派**独立**任务；任务描述写明“限时 + 立即给结论”。
- 审查只审高风险点（手势冲突、生命周期、渲染宿主），不做全量通读。
- 团队结果必须自己复核后再采纳，不直接等半小时。

## 六、已知坑位记录

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| `NoSuchFileException ... kotlin-compiler-in-esture-*.alive` | TMP 指向被清掉的会话临时目录 | 固定 TMP 到 `kt-stable` |
| `Unable to delete directory ... transformFullDebugClassesWithAsm` | 旧构建进程仍占用 class 文件 | `taskkill` 旧 java 进程或 `gradlew --stop` 后重试 |
| `win_bash` 300s 超时把构建杀掉 | 单次调用超时 | `run_in_background: true` |
| 交 debug 包后又改源码，导致 release 重编 | 节奏失控 | 一次性改完再打包 |
