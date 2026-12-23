package com.nuvio.app.core.network

import okhttp3.OkHttpClient

internal object SharedOkHttpClient {
    val base: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(NuvioDns)
            .addInterceptor { chain ->
                val request = chain.request()
                if (AdBlock.isBlocked(request.url.host)) throw java.io.IOException("blocked by ad blocker: ${request.url.host}")
                chain.proceed(request)
            }
            .build()
    }
}
