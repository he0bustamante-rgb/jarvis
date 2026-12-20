package com.jarvis.assistant.router

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.MediaStore
import android.util.Log
import android.view.KeyEvent
import com.jarvis.assistant.R
import com.jarvis.assistant.Settings
import com.jarvis.assistant.accessibility.JarvisAccessibilityService
import com.jarvis.assistant.agent.SensitiveActions
import com.jarvis.assistant.ai.AiMode
import com.jarvis.assistant.apps.AppAction
import com.jarvis.assistant.apps.ScreenItem
import com.jarvis.assistant.apps.YouTubeAction
import com.jarvis.assistant.contacts.ContactEntry
import com.jarvis.assistant.contacts.ContactMatcher
import com.jarvis.assistant.contacts.ContactResolver
import com.jarvis.assistant.contacts.PermissionActivity
import com.jarvis.assistant.contacts.PhoneNumber
import com.jarvis.assistant.memory.MemoryStore
import com.jarvis.assistant.memory.SensitiveFilter
import com.jarvis.assistant.persona.ReplyLanguage
import com.jarvis.assistant.runtime.EmbeddedRuntime
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import android.provider.Settings as AndroidSettings

/**
 * Runs [FastCommand]s with direct Android APIs: intents, AudioManager, the camera flash, media keys and the
 * accessibility service. No language model is involved. Each action reports what actually happened, and checks the
 * result where Android lets it (app in front, volume level, torch state, music playing) before saying it worked.
 *
 * Call [execute] from a worker thread: some actions wait briefly to verify the outcome.
 */
