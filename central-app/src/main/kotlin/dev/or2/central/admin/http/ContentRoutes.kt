package dev.or2.central.admin.http

import dev.or2.central.admin.AdminResult
import dev.or2.central.admin.NewsInput
import dev.or2.central.admin.PollInput
import dev.or2.central.admin.PublishRequest
import dev.or2.central.admin.TestVoteRequest
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put

private suspend inline fun <reified T : Any> ApplicationCall.respondCreated(result: AdminResult<T>) {
    when (result) {
        is AdminResult.Ok -> respond(HttpStatusCode.Created, result.value)
        is AdminResult.Fail -> respondError(result.status, result.message)
    }
}

fun Route.newsRoutes(deps: AdminRouteDeps) {
    get("/news") { staff(deps) { call.respondResult(deps.news.list(it)) } }

    post("/news") {
        staff(deps) { actor ->
            val body = call.readBody<NewsInput>() ?: return@staff
            call.respondCreated(deps.news.create(actor, body))
        }
    }

    get("/news/{id}") {
        staff(deps) { actor ->
            val id = intIdParam("id") ?: return@staff
            call.respondResult(deps.news.get(actor, id))
        }
    }

    put("/news/{id}") {
        staff(deps) { actor ->
            val id = intIdParam("id") ?: return@staff
            val body = call.readBody<NewsInput>() ?: return@staff
            call.respondResult(deps.news.update(actor, id, body))
        }
    }

    post("/news/{id}/publish") {
        staff(deps) { actor ->
            val id = intIdParam("id") ?: return@staff
            val body = call.readBody<PublishRequest>() ?: return@staff
            call.respondResult(deps.news.publish(actor, id, body))
        }
    }

    post("/news/{id}/unpublish") {
        staff(deps) { actor ->
            val id = intIdParam("id") ?: return@staff
            call.respondResult(deps.news.unpublish(actor, id))
        }
    }

    delete("/news/{id}") {
        staff(deps) { actor ->
            val id = intIdParam("id") ?: return@staff
            call.respondResult(deps.news.delete(actor, id))
        }
    }
}

fun Route.pollRoutes(deps: AdminRouteDeps) {
    get("/polls") { staff(deps) { call.respondResult(deps.polls.list(it)) } }

    post("/polls") {
        staff(deps) { actor ->
            val body = call.readBody<PollInput>() ?: return@staff
            call.respondCreated(deps.polls.create(actor, body))
        }
    }

    get("/polls/{id}") {
        staff(deps) { actor ->
            val id = intIdParam("id") ?: return@staff
            call.respondResult(deps.polls.get(actor, id))
        }
    }

    put("/polls/{id}") {
        staff(deps) { actor ->
            val id = intIdParam("id") ?: return@staff
            val body = call.readBody<PollInput>() ?: return@staff
            call.respondResult(deps.polls.update(actor, id, body))
        }
    }

    post("/polls/{id}/status") {
        staff(deps) { actor ->
            val id = intIdParam("id") ?: return@staff
            val body = call.readBody<StatusRequest>() ?: return@staff
            call.respondResult(deps.polls.setStatus(actor, id, body.status))
        }
    }

    delete("/polls/{id}") {
        staff(deps) { actor ->
            val id = intIdParam("id") ?: return@staff
            call.respondResult(deps.polls.delete(actor, id))
        }
    }

    delete("/polls/{id}/votes") {
        staff(deps) { actor ->
            val id = intIdParam("id") ?: return@staff
            call.respondResult(deps.polls.clearVotes(actor, id))
        }
    }

    post("/polls/{id}/test-vote") {
        staff(deps) { actor ->
            val id = intIdParam("id") ?: return@staff
            val body = call.readBody<TestVoteRequest>() ?: return@staff
            call.respondResult(deps.polls.testVote(actor, id, body))
        }
    }
}
