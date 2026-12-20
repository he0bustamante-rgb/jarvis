package com.jarvis.assistant

import android.app.Application
import android.content.Context
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.agent.SensitiveActions
import com.jarvis.assistant.ai.AiMode
import com.jarvis.assistant.ai.RoutePolicy
import com.jarvis.assistant.memory.SensitiveFilter
import com.jarvis.assistant.persona.DailyGreeting
import com.jarvis.assistant.persona.GreetingStore
import com.jarvis.assistant.persona.Persona
import com.jarvis.assistant.persona.ReplyLanguage
import com.jarvis.assistant.router.FastCommand
import com.jarvis.assistant.router.FastCommandRouter
import com.jarvis.assistant.router.GuideTopic
import com.jarvis.assistant.router.MediaAction
import com.jarvis.assistant.router.MemoryIntent
import com.jarvis.assistant.router.MemoryIntentParser
import com.jarvis.assistant.router.MultiStep
import com.jarvis.assistant.router.RuntimeAction
import com.jarvis.assistant.router.TaskRouting
import com.jarvis.assistant.router.VolumeChange
import com.jarvis.assistant.service.JarvisService
import com.jarvis.assistant.share.MessagePlan
import com.jarvis.assistant.tasks.TaskBoard
import com.jarvis.assistant.tasks.TaskControl
import com.jarvis.assistant.tasks.TaskType
import com.jarvis.assistant.ui.MainActivity
import com.jarvis.assistant.ui.OnboardingActivity
import com.jarvis.assistant.voice.Speaker
import com.jarvis.assistant.voice.VoiceInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowTextToSpeech
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "es-rCL")
class SpanishChileAdaptationTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        app.getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun spanishIsDefaultLanguageAndReplyLanguageUsesEsCl() {
        val settings = Settings(app)
        assertEquals("es", settings.speechLanguage)
        assertEquals("es-CL", ReplyLanguage.recognizerTag("es", Locale.US))
        assertEquals("es-CL", ReplyLanguage.recognizerTag("es", Locale("es", "CL")))
        assertEquals("es-AR", ReplyLanguage.recognizerTag("es", Locale("es", "AR")))
        assertEquals("es-CL", ReplyLanguage.systemVoiceTag("es", Locale.US))
        assertTrue(ReplyLanguage.instruction("es").contains("es-CL"))
        assertTrue(JarvisService.chatPrompt("es").contains("Chilean Spanish"))
    }

    @Test
    fun spanishSpeakerSpeaksOfflineWithSystemVoiceAndSkipsKokoro() {
        val settings = Settings(app)
        settings.speechLanguage = "es"
        settings.voiceEngine = "kokoro"
        settings.aiMode = AiMode.OFFLINE
        val speaker = Speaker(app, offlineOnly = true)
        assertFalse(speaker.usingKokoro)
        assertTrue(speaker.canSpeakOffline)
        var done = false
        speaker.speak("Hola, todo listo.") { done = true }
        ShadowLooper.idleMainLooper()
        val tts = ShadowTextToSpeech.getLastTextToSpeechInstance()
        assertNotNull(tts)
        shadowOf(tts).onInitListener.onInit(TextToSpeech.SUCCESS)
        ShadowLooper.idleMainLooper()
        assertEquals("Hola, todo listo.", shadowOf(tts).lastSpokenText)
        speaker.shutdown()
    }

    @Test
    fun spanishPersonaGreetingsAndAcknowledgements() {
        assertEquals("Hola, buenos días. ¿En qué te ayudo hoy?", Persona.greeting(9, "es"))
        assertEquals("Hola, buenas tardes. ¿En qué te ayudo hoy?", Persona.greeting(15, "es"))
        assertEquals("Hola, buenas noches. ¿En qué te ayudo hoy?", Persona.greeting(21, "es"))
        assertEquals("Buenos días.", Persona.greetingPrefix(8, "es"))
        val store = object : GreetingStore { override var lastDate: String? = null }
        val g = DailyGreeting(store, { ZoneId.of("America/Santiago") }, { Instant.parse("2026-12-20T15:00:00Z") })
        assertEquals("Hola, buenas tardes. ¿En qué te ayudo hoy?", g.takeGreeting("es"))
        assertNull(g.takeGreeting("es"))
        val ack = Persona.AckPicker(java.util.Random(1)).next("es")
        assertTrue(ack in Persona.ACKNOWLEDGEMENTS_ES)
    }

    @Test
    fun fastCommandRouterHandlesChileanSpanishCommands() {
        assertEquals(FastCommand.OpenApp("whatsapp"), FastCommandRouter.parse("Oye Jarvis, por favor abre WhatsApp"))
        assertEquals(FastCommand.OpenCamera, FastCommandRouter.parse("abre la cámara"))
        assertEquals(FastCommand.PlayYouTube("soda stereo"), FastCommandRouter.parse("abre YouTube y reproduce Soda Stereo"))
        assertEquals(FastCommand.PlayYouTube("musica relajante"), FastCommandRouter.parse("pon música relajante en YouTube"))
        assertEquals(FastCommand.WebSearch("clima en santiago", "google"), FastCommandRouter.parse("busca clima en Santiago"))
        assertEquals(FastCommand.WebSearch("receta empanadas", "youtube"), FastCommandRouter.parse("busca receta empanadas en YouTube"))
        assertEquals(FastCommand.Volume(VolumeChange.UP), FastCommandRouter.parse("sube el volumen"))
        assertEquals(FastCommand.Volume(VolumeChange.DOWN), FastCommandRouter.parse("baja el volumen"))
        assertEquals(FastCommand.Volume(VolumeChange.SET, 40), FastCommandRouter.parse("pon el volumen al 40"))
        assertEquals(FastCommand.Volume(VolumeChange.MUTE), FastCommandRouter.parse("silenciar el celular"))
        assertEquals(FastCommand.Volume(VolumeChange.UNMUTE), FastCommandRouter.parse("quitar silencio"))
        assertEquals(FastCommand.Flashlight(true), FastCommandRouter.parse("prende la linterna"))
        assertEquals(FastCommand.Flashlight(false), FastCommandRouter.parse("apaga la linterna"))
        assertEquals(FastCommand.Media(MediaAction.PAUSE), FastCommandRouter.parse("pausa la música"))
        assertEquals(FastCommand.Media(MediaAction.PLAY), FastCommandRouter.parse("pon la música"))
        assertEquals(FastCommand.Media(MediaAction.NEXT), FastCommandRouter.parse("siguiente canción"))
        assertEquals(FastCommand.Ask(com.jarvis.assistant.router.QueryKind.TIME), FastCommandRouter.parse("qué hora es"))
        assertEquals(FastCommand.Ask(com.jarvis.assistant.router.QueryKind.DATE), FastCommandRouter.parse("qué fecha es hoy"))
        assertEquals(FastCommand.Ask(com.jarvis.assistant.router.QueryKind.BATTERY), FastCommandRouter.parse("cuánta batería tengo"))
        assertEquals(FastCommand.SetTimer(300), FastCommandRouter.parse("pon un temporizador de 5 minutos"))
        assertEquals(FastCommand.SetAlarm(7, 30), FastCommandRouter.parse("pon una alarma a las 7:30 de la mañana"))
        assertEquals(FastCommand.SetAlarm(20, 0), FastCommandRouter.parse("alarma a las 8 de la noche"))
        assertEquals(FastCommand.CallContact("mama"), FastCommandRouter.parse("llama a mamá"))
        assertEquals(FastCommand.Dial("+56912345678"), FastCommandRouter.parse("llama al +56912345678"))
        assertEquals(FastCommand.Press("back"), FastCommandRouter.parse("volver atrás"))
        assertEquals(FastCommand.Press("home"), FastCommandRouter.parse("ir al inicio"))
        assertEquals(FastCommand.Press("notifications"), FastCommandRouter.parse("abrir notificaciones"))
        assertEquals(FastCommand.Screenshot, FastCommandRouter.parse("toma un pantallazo"))
        assertEquals(FastCommand.LockScreen, FastCommandRouter.parse("bloquea el celular"))
        assertEquals(FastCommand.OpenSettings("wifi"), FastCommandRouter.parse("abrir configuración de wifi"))
        assertEquals(FastCommand.OpenSettings("bluetooth", toggleRequested = true), FastCommandRouter.parse("activa el bluetooth"))
        assertEquals(FastCommand.SetMode(AiMode.OFFLINE), FastCommandRouter.parse("modo sin conexión"))
        assertEquals(FastCommand.SetLanguage("es"), FastCommandRouter.parse("habla en español"))
        assertEquals(FastCommand.SetLanguage("en"), FastCommandRouter.parse("habla en inglés"))
        assertEquals(FastCommand.Guide(GuideTopic.DARK_THEME, null), FastCommandRouter.parse("muéstrame cómo usar modo oscuro"))
        assertEquals(FastCommand.Guide(GuideTopic.NOTIFICATIONS, "reloj"), FastCommandRouter.parse("muéstrame cómo cambiar las notificaciones de Reloj"))
        assertEquals(FastCommand.RuntimeControl(RuntimeAction.DOWNLOAD), FastCommandRouter.parse("descargar modelo local"))
        assertEquals(FastCommand.TypeText("Hola, ¿cómo estás?"), FastCommandRouter.parse("escribe Hola, ¿cómo estás?"))
        assertEquals(FastCommand.TapText("enviar"), FastCommandRouter.parse("toca Enviar"))
    }

    @Test
    fun spanishSafetyConfirmationsAndSensitiveFilterWork() {
        for (label in listOf("Enviar", "Enviar mensaje", "Pagar", "Comprar ahora", "Transferir", "Eliminar", "Borrar", "Publicar", "Llamar", "Confirmar pago")) {
            assertTrue(label, SensitiveActions.needsConfirmation(label))
        }
        for (label in listOf("Buscar", "Volver", "Inicio", "Mensajes", "Llamadas")) {
            assertFalse(label, SensitiveActions.needsConfirmation(label))
        }
        for (yes in listOf("sí", "si", "Sí, dale", "dale", "confirmo", "envíalo", "mándalo", "claro", "adelante")) {
            assertTrue(yes, SensitiveActions.isYes(yes))
        }
        for (no in listOf("no", "cancela", "espera", "no envíes", "tal vez", "mejor no")) {
            assertFalse(no, SensitiveActions.isYes(no))
        }
        assertTrue(SensitiveActions.looksLikeSearch("Buscar en YouTube"))
        assertTrue(SensitiveFilter.isSensitive("mi contraseña del banco es 1234"))
        assertTrue(SensitiveFilter.isSensitive("mi rut es 12.345.678-9"))
        assertTrue(SensitiveFilter.isSensitive("mi clave secreta es hola"))
        assertFalse(SensitiveFilter.isSensitive("prefiero respuestas cortas"))
    }

    @Test
    fun spanishMemoryTaskControlRoutingAndMessagePlanWork() {
        assertEquals(MemoryIntent.Remember("prefiero respuestas cortas", style = true), MemoryIntentParser.parse("Jarvis, recuerda que prefiero respuestas cortas"))
        assertEquals(MemoryIntent.TeachApp("correo", "gmail"), MemoryIntentParser.parse("cuando diga correo abre Gmail"))
        assertEquals(MemoryIntent.Forget("correo"), MemoryIntentParser.parse("olvida el recuerdo de correo"))
        assertEquals(MemoryIntent.ListAll, MemoryIntentParser.parse("¿Qué recuerdas de mí?"))

        assertEquals(TaskControl.Cancel(null), TaskControl.parse("cancela eso"))
        assertEquals(TaskControl.Cancel("abre YouTube"), TaskControl.parse("cancela eso y abre YouTube"))
        assertEquals(TaskControl.Background(null), TaskControl.parse("pon eso en segundo plano"))
        assertEquals(TaskControl.Status, TaskControl.parse("¿Qué estás haciendo?"))
        assertTrue(VoiceInput.isStopCommand("para"))
        assertTrue(VoiceInput.isStopCommand("detente"))
        assertEquals("Abre YouTube", VoiceInput.clean("Hey Jarvis, sí, abre YouTube"))

        val board = TaskBoard({ 0L })
        board.start(1, "buscar receta", TaskType.CHAT)
        assertTrue(board.describeRunning("es").contains("Estoy trabajando en"))

        assertEquals(2, MultiStep.count("abre WhatsApp y busca a Juan"))
        assertEquals(1, MultiStep.count("busca tom y jerry"))
        assertTrue(TaskRouting.isConversation("qué es la fotosíntesis"))
        assertFalse(TaskRouting.isConversation("qué notificaciones tengo"))
        assertFalse(RoutePolicy.preferLocalForChat("explícame cómo funciona el clima hoy"))

        val monday = LocalDate.of(2026, 11, 30)
        val plan = MessagePlan.extract("Asado el viernes a las 8 de la tarde en casa de Pedro, llevar carbón.", monday)
        assertEquals("Asado", plan.title)
        assertEquals("casa de Pedro", plan.location)
        assertEquals("carbón", plan.packing)
        assertEquals(monday.plusDays(4), plan.date)
        assertEquals(LocalTime.of(20, 0), plan.time)
    }

    @Test
    fun uiRendersInChileanSpanishByDefault() {
        assertEquals("Configuración", app.getString(R.string.settings_title))
        assertEquals("Inicio", app.getString(R.string.nav_home))
        assertEquals("Hola, soy Jarvis", app.getString(R.string.ob_welcome_title))
        assertEquals("Español (Chile) · Google", app.getString(R.string.lang_es))

        ActivityScenario.launch(OnboardingActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                val title = a.findViewById<android.widget.TextView>(R.id.stepTitle).text.toString()
                assertEquals("Hola, soy Jarvis", title)
            }
        }
        Settings(app).onboarded = true
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                a.goTo(R.id.nav_settings)
                ShadowLooper.idleMainLooper()
                a.goTo(R.id.nav_models)
                ShadowLooper.idleMainLooper()
                a.goTo(R.id.nav_home)
                ShadowLooper.idleMainLooper()
            }
        }
    }

    @Test
    fun serviceExecutesSpanishCommandsAndRoutinesEndToEnd() {
        shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        Settings(app).apply {
            speechLanguage = "es"
            aiMode = AiMode.OFFLINE
            embeddedRuntimeEnabled = false
        }
        JarvisService.resetForTest()
        val controller = org.robolectric.Robolectric.buildService(JarvisService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(
                android.content.Intent().setAction(JarvisService.ACTION_RUN)
                    .putExtra(JarvisService.EXTRA_TASK, "qué hora es"),
                0,
                1,
            )
            val deadline = System.nanoTime() + java.time.Duration.ofSeconds(5).toNanos()
            while (JarvisService.lastResult == null && System.nanoTime() < deadline) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(10)
            }
            val result = JarvisService.lastResult.orEmpty()
            assertTrue("Expected Spanish time reply, got: $result", result.contains("Son las"))
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun spanishVoiceFallbackAndWakeKeywordsAreConfigured() {
        val settings = Settings(app)
        assertEquals("es", settings.speechLanguage)
        assertEquals("system", settings.voiceEngine)
        settings.speechLanguage = "en"
        assertEquals("kokoro", settings.voiceEngine)

        assertEquals(
            listOf("es-CL", "es-419", "es-ES", null),
            com.jarvis.assistant.voice.CommandListener.languageCandidates("es-CL"),
        )
        assertTrue(com.jarvis.assistant.voice.WakeModel.KEYWORDS.contains("@OYE_JARVIS"))
        assertTrue(com.jarvis.assistant.voice.WakeModel.KEYWORDS.contains("@HEY_HARVIS"))
        assertTrue(com.jarvis.assistant.voice.WakeModel.KEYWORDS.contains("@HEY_YARVIS"))
        assertTrue(com.jarvis.assistant.voice.SpanishSpeechModel.URL.contains("es-kroko"))

        // Native Spanish wake matching (including phonetic transcriptions from es-kroko)
        for (hit in listOf("Hey Jarvis", "Oye Jarvis", "Hola Jarvis", "Jarvis", "Ey Harris", "Oye Harri", "Ey Jarbis", "Oye Yarvis")) {
            assertTrue(hit, VoiceInput.matchesSpanishWake(hit))
        }
        for (miss in listOf("Buenos días en Santiago", "Abre WhatsApp", "Oye Juan ven para acá", "Hola María cómo estás", "Pon una alarma")) {
            assertFalse(miss, VoiceInput.matchesSpanishWake(miss))
        }
        assertEquals("Qué hora es", VoiceInput.clean("Ey Harris qué hora es"))
        assertEquals("Abre WhatsApp", VoiceInput.clean("Oye Harri, abre WhatsApp"))
        assertEquals("Pon una alarma", VoiceInput.clean("Hola Jarvis pon una alarma"))
        assertEquals("", VoiceInput.clean("Oye Harri"))
        assertEquals("", VoiceInput.clean("Hey Jarvis"))
        assertEquals("", VoiceInput.clean("Sí"))
        assertEquals("", VoiceInput.clean("Si."))
    }
}
