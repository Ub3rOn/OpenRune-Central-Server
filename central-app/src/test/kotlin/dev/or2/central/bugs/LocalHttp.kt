package dev.or2.central.bugs

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

class RecordedRequest(
    val method: String,
    val path: String,
    val query: String?,
    val headers: Map<String, String>,
    val body: String,
) {
    fun header(name: String): String? = headers[name.lowercase()]
}

class Reply(val status: Int, val body: String, val headers: Map<String, String> = emptyMap())

class LocalHttp : AutoCloseable {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val requests = CopyOnWriteArrayList<RecordedRequest>()
    val url = "http://127.0.0.1:${server.address.port}"
    var respond: (RecordedRequest) -> Reply = { Reply(500, "") }

    init {
        server.createContext("/") { exchange ->
            val request =
                RecordedRequest(
                    exchange.requestMethod,
                    exchange.requestURI.path,
                    exchange.requestURI.query,
                    exchange.requestHeaders.entries.associate {
                        it.key.lowercase() to it.value.joinToString()
                    },
                    exchange.requestBody.readBytes().decodeToString(),
                )
            requests.add(request)
            val reply = respond(request)
            val bytes = reply.body.encodeToByteArray()
            reply.headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
            exchange.sendResponseHeaders(reply.status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    override fun close() = server.stop(0)
}
