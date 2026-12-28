package dev.fidelco.guardrail

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings

internal data class LaunchableApp(
    val packageName: String,
    val label: String
)

internal object AppCatalog {

    private val FALLBACK_HOME_PACKAGES = setOf(
        "com.android.launcher3",
        "app.olauncher",
        "com.google.android.apps.nexuslauncher"
    )

    /**
     * All launchable apps for the minimalist launcher drawer.
     * Keeps Phone, Settings, Camera, and Clock launchable; excludes only Guardrail itself.
     */
    fun drawerApps(context: Context): List<LaunchableApp> {
        val packageManager = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return queryLauncherActivities(packageManager, launcherIntent)
            .mapNotNull { resolveInfo ->
                val packageName = resolveInfo.activityInfo?.packageName ?: return@mapNotNull null
                val label = resolveInfo.loadLabel(packageManager).toString().trim()
                if (packageName == context.packageName || label.isEmpty()) null
                else LaunchableApp(packageName, label)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    /**
     * Apps eligible to be restricted by focus schedules.
     * Excludes recovery packages (Settings, Home, Dialer, Guardrail).
     */
    fun launchableApps(context: Context): List<LaunchableApp> {
        val protectedPackages = protectedPackages(context)
        return drawerApps(context).filterNot { it.packageName in protectedPackages }
    }

    fun protectedPackages(context: Context): Set<String> =
        settingsPackages(context) + homePackages(context) + dialerPackages(context) + context.packageName

    fun settingsPackages(context: Context): Set<String> =
        setOfNotNull(resolvePackage(context, Intent(Settings.ACTION_SETTINGS)))

    /**
     * All installed HOME handlers, never the framework's "android" ResolverActivity.
     * Fallback launcher packages ensure Home stays recoverable during lockdown even
     * when package visibility or default-launcher resolution is incomplete.
     */
    fun homePackages(context: Context): Set<String> {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = queryLauncherActivities(context.packageManager, homeIntent)
            .mapNotNull { it.activityInfo?.packageName }
            .filterNot { it == "android" }
            .toSet()
        return resolved + FALLBACK_HOME_PACKAGES
    }

    fun dialerPackage(context: Context): String? =
        resolvePackage(context, Intent(Intent.ACTION_DIAL))

    private fun dialerPackages(context: Context): Set<String> =
        setOfNotNull(dialerPackage(context))

    fun cameraPackage(context: Context): String? =
        resolvePackage(context, Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))

    fun isDefaultLauncher(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = context.getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME)) {
                return rm.isRoleHeld(RoleManager.ROLE_HOME)
            }
        }
        return resolvePackage(context, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)) == context.packageName
    }

    @Suppress("DEPRECATION")
    private fun queryLauncherActivities(
        packageManager: PackageManager,
        intent: Intent
    ) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        packageManager.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
    } else {
        packageManager.queryIntentActivities(intent, 0)
    }

    @Suppress("DEPRECATION")
    private fun resolvePackage(context: Context, intent: Intent): String? {
        val packageManager = context.packageManager
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.resolveActivity(
                intent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
            )
        } else {
            packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
        }
        return resolved?.activityInfo?.packageName
    }
}
