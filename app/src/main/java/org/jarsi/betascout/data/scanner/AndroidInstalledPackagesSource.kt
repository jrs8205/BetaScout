package org.jarsi.betascout.data.scanner

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build

/**
 * Thin adapter over the real PackageManager. No logic —
 * all decisions happen in DefaultPackageScanner (unit-tested).
 * Requires the QUERY_ALL_PACKAGES permission to see all packages.
 */
class AndroidInstalledPackagesSource(
    private val packageManager: PackageManager,
) : InstalledPackagesSource {

    override fun installedPackages(): List<RawInstalledPackage> {
        val launcherPackages = launcherPackageNames()
        return getInstalledPackagesCompat().map { describe(it, it.packageName in launcherPackages) }
    }

    override fun installedPackage(pkg: String): RawInstalledPackage? = try {
        val info = packageManager.getPackageInfo(pkg, 0)
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)
        describe(info, packageManager.queryIntentActivities(launcher, 0).isNotEmpty())
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun describe(pkg: android.content.pm.PackageInfo, launcher: Boolean): RawInstalledPackage {
        val info = pkg.applicationInfo
        @Suppress("DEPRECATION")
        val version = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pkg.longVersionCode else pkg.versionCode.toLong()
        return RawInstalledPackage(
            packageName = pkg.packageName,
            label = info?.loadLabel(packageManager)?.toString() ?: pkg.packageName,
            versionName = pkg.versionName,
            versionCode = version,
            installerPackage = installerOf(pkg.packageName),
            isSystem = info != null && (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
            hasLauncher = launcher,
        )
    }

    /** Packages with a launcher activity — the apps a user would call "the apps on my phone". */
    private fun launcherPackageNames(): Set<String> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(intent, 0)
        }
        return activities.mapNotNull { it.activityInfo?.packageName }.toSet()
    }

    private fun getInstalledPackagesCompat() =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getInstalledPackages(0)
        }

    private fun installerOf(packageName: String): String? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            packageManager.getInstallSourceInfo(packageName).installingPackageName
        } else {
            @Suppress("DEPRECATION")
            packageManager.getInstallerPackageName(packageName)
        }
    } catch (e: PackageManager.NameNotFoundException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }
}
