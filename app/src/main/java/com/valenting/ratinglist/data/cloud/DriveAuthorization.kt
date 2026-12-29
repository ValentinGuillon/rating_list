package com.valenting.ratinglist.data.cloud

import android.accounts.Account
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class DriveConsentRequired : IllegalStateException("Google Drive authorization required")
internal class DriveAuthorization(context: Context) {
    companion object { const val SCOPE = "https://www.googleapis.com/auth/drive.appdata" }
    private val client = Identity.getAuthorizationClient(context.applicationContext)
    suspend fun request(email: String? = null, select: Boolean = false): AuthorizationResult {
        val builder = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE)))
            .setOptOutIncludingGrantedScopes(true)
        if (email != null) builder.setAccount(Account(email, "com.google"))
        if (select) builder.setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT)
        return client.authorize(builder.build()).awaitResult()
    }
    fun fromIntent(intent: Intent): AuthorizationResult = client.getAuthorizationResultFromIntent(intent)
    fun token(result: AuthorizationResult): String {
        if (result.hasResolution() || SCOPE !in result.grantedScopes.orEmpty()) throw DriveConsentRequired()
        return result.accessToken?.takeIf(String::isNotBlank) ?: throw DriveConsentRequired()
    }
    suspend fun clear(token: String) { client.clearToken(ClearTokenRequest.builder().setToken(token).build()).awaitResult() }
}

private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener { task ->
        if (task.isCanceled) continuation.cancel()
        else if (task.isSuccessful) continuation.resume(task.result)
        else continuation.resumeWithException(task.exception ?: IllegalStateException("Google authorization failed"))
    }
}
