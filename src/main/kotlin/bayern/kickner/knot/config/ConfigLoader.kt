package bayern.kickner.knot.config

import jakarta.mail.internet.InternetAddress
import kotlinx.serialization.json.Json
import bayern.kickner.knot.ResultOf2
import java.io.File
import java.io.InputStream

/** Shorter keys are trivially brute-forced. The key is the only authentication KNot has. */
private const val MIN_API_KEY_LENGTH = 16

/** The `config=` value that reads the config from standard input, where systemd's `StandardInput=file:` puts it. */
const val CONFIG_FROM_STDIN = "-"

/**
 * Loads and validates the configuration file at [path], or reads it from [stdin] when [path] is [CONFIG_FROM_STDIN].
 *
 * Unknown keys are errors, so a typo cannot silently fall back to a default. Every validation issue is
 * collected into one message, so a broken config needs only one restart to fix.
 *
 * @return the config, or a human-readable failure message. A parse failure keeps only the first line of the
 * parser's message, which names the position and at most the offending token, never the whole document. A secret
 * in a wrongly typed field (a boolean, an enum, a key name) can still show up as that token.
 */
fun loadConfig(path: String, stdin: InputStream = System.`in`): ResultOf2<AppConfig, String> {
    val fromStdin = path == CONFIG_FROM_STDIN
    val file = File(path)
    if (fromStdin.not() && file.exists().not()) return ResultOf2.Failure("Config file not found: ${file.absolutePath}")
    val source = configSource(path)

    val text = runCatching { if (fromStdin) stdin.readBytes().decodeToString() else file.readText() }
        .getOrElse { return ResultOf2.Failure("$source could not be read: ${it.message}") }
    val config = runCatching { Json.decodeFromString<AppConfig>(text) }
        .getOrElse { return ResultOf2.Failure("$source could not be parsed: ${sanitize(it.message)}") }

    val issues = validate(config)
    if (issues.isNotEmpty()) return ResultOf2.Failure("$source is invalid:\n" + issues.joinToString("\n") { "- $it" })

    return ResultOf2.Success(config)
}

/** Names where the config of [path] comes from, for log lines: `Config file /etc/...` or `Config on standard input`. */
fun configSource(path: String): String =
    if (path == CONFIG_FROM_STDIN) "Config on standard input" else "Config file ${File(path).absolutePath}"

/**
 * Keeps only the first line of a kotlinx.serialization message: the following lines are either a developer
 * hint ("Use 'ignoreUnknownKeys = true' ...") or the offending document ("JSON input: ..."), which holds secrets.
 */
private fun sanitize(message: String?): String =
    message?.substringBefore("JSON input")?.lineSequence()?.first()?.trim()?.ifEmpty { null } ?: "unknown error"

private fun validate(config: AppConfig): List<String> {
    val issues = mutableListOf<String>()

    if (config.listenHost.isBlank()) issues += "listenHost must not be blank"
    if (config.listenPort.isValidPort().not()) issues += "listenPort must be between 1 and 65535"
    if (config.rateLimitPerMinute < 1) issues += "rateLimitPerMinute must be at least 1"

    issues += validateTarget("default", config.defaultTarget)
    config.targets.forEachIndexed { index, target -> issues += validateTarget("targets[$index] ('${target.name}')", target) }

    val duplicateKeys = config.allTargets.groupBy { it.apiKey }.filterValues { it.size > 1 }.values
    duplicateKeys.forEach { targets -> issues += "apiKey of ${targets.joinToString(" and ") { "'${it.name}'" }} is not unique" }
    // Names select the target for `test=` and appear in logs and system mails, a duplicate would be ambiguous
    val duplicateNames = config.allTargets.groupBy { it.name }.filterValues { it.size > 1 }.keys
    duplicateNames.forEach { name -> issues += "target name '$name' is not unique" }

    return issues
}

private fun validateTarget(owner: String, target: Target): List<String> {
    val issues = mutableListOf<String>()
    fun report(message: String) = issues.add("$owner: $message")

    if (target.name.isBlank()) report("name must not be blank")
    if (target.apiKey.isBlank()) report("apiKey must not be blank")
    else if (target.apiKey.length < MIN_API_KEY_LENGTH) report("apiKey must be at least $MIN_API_KEY_LENGTH characters long")
    if (target.to.isValidAddress().not()) report("'to' is not a valid mail address")

    val smtp = target.smtp
    if (smtp.host.isBlank()) report("smtp.host must not be blank")
    if (smtp.port.isValidPort().not()) report("smtp.port must be between 1 and 65535")
    if (smtp.username.isBlank()) report("smtp.username must not be blank")
    if (smtp.password.isBlank()) report("smtp.password must not be blank")
    if (smtp.from.isValidAddress().not()) report("smtp.from is not a valid mail address")

    return issues
}

private fun Int.isValidPort() = this in 1..65535

/** Jakarta Mail is the authority on address syntax. A strict parse also rejects address lists. */
private fun String.isValidAddress() = runCatching { InternetAddress(this, true).validate() }.isSuccess
