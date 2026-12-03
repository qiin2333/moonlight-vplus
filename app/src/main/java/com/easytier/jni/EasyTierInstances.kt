package com.easytier.jni

import org.json.JSONObject

internal object EasyTierInstances {
    fun resolve(root: JSONObject, instanceName: String): JSONObject? =
            root.optJSONObject("map")?.optJSONObject(instanceName)
}
