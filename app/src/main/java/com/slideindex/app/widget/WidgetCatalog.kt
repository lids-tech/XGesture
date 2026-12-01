package com.slideindex.app.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.core.content.res.ResourcesCompat
import android.os.UserManager
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import androidx.compose.ui.graphics.ImageBitmap
import com.slideindex.app.util.PinyinHelper
import com.slideindex.app.util.ShortcutUtils
import com.slideindex.app.util.toSafeImageBitmap

import android.content.pm.LauncherApps

data class WidgetProviderEntry(
  val provider: AppWidgetProviderInfo,
  val packageName: String,
  val appLabel: String,
  val widgetLabel: String,
  val spanX: Int,
  val spanY: Int,
)

data class InstalledAppEntry(
  val packageName: String,
  val className: String,
  val appLabel: String,
  val sortKey: String,
  val initialKey: String = "",
  val iconBitmap: ImageBitmap?,
  /** 应用分身所属 user（0 = 主实例）。 */
  val cloneUserId: Int = 0,
)

data class ShortcutEntry(
  val packageName: String,
  val shortcutId: String,
  val label: String,
  val sortKey: String,
  val initialKey: String = "",
  val iconBitmap: ImageBitmap?,
  val intentUri: String,
)

data class WidgetAppGroup(
  val packageName: String,
  val appLabel: String,
  val appIcon: Drawable?,
  val widgets: List<WidgetProviderEntry>,
)

object WidgetCatalog {
  @Volatile
  var cachedGroups: List<WidgetAppGroup>? = null
    private set

  @Volatile
  var cachedInstalledApps: List<InstalledAppEntry>? = null
    private set

  @Volatile
  var cachedShortcuts: List<ShortcutEntry>? = null
    private set

  private var isPreloading = false

  fun invalidate() {
    cachedGroups = null
    cachedInstalledApps = null
    cachedShortcuts = null
    isPreloading = false
  }

