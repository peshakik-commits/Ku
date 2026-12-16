package ku.soft.r.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ku.soft.r.Brain
import ku.soft.r.BuildConfig
import ku.soft.r.engine.ControlService
import ku.soft.r.tr

private fun openAccessibility(context: Context) {
    runCatching {
        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

private fun openAppSettings(context: Context) {
    runCatching {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
private fun rememberControlEnabled(): Boolean {
    val context = LocalContext.current
    var on by remember { mutableStateOf(ControlService.isEnabled(context)) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) on = ControlService.isEnabled(context)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return on
}

@Composable
fun SettingsScreen(brain: Brain, back: () -> Unit) {
    var rules by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    LaunchedEffect(Unit) { rules = withContext(Dispatchers.IO) { brain.rulesFile.takeIf { it.exists() }?.readText().orEmpty() } }
    var wipe by remember { mutableStateOf(false) }
    val uri = LocalUriHandler.current
    val controlOn = rememberControlEnabled()
    Page(tr("Настройки", "Settings"), back) { mod ->
        Column(mod.verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding()) {
            Section(tr("Оформление", "Look"))
            for ((v, label) in listOf("system" to tr("Как в системе", "As the system"), "light" to tr("Светлая", "Light"), "dark" to tr("Тёмная", "Dark"))) {
                Row(Modifier.fillMaxWidth().clickable { brain.update { it.copy(theme = v) } }.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(brain.prefs.theme == v, { brain.update { it.copy(theme = v) } })
                    Text(label)
                }
            }
            if (Build.VERSION.SDK_INT >= 31) Row(
                Modifier.fillMaxWidth().clickable { brain.update { it.copy(dynamic = !it.dynamic) } }.padding(horizontal = 24.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Цвета обоев", "Wallpaper colours"))
                    Text(tr("Вместо мятного", "Instead of the mint"), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(brain.prefs.dynamic, { v -> brain.update { it.copy(dynamic = v) } })
            }

            Section(tr("Правила для модели", "Rules for the model"))
            Text(tr("Общий AGENTS.md opencode: что модель должна помнить в каждом чате.",
                "opencode's global AGENTS.md: what the model keeps in mind in every chat."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
            rules?.let { r ->
                OutlinedTextField(r, { rules = it }, minLines = 3, maxLines = 12,
                    placeholder = { Text(tr("Например: отвечай кратко и по-русски", "For example: answer briefly")) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp))
                TextButton({ scope.launch { runCatching { brain.saveRules(r) } } }, Modifier.padding(start = 12.dp)) {
                    Text(tr("Сохранить правила", "Save the rules"))
                }
            }

            Section(tr("Работа в фоне", "Background work"))
            Text(tr("Агент работает, пока ты в других приложениях и с выключенным экраном, и сам переподключается, если пропала связь.\n\nЭкономия батареи его не останавливает.\n\nНа vivo, Xiaomi, Huawei и им подобных ещё разреши фоновую работу в настройках приложения: там это отдельный пункт.",
                "The agent keeps working while you're in other apps or the screen is off, and reconnects if the connection drops.\n\nBattery saver doesn't stop it.\n\nOn vivo, Xiaomi, Huawei and similar phones, also allow background work in the app's settings: it's a separate item there."),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
            Row(Modifier.fillMaxWidth().clickable { brain.update { it.copy(background = !it.background) }; brain.refreshService() }
                .padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Продолжать работу в фоне", "Keep working in the background"))
                    Text(tr("Агент не остановится, когда приложение свёрнуто или экран выключен",
                        "The agent keeps going when the app is minimised or the screen is off"),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(brain.prefs.background, { v -> brain.update { it.copy(background = v) }; brain.refreshService() })
            }

            Section(tr("Настройки приложения", "App settings"))
            Row(Modifier.fillMaxWidth().clickable { openAppSettings(context) }.padding(horizontal = 24.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Открыть настройки приложения", "Open app settings"))
                    Text(tr("Разрешения, батарея, уведомления", "Permissions, battery, notifications"),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Section(tr("Агенту доступно", "Available to the agent"))
            Row(Modifier.fillMaxWidth().clickable { brain.screens.add("control") }.padding(horizontal = 24.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Управление телефоном", "Phone control"))
                    Text(
                        if (!brain.prefs.phoneControl) tr("Выключено", "Off")
                        else if (controlOn) tr("Включено, каждый раз спросит разрешение", "On, asks permission every time")
                        else tr("Включено, но служба спецвозможностей не включена", "On, but the accessibility service is off"),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Section(tr("Файлы", "Files"))
            var folders by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().clickable { folders = true }.padding(horizontal = 24.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Папка для новых чатов", "Folder for new chats"))
                    Text(brain.folderLabel(brain.folder().absolutePath), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (folders) FolderDialog(brain) { folders = false }
            Row(Modifier.fillMaxWidth().clickable { brain.screens.add("linux") }.padding(horizontal = 24.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Linux для модели", "Linux for the model"))
                    Text(when {
                        !brain.linux.installed -> tr("Не установлен: команды идут в оболочку Android", "Not installed: commands go to Android's shell")
                        brain.prefs.linux -> "Alpine ${brain.linux.version.orEmpty()}"
                        else -> tr("Установлен, выключен", "Installed, off")
                    }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            Section(tr("Данные", "Data"))
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ brain.screens.add("config") }) { Text(tr("Настройки opencode (opencode.json)", "opencode settings (opencode.json)")) }
                OutlinedButton({ brain.restart() }) { Text(tr("Перезапустить opencode", "Restart opencode")) }
                OutlinedButton({ wipe = true }, enabled = brain.sessions.isNotEmpty()) { Text(tr("Удалить все чаты", "Delete every chat")) }
            }

            Section(tr("О приложении", "About"))
            Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Logo(44)
                    Column(Modifier.padding(start = 14.dp)) {
                        Text("Ku ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text("Kik", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(tr("Внутри работает настоящий opencode 2.2.5 (MIT), собранный под Android на официальном Bun. Ключи и чаты хранятся только на телефоне.",
                    "Inside runs real opencode 2.2.5 (MIT), built for Android on the official Bun. Keys and chats stay on the phone."),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton({ uri.openUri("https://opencode.ai") }) { Text("opencode.ai") }
                    TextButton({ uri.openUri("https://models.dev") }) { Text("models.dev") }
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    if (wipe) AlertDialog(
        onDismissRequest = { wipe = false },
        title = { Text(tr("Удалить все чаты?", "Delete every chat?")) },
        text = { Text(tr("Вернуть их будет нельзя.", "They can't be brought back.")) },
        confirmButton = { TextButton({ brain.sessions.toList().forEach { brain.delete(it) }; wipe = false }) { Text(tr("Удалить", "Delete")) } },
        dismissButton = { TextButton({ wipe = false }) { Text(tr("Отмена", "Cancel")) } },
    )
}

@Composable
fun PhoneControlScreen(brain: Brain, back: () -> Unit) {
    val context = LocalContext.current
    val serviceOn = rememberControlEnabled()
    Page(tr("Управление телефоном", "Phone control"), back) { mod ->
        Column(mod.verticalScroll(rememberScrollState()).navigationBarsPadding()
            .padding(horizontal = 24.dp)) {
            Spacer(Modifier.height(12.dp))
            Text(tr("Агент сможет видеть экран, нажимать и печатать в любых приложениях: например, поставить и проверить приложение, которое только что написал.",
                "The agent will be able to see the screen and tap and type in any app: for example, install and test an app it has just written."),
                style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth().clickable {
                val next = !brain.prefs.phoneControl
                brain.update { it.copy(phoneControl = next) }
                if (next && !serviceOn) openAccessibility(context)
            }, verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Дать агенту эти инструменты", "Give the agent these tools"),
                    style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                Switch(brain.prefs.phoneControl, { v ->
                    brain.update { it.copy(phoneControl = v) }
                    if (v && !serviceOn) openAccessibility(context)
                })
            }

            Section(tr("Как это защищено", "How it is protected"))
            Text(tr("Каждый раз, когда агент хочет экран, ты увидишь вопрос с его объяснением. Ответ действует 30 минут после последнего действия.\n\nПока управление у агента, на экране висит мятная плашка. Нажал на неё, и всё: управление снова только у тебя.\n\nЧто агент пишет, думает и запускает, на миг всплывает поверх экрана. Нажатия проходят сквозь эти надписи, а на его снимки экрана они не попадают.\n\nБанковские и другие приложения, запрещающие снимки экрана, агент не увидит.",
                "Every time the agent wants the screen, you'll see a question with its explanation. The answer lasts 30 minutes after the last action.\n\nWhile the agent is in control, a mint banner stays on screen. Tap it and control is yours again.\n\nWhat the agent types, thinks and launches flashes over the screen for a moment. Taps go through these captions, and they don't appear in its screenshots.\n\nBanking and other apps that block screenshots are not visible to the agent."),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

            Section(tr("Что нужно один раз", "What is needed once"))
            Text(
                if (serviceOn) tr("Служба спецвозможностей включена.", "The accessibility service is on.")
                else tr("Служба спецвозможностей не включена. Включи «Ku: управление телефоном» в списке скачанных приложений.",
                    "The accessibility service is off. Turn on “Ku: phone control” in the downloaded apps list."),
                style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(10.dp))
            OutlinedButton({ openAccessibility(context) }) {
                Text(tr("Настройки спецвозможностей", "Accessibility settings"))
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}
