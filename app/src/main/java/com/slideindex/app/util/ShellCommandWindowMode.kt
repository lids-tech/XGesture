package com.slideindex.app.util

import com.slideindex.app.settings.AppSettings
import com.slideindex.app.settings.resolvedFreeWindowMode

/**
 * 把 shell 命令里的 `am start` 改造成带窗口形态的启动。
 *
 * 「我的直达」里的 Shell 快捷方式（例如微信扫一扫的 `am start -a ...BIZSHORTCUT`）
 * 原本以 shell 身份全屏启动，无法走面板普通应用的小窗启动链；但 `am start` 本身
 * 支持 `--windowingMode`，长按要求小窗时补上当前小窗模式的 windowingMode 即可。
 */
object ShellCommandWindowMode {
  private val amStart = Regex("""(?i)\bam\s+start(?:-in-vsync)?(?=\s|$)""")
  private val windowModeArg = Regex("""--windowingMode\s+\d+""")

  fun forLongPressFreeWindow(command: String, settings: AppSettings): String {
    if (!settings.freeWindowEnabled) return command
    val windowingMode = runCatching { settings.resolvedFreeWindowMode().windowingMode }.getOrDefault(0)
    if (windowingMode <= 0) return command
    if (!amStart.containsMatchIn(command)) return command
    if (windowModeArg.containsMatchIn(command)) {
      return windowModeArg.replace(command, "--windowingMode $windowingMode")
    }
    val match = amStart.find(command) ?: return command
    val insertAt = match.range.last + 1
    return command.substring(0, insertAt) +
      " --windowingMode $windowingMode" +
      command.substring(insertAt)
  }
}
