package ku.soft.r.engine

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.FileProvider
import ku.soft.r.data.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lets the agent look at the screen and touch it, after the person turns it on in
 * Android's accessibility settings. The phone_* tools in PhoneControlServer call it.
 */
class ControlService : AccessibilityService() {
    @Volatile private var activeUntil = 0L
    private var promptView: View? = null
    private var bannerView: View? = null
    private var captionView: View? = null
    private var captionHide: Runnable? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        clearOverlays()
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearOverlays()
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun clearOverlays() {
        val wm = getSystemService(WindowManager::class.java)
        promptView?.let { runCatching { wm.removeView(it) } }
        bannerView?.let { runCatching { wm.removeView(it) } }
        captionHide?.let { main.removeCallbacks(it) }
        captionView?.let { runCatching { wm.removeView(it) } }
        promptView = null
        bannerView = null
        captionView = null
        captionHide = null
    }

    private fun showCaption(text: String) {
        main.post {
            val wm = getSystemService(WindowManager::class.java)
            val d = resources.displayMetrics.density
            captionHide?.let { main.removeCallbacks(it) }
            captionView?.let { runCatching { wm.removeView(it) } }
            captionView = null
            runCatching {
                val tv = TextView(this).apply {
                    this.text = text
                    setTextColor(Color.WHITE)
                    textSize = 13f
                    setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
                    maxLines = 3
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    maxWidth = (resources.displayMetrics.widthPixels - (40 * d).toInt()).toInt()
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#D91A1A1A"))
                        cornerRadius = 18 * d
                    }
                }
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    android.graphics.PixelFormat.TRANSLUCENT,
                )
                lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                lp.y = (112 * d).toInt()
                wm.addView(tv, lp)
                captionView = tv
                val hide = Runnable {
                    val v = captionView
                    captionView = null
                    if (v != null) runCatching { wm.removeView(v) }
                }
                captionHide = hide
                main.postDelayed(hide, 2600)
            }
        }
    }

    private fun hideOverlaysForScreenshot() {
        val done = CountDownLatch(1)
        main.post {
            runCatching {
                val wm = getSystemService(WindowManager::class.java)
                captionHide?.let { main.removeCallbacks(it) }
                captionView?.let { wm.removeView(it) }
                bannerView?.let { wm.removeView(it) }
                captionView = null
                captionHide = null
                bannerView = null
            }
            done.countDown()
        }
        done.await(1, TimeUnit.SECONDS)
    }

    private fun captionFor(name: String, args: JSONObject): String {
        fun short(s: String): String = if (s.length > 60) s.take(57) + "…" else s
        return when (name) {
            "phone_ui" -> "Смотрю, что на экране"
            "phone_tap" -> if (args.optBoolean("hold", false)) "Удерживаю палец на экране"
                else "Нажимаю: ${args.optString("x")}, ${args.optString("y")}"
            "phone_tap_text" -> "Нажимаю «${short(args.optString("text"))}»"
            "phone_swipe" -> "Листаю экран"
            "phone_type" -> "Печатаю: ${short(args.optString("text"))}"
            "phone_key" -> when (args.optString("key").lowercase()) {
                "back" -> "Нажимаю «Назад»"
                "home" -> "Нажимаю «Домой»"
                "recents" -> "Открываю последние приложения"
                "notifications", "shade" -> "Открываю шторку уведомлений"
                "quick_settings" -> "Открываю быстрые настройки"
                "enter" -> "Нажимаю Enter"
                else -> "Нажимаю кнопку: ${args.optString("key")}"
            }
            "phone_open" -> {
                val pkg = args.optString("package").ifEmpty { args.optString("app") }
                val url = args.optString("url")
                "Открываю: ${short(pkg.ifEmpty { url })}"
            }
            "phone_screenshot" -> "Смотрю на экран (снимок)"
            "phone_apps" -> "Смотрю список приложений"
            "phone_install_apk" -> "Открываю установщик: ${short(args.optString("path").substringAfterLast('/'))}"
            else -> "Управляю телефоном"
        }
    }

    private fun allowed(why: String): Boolean {
        val now = SystemClock.uptimeMillis()
        if (activeUntil > now) {
            activeUntil = now + SESSION_MS
            return true
        }
        val granted = AtomicBoolean(false)
        val done = CountDownLatch(1)
        main.post {
            showPrompt(why) { yes ->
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

    private fun showPrompt(why: String, answer: (Boolean) -> Unit) {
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
            val reason = why.trim().ifEmpty { "Выполнить задачу в приложении" }
            val desc = TextView(this).apply {
                text = "Причина: $reason\n\nОн сможет видеть экран, нажимать кнопки и вводить текст. Разрешение действует 30 минут после последнего действия."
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
                    text = "Агент управляет телефоном  ✕"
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

    // ---- MCP tool calls ----

    fun call(name: String, args: JSONObject): JSONObject {
        val why = args.optString("why", "")
        if (!Prefs.load(this).phoneControl) return toolError("Управление телефоном выключено в настройках Ku.")
        if (!allowed(why)) {
            return toolError("Человек не разрешил управление телефоном (или ещё не ответил). Объясни, зачем это нужно, и попроси разрешить; не ищи обходной путь.")
        }
        val caption = captionFor(name, args)
        if (name != "phone_screenshot") showCaption(caption)
        return when (name) {
            "phone_ui" -> toolText(screen().toString())
            "phone_tap" -> {
                val x = args.optDouble("x", Double.NaN).toFloat()
                val y = args.optDouble("y", Double.NaN).toFloat()
                val hold = args.optBoolean("hold", false)
                if (x.isNaN() || y.isNaN()) toolError("Нужны x и y.")
                else if (tap(x, y, if (hold) 650 else 60)) toolText(if (hold) "Удержание: $x, $y" else "Нажато: $x, $y")
                else toolError("Жест не сработал.")
            }
            "phone_tap_text" -> clickText(args.optString("text", ""), args.optInt("index", 0))
            "phone_swipe" -> {
                val x1 = args.optDouble("x1", Double.NaN).toFloat()
                val y1 = args.optDouble("y1", Double.NaN).toFloat()
                val x2 = args.optDouble("x2", Double.NaN).toFloat()
                val y2 = args.optDouble("y2", Double.NaN).toFloat()
                val ms = args.optLong("ms", 300).coerceIn(50, 3000)
                if (x1.isNaN() || y1.isNaN() || x2.isNaN() || y2.isNaN()) toolError("Нужны x1, y1, x2, y2.")
                else if (swipe(x1, y1, x2, y2, ms)) toolText("Свайп: $x1,$y1 → $x2,$y2")
                else toolError("Жест не сработал.")
            }
            "phone_type" -> setText(args.optString("text", ""), args.optBoolean("append", false))
            "phone_key" -> key(args.optString("key", ""))
            "phone_open" -> launch(
                args.optString("package", "").ifEmpty { args.optString("app", "").ifEmpty { null } },
                args.optString("url", "").ifEmpty { null },
            )
            "phone_screenshot" -> screenshot()
            "phone_apps" -> toolText(apps())
            "phone_install_apk" -> installApk(args.optString("path", ""))
            else -> toolError("Неизвестный инструмент: $name")
        }
    }

    private fun toolText(text: String): JSONObject =
        JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text))).put("isError", false)

    private fun toolError(text: String): JSONObject =
        JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text))).put("isError", true)

    private fun toolImage(bytes: ByteArray, mime: String): JSONObject =
        JSONObject().put("content", JSONArray().put(JSONObject()
            .put("type", "image")
            .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
            .put("mimeType", mime)))
            .put("isError", false)

    private fun screenshot(): JSONObject {
        if (Build.VERSION.SDK_INT < 30) return toolError("Скриншоты нужны Android 11 или новее.")
        val hadBanner = bannerView != null
        hideOverlaysForScreenshot()
        val done = CountDownLatch(1)
        var bytes: ByteArray? = null
        var failure = "Не удалось сделать снимок экрана."
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    runCatching {
                        val buffer = result.hardwareBuffer
                        val wrapped = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                        val copy = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                        runCatching { buffer.close() }
                        if (copy != null) {
                            val out = ByteArrayOutputStream()
                            copy.compress(Bitmap.CompressFormat.JPEG, 78, out)
                            copy.recycle()
                            bytes = out.toByteArray()
                        }
                    }.onFailure { failure = it.message ?: failure }
                    done.countDown()
                }

                override fun onFailure(errorCode: Int) {
                    failure = "Android refused the screenshot, code $errorCode"
                    done.countDown()
                }
            })
        } catch (e: Exception) {
            if (hadBanner && activeUntil > SystemClock.uptimeMillis()) showBanner()
            return toolError(e.message ?: failure)
        }
        done.await(10, TimeUnit.SECONDS)
        if (hadBanner && activeUntil > SystemClock.uptimeMillis()) showBanner()
        val data = bytes ?: return toolError(failure)
        return toolImage(data, "image/jpeg")
    }

    private fun installApk(path: String): JSONObject {
        if (path.isBlank()) return toolError("Нужен path к APK-файлу.")
        val file = if (path.startsWith("/")) File(path) else File(filesDir.parentFile, path)
        if (!file.isFile) return toolError("Файл не найден: $path")
        return runCatching {
            val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(intent)
            toolText("Открыт установщик: $path. Подтверди установку на экране (или нажми Install через phone_tap_text).")
        }.getOrElse { toolError("Не удалось открыть установщик: ${it.message ?: it}") }
    }

    private fun screen(): JSONObject {
        val root = rootInActiveWindow ?: return JSONObject().put("error", "Экран недоступен")
        val nodes = JSONArray()
        val counter = intArrayOf(0)
        collect(root, nodes, 0, counter)
        return JSONObject()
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

    private fun tap(x: Float, y: Float, ms: Long = 60): Boolean {
        val path = Path()
        path.moveTo(x, y)
        return gesture(GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, ms))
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
        if (text.isEmpty()) return toolError("Нужен text.")
        val list = mutableListOf<AccessibilityNodeInfo>()
        findAll(rootInActiveWindow, text, list)
        val node = list.getOrNull(index) ?: return toolError("Не найдено: $text (всего совпадений: ${list.size})")
        var n: AccessibilityNodeInfo? = node
        while (n != null) {
            if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return toolText("Нажато: $text")
            }
            n = n.parent
        }
        val r = Rect()
        node.getBoundsInScreen(r)
        if (r.width() > 0 && r.height() > 0 && tap(r.centerX().toFloat(), r.centerY().toFloat())) {
            return toolText("Нажато по координатам: $text")
        }
        return toolError("Не удалось нажать: $text")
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
            ?: return toolError("Нет поля ввода. Сначала нажми на поле через phone_tap_text или phone_tap.")
        val value = if (append) (node.text?.toString().orEmpty() + text) else text
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        return if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) toolText("Введено: $value")
        else toolError("Не удалось ввести текст.")
    }

    private fun key(key: String): JSONObject {
        val k = key.lowercase()
        val action = when (k) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications", "shade" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            else -> -1
        }
        if (action >= 0) {
            return if (performGlobalAction(action)) toolText("Нажато: $k") else toolError("Действие не сработало.")
        }
        if (k == "enter" && Build.VERSION.SDK_INT >= 30) {
            val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: return toolError("Нет поля в фокусе.")
            return if (node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) toolText("Enter")
            else toolError("Enter не сработал.")
        }
        return toolError("Ключ не поддерживается: $key. Можно: back, home, recents, notifications, quick_settings, enter.")
    }

    private fun launch(pkg: String?, url: String?): JSONObject {
        if (url != null) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            return runCatching {
                startActivity(intent)
                toolText("Открыто: $url")
            }.getOrElse { toolError("Не удалось открыть: ${it.message ?: it}") }
        }
        if (pkg == null) return toolError("Нужен package или url.")
        val intent = packageManager.getLaunchIntentForPackage(pkg)
            ?: Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return runCatching {
            startActivity(intent)
            toolText("Открыто: $pkg")
        }.getOrElse { toolError("Приложение не найдено: $pkg") }
    }

    private fun apps(): String {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = runCatching { packageManager.queryIntentActivities(intent, 0) }.getOrDefault(emptyList())
        val seen = LinkedHashMap<String, String>()
        for (ri in list) {
            val p = ri.activityInfo.packageName
            if (!seen.containsKey(p)) {
                val label = runCatching { ri.loadLabel(packageManager).toString() }.getOrDefault(p)
                seen[p] = label
            }
        }
        return seen.entries.sortedBy { it.value.lowercase() }
            .joinToString("\n") { "${it.value} — ${it.key}" }
            .ifEmpty { "Нет доступных приложений" }
    }

    companion object {
        @Volatile var instance: ControlService? = null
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