  fun preload(context: Context) {
    if (isPreloading) return
    isPreloading = true
    kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
      runCatching {
        loadGroups(context, force = true)
        loadInstalledApps(context, force = true)
        loadShortcuts(context, force = true)
      }
      isPreloading = false
    }
  }

  suspend fun loadShortcuts(context: Context, force: Boolean = false): List<ShortcutEntry> = withContext(Dispatchers.IO) {
    if (!force && cachedShortcuts != null) {
      return@withContext cachedShortcuts!!
    }
    val result = runCatching {
      val appContext = context.applicationContext
      val pm = appContext.packageManager
      val manifestShortcuts = ShortcutUtils.getAllAppsWithShortcut(appContext)
      val list = mutableListOf<ShortcutEntry>()
      for (info in manifestShortcuts) {
        val pkg = info.packageName
        val appLabel = info.label
        for (entry in info.shortcuts) {
          runCatching {
            val label = entry.label.ifBlank { appLabel }
            val intentUri = entry.intents.firstOrNull().orEmpty()
            val iconDrawable = if (entry.iconRes != 0) {
              runCatching {
                val res = pm.getResourcesForApplication(pkg)
                ResourcesCompat.getDrawable(res, entry.iconRes, null)
              }.getOrNull()
            } else null
            val iconBitmap = (
              iconDrawable
                // 全局图标覆盖优先（扩展 → 图标库 → 应用图标）
                ?: com.slideindex.app.ui.AppIconOverride.drawable(appContext, pkg, 48)
                ?: runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
              )?.toSafeImageBitmap(48)
            val sortKey = PinyinHelper.sortKey(label)
            val initialKey = PinyinHelper.initialKey(label)
            list.add(
              ShortcutEntry(
                packageName = pkg,
                shortcutId = entry.className + "_" + label.hashCode(),
                label = if (label != appLabel) "$appLabel - $label" else label,
                sortKey = sortKey,
                initialKey = initialKey,
                iconBitmap = iconBitmap,
                intentUri = intentUri,
              )
            )
          }
        }
      }
      list.sortedBy { it.sortKey }
    }.getOrDefault(emptyList())
    cachedShortcuts = result
    result
  }

  suspend fun loadInstalledApps(context: Context, force: Boolean = false): List<InstalledAppEntry> = withContext(Dispatchers.IO) {
    if (!force && cachedInstalledApps != null) {
      return@withContext cachedInstalledApps!!
    }
    val result = runCatching {
      val appContext = context.applicationContext
      val launcherApps = appContext.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
      val userManager = appContext.getSystemService(Context.USER_SERVICE) as? UserManager
      // 用户列表：公开 profile + `pm list users` 兜底。
      // Flyme 的平行空间（user 999）在部分版本不出现在 `getUserProfiles()` 里，
      // 只信公开 API 的话分身会整条消失（`CloneAppsIndex` 就是因此加了 shell 兜底）。
      val userIds = LinkedHashSet<Int>()
      userIds += android.os.Process.myUserHandle().hashCode()
      userManager?.userProfiles.orEmpty().forEach { profile ->
        runCatching { profile.hashCode() }.getOrNull()?.let { userIds += it }
      }
      runCatching {
        val shell = com.slideindex.app.util.TaskManagerUtil.runShellCommandOutput("pm", "list", "users")
        if (shell.exitCode == 0) {
          Regex("""UserInfo\{(\d+):""").findAll(shell.output).forEach { match ->
            match.groupValues[1].toIntOrNull()?.let { userIds += it }
          }
        }
      }
      val entries = mutableListOf<InstalledAppEntry>()
      val seen = HashSet<String>()
      if (launcherApps != null) {
        // 「应用分身 / 工作资料」下同一个包会在多个 user 里各有一个实例。
        // 每个 user 一条，身份用 (包名, userId) 区分：面板的勾选与增删都按这个身份走，
        // 同包名的主实例与分身不会再互相覆盖（旧的「按包名去重」正是分身列不出来的原因）。
        for (userId in userIds.sortedBy { if (it == android.os.Process.myUserHandle().hashCode()) 0 else 1 }) {
          val handle = runCatching {
            android.os.UserHandle.getUserHandleForUid(userId * 100_000)
          }.getOrNull() ?: continue
          runCatching { launcherApps.getActivityList(null, handle) }.getOrDefault(emptyList()).forEach { info ->
            val pkg = info.applicationInfo?.packageName ?: return@forEach
            val cls = info.name
            if (!seen.add("$pkg/$cls/$userId")) return@forEach
            val label = runCatching { info.label.toString() }.getOrNull()?.takeIf { it.isNotBlank() } ?: pkg
            val iconDrawable = runCatching { info.getBadgedIcon(0) }.getOrNull()
              ?: runCatching { info.getIcon(0) }.getOrNull()
            val iconBitmap = iconDrawable?.toSafeImageBitmap(48)
            entries += InstalledAppEntry(
              packageName = pkg,
              className = cls,
              appLabel = label,
              sortKey = PinyinHelper.sortKey(label),
              initialKey = PinyinHelper.initialKey(label),
              iconBitmap = iconBitmap,
              cloneUserId = userId,
            )
          }
        }
      }
      // ── 兜底补齐：LauncherApps 漏掉的「有启动入口」应用 ──
      // LauncherApps.getActivityList 只返回**当前可见**的启动项：被 MIUI 隐藏的应用、
      // 处于 disabled / suspended 状态的应用、以及个别 ROM 上 getActivityList 返回不全的
      // 情况，都会让应用从面板添加列表里凭空消失（用户反馈「列表里没有某应用」）。
      // 这里用 PackageManager + getLaunchIntentForPackage 再扫一遍系统应用列表：
      // 只要有可启动入口且还没收录，就补进来。图标一律懒加载（peek 未命中时异步取），
      // 避免几百个包在这里同步栅格化。
      runCatching {
        val pm = appContext.packageManager
        val appInfos = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
          pm.getInstalledApplications(
            android.content.pm.PackageManager.ApplicationInfoFlags.of(
              (android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS or
                android.content.pm.PackageManager.MATCH_UNINSTALLED_PACKAGES).toLong(),
            ),
          )
        } else {
          @Suppress("DEPRECATION")
          pm.getInstalledApplications(
            android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS or
              android.content.pm.PackageManager.MATCH_UNINSTALLED_PACKAGES,
          )
        }
        var added = 0
        appInfos.forEach { appInfo ->
          val pkg = appInfo.packageName
          val launchIntent = runCatching { pm.getLaunchIntentForPackage(pkg) }.getOrNull()
            ?: return@forEach
          val cls = launchIntent.component?.className ?: return@forEach
          val userId = android.os.Process.myUserHandle().hashCode()
          if (!seen.add("$pkg/$cls/$userId")) return@forEach
          val label = runCatching { pm.getApplicationLabel(appInfo).toString() }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: pkg
          entries += InstalledAppEntry(
            packageName = pkg,
            className = cls,
            appLabel = label,
            sortKey = PinyinHelper.sortKey(label),
            initialKey = PinyinHelper.initialKey(label),
            iconBitmap = null,
            cloneUserId = userId,
          )
          added++
        }
        if (added > 0) {
          android.util.Log.i("WidgetCatalog", "fallback added $added launcherable app(s)")
        }
      }
      android.util.Log.i(
        "WidgetCatalog",
        "users=${userIds.toList()} entries=${entries.size} clones=${entries.count { it.cloneUserId > 0 }}",
      )
      entries.sortedBy { it.sortKey }
    }.getOrDefault(emptyList())
    cachedInstalledApps = result
    result
  }

  suspend fun loadGroups(context: Context, force: Boolean = false): List<WidgetAppGroup> = withContext(Dispatchers.IO) {
    if (!force && cachedGroups != null) {
      return@withContext cachedGroups!!
    }
    val result = runCatching {
      val appContext = context.applicationContext
      val manager = runCatching { AppWidgetManager.getInstance(appContext) }.getOrNull() ?: return@withContext emptyList()
      val pm = appContext.packageManager
      val providers = loadInstalledProviders(appContext, manager)
      val grouped = LinkedHashMap<String, MutableList<WidgetProviderEntry>>()
      for (info in providers) {
        val packageName = info.provider?.packageName ?: continue
        if (packageName == appContext.packageName) continue

        val appLabel = runCatching {
          pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
        }.getOrNull()?.takeIf { it.isNotBlank() }
          ?: runCatching {
            info.loadLabel(pm)
          }.getOrNull()?.takeIf { it.isNotBlank() }
          ?: packageName

        val widgetLabel = runCatching { info.loadLabel(pm) }.getOrNull().orEmpty().ifBlank { appLabel }
        val (spanX, spanY) = runCatching { WidgetSpanUtil.spanFromProviderInfo(info) }.getOrDefault(Pair(2, 2))
        val entry = WidgetProviderEntry(
          provider = info,
          packageName = packageName,
          appLabel = appLabel,
          widgetLabel = widgetLabel,
          spanX = spanX,
          spanY = spanY,
        )
        grouped.getOrPut(packageName) { mutableListOf() }.add(entry)
      }
      grouped.map { (pkg, widgets) ->
        val appLabel = widgets.firstOrNull()?.appLabel ?: pkg
        // 全局图标覆盖优先（扩展 → 图标库 → 应用图标）
        val icon = com.slideindex.app.ui.AppIconOverride.drawable(appContext, pkg, 128)
          ?: runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
        WidgetAppGroup(
          packageName = pkg,
          appLabel = appLabel,
          appIcon = icon,
          widgets = widgets.sortedBy { it.widgetLabel },
        )
      }.sortedBy { PinyinHelper.sortKey(it.appLabel) }
    }.getOrDefault(emptyList())
    cachedGroups = result
    result
  }

  private fun loadInstalledProviders(
    context: Context,
    manager: AppWidgetManager,
  ): List<AppWidgetProviderInfo> {
    val seen = HashSet<String>()
    val merged = mutableListOf<AppWidgetProviderInfo>()

    fun absorb(list: List<AppWidgetProviderInfo>?) {
      if (list.isNullOrEmpty()) return
      for (info in list) {
        val key = info.provider?.flattenToString() ?: continue
        if (seen.add(key)) merged.add(info)
      }
    }

    runCatching {
      // 1. Default installedProviders
      runCatching { absorb(manager.installedProviders) }

      // 2. Multi-user / profiles
      val userManager = runCatching { context.getSystemService(UserManager::class.java) }.getOrNull()
      if (userManager != null) {
        val profiles = runCatching { userManager.userProfiles }.getOrNull()
        if (profiles != null) {
          for (profile in profiles) {
            runCatching { absorb(manager.getInstalledProvidersForProfile(profile)) }
          }
        }
      }

      // 3. 逐个已安装应用再问一次。
      //
      // 真机反馈「面板里能选的小部件远少于桌面添加上部件时的数量」：部分 ROM
      // （小米 / 三星等）的 `installedProviders` 只返回"对调用方可见"的那批，
      // 预装应用的小组件会被漏掉。`getInstalledProvidersForPackage` 按包查询
      // 走的是另一条过滤路径，逐包并集能把这些捞回来。
      // 只在缓存未命中时跑一次（约 200 次 binder 调用，IO 线程，可接受）。
      val pm = context.packageManager
      val packages = runCatching { pm.getInstalledPackages(0) }.getOrNull()
      if (packages != null) {
        for (pkg in packages) {
          runCatching { absorb(manager.getInstalledProvidersForPackage(pkg.packageName, null)) }
        }
      }
    }
    if (merged.isNotEmpty()) {
      // 排查「桌面能加、面板里没有」时用：`adb logcat -s WidgetCatalog`
      // 会把拿到的 provider 全列出来，和桌面逐条对比就能确认到底是谁没被系统报出来。
      val labels = merged.mapNotNull { info ->
        runCatching {
          val pkg = info.provider?.packageName ?: return@runCatching null
          "$pkg/${info.loadLabel(context.packageManager)}"
        }.getOrNull()
      }
      android.util.Log.i("WidgetCatalog", "installedProviders=${merged.size}: $labels")
    }
    return merged
  }
}

