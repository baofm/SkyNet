package com.skynet.capture.core

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

data class AppDisplayInfo(
    val uid: Int,
    val packageName: String,
    val appName: String,
    val icon: ImageBitmap?,
    val isSystem: Boolean
)

class AppInfoCache(private val context: Context) {
    private val pm: PackageManager = context.packageManager
    private val uidCache = ConcurrentHashMap<Int, AppDisplayInfo>()

    fun getAppInfoForUid(uid: Int): AppDisplayInfo {
        if (uid < 0) {
            return AppDisplayInfo(uid, "unknown", "Unknown ($uid)", null, true)
        }
        uidCache[uid]?.let { return it }

        val resolved = resolveUid(uid)
        uidCache[uid] = resolved
        return resolved
    }

    private fun resolveUid(uid: Int): AppDisplayInfo {
        if (uid == 0) {
            return AppDisplayInfo(0, "root", "root (UID 0)", null, true)
        }
        if (uid == 1000) {
            return AppDisplayInfo(1000, "android.uid.system", "Android System", null, true)
        }
        if (uid == 2000) {
            return AppDisplayInfo(2000, "com.android.shell", "ADB Shell", null, true)
        }

        return try {
            val packages = pm.getPackagesForUid(uid)
            val pkg = packages?.firstOrNull()
            if (pkg != null) {
                val appInfo = pm.getApplicationInfo(pkg, 0)
                val label = pm.getApplicationLabel(appInfo).toString()
                val isSys = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                val iconBitmap = runCatching { drawableToImageBitmap(pm.getApplicationIcon(appInfo)) }.getOrNull()
                AppDisplayInfo(uid, pkg, label, iconBitmap, isSys)
            } else {
                AppDisplayInfo(uid, "uid.$uid", "UID $uid", null, true)
            }
        } catch (_: Exception) {
            AppDisplayInfo(uid, "uid.$uid", "UID $uid", null, true)
        }
    }

    suspend fun loadInstalledApps(includeSystem: Boolean): List<AppDisplayInfo> =
        withContext(Dispatchers.IO) {
            val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            val byUid = LinkedHashMap<Int, AppDisplayInfo>()
            for (appInfo in apps) {
                val isSys = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                if (!includeSystem && isSys) continue
                val uid = appInfo.uid
                if (byUid.containsKey(uid)) continue

                val cached = uidCache[uid]
                if (cached != null) {
                    byUid[uid] = cached
                } else {
                    val label = runCatching { pm.getApplicationLabel(appInfo).toString() }
                        .getOrDefault(appInfo.packageName)
                    val icon = runCatching { drawableToImageBitmap(pm.getApplicationIcon(appInfo)) }.getOrNull()
                    val info = AppDisplayInfo(
                        uid = uid,
                        packageName = appInfo.packageName,
                        appName = label,
                        icon = icon,
                        isSystem = isSys
                    )
                    uidCache[uid] = info
                    byUid[uid] = info
                }
            }
            byUid.values.sortedWith(compareBy<AppDisplayInfo> { it.isSystem }.thenBy { it.appName.lowercase() })
        }

    private fun drawableToImageBitmap(drawable: Drawable): ImageBitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return drawable.bitmap.asImageBitmap()
        }
        val width = drawable.intrinsicWidth.coerceIn(1, 96)
        val height = drawable.intrinsicHeight.coerceIn(1, 96)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap.asImageBitmap()
    }
}
