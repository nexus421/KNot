package bayern.kickner.knot.routes

import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

/**
 * `GET /healthz`: unauthenticated liveness check for monitoring, the same path as in the other tools of the family.
 * Answers `ok` as long as the process runs. A config that failed to load never gets this far, because KNot exits at
 * startup instead. `GET /health` stays as an alias, so existing monitors keep working.
 */
fun Route.healthRoute() {
    for (path in listOf("/healthz", "/health")) {
        get(path) {
            call.respondText("ok")
        }
    }
}
