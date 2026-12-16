package ku.soft.r.engine

import android.content.Context
import ku.soft.r.data.jsonOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.UUID
import kotlin.concurrent.thread

/**
 * A tiny MCP server on localhost. opencode sees it as the "margycode" MCP server
 * and gets the phone_* tools, which call ControlService.
 */
object PhoneControlServer {
    const val PORT = 38477
    private var started = false

    @Synchronized
    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        thread(name = "ku-phone-server", isDaemon = true) {
            try {
                val s = ServerSocket()
                s.reuseAddress = true
                s.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT))
                while (!s.isClosed) {
                    val c = try { s.accept() } catch (e: Exception) { break }
                    thread(name = "ku-phone-http", isDaemon = true) { runCatching { serve(app, c) } }
                }
            } catch (_: Exception) {
                started = false
            }
        }
    }

    fun token(context: Context): String {
        val f = File(context.filesDir, "control.token")
        val old = runCatching { f.readText().trim() }.getOrNull()
        if (!old.isNullOrEmpty()) return old
        val t = UUID.randomUUID().toString().replace("-", "")
        runCatching { f.writeText(t) }
        return t
    }

    private fun serve(context: Context, socket: java.net.Socket) {
        socket.use { s ->
            s.soTimeout = 15_000
            val input = s.getInputStream()
            val output = s.getOutputStream()
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0) ?: return
            val path = (parts.getOrNull(1) ?: "/").substringBefore("?").trimEnd('/').ifEmpty { "/" }
            val headers = HashMap<String, String>()
            var length = 0
            while (true) {
                val h = readLine(input) ?: break
                if (h.isEmpty()) break
                val i = h.indexOf(':')
                if (i > 0) {
                    val key = h.substring(0, i).trim().lowercase()
                    val value = h.substring(i + 1).trim()
                    headers[key] = value
                    if (key == "content-length") length = value.toIntOrNull() ?: 0
                }
            }
            val bodyBytes = ByteArray(length)
            var got = 0
            while (got < length) {
                val n = input.read(bodyBytes, got, length - got)
                if (n < 0) break
                got += n
            }
            val body = if (got > 0) String(bodyBytes, 0, got, Charsets.UTF_8) else ""

            if (path == "/status") {
                respond(output, 200, JSONObject().put("ok", true).put("service", "ku-phone").toString())
                return
            }
            if (path != "/mcp") {
                respond(output, 404, JSONObject().put("error", "not found").toString())
                return
            }
            val auth = headers["authorization"].orEmpty()
            if (auth != "Bearer ${token(context)}") {
                respond(output, 401, JSONObject().put("error", "unauthorized").toString())
                return
            }
            if (method == "GET") {
                respond(output, 405, JSONObject().put("error", "use POST").toString())
                return
            }
            val req = runCatching { JSONObject(body) }.getOrNull()
                ?: run {
                    respond(output, 400, JSONObject().put("error", "bad json").toString())
                    return
                }
            val id = if (req.has("id") && !req.isNull("id")) req.get("id") else null
            if (id == null) {
                // notification, e.g. notifications/initialized: no JSON-RPC answer
                respond(output, 202, "")
                return
            }
            val reply = runCatching { handle(context, req) }.getOrElse { e ->
                JSONObject().put("jsonrpc", "2.0").put("id", id)
                    .put("error", JSONObject().put("code", -32603).put("message", e.message ?: e.toString()))
            }
            respond(output, 200, reply.toString())
        }
    }

    private fun handle(context: Context, req: JSONObject): JSONObject {
        val id = req.get("id")
        val method = req.optString("method", "")
        val params = req.optJSONObject("params") ?: JSONObject()
        return when (method) {
            "initialize" -> {
                val version = params.optString("protocolVersion", "2024-11-05").ifEmpty { "2024-11-05" }
                val result = jsonOf(
                    "protocolVersion" to version,
                    "capabilities" to jsonOf("tools" to JSONObject()),
                    "serverInfo" to jsonOf("name" to "margycode", "version" to "1.0"),
                )
                JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result)
            }
            "ping" -> JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", JSONObject())
            "tools/list" -> {
                val arr = JSONArray()
                for (t in tools()) arr.put(t)
                JSONObject().put("jsonrpc", "2.0").put("id", id)
                    .put("result", JSONObject().put("tools", arr))
            }
            "tools/call" -> {
                val name = params.optString("name", "")
                val args = params.optJSONObject("arguments") ?: JSONObject()
                val service = ControlService.instance
                val result = if (service == null) {
                    JSONObject().put("content", JSONArray().put(JSONObject()
                        .put("type", "text")
                        .put("text", "Служба спецвозможностей Ku выключена. Попроси человека включить «Ku: управление телефоном» в настройках Android: Настройки → Специальные возможности → Скачанные приложения → Ku.")))
                        .put("isError", true)
                } else {
                    service.call(name, args)
                }
                JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result)
            }
            else -> JSONObject().put("jsonrpc", "2.0").put("id", id)
                .put("error", JSONObject().put("code", -32601).put("message", "Method not found: $method"))
        }
    }

    private fun prop(type: String, desc: String) =
        JSONObject().put("type", type).put("description", desc)

    private fun tool(name: String, desc: String, props: JSONObject, required: List<String> = emptyList()): JSONObject {
        val schema = JSONObject().put("type", "object").put("properties", props)
        if (required.isNotEmpty()) schema.put("required", JSONArray(required))
        return JSONObject().put("name", name).put("description", desc).put("inputSchema", schema)
    }

    private fun withWhy(props: JSONObject): JSONObject =
        props.put("why", prop("string", "Короткая честная причина, которую человек увидит в запросе разрешения"))

    private fun tools(): List<JSONObject> {
        val x = prop("number", "X в пикселях экрана")
        val y = prop("number", "Y в пикселях экрана")
        val whyDesc = "Короткая честная причина, которую человек увидит в запросе разрешения"
        return listOf(
            tool(
                "phone_ui",
                "Посмотреть экран телефона: список элементов с text, desc, id, bounds [left,top,right,bottom] и признаками clickable, editable, scrollable, focused. Используй перед действием, чтобы узнать координаты и текст.",
                withWhy(JSONObject()),
            ),
            tool(
                "phone_tap",
                "Tap the screen at a point. Pass hold=true for a long press.",
                withWhy(JSONObject()
                    .put("x", x)
                    .put("y", y)
                    .put("hold", prop("boolean", "Long press instead of a quick tap"))),
                listOf("x", "y"),
            ),
            tool(
                "phone_tap_text",
                "Нажать элемент, у которого текст или описание содержит указанную строку. Если подходящих несколько, можно указать index (с нуля).",
                withWhy(JSONObject()
                    .put("text", prop("string", "Текст или описание элемента"))
                    .put("index", prop("integer", "Какой по счёту из совпадений, по умолчанию 0"))),
                listOf("text"),
            ),
            tool(
                "phone_swipe",
                "Смахнуть пальцем от x1,y1 к x2,y2. ms — длительность в миллисекундах (по умолчанию 300).",
                withWhy(JSONObject()
                    .put("x1", prop("number", "Начало X"))
                    .put("y1", prop("number", "Начало Y"))
                    .put("x2", prop("number", "Конец X"))
                    .put("y2", prop("number", "Конец Y"))
                    .put("ms", prop("integer", "Длительность в миллисекундах"))),
                listOf("x1", "y1", "x2", "y2"),
            ),
            tool(
                "phone_type",
                "Ввести текст в активное поле ввода. Если поле не в фокусе, сначала нажми на него через phone_tap_text или phone_tap. append=true дописывает к уже введённому.",
                withWhy(JSONObject()
                    .put("text", prop("string", "Текст для ввода"))
                    .put("append", prop("boolean", "Дописать в конец, а не заменить"))),
                listOf("text"),
            ),
            tool(
                "phone_key",
                "Press a system key: back, home, recents, notifications, quick_settings or enter.",
                withWhy(JSONObject().put("key", prop("string", "back | home | recents | notifications | quick_settings | enter"))),
                listOf("key"),
            ),
            tool(
                "phone_open",
                "Open an app by package name, or a link in whatever handles it.",
                withWhy(JSONObject()
                    .put("package", prop("string", "Имя пакета приложения"))
                    .put("url", prop("string", "URL для открытия в браузере/приложении"))),
            ),
            tool(
                "phone_screenshot",
                "See the phone's screen. The first use asks the person for permission. Use phone_ui too when you need exact positions.",
                withWhy(JSONObject()),
            ),
            tool(
                "phone_apps",
                "List the apps on the phone that can be opened, with their package names.",
                withWhy(JSONObject()),
            ),
            tool(
                "phone_install_apk",
                "Install an apk you built, from a path on the phone. Android asks the person to confirm; they (or you, with phone_tap_text) press Install.",
                withWhy(JSONObject().put("path", prop("string", "Путь к APK-файлу на телефоне"))),
                listOf("path"),
            ),
        ).onEach { t ->
            // keep why description available even though it isn't required
            val props = t.optJSONObject("inputSchema")?.optJSONObject("properties")
            if (props != null && !props.has("why")) props.put("why", prop("string", whyDesc))
        }
    }

    private fun respond(output: OutputStream, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (code) {
            200 -> "OK"
            202 -> "Accepted"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            else -> "OK"
        }
        val head = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        output.write(head.toByteArray(Charsets.UTF_8))
        if (bytes.isNotEmpty()) output.write(bytes)
        output.flush()
    }

    private fun readLine(input: InputStream): String? {
        val out = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (out.isEmpty()) null else out.toString()
            if (b == '\n'.code) return out.toString().trimEnd('\r')
            out.append(b.toChar())
        }
    }
}
