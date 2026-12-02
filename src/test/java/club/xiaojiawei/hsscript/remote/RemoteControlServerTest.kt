package club.xiaojiawei.hsscript.remote

import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 远程控制接口的访问控制：令牌、Host 校验和控制面板页面。
 * 使用原始 socket 发送请求，因为 java.net.http 不允许自定义 Host 请求头。
 */
class RemoteControlServerTest {

    private val dir: Path = Files.createTempDirectory("hs-remote")
    private val tokenFile: Path = dir.resolve("remote-control.token")
    private lateinit var token: String
    private var port = 0

    @BeforeTest
    fun start() {
        assertTrue(RemoteControlServer.start(0, tokenFile))
        port = RemoteControlServer.port
        token = Files.readString(tokenFile).trim()
    }

    @AfterTest
    fun stop() {
        RemoteControlServer.stop()
        dir.toFile().deleteRecursively()
    }

    private fun request(
        method: String,
        path: String,
        host: String = "127.0.0.1:$port",
        token: String? = null,
        body: String? = null,
    ): Pair<Int, String> {
        Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
            val payload = body?.toByteArray() ?: ByteArray(0)
            val head = buildString {
                append("$method $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n")
                token?.let { append("Authorization: Bearer $it\r\n") }
                if (body != null) append("Content-Type: application/json\r\nContent-Length: ${payload.size}\r\n")
                append("\r\n")
            }
            socket.getOutputStream().apply { write(head.toByteArray() + payload); flush() }
            val response = socket.getInputStream().readAllBytes().toString(Charsets.UTF_8)
            val status = response.substringAfter(' ').substringBefore(' ').toInt()
            return status to response.substringAfter("\r\n\r\n")
        }
    }

    @Test
    fun `token is generated once, private and reused`() {
        assertEquals(64, token.length)
        if (!System.getProperty("os.name").startsWith("Windows")) {
            assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(tokenFile)))
        }
        RemoteControlServer.stop()
        assertTrue(RemoteControlServer.start(0, tokenFile))
        port = RemoteControlServer.port
        assertEquals(token, Files.readString(tokenFile).trim())
    }

    @Test
    fun `control panel page needs no token`() {
        val (status, body) = request("GET", "/")
        assertEquals(200, status)
        assertTrue(body.contains("<title>HS Control</title>"))
    }

    @Test
    fun `api requires the token`() {
        assertEquals(401, request("GET", "/api/status").first)
        assertEquals(401, request("GET", "/api/status", token = "0".repeat(64)).first)
        val (status, body) = request("GET", "/api/log?lines=5", token = token)
        assertEquals(200, status, body)
        assertTrue(body.contains("\"ok\":true"), body)
    }

    @Test
    fun `requests for other host names are refused`() {
        // A web page that rebinds its own domain to 127.0.0.1 still sends its domain as Host.
        assertEquals(403, request("GET", "/", host = "evil.example:$port").first)
        assertEquals(403, request("GET", "/api/status", host = "evil.example", token = token).first)
        assertEquals(200, request("GET", "/", host = "localhost:$port").first)
    }

    @Test
    fun `bad input is rejected with a message`() {
        val (status, body) = request("POST", "/api/deck", token = token, body = """{"slots":[0,12]}""")
        assertEquals(400, status)
        assertTrue(body.contains("1 to 9"), body)
        for (turn in listOf("-2", "100000", "2.5", "\"soon\"", "true")) {
            val (code, text) = request("POST", "/api/surrender", token = token, body = """{"turn":$turn}""")
            assertEquals(400, code, "turn=$turn: $text")
            assertTrue(text.contains("whole number"), text)
        }
        assertEquals(400, request("POST", "/api/select", token = token, body = "not json").first)
        assertEquals(404, request("GET", "/api/nope", token = token).first)
    }

    @Test
    fun `battle net login rejects bad input before storing anything`() {
        for (body in listOf("{}", """{"account":5}""", """{"password":["x"]}""", """{"account":"a\nb"}""",
                            """{"account":"${"a".repeat(321)}"}""", """{"password":"${"p".repeat(257)}"}""")) {
            val (code, text) = request("POST", "/api/battlenet", token = token, body = body)
            assertEquals(400, code, "$body: $text")
            assertTrue(text.contains("\"ok\":false"), text)
            assertTrue(!text.contains("pppp"), "the password must not be echoed: $text")
        }
        assertEquals(401, request("POST", "/api/battlenet", body = """{"password":"x"}""").first)
    }
}
