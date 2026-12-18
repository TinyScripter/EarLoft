package de.kleinabersmart.earloft.core.ui.devicesync

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import de.kleinabersmart.earloft.core.data.devicesync.DriveAuth
import de.kleinabersmart.earloft.core.network.drive.DriveApi
import kotlinx.coroutines.tasks.await
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Google Drive is not usable here: no Play services, or the app is not registered with Google for this signature. */
class DriveUnavailableException(cause: Throwable) : IOException("Google Drive not available", cause)

/**
 * Access to the app's hidden folder in Google Drive with Play services' authorization API (`sync_konzept.md` 4.1). Tokens are
 * fetched anew for every exchange (they last an hour, there is no refresh token on the device); without a needed consent that
 * happens silently. Only [authorize] with an activity can show the consent.
 */
@Singleton
class GoogleDriveAuth @Inject constructor(@param:ApplicationContext private val context: Context) : DriveAuth {

    private val request: AuthorizationRequest =
        AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(DriveApi.SCOPE))).build()

    override suspend fun token(): String? {
        val result = authorize(context)
        return if (result.hasResolution()) null else result.accessToken
    }

    override suspend fun clearToken(token: String) {
        try {
            Identity.getAuthorizationClient(context).clearToken(ClearTokenRequest.builder().setToken(token).build()).await()
        } catch (e: ApiException) {
            Log.w(TAG, "Token not cleared", e)
        }
    }

    /**
     * Asks for access. If the result [AuthorizationResult.hasResolution], its pending intent shows the account choice and consent;
     * its answer goes to [resultOf]. @throws DriveUnavailableException without Play services or registration.
     */
    suspend fun authorize(context: Context): AuthorizationResult = try {
        Identity.getAuthorizationClient(context).authorize(request).await()
    } catch (e: ApiException) {
        throw DriveUnavailableException(e)
    }

    /**
     * Like [authorize], for turning the sync on: a token that Play services still hold is not trusted but fetched anew. Access
     * withdrawn in the Google account then asks for consent right away, instead of turning on and failing at the first exchange.
     * Without a connection, the held token is used.
     */
    suspend fun authorizeFresh(context: Context): AuthorizationResult {
        val held = authorize(context)
        val token = held.accessToken
        if (held.hasResolution() || token == null) return held
        clearToken(token)
        return try {
            authorize(context)
        } catch (e: DriveUnavailableException) {
            Log.w(TAG, "Token not renewed", e)
            held
        }
    }

    /** The answer of the consent screen. @throws DriveUnavailableException if refused or not possible. */
    fun resultOf(data: Intent?): AuthorizationResult = try {
        Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)
    } catch (e: ApiException) {
        throw DriveUnavailableException(e)
    }

    private companion object {
        const val TAG = "GoogleDriveAuth"
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal interface DriveAuthModule {
    @Binds
    fun bindDriveAuth(auth: GoogleDriveAuth): DriveAuth
}
