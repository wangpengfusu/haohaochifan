package app.chompass.services.ai

import android.content.Context
import app.chompass.R
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException

/** Settings and onboarding must show the same actionable failure, without key/header data. */
internal fun apiKeyTestFailureMessage(context: Context, error: Throwable?): String {
    if (error is AiError.Network) {
        val causes = generateSequence(error.cause) { it.cause }.take(16).toList()
        val resource = when {
            causes.any { it is UnknownHostException } -> R.string.ai_key_test_dns
            causes.any { it is SSLException || it is CertificateException } -> R.string.ai_key_test_tls
            causes.any { it is InterruptedIOException } -> R.string.ai_key_test_timeout
            causes.any { it is ConnectException || it is NoRouteToHostException } -> R.string.ai_key_test_connect
            else -> R.string.ai_key_test_network_detail
        }
        // Class names supply diagnostics without exposing raw socket messages or credentials.
        return context.getString(resource, error.cause?.javaClass?.simpleName ?: "Network")
    }
    val detail = (error as? AiError)?.userMessage(context)
        ?: context.getString(R.string.ai_error_provider_error)
    return if (error is AiError.Api && error.httpStatus != null) {
        context.getString(R.string.ai_key_test_http, error.httpStatus, detail)
    } else {
        context.getString(R.string.settings_ai_key_test_failed, detail)
    }
}
