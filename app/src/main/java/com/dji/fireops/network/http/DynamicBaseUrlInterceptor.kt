package com.dji.fireops.network.http

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Rewrites scheme, host, port, and base path dynamically for Retrofit OpenAPI calls
 * targeting PLACEHOLDER_HOST, leaving external/Glide URLs untouched.
 */
class DynamicBaseUrlInterceptor(
    private val baseUrlProvider: () -> String
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        if (!original.url.host.equals(PLACEHOLDER_HOST, ignoreCase = true)) {
            return chain.proceed(original)
        }
        val configuredBase = baseUrlProvider().trimEnd('/') + "/"
        val parsedBase = configuredBase.toHttpUrlOrNull() ?: return chain.proceed(original)
        val placeholderBase = PLACEHOLDER_BASE_URL.toHttpUrlOrNull() ?: return chain.proceed(original)

        val origPath = original.url.encodedPath
        val basePath = parsedBase.encodedPath.trimEnd('/')
        val relativePath = origPath.removePrefix(placeholderBase.encodedPath.trimEnd('/'))
        val newPath = (basePath + "/" + relativePath.trimStart('/')).replace("//", "/")

        val newUrl = original.url.newBuilder()
            .scheme(parsedBase.scheme)
            .host(parsedBase.host)
            .port(parsedBase.port)
            .encodedPath(newPath)
            .build()

        return chain.proceed(original.newBuilder().url(newUrl).build())
    }

    companion object {
        const val PLACEHOLDER_HOST = "fireops.local"
        const val PLACEHOLDER_BASE_URL = "https://$PLACEHOLDER_HOST/"
    }
}
