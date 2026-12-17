package com.ermao.library.features.auth

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

data class MobileAccessState(
    val checking: Boolean = false,
    val awaitingApproval: Boolean = false,
    val webAddress: String? = null,
    val gateway: String? = null,
    val message: String? = null,
    val offer: BindingOffer? = null,
)

data class BindingOffer(val subject: String, val username: String, val userId: String, val account: String)

interface MobileAccessActions {
    fun scanInvitation(text: String, addressOnly: Boolean)
    fun loginWithFnos(address: String)
    fun cancelMobileLogin()
    fun finishFnosWebLogin(address: String?, cookies: String?)
    fun forgetFnos(address: String)
    fun answerBinding(confirm: Boolean)
    fun dismissMobileMessage()
}

fun Context.prefersLocalRoute(): Boolean {
    val manager = getSystemService(ConnectivityManager::class.java) ?: return true
    val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return true
    return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
}
