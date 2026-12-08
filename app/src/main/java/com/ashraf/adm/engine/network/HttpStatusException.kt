package com.ashraf.adm.engine.network

import java.io.IOException

/**
 * An HTTP response failure with an explicit retry policy.
 *
 * Only request timeouts, rate limits, and server-side failures are retryable.
 * Other HTTP statuses indicate a request/resource problem that repeating the
 * same request is not expected to fix.
 */
class HttpStatusException(
    val statusCode: Int
) : IOException("Server returned HTTP $statusCode") {
    val isRetryable: Boolean
        get() = statusCode == 408 || statusCode == 429 || statusCode in 500..599
}