class FastActionExecutor(
    context: Context,
    private val settings: Settings,
    private val memory: () -> MemoryStore?,
) {
    /**
     * [handled] false means "not something I can do directly": the caller should hand the request to the model.
     * [app] and [how] tell which app was opened and how it was matched.
     */
    data class Result(
        val handled: Boolean,
        val success: Boolean,
        val message: String,
        val app: AppEntry? = null,
        val how: String = "",
        /** True when the action cannot be taken back (a call was placed). */
        val irreversible: Boolean = false,
    )

    private val app = context.applicationContext
    private val a11y get() = JarvisAccessibilityService.instance
    private val es get() = ReplyLanguage.isSpanish(settings.speechLanguage)
    private fun msg(esText: String, enText: String) = if (es) esText else enText

    @Volatile private var appCache: Pair<Long, List<AppEntry>>? = null

    @Volatile private var torchOn = false
    @Volatile private var torchWatching = false
    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            torchOn = enabled
        }
    }

    private val resolver by lazy { ContactResolver(app) }

    /**
     * [asker] speaks a question and returns what the user answers (null if nothing). It is used for "which one?" and
     * "call her?" questions. Without it, actions that need an answer do nothing risky.
     */
    fun execute(cmd: FastCommand, asker: ((String) -> String?)? = null): Result = execute(cmd, {}, { true }, asker)

    fun execute(cmd: FastCommand, recordStep: (String) -> Unit, canAct: () -> Boolean = { true }, asker: ((String) -> String?)?): Result = try {
        if (!canAct()) Result(true, false, msg("Tarea detenida.", "Task stopped.")) else run(cmd, recordStep, canAct, asker)
    } catch (e: SecurityException) {
        Log.w(TAG, "${cmd.javaClass.simpleName} not permitted", e)
        Result(true, false, msg("Android no permitió esa acción.", "Android didn't allow that."))
    } catch (e: Exception) {
        Log.w(TAG, "${cmd.javaClass.simpleName} failed", e)
        Result(true, false, msg("Disculpa, eso no funcionó.", "Sorry, that didn't work."))
    }

    private fun run(cmd: FastCommand, recordStep: (String) -> Unit, canAct: () -> Boolean, asker: ((String) -> String?)?): Result = when (cmd) {
        is FastCommand.OpenApp -> openApp(cmd.query, canAct, asker)
        is FastCommand.OpenInstalledApp -> {
            val entry = installedApps().firstOrNull { it.packageName == cmd.packageName }
            if (entry == null) Result(true, false, app.getString(R.string.routine_app_missing))
            else launchApp(entry, "package", canAct, requireForeground = true)
        }
        is FastCommand.Press -> press(cmd.key)
        is FastCommand.Scroll -> withPhoneControl { svc ->
            val out = svc.scroll(null, cmd.direction)
            val dirEs = when (cmd.direction) {
                "up" -> "arriba"
                "left" -> "la izquierda"
                "right" -> "la derecha"
                else -> "abajo"
            }
            Result(
                true,
                !out.contains("failed"),
                if (out.contains("failed")) msg("No pude deslizar la pantalla.", "I couldn't scroll.")
                else msg("Deslizando hacia $dirEs.", "Scrolled ${cmd.direction}."),
            )
        }
        is FastCommand.Volume -> volume(cmd)
        is FastCommand.Flashlight -> flashlight(cmd)
        is FastCommand.Media -> media(cmd.action)
        is FastCommand.WebSearch -> webSearch(cmd)
        is FastCommand.Guide -> {
            if (cmd.topic == null) Result(true, true, app.getString(R.string.guide_topics))
            else withPhoneControl { svc ->
                val target = if (cmd.topic != GuideTopic.NOTIFICATIONS) null else {
                    val apps = installedApps()
                    if (cmd.appName == "this app") {
                        val foreground = svc.rootInActiveWindow?.packageName?.toString()
                        val home = app.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                            PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
                        apps.singleOrNull { it.packageName == foreground && it.packageName != home }
                    }
                    else apps.singleOrNull { Lexicon.normalize(it.label) == cmd.appName }
                }
                if (cmd.topic == GuideTopic.NOTIFICATIONS && target == null) Result(true, false, app.getString(R.string.guide_name_app))
                else {
                    val outcome = com.jarvis.assistant.accessibility.SettingsGuide(svc).run(cmd.topic, target?.packageName, canAct)
                    Result(true, outcome == R.string.guide_changed, app.getString(outcome))
                }
            }
        }
        is FastCommand.OpenSettings -> openSettings(cmd)
        FastCommand.OpenCamera -> {
            val ok = startIntent(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
            Result(true, ok, if (ok) msg("Abriendo la cámara.", "Opening the camera.") else msg("No pude abrir la cámara.", "I couldn't open the camera."))
        }
        is FastCommand.SetAlarm -> setAlarm(cmd)
        is FastCommand.SetTimer -> setTimer(cmd)
        is FastCommand.Dial -> {
            val ok = startIntent(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(cmd.number))))
            Result(
                true,
                ok,
                if (ok) msg("Abrí el marcador con ese número. Toca llamar para iniciar la llamada.", "The dialer is open with that number. Tap call to place it.")
                else msg("No pude abrir el marcador.", "I couldn't open the dialer."),
            )
        }
        is FastCommand.CallContact -> callContact(cmd.name, canAct, asker)
        is FastCommand.PlayYouTube -> if (settings.aiMode == AiMode.OFFLINE) {
            Result(true, false, msg("Buscar en YouTube requiere modo en línea.", "YouTube search requires an online mode."))
        } else {
            playYouTube(cmd.query, recordStep, canAct)
        }
        is FastCommand.TapText -> withPhoneControl { svc ->
            val out = svc.tapByText(cmd.text, canAct)
            Result(true, out.startsWith("Tapped"), out, irreversible = out == "Tapped by you.")
        }
        is FastCommand.TypeText -> withPhoneControl { svc ->
            val out = try { svc.typeText(null, cmd.text, false) } catch (e: IllegalStateException) { e.message ?: msg("No hay ningún campo de texto seleccionado.", "No text field is focused.") }
            Result(true, out.startsWith("Typed"), if (out.startsWith("Typed")) msg("Listo, escrito.", "Typed it.") else out)
        }
        FastCommand.Screenshot -> withPhoneControl { svc ->
            val out = svc.pressKey("screenshot")
            Result(true, out.startsWith("Pressed"), if (out.startsWith("Pressed")) msg("Tomando captura de pantalla.", "Taking a screenshot.") else msg("No pude tomar la captura de pantalla.", "I couldn't take a screenshot."))
        }
        FastCommand.LockScreen -> withPhoneControl { svc ->
            val out = svc.pressKey("lock")
            Result(true, out.startsWith("Pressed"), if (out.startsWith("Pressed")) msg("Bloqueando la pantalla.", "Locking the screen.") else msg("No pude bloquear la pantalla.", "I couldn't lock the screen."))
        }
        is FastCommand.Ask -> ask(cmd.kind)
        is FastCommand.SetMode -> setMode(cmd.mode)
        is FastCommand.SetLanguage -> setLanguage(cmd.lang)
        is FastCommand.RuntimeControl -> runtimeControl(cmd.action)
    }

    // ---- Apps ----

    /** Launchable apps, cached for a short time so repeated commands are instant. */
    fun installedApps(): List<AppEntry> {
        val now = SystemClock.elapsedRealtime()
        appCache?.let { if (now - it.first < APP_CACHE_MS) return it.second }
        val pm = app.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = pm.queryIntentActivities(launcher, PackageManager.MATCH_ALL)
            .map { AppEntry(it.loadLabel(pm).toString(), it.activityInfo.packageName, it.activityInfo.name) }
            .distinctBy { it.packageName }
        appCache = now to list
        return list
    }

    private fun openApp(query: String, canAct: () -> Boolean, asker: ((String) -> String?)?): Result {
        val m = AppMatcher.match(query, installedApps()) { phrase -> runCatching { memory()?.appAlias(phrase) }.getOrNull() }
        val entry = m.app
        if (entry == null) {
            if (m.ambiguous.isNotEmpty()) {
                val sep = msg(" o ", " or ")
                return Result(
                    true,
                    false,
                    msg(
                        "¿Cuál prefieres: ${m.ambiguous.joinToString(sep) { it.label }}? Di el nombre completo.",
                        "Which one: ${m.ambiguous.joinToString(sep) { it.label }}? Please say the full name.",
                    ),
                )
            }
            m.notInstalled?.let {
                val cap = it.replaceFirstChar { c -> c.uppercase() }
                return Result(true, false, msg("$cap no está instalada en este celular.", "$cap isn't installed on this phone."))
            }
            return Result(false, false, "")
        }
        // A match that only "sounds like" the name is confirmed first. A yes teaches Jarvis the name for next time.
        if (m.how == "sound" && asker != null) {
            val answer = asker(msg("¿Te referías a ${entry.label}?", "Did you mean ${entry.label}?"))
            if (!SensitiveActions.isYes(answer)) return Result(true, true, msg("Listo, no la abro.", "Okay, I won't open it."))
            if (!canAct()) return Result(true, false, msg("Tarea detenida.", "Task stopped."))
            learnAlias(query, entry)
        }
        return launchApp(entry, m.how, canAct)
    }

    private fun launchApp(entry: AppEntry, how: String, canAct: () -> Boolean, requireForeground: Boolean = false): Result {
        val svc = a11y
        if (!canAct()) return Result(true, false, msg("Tarea detenida.", "Task stopped."))
        val started = if (svc != null) svc.openPackage(entry.packageName, entry.activity) else startLaunchIntent(entry.packageName)
        if (!started) return Result(true, false, msg("No pude abrir ${entry.label}.", "I couldn't open ${entry.label}."), entry, how)
        if (svc == null) {
            return Result(
                true,
                false,
                msg(
                    "Intenté abrir ${entry.label}. Activa el control del teléfono en Jarvis para abrir apps de forma confiable.",
                    "I tried to open ${entry.label}. Turn on phone control in Jarvis so I can open apps reliably.",
                ),
                entry,
                how,
            )
        }
        val shown = svc.waitForForeground(entry.packageName, FOREGROUND_WAIT_MS)
        val out = if (shown) {
            msg("Abrí ${entry.label}.", "Opened ${entry.label}.")
        } else {
            msg(
                "Le pedí a Android abrir ${entry.label}, pero no pude confirmar que quedara en pantalla.",
                "I asked Android to open ${entry.label}, but I couldn't confirm it came to the front.",
            )
        }
        return Result(true, shown || !requireForeground, out, entry, how)
    }

    private fun startLaunchIntent(pkg: String): Boolean {
        val intent = app.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        return startIntent(intent)
    }

    // ---- Navigation and screen ----

    private fun press(key: String): Result = withPhoneControl { svc ->
        val out = svc.pressKey(key)
        val ok = out.startsWith("Pressed")
        val say = when (key) {
            "back" -> msg("Volviendo atrás.", "Going back.")
            "home" -> msg("Inicio.", "Home.")
            "recents" -> msg("Aplicaciones recientes.", "Recent apps.")
            "notifications" -> msg("Notificaciones.", "Notifications.")
            "quick_settings" -> msg("Ajustes rápidos.", "Quick settings.")
            else -> msg("Listo.", "Done.")
        }
        Result(true, ok, if (ok) say else msg("No pude hacer eso.", "I couldn't do that."))
    }

    private inline fun withPhoneControl(block: (JarvisAccessibilityService) -> Result): Result {
        val svc = a11y ?: return Result(
            true,
            false,
            msg("Activa primero el control del teléfono en la app Jarvis.", "Please turn on phone control in the Jarvis app first."),
        )
        return block(svc)
    }

    // ---- Sound, flashlight, media ----

    private fun volume(cmd: FastCommand.Volume): Result {
        val am = app.getSystemService(AudioManager::class.java)
        val stream = AudioManager.STREAM_MUSIC
        val max = am.getStreamMaxVolume(stream).coerceAtLeast(1)
        when (cmd.change) {
            VolumeChange.UP -> am.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            VolumeChange.DOWN -> am.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            VolumeChange.MUTE -> am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
            VolumeChange.UNMUTE -> am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
            VolumeChange.SET -> {
                val level = ((cmd.percent ?: 50) * max / 100f).roundToInt().coerceIn(0, max)
                am.setStreamVolume(stream, level, AudioManager.FLAG_SHOW_UI)
                if (am.getStreamVolume(stream) != level) return Result(true, false, app.getString(R.string.routine_volume_failed))
            }
        }
        val percent = (am.getStreamVolume(stream) * 100f / max).roundToInt()
        return Result(
            true,
            true,
            if (am.isStreamMute(stream)) msg("Silenciado.", "Muted.")
            else msg("Volumen en $percent por ciento.", "Volume is $percent percent."),
        )
    }

    private fun flashlight(cmd: FastCommand.Flashlight): Result {
        val cm = app.getSystemService(CameraManager::class.java)
        val cameraId = cm.cameraIdList.firstOrNull { id ->
            val c = cm.getCameraCharacteristics(id)
            c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: return Result(true, false, msg("Este celular no tiene una linterna que pueda usar.", "This phone has no flashlight I can use."))
        if (!torchWatching) {
            cm.registerTorchCallback(torchCallback, Handler(Looper.getMainLooper()))
            torchWatching = true
            Thread.sleep(200) // the callback reports the current state shortly after registering
        }
        val want = cmd.on ?: !torchOn
        cm.setTorchMode(cameraId, want)
        waitUntil(800) { torchOn == want }
        return if (torchOn == want) {
            Result(true, true, if (want) msg("Linterna encendida.", "Flashlight on.") else msg("Linterna apagada.", "Flashlight off."))
        } else {
            Result(
                true,
                false,
                msg(
                    "No pude ${if (want) "encender" else "apagar"} la linterna.",
                    "I couldn't turn the flashlight ${if (want) "on" else "off"}.",
                ),
            )
        }
    }

    private fun media(action: MediaAction): Result {
        val am = app.getSystemService(AudioManager::class.java)
        val playing = am.isMusicActive
        if (!playing && action != MediaAction.PLAY) {
            return Result(true, action == MediaAction.PAUSE, msg("No hay nada reproduciéndose ahora.", "Nothing is playing right now."))
        }
        val code = when (action) {
            MediaAction.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            MediaAction.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MediaAction.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaAction.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        }
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return when (action) {
            MediaAction.PAUSE ->
                if (waitUntil(900) { !am.isMusicActive }) Result(true, true, msg("En pausa.", "Paused."))
                else Result(true, false, msg("Envié pausa, pero la música sigue sonando.", "I sent pause, but music is still playing."))
            MediaAction.PLAY ->
                if (playing || waitUntil(1500) { am.isMusicActive }) Result(true, true, msg("Reproduciendo.", "Playing."))
                else Result(true, false, msg("Envié reproducir, pero no empezó nada. Abre primero tu app de música.", "I sent play, but nothing started. Open your music app first."))
            MediaAction.NEXT -> Result(true, true, msg("Siguiente canción.", "Next track."))
            MediaAction.PREVIOUS -> Result(true, true, msg("Canción anterior.", "Previous track."))
        }
    }

    private fun waitUntil(ms: Long, condition: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + ms
        while (true) {
            if (condition()) return true
            if (SystemClock.elapsedRealtime() >= end) return false
            Thread.sleep(60)
        }
    }

    // ---- Search, settings, clock ----

    private fun webSearch(cmd: FastCommand.WebSearch): Result {
        if (settings.aiMode == AiMode.OFFLINE) return Result(true, false, msg("Buscar en internet requiere modo en línea.", "Web search requires an online mode."))
        val q = URLEncoder.encode(cmd.query, "UTF-8")
        val youtube = cmd.site == "youtube"
        val url = if (youtube) "https://www.youtube.com/results?search_query=$q" else "https://www.google.com/search?q=$q"
        val ok = startIntent(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        val where = if (youtube) "YouTube" else "Google"
        return Result(
            true,
            ok,
            if (ok) msg("Buscando ${cmd.query} en $where.", "Searching $where for ${cmd.query}.")
            else msg("No pude iniciar la búsqueda.", "I couldn't start the search."),
        )
    }

    private fun openSettings(cmd: FastCommand.OpenSettings): Result {
        val action = when (cmd.page) {
            "wifi" -> AndroidSettings.ACTION_WIFI_SETTINGS
            "bluetooth" -> AndroidSettings.ACTION_BLUETOOTH_SETTINGS
            "battery" -> AndroidSettings.ACTION_BATTERY_SAVER_SETTINGS
            "display" -> AndroidSettings.ACTION_DISPLAY_SETTINGS
            "sound" -> AndroidSettings.ACTION_SOUND_SETTINGS
            "location" -> AndroidSettings.ACTION_LOCATION_SOURCE_SETTINGS
            "airplane" -> AndroidSettings.ACTION_AIRPLANE_MODE_SETTINGS
            "hotspot", "data" -> AndroidSettings.ACTION_WIRELESS_SETTINGS
            "apps" -> AndroidSettings.ACTION_APPLICATION_SETTINGS
            "storage" -> AndroidSettings.ACTION_INTERNAL_STORAGE_SETTINGS
            "accessibility" -> AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS
            "developer" -> AndroidSettings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
            "date" -> AndroidSettings.ACTION_DATE_SETTINGS
            "language" -> AndroidSettings.ACTION_LOCALE_SETTINGS
            "notification" -> "android.settings.ALL_APPS_NOTIFICATION_SETTINGS"
            else -> AndroidSettings.ACTION_SETTINGS
        }
        val ok = startIntent(Intent(action)) || startIntent(Intent(AndroidSettings.ACTION_SETTINGS))
        val nameEs = when (cmd.page) {
            "wifi" -> "Wi-Fi"
            "bluetooth" -> "Bluetooth"
            "battery" -> "Batería"
            "display" -> "Pantalla"
            "sound" -> "Sonido"
            "location" -> "Ubicación"
            "airplane" -> "Modo avión"
            "hotspot" -> "Zona Wi-Fi"
            "data" -> "Datos móviles"
            "apps" -> "Aplicaciones"
            "storage" -> "Almacenamiento"
            "accessibility" -> "Accesibilidad"
            "developer" -> "Opciones de desarrollador"
            "date" -> "Fecha y hora"
            "language" -> "Idioma"
            "notification" -> "Notificaciones"
            else -> cmd.page.replaceFirstChar { it.uppercase() }
        }
        val nameEn = cmd.page.replaceFirstChar { it.uppercase() }
        return when {
            !ok -> Result(true, false, msg("No pude abrir Configuración.", "I couldn't open settings."))
            cmd.toggleRequested -> Result(
                true,
                true,
                msg(
                    "Android no permite activar o desactivar $nameEs directamente desde apps, así que abrí su configuración.",
                    "Android doesn't let apps switch $nameEn directly, so I opened its settings.",
                ),
            )
            else -> Result(true, true, msg("Abriendo configuración de $nameEs.", "Opening $nameEn settings."))
        }
    }

    private fun setAlarm(cmd: FastCommand.SetAlarm): Result {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, cmd.hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, cmd.minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "Jarvis")
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        val ok = startIntent(intent)
        val h12 = if (cmd.hour % 12 == 0) 12 else cmd.hour % 12
        val labelEn = "%d:%02d %s".format(Locale.US, h12, cmd.minute, if (cmd.hour < 12) "AM" else "PM")
        val labelEs = "%02d:%02d".format(Locale("es", "CL"), cmd.hour, cmd.minute)
        return Result(
            true,
            ok,
            if (ok) msg("Le pedí a tu reloj poner una alarma a las $labelEs.", "I've asked your clock app to set an alarm for $labelEn.")
            else msg("No encontré una app de reloj para poner la alarma.", "I couldn't find a clock app to set the alarm."),
        )
    }

    private fun setTimer(cmd: FastCommand.SetTimer): Result {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, cmd.seconds)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "Jarvis")
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        val ok = startIntent(intent)
        val minutes = cmd.seconds / 60
        val labelEn = when {
            cmd.seconds % 3600 == 0 -> "${cmd.seconds / 3600} hour"
            minutes > 0 && cmd.seconds % 60 == 0 -> "$minutes minute"
            else -> "${cmd.seconds} second"
        }
        val labelEs = when {
            cmd.seconds % 3600 == 0 -> {
                val h = cmd.seconds / 3600
                if (h == 1) "1 hora" else "$h horas"
            }
            minutes > 0 && cmd.seconds % 60 == 0 -> if (minutes == 1) "1 minuto" else "$minutes minutos"
            else -> if (cmd.seconds == 1) "1 segundo" else "${cmd.seconds} segundos"
        }
        return Result(
            true,
            ok,
            if (ok) msg("Le pedí a tu reloj iniciar un temporizador de $labelEs.", "I've asked your clock app to start a $labelEn timer.")
            else msg("No encontré una app de reloj para iniciar el temporizador.", "I couldn't find a clock app to start the timer."),
        )
    }

    // ---- Actions inside other apps ----

    private fun playYouTube(rawQuery: String, recordStep: (String) -> Unit, canAct: () -> Boolean): Result {
        val query = YouTubeAction.cleanQuery(rawQuery)
        val svc = a11y ?: return Result(true, false, msg("Activa primero el control del teléfono en la app Jarvis.", "Please turn on phone control in the Jarvis app first."))
        val installed = installedApps().any { it.packageName == YouTubeAction.packageName }
        if (!installed) {
            val url = "https://www.youtube.com/results?search_query=" + URLEncoder.encode(query, "UTF-8")
            val ok = startIntent(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            return Result(
                true,
                ok,
                if (ok) msg("YouTube no está instalado, así que busqué $query en el navegador. No puedo iniciar la reproducción ahí.", "YouTube isn't installed, so I searched for $query in the browser. I can't start playback there.")
                else msg("No pude abrir YouTube.", "I couldn't open YouTube."),
            )
        }
        val search = Intent(Intent.ACTION_SEARCH).setPackage(YouTubeAction.packageName).putExtra(android.app.SearchManager.QUERY, query)
        if (!svc.launch(search)) return Result(true, false, msg("No pude abrir el buscador de YouTube.", "I couldn't open YouTube's search."))
        recordStep(msg("Se solicitó una búsqueda en YouTube.", "Requested a search in YouTube."))
        if (!svc.waitForForeground(YouTubeAction.packageName, 6_000)) {
            return Result(true, false, msg("Le pedí a YouTube buscar $query, pero no pude confirmar que se abriera.", "I asked YouTube to search for $query, but I couldn't confirm that it opened."))
        }
        recordStep(msg("Se abrió YouTube.", "Opened YouTube."))
        val pick = waitForResult(svc, YouTubeAction, 8_000)
            ?: return Result(true, false, msg("YouTube muestra resultados para $query, pero no pude elegir un video automáticamente. Quedó en pantalla.", "YouTube is showing results for $query, but I couldn't pick a video myself. It's on the screen."))
        recordStep(msg("Se encontró un video en los resultados.", "Found a video in the search results."))
        if (!canAct()) return Result(true, false, msg("Tarea detenida.", "Task stopped."))
        val tapped = svc.tapVideoResult(pick.first, pick.second)
        if (!tapped.startsWith("Tapped")) return Result(true, false, msg("Encontré un video pero no pude tocarlo.", "I found a video but couldn't tap it."))
        val am = app.getSystemService(AudioManager::class.java)
        recordStep(msg("Se tocó el video.", "Tapped the video."))
        val title = pick.second
        return if (waitUntil(9_000) { am.isMusicActive }) Result(true, true, msg("Reproduciendo $title.", "Playing $title."))
        else Result(true, false, msg("Abrí $title, pero no puedo confirmar que esté sonando. Puede estar cargando o mostrando un anuncio.", "I opened $title, but I can't confirm that it's playing. It may be loading or showing an ad."))
    }

    /** Reads the screen every half second until [action] finds a result to tap. Returns the element id and a title. */
    private fun waitForResult(svc: JarvisAccessibilityService, action: AppAction, timeoutMs: Long): Pair<Int, String>? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val shot = svc.readScreen(150)
            if (shot.foregroundPackage == action.packageName) {
                val items = shot.elements.map { (id, node) ->
                    ScreenItem(id, (node.contentDescription ?: node.text)?.toString().orEmpty(), node.isClickable)
                }
                action.pickResult(items)?.let { return it.id to action.titleOf(it) }
            }
            Thread.sleep(500)
        }
        return null
    }

    // ---- Calling ----

    private fun askForPermissions() {
        startIntent(PermissionActivity.intent(app))
    }

    private fun callContact(name: String, canAct: () -> Boolean, asker: ((String) -> String?)?): Result {
        if (!resolver.hasContactsPermission()) {
            askForPermissions()
            return Result(
                true,
                false,
                msg("Necesito permiso de contactos antes de llamar a $name. Abrí la pantalla de permisos.", "I need permission to read your contacts before I can call $name. I've opened the permission screen."),
            )
        }
        val match = ContactMatcher.find(name, resolver.contacts())
        val contact: ContactEntry = when {
            match.matches.isEmpty() -> return Result(true, false, msg("No encontré a nadie llamado $name en tus contactos.", "I couldn't find anyone called $name in your contacts."))
            match.ambiguous -> {
                val options = match.matches.joinToString(msg(" o ", " or ")) { it.name }
                if (asker == null) return Result(true, false, msg("$name coincide con $options. Di el nombre completo.", "$name matches $options. Please say the full name."))
                val answer = asker(msg("¿A cuál te refieres: $options?", "Which one: $options?"))
                ContactMatcher.pick(answer.orEmpty(), match.matches)
                    ?: return Result(true, false, msg("No estoy seguro de a quién te referías, así que no llamé a nadie.", "I'm not sure which one you meant, so I haven't called anyone."))
            }
            else -> match.matches.single()
        }
        val number = ContactMatcher.bestNumber(contact) ?: return Result(true, false, msg("${contact.name} no tiene ningún número guardado.", "${contact.name} has no phone number saved."))

        // A call is never placed on a guess: sound-alike matches are always confirmed, and so is everything else unless
        // the user turned confirmations off. Without a way to ask, the dialer is opened instead of calling.
        val weak = match.how in setOf("fuzzy", "sound", "prefix")
        if (settings.confirmSensitive || weak) {
            if (asker == null) return dialInstead(contact, number)
            val answer = asker(msg("¿Llamar a ${ContactMatcher.describe(contact, number)} al ${number.number}?", "Call ${ContactMatcher.describe(contact, number)} at ${number.number}?"))
            if (!SensitiveActions.isYes(answer)) return Result(true, true, msg("Listo, no llamo.", "Okay, I won't call."))
        }
        if (!canAct()) return Result(true, false, msg("Tarea detenida.", "Task stopped."))
        return placeCall(contact, number)
    }

    private fun uriFor(n: PhoneNumber) = Uri.parse("tel:" + Uri.encode(n.number.filter { it.isDigit() || it == '+' }))

    private fun dialInstead(contact: ContactEntry, number: PhoneNumber): Result {
        val ok = startIntent(Intent(Intent.ACTION_DIAL, uriFor(number)))
        return Result(
            true,
            ok,
            if (ok) msg("Abrí el marcador con el número de ${contact.name}. Toca llamar para iniciar la llamada.", "I opened the dialer with ${contact.name}'s number. Tap call to place it.")
            else msg("No pude abrir el marcador.", "I couldn't open the dialer."),
        )
    }

    // CALL_PHONE is checked through ContactResolver.hasCallPermission() just below; lint cannot see through that.
    @SuppressLint("MissingPermission")
    private fun placeCall(contact: ContactEntry, number: PhoneNumber): Result {
        if (!resolver.hasCallPermission()) {
            askForPermissions()
            val r = dialInstead(contact, number)
            return r.copy(
                message = if (r.success) {
                    msg("Todavía no tengo permiso para llamar directo, así que abrí el marcador con el número de ${contact.name}. Toca llamar.", "I'm not allowed to place calls yet, so I opened the dialer with ${contact.name}'s number. Tap call.")
                } else r.message,
            )
        }
        if (!startIntent(Intent(Intent.ACTION_CALL, uriFor(number)))) return Result(true, false, msg("No pude iniciar la llamada a ${contact.name}.", "I couldn't start the call to ${contact.name}."))
        if (!resolver.hasPhoneStatePermission()) {
            return Result(true, true, msg("Le pedí a Android llamar a ${contact.name}. No puedo confirmar si conectó.", "I've asked Android to call ${contact.name}. I can't confirm that it connected."), irreversible = true)
        }
        return if (waitUntil(7_000) { resolver.inCall() }) Result(true, true, msg("Llamando a ${contact.name}.", "Calling ${contact.name}."), irreversible = true)
        else Result(true, false, msg("Le pedí a Android llamar a ${contact.name}, pero la llamada no inició.", "I asked Android to call ${contact.name}, but the call didn't start."), irreversible = true)
    }

    // ---- Things Jarvis can answer itself ----

    private fun ask(kind: QueryKind): Result = when (kind) {
        QueryKind.TIME -> {
            if (es) {
                val time = SimpleDateFormat("HH:mm", Locale("es", "CL")).format(Date())
                Result(true, true, "Son las $time.")
            } else {
                Result(true, true, "It's ${SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())}.")
            }
        }
        QueryKind.DATE -> {
            if (es) {
                val date = SimpleDateFormat("EEEE d 'de' MMMM", Locale("es", "CL")).format(Date())
                Result(true, true, "Hoy es $date.")
            } else {
                Result(true, true, "Today is ${SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(Date())}.")
            }
        }
        QueryKind.BATTERY -> {
            val bm = app.getSystemService(BatteryManager::class.java)
            val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            Result(
                true,
                true,
                msg(
                    "La batería está en $level por ciento${if (bm.isCharging) " y cargando" else ""}.",
                    "Battery is at $level percent${if (bm.isCharging) " and charging" else ""}.",
                ),
            )
        }
    }

    private fun setMode(mode: AiMode): Result {
        settings.aiMode = mode
        val out = when (mode) {
            AiMode.AUTO -> msg("Modo automático. Elegiré el modelo local o en la nube según la solicitud.", "Automatic mode. I'll pick the local or cloud model for each request.")
            AiMode.ONLINE -> msg("Modo en línea. Usaré primero tus modelos en la nube.", "Online mode. I'll prefer your cloud models.")
            AiMode.OFFLINE -> msg("Modo sin conexión. Solo responderá el modelo local.", "Offline mode. Only the local model will answer.")
        }
        return Result(true, true, out)
    }

    private fun runtimeControl(action: RuntimeAction): Result {
        val rt = EmbeddedRuntime.get(app)
        if (!rt.isSupported()) return Result(true, false, msg("Esta compilación no incluye el motor de IA local.", "This build doesn't include the on-device model runtime."))
        val s = rt.status
        return when (action) {
            RuntimeAction.DOWNLOAD -> when {
                rt.hasModel() -> Result(true, true, msg("El modelo local ya está instalado.", "The on-device model is already installed."))
                s.phase == EmbeddedRuntime.Phase.DOWNLOADING -> Result(
                    true,
                    true,
                    msg(
                        "Ya se está descargando${if (s.percent >= 0) ", va en ${s.percent} por ciento" else ""}.",
                        "It's already downloading${if (s.percent >= 0) ", ${s.percent} percent done" else ""}.",
                    ),
                )
                else -> {
                    rt.startDownloadIfNeeded(allowMobileData = true) // the user asked for it explicitly
                    Result(true, true, msg("Iniciando la descarga del modelo local, pesa cerca de 1 gigabyte. Te aviso cuando esté listo.", "Starting the download of the on-device model, about 1 gigabyte. I'll tell you when it's ready."))
                }
            }
            RuntimeAction.STATUS -> Result(true, true, when (s.phase) {
                EmbeddedRuntime.Phase.RUNNING -> msg("El modelo local está en ejecución.", "The on-device model is running.")
                EmbeddedRuntime.Phase.STARTING -> msg("El modelo local se está iniciando.", "The on-device model is starting.")
                EmbeddedRuntime.Phase.DOWNLOADING -> msg("El modelo local se está descargando${if (s.percent >= 0) ", ${s.percent} por ciento" else ""}.", "The on-device model is downloading${if (s.percent >= 0) ", ${s.percent} percent" else ""}.")
                EmbeddedRuntime.Phase.NO_MODEL -> msg("El modelo local todavía no se descarga. Di descargar modelo local.", "The on-device model isn't downloaded yet. Say download the offline model.")
                EmbeddedRuntime.Phase.FAILED -> msg("El modelo local tuvo un problema. ${s.detail}", "The on-device model has a problem. ${s.detail}")
                EmbeddedRuntime.Phase.STOPPED -> msg("El modelo local está instalado y se iniciará cuando haga falta.", "The on-device model is installed and will start when needed.")
                EmbeddedRuntime.Phase.NO_BINARY -> msg("Esta compilación no incluye el motor de IA local.", "This build doesn't include the on-device model runtime.")
            })
        }
    }

    private fun setLanguage(lang: String): Result {
        settings.speechLanguage = lang
        return when (lang) {
            "es" -> Result(true, true, "Listo. Voy a escuchar y responder en español de Chile.")
            "hi" -> Result(true, true, "Okay. I'll listen for Hindi and Hinglish with Google speech recognition, and answer in English.")
            else -> Result(true, true, "Okay. English with offline recognition.")
        }
    }

    // ---- Memory ----

    /** Carries out a memory request. Only called for sentences the user spoke. */
    fun handleMemory(intent: MemoryIntent): Result {
        val store = memory() ?: return Result(true, false, msg("Mi memoria no está disponible ahora.", "My memory isn't available right now."))
        return when (intent) {
            is MemoryIntent.TeachApp -> teach(store, intent)
            is MemoryIntent.TeachPhrase -> {
                if (SensitiveFilter.isSensitive(intent.phrase) || SensitiveFilter.isSensitive(intent.meaning)) Result(true, false, SensitiveFilter.refusal(settings.speechLanguage))
                else {
                    store.addPhraseCorrection(intent.phrase, intent.meaning)
                    Result(true, true, msg("Listo. Cuando escuche “${intent.phrase}”, entenderé “${intent.meaning}”.", "Got it. When I hear \"${intent.phrase}\", I'll understand \"${intent.meaning}\"."))
                }
            }
            is MemoryIntent.Remember -> {
                if (SensitiveFilter.isSensitive(intent.text)) return Result(true, false, SensitiveFilter.refusal(settings.speechLanguage))
                val id = store.addFact(intent.text, intent.style)
                if (id >= 0) Result(true, true, if (intent.style) msg("Listo, lo tendré en cuenta.", "Okay, I'll keep that in mind.") else msg("Listo, lo voy a recordar.", "Okay, I'll remember that."))
                else Result(true, false, msg("No pude guardar eso.", "I couldn't save that."))
            }
            is MemoryIntent.Forget -> {
                val n = store.forget(intent.what)
                if (n > 0) Result(true, true, msg("Listo, olvidé $n ${if (n == 1) "recuerdo" else "recuerdos"}.", "Okay, I forgot $n ${if (n == 1) "thing" else "things"}."))
                else Result(true, true, msg("No tengo nada guardado sobre eso.", "I don't have anything saved about that."))
            }
            MemoryIntent.ListAll -> {
                val items = store.all()
                if (items.isEmpty()) Result(true, true, msg("Todavía no guardo nada.", "I haven't saved anything yet."))
                else Result(
                    true,
                    true,
                    msg(
                        "Recuerdo ${items.size} ${if (items.size == 1) "cosa" else "cosas"}. Lo último: ${items.take(3).joinToString("; ") { it.title }}. Abre Recuerdos en Jarvis para verlo o cambiarlo.",
                        "I remember ${items.size} ${if (items.size == 1) "thing" else "things"}. The latest: ${items.take(3).joinToString("; ") { it.title }}. Open Memories in Jarvis to see or change them.",
                    ),
                )
            }
        }
    }

    private fun teach(store: MemoryStore, t: MemoryIntent.TeachApp): Result {
        val apps = installedApps()
        val target = AppMatcher.match(t.target, apps)
        val entry = target.app
        if (entry == null) {
            return if (target.ambiguous.isNotEmpty()) {
                Result(
                    true,
                    false,
                    msg(
                        "${t.target} coincide con ${target.ambiguous.joinToString(" y ") { it.label }}. Di el nombre completo de la app.",
                        "${t.target} matches ${target.ambiguous.joinToString(" and ") { it.label }}. Please say the full app name.",
                    ),
                )
            } else {
                Result(true, false, msg("No encontré una app llamada ${t.target}, así que no lo guardé.", "I couldn't find an app called ${t.target}, so I didn't save that."))
            }
        }
        val already = AppMatcher.match(t.phrase, apps) { runCatching { store.appAlias(it) }.getOrNull() }.app
        if (already?.packageName == entry.packageName) {
            return Result(true, true, msg("Ya entiendo “${t.phrase}” como ${entry.label}.", "I already understand \"${t.phrase}\" as ${entry.label}."))
        }
        store.addAlias(t.phrase, entry.packageName, entry.label)
        return Result(true, true, msg("Listo. Cuando digas “${t.phrase}”, abriré ${entry.label}.", "Got it. When you say \"${t.phrase}\", I'll open ${entry.label}."))
    }

    /** Saves "[phrase] -> [entry]" after the user repeated a failed command with the right name. */
    fun learnAlias(phrase: String, entry: AppEntry) {
        runCatching { memory()?.addAlias(phrase, entry.packageName, entry.label) }
    }

    // ---- helpers ----

    private fun startIntent(intent: Intent): Boolean {
        a11y?.let { return it.launch(intent) }
        return try {
            app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    companion object {
        private const val TAG = "FastAction"
        private const val APP_CACHE_MS = 30_000L
        private const val FOREGROUND_WAIT_MS = 3_000L
    }
}