object WidgetPreviewLoader {
  fun loadPreviewBitmap(context: Context, info: AppWidgetProviderInfo, maxPx: Int): Bitmap? {
    val previewRes = info.previewImage
    if (previewRes != 0) {
      loadDrawableBitmap(context, info.provider.packageName, previewRes, maxPx)?.let { return it }
    }
    val icon = runCatching {
      info.loadIcon(context, context.resources.displayMetrics.densityDpi)
    }.getOrNull()
    return icon?.let { drawableToBitmap(it, maxPx) }
  }

  private fun loadDrawableBitmap(
    context: Context,
    packageName: String,
    resId: Int,
    maxPx: Int,
  ): Bitmap? = runCatching {
    val pm = context.packageManager
    val resources = pm.getResourcesForApplication(packageName)
    val drawable = ResourcesCompat.getDrawable(resources, resId, null) ?: return null
    drawableToBitmap(drawable, maxPx)
  }.getOrNull()

  private fun drawableToBitmap(drawable: Drawable, maxPx: Int): Bitmap {
    if (drawable is BitmapDrawable && drawable.bitmap != null) {
      return scaleBitmap(drawable.bitmap, maxPx)
    }
    // 不信任第三方 drawable 的 intrinsic 尺寸：异常图标包可能声明 7K 画布。
    val width = drawable.intrinsicWidth.coerceIn(1, 1024)
    val height = drawable.intrinsicHeight.coerceIn(1, 1024)
    val bitmap = createBitmap(width, height)
    val canvas = Canvas(bitmap)
    drawable.setBounds(0, 0, width, height)
    drawable.draw(canvas)
    return scaleBitmap(bitmap, maxPx)
  }

  private fun scaleBitmap(source: Bitmap, maxPx: Int): Bitmap {
    val maxDim = maxOf(source.width, source.height)
    if (maxDim <= maxPx) return source
    val scale = maxPx.toFloat() / maxDim
    val w = (source.width * scale).toInt().coerceAtLeast(1)
    val h = (source.height * scale).toInt().coerceAtLeast(1)
    return source.scale(w, h)
  }
}
