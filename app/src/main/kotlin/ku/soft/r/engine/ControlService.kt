package ku.soft.r.engine

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import ku.soft.r.data.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Lets the agent look at the screen and touch it, after the person turns it on in
 * Android's accessibility settings. Commands come over a tiny HTTP server on
 * localhost, so the shell inside the app can use curl.
 */
class ControlService : AccessibilityService() {
    @Volatile private var server: ServerSocket? = null
    @Volatile private var activeUntil = 0L
    private var promptView: View? = null
    private var bannerView: View? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        startServer()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        stopServer()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopServer()
        val wm = getSystemService(WindowManager::class.java)
        promptView?.let { runCatching { wm.removeView(it) } }
        bannerView?.let { runCatching { wm.removeView(it) } }
        promptView = null
        bannerView = null
        super.onDestroy()
    }

    private fun startServer() {
        stopServer()
        thread(name = "ku-control", isDaemon = true) {
            try {
                val s = ServerSocket()
                s.reuseAddress = true
                s.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT))
                server = s
                while (!s.isClosed) {
                    val c = try { s.accept() } catch (e: Exception) { break }
                    thread(name = "ku-control-http", isDaemon = true) { runCatching { serve(c) } }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun stopServer() {
        val s = server
        server = null
        runCatching { s?.close() }
    }

    private fun serve(socket: java.net.Socket) {
        socket.use { s ->
            s.soTimeout = 15_000
            val input = s.getInputStream()
            val output = s.getOutputStream()
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0) ?: return
            val path = (parts.getOrNull(1) ?: "/").substringBefore("?").trimEnd('/').ifEmpty { "/" }
            var length = 0
            while (true) {
                val h = readLine(input) ?: break
                if (h.isEmpty()) break
                val i = h.indexOf(':')
                if (i > 0 && h.substring(0, i).trim().equals("content-length", true)) {
                    length = h.substring(i + 1).trim().toIntOrNull() ?: 0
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
            val answer = try {
                route(method, path, body)
            } catch (e: Exception) {
                JSONObject().put("ok", false).put("error", e.message ?: e.toString())
            }
            val bytes = answer.toString().toByteArray(Charsets.UTF_8)
            write(output, "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
            output.write(bytes)
            output.flush()
        }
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

    private fun write(output: OutputStream, text: String) {
        output.write(text.toByteArray(Charsets.UTF_8))
    }

    private fun route(method: String, path: String, body: String): JSONObject {
        if (!Prefs.load(this).phoneControl) return fail("управление телефоном выключено в настройках Ku")
        if (path != "/status" && !allowed()) return fail("пользователь не разрешил управление телефоном")
        return when {
            method == "GET" && path == "/status" -> ok().put("service", "ku-control").put("active", activeUntil > SystemClock.uptimeMillis())
            method == "GET" && path == "/ui" -> screen()
            method == "POST" && path == "/tap" -> {
                val o = JSONObject(body)
                val x = o.optDouble("x", Double.NaN).toFloat()
                val y = o.optDouble("y", Double.NaN).toFloat()
                if (x.isNaN() || y.isNaN()) error("нужны x и y")
                if (tap(x, y)) ok() else fail("жест не сработал")
            }
            method == "POST" && path == "/swipe" -> {
                val o = JSONObject(body)
                val x1 = o.optDouble("x1", Double.NaN).toFloat()
                val y1 = o.optDouble("y1", Double.NaN).toFloat()
                val x2 = o.optDouble("x2", Double.NaN).toFloat()
                val y2 = o.optDouble("y2", Double.NaN).toFloat()
                val ms = o.optLong("ms", 300).coerceIn(50, 3000)
                if (x1.isNaN() || y1.isNaN() || x2.isNaN() || y2.isNaN()) error("нужны x1, y1, x2, y2")
                if (swipe(x1, y1, x2, y2, ms)) ok() else fail("жест не сработал")
            }
            method == "POST" && path == "/click" -> {
                val o = JSONObject(body)
                val text = o.optString("text", "")
                if (text.isEmpty()) error("нужен text")
                clickText(text, o.optInt("index", 0))
            }
            method == "POST" && path == "/settext" -> {
                val o = JSONObject(body)
                val text = o.optString("text", "")
                setText(text, o.optBoolean("append", false))
            }
            method == "POST" && path == "/key" -> {
                val o = JSONObject(body)
                key(o.optString("key", ""))
            }
            method == "POST" && path == "/launch" -> {
                val o = JSONObject(body)
                launch(o.optString("package", "").ifEmpty { null }, o.optString("url", "").ifEmpty { null })
            }
            else -> fail("неизвестный путь $method $path")
        }
    }

    private fun ok() = JSONObject().put("ok", true)

    private fun fail(message: String) = JSONObject().put("ok", false).put("error", message)

    private fun allowed(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (activeUntil > now) {
            activeUntil = now + SESSION_MS
            return true
        }
        val granted = AtomicBoolean(false)
        val done = CountDownLatch(1)
        main.post {
            showPrompt { yes ->
                if (yes) {
                    activeUntil = SystemClock.uptimeMillis() + SESSION_MS
                    showBanner()
                }
                granted.set(yes)
                done.countDown()
            }
        }
        done.await(90, TimeUnit.SECONDS)
        return granted.get()
    }

    private fun showPrompt(answer: (Boolean) -> Unit) {
        if (promptView != null) {
            answer(false)
            return
        }
        runCatching {
            val wm = getSystemService(WindowManager::class.java)
            val d = resources.displayMetrics.density
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((22 * d).toInt(), (18 * d).toInt(), (22 * d).toInt(), (14 * d).toInt())
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#232323"))
                    cornerRadius = 22 * d
                }
            }
            val title = TextView(this).apply {
                text = "Агент Ku хочет управлять телефоном"
                setTextColor(Color.WHITE)
                textSize = 18f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            val desc = TextView(this).apply {
                text = "Он сможет видеть экран, нажимать кнопки и вводить текст. Разрешение действует 30 минут после последнего действия."
                setTextColor(Color.parseColor("#CCCCCC"))
                textSize = 14f
                setPadding(0, (8 * d).toInt(), 0, (14 * d).toInt())
            }
            val buttons = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
            }
            fun finish(ok: Boolean) {
                runCatching { wm.removeView(card) }
                if (promptView === card) promptView = null
                answer(ok)
            }
            val deny = Button(this).apply {
                text = "Запретить"
                setOnClickListener { finish(false) }
            }
            val allow = Button(this).apply {
                text = "Разрешить"
                setOnClickListener { finish(true) }
            }
            buttons.addView(deny)
            buttons.addView(allow)
            card.addView(title)
            card.addView(desc)
            card.addView(buttons)
            val lp = WindowManager.LayoutParams(
                resources.displayMetrics.widthPixels - (48 * d).toInt(),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                android.graphics.PixelFormat.TRANSLUCENT,
            )
            lp.gravity = Gravity.CENTER
            wm.addView(card, lp)
            promptView = card
        }.onFailure {
            if (promptView == null) answer(false)
        }
    }

    private fun showBanner() {
        main.post {
            if (bannerView != null) return@post
            runCatching {
                val wm = getSystemService(WindowManager::class.java)
                val d = resources.displayMetrics.density
                val pill = TextView(this).apply {
                    text = "Ku управляет телефоном · нажми, чтобы остановить"
                    setTextColor(Color.parseColor("#103426"))
                    textSize = 13f
                    setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt())
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#8DD1B0"))
                        cornerRadius = 24 * d
                    }
                    setOnClickListener {
                        activeUntil = 0
                        removeBanner()
                    }
                }
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    android.graphics.PixelFormat.TRANSLUCENT,
                )
                lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                lp.y = (56 * d).toInt()
                wm.addView(pill, lp)
                bannerView = pill
            }
        }
    }

    private fun removeBanner() {
        main.post {
            val v = bannerView ?: return@post
            bannerView = null
            runCatching { getSystemService(WindowManager::class.java).removeView(v) }
        }
    }

    private fun error(message: String): Nothing = throw IllegalArgumentException(message)

    private fun screen(): JSONObject {
        val root = rootInActiveWindow ?: return fail("экран недоступен")
        val nodes = JSONArray()
        val counter = intArrayOf(0)
        collect(root, nodes, 0, counter)
        return ok()
            .put("package", root.packageName?.toString().orEmpty())
            .put("nodes", nodes)
    }

    private fun collect(node: AccessibilityNodeInfo, out: JSONArray, depth: Int, counter: IntArray) {
        if (depth > 40 || counter[0] >= 300) return
        counter[0]++
        val b = Rect()
        node.getBoundsInScreen(b)
        val item = JSONObject()
            .put("text", node.text?.toString().orEmpty())
            .put("desc", node.contentDescription?.toString().orEmpty())
            .put("id", node.viewIdResourceName ?: "")
            .put("class", node.className?.toString() ?: "")
            .put("bounds", JSONArray().put(b.left).put(b.top).put(b.right).put(b.bottom))
            .put("clickable", node.isClickable)
            .put("editable", node.isEditable)
            .put("scrollable", node.isScrollable)
            .put("checkable", node.isCheckable)
            .put("checked", node.isChecked)
            .put("focused", node.isFocused)
            .put("enabled", node.isEnabled)
        out.put(item)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collect(child, out, depth + 1, counter)
        }
    }

    private fun gesture(description: GestureDescription): Boolean {
        val done = CountDownLatch(1)
        var completed = false
        val sent = dispatchGesture(description, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                completed = true
                done.countDown()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                done.countDown()
            }
        }, null)
        if (!sent) return false
        done.await(3, TimeUnit.SECONDS)
        return completed
    }

    private fun tap(x: Float, y: Float): Boolean {
        val path = Path()
        path.moveTo(x, y)
        return gesture(GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build())
    }

    private fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean {
        val path = Path()
        path.moveTo(x1, y1)
        path.lineTo(x2, y2)
        return gesture(GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, ms))
            .build())
    }

    private fun findAll(root: AccessibilityNodeInfo?, text: String, out: MutableList<AccessibilityNodeInfo>) {
        if (root == null || out.size >= 40) return
        val needle = text.lowercase()
        val own = (root.text?.toString().orEmpty() + " " + root.contentDescription?.toString().orEmpty()).lowercase()
        if (own.contains(needle)) out.add(root)
        for (i in 0 until root.childCount) {
            findAll(root.getChild(i), text, out)
        }
    }

    private fun clickText(text: String, index: Int): JSONObject {
        val list = mutableListOf<AccessibilityNodeInfo>()
        findAll(rootInActiveWindow, text, list)
        val node = list.getOrNull(index) ?: return fail("не найдено: $text").put("count", list.size)
        var n: AccessibilityNodeInfo? = node
        while (n != null) {
            if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return ok().put("clicked", text).put("count", list.size)
            }
            n = n.parent
        }
        val r = Rect()
        node.getBoundsInScreen(r)
        if (r.width() > 0 && r.height() > 0 && tap(r.centerX().toFloat(), r.centerY().toFloat())) {
            return ok().put("clicked", text).put("count", list.size)
        }
        return fail("не удалось нажать: $text").put("count", list.size)
    }

    private fun findEditable(root: AccessibilityNodeInfo?, focused: Boolean): AccessibilityNodeInfo? {
        if (root == null) return null
        if (root.isEditable && (!focused || root.isFocused)) return root
        for (i in 0 until root.childCount) {
            val found = findEditable(root.getChild(i), focused)
            if (found != null) return found
        }
        return null
    }

    private fun setText(text: String, append: Boolean): JSONObject {
        val root = rootInActiveWindow
        val node = findEditable(root, true) ?: findEditable(root, false)
            ?: return fail("нет поля ввода")
        val value = if (append) (node.text?.toString().orEmpty() + text) else text
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        return if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) ok().put("text", value)
        else fail("не удалось ввести текст")
    }

    private fun key(key: String): JSONObject {
        val action = when (key.lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications", "shade" -> GLOBAL_ACTION_NOTIFICATIONS
            else -> -1
        }
        if (action < 0) return fail("ключ не поддерживается: $key")
        return if (performGlobalAction(action)) ok() else fail("действие не сработало")
    }

    private fun launch(pkg: String?, url: String?): JSONObject {
        val intent = when {
            url != null -> Intent(Intent.ACTION_VIEW, Uri.parse(url))
            pkg != null -> packageManager.getLaunchIntentForPackage(pkg)
            else -> null
        } ?: return fail("приложение не найдено")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            startActivity(intent)
            ok()
        }.getOrElse { fail(it.message ?: it.toString()) }
    }

    companion object {
        const val PORT = 38477
        private const val SESSION_MS = 30 * 60 * 1000L

        fun isEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            return enabled.split(':').any {
                it.equals("${context.packageName}/${ControlService::class.java.name}", true) ||
                    it.endsWith("/${ControlService::class.java.name}", true)
            }
        }
    }
}
