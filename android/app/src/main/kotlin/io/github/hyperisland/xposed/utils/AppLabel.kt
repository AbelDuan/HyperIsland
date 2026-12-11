package io.github.hyperisland.xposed.utils

import android.content.Context
import io.github.hyperisland.xposed.logWarn

/**
 * 取应用名，作为超级岛右侧文本的兜底。
 *
 * 不少系统应用（安全中心、米联、跨屏协同等）只把文案画在自定义 RemoteViews 里，
 * 通知的 `EXTRA_TITLE` / `EXTRA_TEXT` 都是空的。此时岛左侧还能用状态词（完成/下载中），
 * 右侧若留空就会出现「图标和文字都挤在左边、右边一片空白」的观感，所以用应用名补位。
 */
private val labelCache = HashMap<String, String>()

fun appLabel(context: Context, pkg: String): String {
    if (pkg.isEmpty()) return ""
    labelCache[pkg]?.let { return it }
    val label = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().trim()
    } catch (e: Exception) {
        logWarn("appLabel($pkg) failed: ${e.javaClass.simpleName}")
        ""
    }
    if (label.isNotEmpty()) labelCache[pkg] = label
    return label
}
