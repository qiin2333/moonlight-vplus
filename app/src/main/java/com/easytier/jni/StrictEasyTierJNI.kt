package com.easytier.jni

/** Separate native runtime for authenticated direct streaming without a TUN. */
internal object StrictEasyTierJNI {
    const val LIBRARY = "libeasytier_strict_android_jni.so"

    init {
        System.loadLibrary("easytier_strict_android_jni")
    }

    external fun strictDataVersion(): Int
    external fun runNetworkInstance(config: String): Int
    external fun deleteNetworkInstance(instanceName: String): Int
    external fun collectNetworkInfos(maxLength: Int): String?
    external fun listInstances(maxLength: Int): String?
}
