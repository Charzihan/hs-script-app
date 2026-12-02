package club.xiaojiawei.hsscript.remote

import club.xiaojiawei.hsscript.consts.CONFIG_PATH
import club.xiaojiawei.hsscriptbase.config.log
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.HexFormat
import java.util.concurrent.Executors

/**
 * 远程控制 HTTP 接口（JSON），以及 `/` 下的控制面板网页。
 *
 * 安全措施：
 * - 只监听本机回环地址，其他机器只能通过 SSH 端口转发访问；
 * - `/api/` 下的请求必须带 `Authorization: Bearer <令牌>`，令牌保存在 `config/remote-control.token`；
 *   浏览器跨站请求无法附带该请求头，因此其他网页无法操作脚本；
 * - 只接受 Host 为回环地址的请求，防止 DNS 重绑定。
 *
 * 接口说明见 doc/remote-control.md。
 */
object RemoteControlServer {

    const val TOKEN_FILE_NAME = "remote-control.token"

    private val mapper = jacksonObjectMapper()

    private val LOOPBACK_HOSTS = setOf("127.0.0.1", "localhost", "[::1]")

    private var server: HttpServer? = null

    val defaultTokenFile: Path get() = Path.of(CONFIG_PATH, TOKEN_FILE_NAME)

    /**
     * @param port 监听端口（0 表示随机端口，见 [port]）
     * @param tokenFile 令牌文件，不存在时生成
     */
    @Synchronized
    fun start(port: Int, tokenFile: Path = defaultTokenFile): Boolean {
        if (server != null) return true
        return try {
            val token = loadOrCreateToken(tokenFile)
            val httpServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0)
            httpServer.executor = Executors.newVirtualThreadPerTaskExecutor()
            httpServer.createContext("/") { exchange -> handle(exchange, token) }
            httpServer.start()
            server = httpServer
            log.info { "远程控制已启动：http://127.0.0.1:${this.port} （仅本机可访问，令牌保存在 $tokenFile）" }
            true
        } catch (e: Exception) {
            log.error(e) { "远程控制启动失败（端口 $port）" }
            false
        }
    }

    /** 实际监听的端口，未启动时为 -1 */
    val port: Int get() = server?.address?.port ?: -1

    @Synchronized
    fun stop() {
        server?.let {
            it.stop(0)
            log.info { "远程控制已停止" }
        }
        server = null
    }

    private fun loadOrCreateToken(file: Path): String {
        if (Files.isRegularFile(file)) {
            Files.readString(file).trim().takeIf { it.length >= 32 }?.let { return it }
        }
        val token = HexFormat.of().formatHex(ByteArray(32).also { SecureRandom().nextBytes(it) })
        Files.createDirectories(file.parent)
        Files.writeString(file, token)
        // 令牌只允许当前用户读取（Windows 不支持 POSIX 权限，依赖用户目录本身的权限）
        runCatching { Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------")) }
        return token
    }

    private fun handle(exchange: HttpExchange, token: String) {
        try {
            exchange.responseHeaders.apply {
                add("Cache-Control", "no-store")
                add("X-Content-Type-Options", "nosniff")
                add("X-Frame-Options", "DENY")
            }
            val host = exchange.requestHeaders.getFirst("Host")?.substringBeforeLast(':')?.lowercase()
            if (host !in LOOPBACK_HOSTS) {
                sendJson(exchange, 403, error("requests must address the loopback interface"))
                return
            }
            val method = exchange.requestMethod
            val path = exchange.requestURI.path
            if (method == "GET" && (path == "/" || path == "/index.html")) {
                sendPage(exchange)
                return
            }
            if (!path.startsWith("/api/")) {
                sendJson(exchange, 404, error("not found"))
                return
            }
            if (!authorized(exchange, token)) {
                sendJson(exchange, 401, error("missing or wrong token (see config/$TOKEN_FILE_NAME)"))
                return
            }
            val body: Map<String, Any?> = if (method == "POST") readBody(exchange) else emptyMap()
            val result = when ("$method $path") {
                "GET /api/status" -> RemoteControl.status()
                "GET /api/log" -> RemoteControl.logTail(query(exchange)["lines"]?.toIntOrNull() ?: 200)
                "POST /api/pause" -> RemoteControl.setPaused(true)
                "POST /api/resume" -> RemoteControl.setPaused(false)
                "POST /api/select" -> RemoteControl.select(body["mode"] as? String, body["strategy"] as? String)
                "POST /api/deck" -> RemoteControl.setDeckSlots(body["slots"])
                "POST /api/surrender" -> RemoteControl.setSurrenderTurn(body["turn"])
                "POST /api/battlenet" -> RemoteControl.setBattleNetLogin(body)
                "POST /api/quit" -> RemoteControl.quit()
                else -> {
                    sendJson(exchange, 404, error("unknown endpoint: $method $path"))
                    return
                }
            }
            sendJson(exchange, 200, linkedMapOf<String, Any?>("ok" to true) + result)
        } catch (e: RemoteControl.RemoteControlException) {
            sendJson(exchange, e.status, error(e.message))
        } catch (e: Exception) {
            log.warn(e) { "远程控制请求处理失败" }
            sendJson(exchange, 500, error(e.message ?: e.javaClass.simpleName))
        } finally {
            exchange.close()
        }
    }

    private fun authorized(exchange: HttpExchange, token: String): Boolean {
        val given = exchange.requestHeaders.getFirst("Authorization")?.removePrefix("Bearer ")?.trim() ?: return false
        return MessageDigest.isEqual(given.toByteArray(), token.toByteArray())
    }

    private fun readBody(exchange: HttpExchange): Map<String, Any?> {
        val bytes = exchange.requestBody.use { it.readNBytes(64 * 1024) }
        if (bytes.isEmpty()) return emptyMap()
        return try {
            @Suppress("UNCHECKED_CAST")
            mapper.readValue(bytes, Map::class.java) as Map<String, Any?>
        } catch (e: Exception) {
            throw RemoteControl.RemoteControlException("request body must be a JSON object")
        }
    }

    private fun query(exchange: HttpExchange): Map<String, String> =
        exchange.requestURI.rawQuery?.split('&')?.mapNotNull { part ->
            val i = part.indexOf('=')
            if (i <= 0) null else URLDecoder.decode(part.substring(0, i), Charsets.UTF_8) to
                    URLDecoder.decode(part.substring(i + 1), Charsets.UTF_8)
        }?.toMap() ?: emptyMap()

    private fun error(message: String?) = mapOf("ok" to false, "error" to (message ?: "error"))

    private fun sendJson(exchange: HttpExchange, status: Int, body: Any) {
        send(exchange, status, "application/json; charset=utf-8", mapper.writeValueAsBytes(body))
    }

    private fun sendPage(exchange: HttpExchange) {
        val page = RemoteControlServer::class.java.getResourceAsStream("/remote/index.html")?.use { it.readAllBytes() }
        if (page == null) {
            sendJson(exchange, 500, error("control panel page is missing from the build"))
            return
        }
        exchange.responseHeaders.add(
            "Content-Security-Policy",
            "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; " +
                    "img-src data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"
        )
        send(exchange, 200, "text/html; charset=utf-8", page)
    }

    private fun send(exchange: HttpExchange, status: Int, contentType: String, bytes: ByteArray) {
        exchange.responseHeaders.set("Content-Type", contentType)
        exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
    }
}
