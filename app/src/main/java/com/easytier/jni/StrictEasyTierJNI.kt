package com.easytier.jni

/** Authenticated direct streaming without a TUN, with independent native instances. */
internal object StrictEasyTierJNI {
    const val LIBRARY = "libeasytier_ffi.so"

    init {
        System.loadLibrary("easytier_ffi")
    }

    external fun strictDataVersion(): Int
    external fun runNetworkInstance(config: String): Int
    external fun deleteNetworkInstance(instanceName: String): Int
    external fun collectNetworkInfos(maxLength: Int): String?
    external fun listInstances(maxLength: Int): String?
}
