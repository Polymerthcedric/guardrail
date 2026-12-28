package dev.fidelco.guardrail

import android.annotation.SuppressLint
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.provider.Settings
import android.util.Log

class GuardrailAdminReceiver : DeviceAdminReceiver() {

    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = ComponentName(context, GuardrailAdminReceiver::class.java)
        if (!dpm.isDeviceOwnerApp(context.packageName)) {
            Log.w(TAG, "active as device ADMIN only; owner ops skipped")
            return
        }
        applyOwnerHardening(dpm, admin, context.packageName)
        Log.i(TAG, "device owner hardening applied")
    }

    companion object {
        private const val TAG = "Guardrail"

        @SuppressLint("InlinedApi", "NewApi")
        fun applyOwnerHardening(dpm: DevicePolicyManager, admin: ComponentName, packageName: String) {
            runCatching {
                dpm.setUninstallBlocked(admin, packageName, true)
            }.onFailure { Log.w(TAG, "setUninstallBlocked failed: ${it.message}") }
            runCatching {
                dpm.setGlobalSetting(admin, Settings.Global.AUTO_TIME, "1")
            }.onFailure { Log.w(TAG, "setGlobalSetting AUTO_TIME failed: ${it.message}") }
            runCatching {
                dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_DATE_TIME)
            }.onFailure { Log.w(TAG, "addUserRestriction DISALLOW_CONFIG_DATE_TIME failed: ${it.message}") }
        }
    }
}
