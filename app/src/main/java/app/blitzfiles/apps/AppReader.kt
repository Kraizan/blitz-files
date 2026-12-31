package app.blitzfiles.apps

import android.app.usage.StorageStatsManager
import android.app.usage.UsageStats
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import java.time.ZoneId
import java.util.Calendar

/** How far back usage is asked for. Android keeps no more. */
private const val YEARS_BACK = 2

/** The apps of this user that could be offered. All of it is slow: off the main thread only. */
object AppReader {
    /**
     * Apps with a launcher icon that the user can uninstall. Sizes are read only for those that
     * could be listed under the shortest period.
     */
    fun read(context: Context): List<InstalledApp> {
        val packages = context.packageManager
        val kept = keptApps(context)
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val used = lastUses(context)
        // Part of the system, updated or not: it can't be removed.
        val system = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
        val apps = packages.queryIntentActivities(launcher, 0)
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.flags and system == 0 && it.packageName !in kept }
            .mapNotNull { info ->
                val installed = try {
                    packages.getPackageInfo(info.packageName, 0).firstInstallTime
                } catch (e: PackageManager.NameNotFoundException) {
                    return@mapNotNull null
                }
                InstalledApp(info.packageName, packages.getApplicationLabel(info).toString(),
                    installed, used[info.packageName] ?: 0)
            }
        val shortest = Period.QUARTER.cutoff(System.currentTimeMillis(), ZoneId.systemDefault())
        val listed = split(apps, shortest).let { it.unused + it.unrecorded }
            .mapTo(HashSet()) { it.name }
        return apps.map { if (it.name in listed) it.copy(bytes = sizeOf(context, it.name)) else it }
    }

    private fun lastUses(context: Context): Map<String, Long> {
        val now = System.currentTimeMillis()
        val from = Calendar.getInstance().apply { add(Calendar.YEAR, -YEARS_BACK) }.timeInMillis
        val buckets = context.getSystemService(UsageStatsManager::class.java)
            .queryUsageStats(UsageStatsManager.INTERVAL_YEARLY, from, now) ?: return emptyMap()
        return buckets.groupBy { it.packageName }
            .mapValues { (_, all) -> latestUse(all.flatMap(::times).toLongArray()) }
    }

    private fun times(stats: UsageStats) =
        listOf(stats.lastTimeUsed, stats.lastTimeVisible, stats.lastTimeForegroundServiceUsed)

    /** App and data, the cache being part of the data. [NO_SIZE] if Android won't say. */
    fun sizeOf(context: Context, name: String): Long = try {
        val volume = context.packageManager.getApplicationInfo(name, 0).storageUuid
        val stats = context.getSystemService(StorageStatsManager::class.java)
            .queryStatsForPackage(volume, name, Process.myUserHandle())
        stats.appBytes + stats.dataBytes
    } catch (e: Exception) {
        // Gone, on a card that is out, or access taken back meanwhile.
        NO_SIZE
    }

    fun installed(context: Context, name: String): Boolean = try {
        context.packageManager.getPackageInfo(name, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }
}
