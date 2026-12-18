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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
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
    private val iconCache = ConcurrentHashMap<Int, ImageBitmap>()
    private val iconAttempted = ConcurrentHashMap.newKeySet<Int>()
    private val pngIconCache = ConcurrentHashMap<String, ByteArray>()

    private val _cacheVersion = MutableStateFlow(0)
    val cacheVersion: StateFlow<Int> = _cacheVersion.asStateFlow()

    /**
     * Non-blocking memory lookup safe to call directly on the Compose main thread.
     */
    fun peekAppInfoForUid(uid: Int): AppDisplayInfo {
        if (uid < 0) return AppDisplayInfo(uid, "unknown", "Unknown ($uid)", null, true)
        uidCache[uid]?.let { cached ->
            val icon = cached.icon ?: iconCache[uid]
            return if (icon != null && cached.icon == null) cached.copy(icon = icon) else cached
        }
        return when (uid) {
            0 -> AppDisplayInfo(0, "root", "root (UID 0)", null, true)
            1000 -> AppDisplayInfo(1000, "android.uid.system", "Android System", null, true)
            2000 -> AppDisplayInfo(2000, "com.android.shell", "ADB Shell", null, true)
            else -> AppDisplayInfo(uid, "uid.$uid", "UID $uid", iconCache[uid], false)
        }
    }

    fun peekIconForUid(uid: Int): ImageBitmap? = iconCache[uid] ?: uidCache[uid]?.icon

    /**
     * Resolves lightweight app metadata (package + label) without decoding icons.
     * Prefer calling from a background thread (e.g. FlowFilterEngine or warmUpUids).
     */
    fun getAppInfoForUid(uid: Int): AppDisplayInfo {
        if (uid < 0) {
            return AppDisplayInfo(uid, "unknown", "Unknown ($uid)", null, true)
        }
        uidCache[uid]?.let { cached ->
            val icon = cached.icon ?: iconCache[uid]
            return if (icon != null && cached.icon == null) cached.copy(icon = icon) else cached
        }

        val resolved = resolveUidMetadata(uid)
        uidCache[uid] = resolved
        return resolved
    }

    /**
     * Lazily loads and caches the app icon for a single UID on Dispatchers.IO.
     */
    suspend fun loadIconForUid(uid: Int): ImageBitmap? {
        if (uid <= 2000) return null
        iconCache[uid]?.let { return it }
        if (uid in iconAttempted) return null

        return withContext(Dispatchers.IO) {
            iconCache[uid]?.let { return@withContext it }
            if (!iconAttempted.add(uid)) return@withContext iconCache[uid]

            val pkg = uidCache[uid]?.packageName?.takeIf { !it.startsWith("uid.") }
                ?: runCatching { pm.getPackagesForUid(uid)?.firstOrNull() }.getOrNull()
                ?: return@withContext null

            val icon = runCatching {
                drawableToImageBitmap(pm.getApplicationIcon(pkg))
            }.getOrNull()

            if (icon != null) {
                iconCache[uid] = icon
                uidCache[uid]?.let { existing ->
                    uidCache[uid] = existing.copy(icon = icon)
                }
            }
            icon
        }
    }

    /**
     * Pre-resolves metadata (and optionally icons) for visible flow UIDs off the main thread.
     */
    suspend fun warmUpUids(uids: Collection<Int>, loadIcons: Boolean = true) {
        if (uids.isEmpty()) return
        val changed = withContext(Dispatchers.IO) {
            var anyUpdated = false
            for (uid in uids) {
                if (uid < 0) continue
                if (!uidCache.containsKey(uid)) {
                    uidCache[uid] = resolveUidMetadata(uid)
                    anyUpdated = true
                }
                if (loadIcons && uid > 2000 && !iconCache.containsKey(uid) && uid !in iconAttempted) {
                    if (iconAttempted.add(uid)) {
                        val pkg = uidCache[uid]?.packageName?.takeIf { !it.startsWith("uid.") }
                        if (pkg != null) {
                            val icon = runCatching {
                                drawableToImageBitmap(pm.getApplicationIcon(pkg))
                            }.getOrNull()
                            if (icon != null) {
                                iconCache[uid] = icon
                                uidCache[uid]?.let { existing ->
                                    uidCache[uid] = existing.copy(icon = icon)
                                }
                                anyUpdated = true
                            }
                        }
                    }
                }
            }
            anyUpdated
        }
        if (changed) {
            _cacheVersion.value = _cacheVersion.value + 1
        }
    }

    private fun resolveUidMetadata(uid: Int): AppDisplayInfo {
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
                AppDisplayInfo(uid, pkg, label, iconCache[uid], isSys)
            } else {
                AppDisplayInfo(uid, "uid.$uid", "UID $uid", null, true)
            }
        } catch (_: Exception) {
            AppDisplayInfo(uid, "uid.$uid", "UID $uid", null, true)
        }
    }

    /**
     * Loads installed apps metadata quickly (flags = 0, no GET_META_DATA and no upfront icon decoding).
     * Icons are loaded lazily per visible row via [loadIconForUid].
     */
    suspend fun loadInstalledApps(includeSystem: Boolean): List<AppDisplayInfo> =
        withContext(Dispatchers.IO) {
            val apps = pm.getInstalledApplications(0)
            val byUid = LinkedHashMap<Int, AppDisplayInfo>(apps.size)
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
                    val info = AppDisplayInfo(
                        uid = uid,
                        packageName = appInfo.packageName,
                        appName = label,
                        icon = iconCache[uid],
                        isSystem = isSys
                    )
                    uidCache[uid] = info
                    byUid[uid] = info
                }
            }
            byUid.values.sortedWith(compareBy<AppDisplayInfo> { it.isSystem }.thenBy { it.appName.lowercase() })
        }

    /**
     * Loads and caches a 96x96 PNG representation of an installed app's launcher icon by package name.
     */
    suspend fun loadIconPngForPackage(packageName: String): ByteArray? {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || pkg.startsWith("uid.")) return null
        pngIconCache[pkg]?.let { return it }

        return withContext(Dispatchers.IO) {
            pngIconCache[pkg]?.let { return@withContext it }
            val bytes = runCatching {
                val drawable = pm.getApplicationIcon(pkg)
                val bitmap = drawableToBitmap(drawable, maxSize = 96)
                val out = ByteArrayOutputStream(4096)
                bitmap.compress(Bitmap.CompressFormat.PNG, 90, out)
                out.toByteArray()
            }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) {
                if (pngIconCache.size >= 512) pngIconCache.clear()
                pngIconCache[pkg] = bytes
            }
            bytes
        }
    }

    private fun drawableToImageBitmap(drawable: Drawable): ImageBitmap =
        drawableToBitmap(drawable, maxSize = 96).asImageBitmap()

    private fun drawableToBitmap(drawable: Drawable, maxSize: Int): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            val bmp = drawable.bitmap
            if (bmp.width <= maxSize && bmp.height <= maxSize) {
                return bmp
            }
            return Bitmap.createScaledBitmap(bmp, maxSize, maxSize, true)
        }
        val width = drawable.intrinsicWidth.coerceIn(48, maxSize)
        val height = drawable.intrinsicHeight.coerceIn(48, maxSize)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }
}
