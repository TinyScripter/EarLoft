package de.kleinabersmart.earloft.core.network

import okhttp3.Interceptor
import okhttp3.Response
import javax.inject.Inject

/**
 * Turns the account in a URL ([forAccount]) into the request tag [AccountTag], which the servers' auth interceptors read. The first
 * *application* interceptor: no other interceptor, no cache key and no server sees the parameter, and OkHttp keeps the tag when it
 * follows a redirect (each server only accepts it on its own host, as with its own tag).
 */
class AccountInterceptor @Inject constructor() : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val sourceId = request.url.queryParameter(ACCOUNT_PARAMETER) ?: return chain.proceed(request)
        val url = request.url.newBuilder().removeAllQueryParameters(ACCOUNT_PARAMETER).build()
        return chain.proceed(request.newBuilder().url(url).tag(AccountTag::class.java, AccountTag(sourceId)).build())
    }
}
