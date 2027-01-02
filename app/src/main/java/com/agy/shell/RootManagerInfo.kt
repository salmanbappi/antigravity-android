package com.agy.shell

import org.json.JSONObject

/** Immutable snapshot of live root (`su`) availability and manager guidance. */
class RootManagerInfo(
    @JvmField val granted: Boolean,
    suPath: String?,
    suVersion: String?,
    managerType: String?,
    detectedManagerPackage: String?,
    selinuxContext: String?,
    @JvmField val mountMasterSupported: Boolean,
    guidance: String?,
) {
    @JvmField val suPath: String = suPath ?: ""
    @JvmField val suVersion: String = suVersion ?: ""
    @JvmField val managerType: String = managerType ?: "none"
    @JvmField val detectedManagerPackage: String = detectedManagerPackage ?: ""
    @JvmField val selinuxContext: String = selinuxContext ?: ""
    @JvmField val guidance: String = guidance ?: ""

    fun toJson(): JSONObject = JSONObject().apply {
        try {
            put("granted", granted)
            put("suPath", suPath)
            put("suVersion", suVersion)
            put("managerType", managerType)
            put("detectedManagerPackage", detectedManagerPackage)
            put("selinuxContext", selinuxContext)
            put("mountMasterSupported", mountMasterSupported)
            put("guidance", guidance)
        } catch (_: Exception) {
        }
    }
}
