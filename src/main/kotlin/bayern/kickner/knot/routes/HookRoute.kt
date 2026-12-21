package bayern.kickner.knot.routes

import bayern.kickner.klogger.KLogger
import bayern.kickner.klogger.staticLog
import bayern.kickner.knot.config.AppConfig
import bayern.kickner.knot.mail.MailSender
import bayern.kickner.knot.mail.compose
import bayern.kickner.knot.notify.SystemNotifier
import bayern.kickner.knot.ratelimit.RateLimiter
import bayern.kickner.knot.ratelimit.RateLimiter.Verdict
import io.ktor.http.*
import io.ktor.server.plugins.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import bayern.kickner.knot.ResultOf2

private const val TAG = "HookRoute"
private const val API_KEY_HEADER = "X-API-Key"
private const val API_KEY_QUERY_PARAMETER = "apiKey"

/** The rate limit window is one minute, so a request is allowed again after 60 s at the latest. */
private const val RETRY_AFTER_SECONDS = "60"

/**
 * Rejected requests logged per minute. Without a cap, a flood of wrong keys exceeds journald's rate limit, and
 * journald then drops every further line of the service, including real deliveries. Deliberately not configurable.
 */
private const val REJECTION_LOG_LIMIT_PER_MINUTE = 10

/** The single key of the rejection log limiter. All rejected requests share one budget, whoever sends them. */
private const val REJECTION_LOG_KEY = "rejected"

/**
 * JSON payload of a hook request. Everything else in the document is ignored.
 *
 * @property subject Optional mail subject, blank falls back to the fixed default.
 * @property body Required plain-text mail body.
 */
@Serializable
data class HookPayload(val subject: String? = null, val body: String? = null)

private val payloadJson = Json { ignoreUnknownKeys = true }

/**
 * `POST /hook`: authenticates the caller by API key, applies the per-target rate limit, then sends the
 * framed payload as a mail. Failures map to 401 (no or unknown key), 429 (rate limit, with `Retry-After`),
 * 400 (payload), 413 (payload too large) and 502 (delivery failed after all retries).
 *
 * When a target starts exceeding its limit, [systemNotifier] (if configured) is told once per episode. That
 * mail is sent in the background so the 429 does not wait for SMTP.
 *
 * Rejected requests (401) are logged at most [REJECTION_LOG_LIMIT_PER_MINUTE] times per minute, plus one line
 * when that cap is first exceeded. Only the log is capped. Every rejected request still gets its 401, and
 * requests with a valid key are not affected at all.
 */
fun Route.hookRoute(
    config: AppConfig,
    mailSender: MailSender,
    rateLimiter: RateLimiter,
    systemNotifier: SystemNotifier?
) {
    val rejectionLog = RateLimiter(REJECTION_LOG_LIMIT_PER_MINUTE)

    post("/hook") {
        val target = call.apiKey(config.allowApiKeyInQuery)?.let { config.targetForApiKey(it) }
        if (target == null) {
            val rejected = "Rejected hook request from ${call.clientAddress()}: missing or unknown API key"
            when (rejectionLog.tryAcquire(REJECTION_LOG_KEY)) {
                Verdict.ALLOWED -> staticLog(KLogger.Level.WARN, TAG) { rejected }
                Verdict.LIMIT_REACHED -> staticLog(KLogger.Level.WARN, TAG) {
                    "$rejected. More than $REJECTION_LOG_LIMIT_PER_MINUTE rejections per minute, further rejections are not logged until a calm minute"
                }
                Verdict.REJECTED -> Unit
            }
            return@post call.respond(HttpStatusCode.Unauthorized, "Missing or invalid API key")
        }

        when (val result = rateLimiter.tryAcquire(target.apiKey)) {
            Verdict.ALLOWED -> Unit
            Verdict.LIMIT_REACHED, Verdict.REJECTED -> {
                if (result == Verdict.LIMIT_REACHED) {
                    // Logged and mailed once per episode, the following rejections stay quiet so an attack cannot flood the journal
                    staticLog(KLogger.Level.WARN, TAG) {
                        "Rate limit of ${config.rateLimitPerMinute}/min reached for target '${target.name}', rejecting further requests"
                    }
                    if (systemNotifier != null) call.application.launch {
                        systemNotifier.notifyRateLimitReached(target, config.rateLimitPerMinute)
                    }
                }
                call.response.header(HttpHeaders.RetryAfter, RETRY_AFTER_SECONDS)
                return@post call.respond(HttpStatusCode.TooManyRequests, "Rate limit exceeded")
            }
        }

        // receiveText stays outside runCatching: an oversized body throws PayloadTooLargeException, which Ktor answers with 413
        val text = call.receiveText()
        val payload = runCatching { payloadJson.decodeFromString<HookPayload>(text) }
            .getOrElse { return@post call.respond(HttpStatusCode.BadRequest, "Invalid JSON payload") }
        if (payload.body.isNullOrBlank()) return@post call.respond(HttpStatusCode.BadRequest, "Field 'body' must not be empty")

        when (mailSender.send(target, target.compose(payload.subject, payload.body))) {
            is ResultOf2.Success -> {
                staticLog(KLogger.Level.INFO, TAG) { "Mail sent for target '${target.name}'" }
                call.respond(HttpStatusCode.OK, "ok")
            }

            is ResultOf2.Failure -> call.respond(HttpStatusCode.BadGateway, "Mail delivery failed")
        }
    }
}

/** An IPv4 or IPv6 address in text form, at most 45 characters long. A loose check, it only keeps other text out. */
private val ipAddress = Regex("[0-9a-fA-F.:]{1,45}")

/**
 * Behind the reverse proxy the connection peer is always the proxy, so the forwarded header names the real client.
 * Only its last entry counts, because the proxy appends that one itself and everything before it comes from the
 * client. An entry that is no IP address is ignored and the peer is logged instead, so a client cannot put control
 * characters or long text into the log. The IP address, not the host name: that would cost a reverse DNS lookup.
 */
private fun RoutingCall.clientAddress(): String =
    request.headers.getAll("X-Forwarded-For")?.lastOrNull()?.substringAfterLast(',')?.trim()
        ?.takeIf { ipAddress.matches(it) }
        ?: request.origin.remoteAddress

/** The presented API key: the header wins, the query parameter only counts when enabled. Blank values count as absent. */
private fun RoutingCall.apiKey(allowQueryParameter: Boolean): String? {
    val fromHeader = request.header(API_KEY_HEADER)?.takeUnless { it.isBlank() }
    return fromHeader
        ?: if (allowQueryParameter) request.queryParameters[API_KEY_QUERY_PARAMETER]?.takeUnless { it.isBlank() } else null
}
