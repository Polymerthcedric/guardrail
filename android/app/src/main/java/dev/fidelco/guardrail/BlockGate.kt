package dev.fidelco.guardrail

import dev.fidelco.guardrail.core.FocusPolicyEngine

internal fun shouldGatePackage(
    packageName: String,
    restrictedApps: Set<String>,
    lockdownActive: Boolean,
    recoveryPackages: Set<String> = emptySet(),
): Boolean = FocusPolicyEngine.shouldGatePackage(packageName, restrictedApps, lockdownActive, recoveryPackages)

internal fun packagesToObserve(
    restrictedApps: Set<String>,
    recoveryPackages: Set<String>,
    browserPackages: Set<String>,
    lockdownActive: Boolean = false,
): Set<String>? = FocusPolicyEngine.packagesToObserve(
    restrictedApps,
    recoveryPackages,
    browserPackages,
    lockdownActive
)
