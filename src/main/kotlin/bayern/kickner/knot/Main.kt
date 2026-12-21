package bayern.kickner.knot

import bayern.kickner.klogger.KLogger
import bayern.kickner.klogger.slf4j.slf4jBridge
import bayern.kickner.klogger.staticLog
import bayern.kickner.knot.cli.generateApiKey
import bayern.kickner.knot.cli.sendTestMail
import bayern.kickner.knot.config.AppConfig
import bayern.kickner.knot.config.configSource
import bayern.kickner.knot.config.loadConfig
import bayern.kickner.knot.mail.MailSender
import bayern.kickner.knot.notify.SystemNotifier
import bayern.kickner.knot.notify.timestampFormat
import bayern.kickner.knot.ratelimit.RateLimiter
import bayern.kickner.knot.routes.healthRoute
import bayern.kickner.knot.routes.hookRoute
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.plugins.bodylimit.*
import io.ktor.server.routing.*
import kotlinx.coroutines.*
import java.time.Instant
import java.time.ZoneId
import kotlin.concurrent.thread
import kotlin.system.exitProcess

private const val TAG = "Main"

/**
 * `EX_CONFIG` from sysexits.h, used when the config file is rejected. knot.service lists it in
 * `RestartPreventExitStatus`: a restart cannot fix a broken config, so systemd must not loop.
 */
private const val EXIT_CONFIG_ERROR = 78

/**
 * The server could not start, typically because the address could not be bound. A plain failure, so systemd
 * restarts KNot (knot.service allows 5 starts in 5 minutes): an address that is not assigned yet at boot, e.g. a
 * VPN interface, usually is a few seconds later.
 */
private const val EXIT_START_FAILED = 1

/**
 * `EX_USAGE` from sysexits.h: an unknown command line argument. A typo must not silently start the server, and
 * knot.service does not restart on it either.
 */
private const val EXIT_USAGE = 64

private const val USAGE = "Usage: java -jar knot.jar [config=<path> | config=-] [check | key | test=<target name>]"

/** Alert texts are short. Anything bigger is a mistake or an attempt to exhaust memory. */
private const val MAX_BODY_BYTES = 256L * 1024

/** Version and build time for the log banner and the mails, e.g. `1.0.0 (built 20.09.2026 12:06:19 CEST)`. */
internal val appVersion: String =
    "${BuildConfig.VERSION} (built ${Instant.ofEpochMilli(BuildConfig.BUILD_TIME).atZone(ZoneId.systemDefault()).format(timestampFormat)})"

val globalScope = CoroutineScope(Dispatchers.Default + SupervisorJob() + CoroutineName("global"))

/**
 * Entry point. Loads the config (`config=<path>`, default `config.json` in the working directory, `config=-` reads
 * standard input), then serves `/hook` and `/healthz` until the process is stopped. A config problem ends the process
 * with [EXIT_CONFIG_ERROR], a failed start (e.g. a taken port) with [EXIT_START_FAILED].
 *
 * Three arguments run a one-off command instead of the server: `key` prints a fresh API key (no config needed),
 * `check` only loads and validates the config, `test=<target name>` sends a test mail through that target and
 * exits with 0 on success, 1 otherwise. Any other argument ends the process with [EXIT_USAGE].
 */
fun main(args: Array<String>) {
    KLogger.configure {
        logToConsole()
        minLevel = KLogger.Level.DEBUG
        // Ktor logs through SLF4J, which Klogger picks up. Only its warnings and errors are worth the journal.
        slf4jBridge { minLevel = KLogger.Level.WARN }
    }

    val unknown = args.filterNot(::isKnownArgument)
    if (unknown.isNotEmpty()) {
        staticLog(KLogger.Level.ERROR, TAG) { "Unknown argument(s): ${unknown.joinToString(" ")}. $USAGE" }
        exitProcess(EXIT_USAGE)
    }

    if (args.contains("key")) {
        // Key on stdout, hint on stderr, so `KEY=$(java -jar knot.jar key)` captures only the key
        System.err.println("Fresh API key for a target's apiKey. Keep it secret:")
        println(generateApiKey())
        return
    }

    val configPath = argValue(args, "config") ?: "config.json"
    val config = when (val result = loadConfig(configPath)) {
        is ResultOf2.Success -> result.value
        is ResultOf2.Failure -> {
            staticLog(KLogger.Level.ERROR, TAG) { result.value }
            exitProcess(EXIT_CONFIG_ERROR)
        }
    }

    if (args.contains("check")) {
        staticLog(KLogger.Level.INFO, TAG) { "${configSource(configPath)} is valid" }
        return
    }

    val mailSender = MailSender()
    argValue(args, "test")?.let { targetName ->
        val result = runBlocking { sendTestMail(config, targetName, mailSender, appVersion) }
        exitProcess(if (result is ResultOf2.Success) 0 else 1)
    }

    val notifier = if (config.sendSystemMails) SystemNotifier(config.defaultTarget, mailSender, appVersion) else null
    val server = knotServer(config, mailSender, notifier)

    runCatching { server.start(wait = true) }.onFailure { error ->
        staticLog(KLogger.Level.ERROR, TAG) { "Could not start on ${config.listenHost}:${config.listenPort}: ${error.rootCause().message}" }
        exitProcess(EXIT_START_FAILED)
    }
}

/**
 * Builds the HTTP server: logs the banner, sends the startup mail in the background and registers the JVM
 * shutdown hook that sends the stop mail. Ktor's own shutdown hook stops the engine.
 */
fun knotServer(
    config: AppConfig,
    mailSender: MailSender,
    notifier: SystemNotifier?
): EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration> {
    staticLog(KLogger.Level.INFO, TAG) {
        "KNot $appVersion listening on ${config.listenHost}:${config.listenPort} with ${config.allTargets.size} target(s): ${config.allTargets.joinToString { it.name }}"
    }

    globalScope.launch {
        notifier?.notifyStarted()
    }

    val server = embeddedServer(CIO, host = config.listenHost, port = config.listenPort) {
        knot(config, mailSender, RateLimiter(config.rateLimitPerMinute), notifier)
    }

    Runtime.getRuntime().addShutdownHook(thread(false) {
        staticLog(KLogger.Level.INFO, TAG) { "Shutting down" }
        notifier?.notifyStopped()
    })

    return server
}

/**
 * Ktor module wiring the two endpoints. Kept apart from the server setup so route tests can host it with fakes.
 */
fun Application.knot(config: AppConfig, mailSender: MailSender, rateLimiter: RateLimiter, systemNotifier: SystemNotifier?) {
    install(RequestBodyLimit) {
        bodyLimit { MAX_BODY_BYTES }
    }
    routing {
        healthRoute()
        hookRoute(config, mailSender, rateLimiter, systemNotifier)
    }
}

/** The value of the first `key=value` argument with [key], `null` without one. */
private fun argValue(args: Array<String>, key: String): String? = args.firstNotNullOfOrNull { arg ->
    val parts = arg.split('=', limit = 2)
    if (parts.first() == key) parts.getOrNull(1) else null
}

/** True for every argument KNot knows. */
private fun isKnownArgument(arg: String) =
    arg == "key" || arg == "check" || arg.startsWith("config=") || arg.startsWith("test=")

private fun Throwable.rootCause(): Throwable = generateSequence(this) { it.cause }.last()
