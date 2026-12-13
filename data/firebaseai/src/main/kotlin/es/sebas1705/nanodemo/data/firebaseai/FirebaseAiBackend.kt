package es.sebas1705.nanodemo.data.firebaseai

import android.content.Context
import android.util.Log
import es.sebas1705.nanodemo.core.common.AppTexts
import es.sebas1705.nanodemo.core.common.AppTextsProvider
import es.sebas1705.nanodemo.core.common.DemoTools
import es.sebas1705.nanodemo.core.common.QuotaService
import es.sebas1705.nanodemo.core.common.UsageQuota
import es.sebas1705.nanodemo.core.common.appContextPreamble
import es.sebas1705.nanodemo.core.common.groundingMarker
import es.sebas1705.nanodemo.core.common.hasInternetConnection
import es.sebas1705.nanodemo.core.common.toolMarker
import es.sebas1705.nanodemo.domain.models.ChatMessage
import es.sebas1705.nanodemo.domain.models.GenerationConfig
import es.sebas1705.nanodemo.domain.models.InferenceBackend
import es.sebas1705.nanodemo.domain.models.Role
import es.sebas1705.nanodemo.domain.models.TierAvailability
import es.sebas1705.nanodemo.domain.models.TierCapabilities
import es.sebas1705.nanodemo.domain.models.cloudOutputLimit
import es.sebas1705.nanodemo.data.firebasecore.FirebaseBootstrap
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.FunctionCallPart
import com.google.firebase.ai.type.FunctionDeclaration
import com.google.firebase.ai.type.FunctionResponsePart
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.content
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import javax.inject.Inject
import com.google.firebase.ai.type.GenerationConfig as FirebaseGenerationConfig

private const val TAG = "NanoDemo.FirebaseAI"

// El mismo modelo que usa el Tier C (REST directo), a propósito: así la diferencia que se
// mide entre C y E es el camino de acceso (REST + API key embebida vs SDK de Firebase),
// no el modelo.
private const val CLOUD_MODEL = "gemini-3.5-flash"

/**
 * Tier E: Firebase AI Logic — la vía que Google recomienda para llamar a Gemini desde una
 * app móvil, en contraste con el Tier C (REST directo con la API key embebida en el
 * cliente, que el propio código marca como solo apto para demo).
 *
 * API verificada contra el `.aar` real de `firebase-ai:17.17.0`: `Firebase.ai(backend =
 * GenerativeBackend.googleAI()).generativeModel(...)` y `generateContentStream(List<Content>)`.
 *
 * Decisiones:
 * - Sin el plugin google-services: `FirebaseApp` se inicializa a mano con `FirebaseOptions`
 *   desde Doppler o `local.properties` (ver `data:firebasecore`). Sin esos tres
 *   valores el tier queda UNAVAILABLE.
 * - No se activa App Check (la doc lo recomienda para producción): el proyecto de Firebase
 *   queda sin enforcement, suficiente para un demo local.
 * - No se usa Hybrid Inference (`onDeviceConfig`): hoy es experimental (`firebase-ai-ondevice`
 *   en beta), solo hace una pasada de texto, y en la práctica vuelve a ser Gemini Nano, que
 *   ya cubre el Tier A.
 * - Se crea el `GenerativeModel` en cada turno: es liviano y así los parámetros y el system
 *   prompt de la UI se aplican siempre (la charla la lleva la app, mandando todo el historial).
 * - `functionCalling`: el constructor de `Schema` y `Schema.Companion.str()/obj()` resultaron
 *   `internal` en este `.aar` (no en la doc, en el bytecode real) — la única herramienta de demo
 *   (`DemoTools`) queda sin parámetros acá, a diferencia del Tier C que sí puede declarar el
 *   parámetro de zona horaria (JSON crudo, sin ese límite). Ver `currentTimeDeclaration()`.
 */
class FirebaseAiBackend @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val firebase: FirebaseBootstrap,
    private val textsProvider: AppTextsProvider,
) : InferenceBackend {

    override val capabilities = TierCapabilities(
        temperature = true,
        topK = true,
        topP = true,
        maxOutputTokens = true,
        systemPrompt = true,
        multiTurn = true,
        images = true,
        structuredOutput = true,
        functionCalling = true,
        webSearch = true,
    )

    private var lastResponseTokens: Int? = null

    /** Garantiza la `FirebaseApp` "default" (la que usa `Firebase.ai`); normalmente ya la creó `Application`. */
    private fun ensureInitialized(texts: AppTexts) {
        check(firebase.ensureInitialized()) { texts.errorMissingFirebaseConfig }
    }

    override suspend fun checkAvailability(): TierAvailability {
        val configured = firebase.isConfigured
        val hasInternet = hasInternetConnection(context)
        Log.d(TAG, "checkAvailability: configured=$configured hasInternet=$hasInternet")
        return if (configured && hasInternet) TierAvailability.AVAILABLE else TierAvailability.UNAVAILABLE
    }

    /**
     * `functionCalling`: hasta 2 idas y vueltas al modelo por turno, igual que en el Tier C (ver su
     * comentario). La primera declara la herramienta; si `GenerateContentResponse.functionCalls`
     * viene con algo (convenience getter verificado contra el `.aar` real), se ejecuta local
     * (`DemoTools`, sin red) y se manda una segunda vez con el turno del modelo (`FunctionCallPart`)
     * + la respuesta (`FunctionResponsePart`) agregados — ahí sí llega el texto final.
     */
    override fun generateContentStream(history: List<ChatMessage>, config: GenerationConfig): Flow<String> = flow {
        lastResponseTokens = null
        val texts = textsProvider.current()
        ensureInitialized(texts)

        val model = buildModel(config, texts)
        val contents = history.map { it.toFirebaseContent() }

        Log.d(TAG, "generateContentStream: $CLOUD_MODEL, ${contents.size} turnos")
        var result = streamRequest(model, contents) { text -> emit(text) }
        val functionCall = result.functionCall
        if (functionCall != null) {
            Log.d(TAG, "generateContentStream: pidió la función ${functionCall.name}")
            emit(toolMarker(texts.usingToolNotice(functionCall.name)))
            // Sin parámetros en esta declaración (ver currentTimeDeclaration): siempre la zona del
            // dispositivo, no la que elija el modelo.
            val toolResult = DemoTools.executeCurrentTime(java.time.ZoneId.systemDefault().id, texts)
            val extraTurns = listOf(
                Content(role = "model", parts = listOf(functionCall)),
                // "user" (no "function"): así lo documenta ai.google.dev/api/generate-content para
                // el turno con functionResponse en el API de contents/parts clásico que usa este
                // SDK por debajo — a confirmar en un dispositivo real si el runtime lo rechaza.
                Content(
                    role = "user",
                    parts = listOf(
                        FunctionResponsePart(
                            name = functionCall.name,
                            response = JsonObject(toolResult.mapValues { (_, v) -> JsonPrimitive(v) }),
                        )
                    ),
                ),
            )
            result = streamRequest(model, contents + extraTurns) { text -> emit(text) }
        }
        result.grounding?.let { grounding ->
            Log.d(TAG, "generateContentStream: grounding con ${grounding.sourceCount} fuente(s)")
            val queries = grounding.queries.joinToString { "\"$it\"" }
            emit(groundingMarker(texts.groundingNotice(queries, grounding.sourceCount)))
        }
    }.flowOn(Dispatchers.IO)

    private fun buildModel(config: GenerationConfig, texts: AppTexts): com.google.firebase.ai.GenerativeModel {
        val generationConfig = FirebaseGenerationConfig.builder()
            .setTemperature(config.temperature)
            .setTopK(config.topK)
            .setTopP(config.topP)
            .setMaxOutputTokens(cloudOutputLimit(config.maxOutputTokens))
            // setResponseMimeType/responseMimeType verificado contra el .aar real de firebase-ai
            // 17.17.0 (GenerationConfig.Builder). `.apply` porque solo se llama condicionalmente.
            .apply { if (config.jsonMode) setResponseMimeType("application/json") }
            .build()
        // webSearch y functionCalling son mutuamente excluyentes acá — mismo motivo que en el
        // Tier C (no probado combinar Tool.googleSearch() con Tool.functionDeclarations() a la vez).
        val tools = when {
            config.webSearch -> listOf(Tool.googleSearch())
            config.functionCalling -> listOf(Tool.functionDeclarations(listOf(currentTimeDeclaration(texts))))
            else -> null
        }
        return Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
            modelName = CLOUD_MODEL,
            generationConfig = generationConfig,
            systemInstruction = content {
                text(listOfNotNull(appContextPreamble(texts), config.systemPrompt, texts.searchAnswerFormat.takeIf { config.webSearch }).joinToString("\n\n"))
            },
            tools = tools,
        )
    }

    /**
     * `FunctionDeclaration` verificado contra el `.aar` real de firebase-ai 17.17.0 — pero tanto el
     * constructor de `Schema` como `Schema.Companion.str(...)`/`.obj(...)` resultaron `internal` en
     * esta versión (compila con "Cannot access ... it is internal" / "Unresolved reference"), así
     * que esta declaración no toma parámetros: usa siempre la zona horaria del dispositivo. El Tier
     * C (REST directo, JSON crudo sin esta limitación) sí deja que el modelo elija la zona.
     */
    private fun currentTimeDeclaration(texts: AppTexts): FunctionDeclaration = FunctionDeclaration(
        name = DemoTools.GET_CURRENT_TIME,
        description = "${texts.currentTimeDescription} ${texts.deviceTimeZoneNote}",
        parameters = emptyMap(),
    )

    private fun ChatMessage.toFirebaseContent(): Content {
        val image = imageUri?.let { readImage(it) }
        return content(role = if (role == Role.USER) "user" else "model") {
            text(text)
            if (image != null) inlineData(image.first, image.second)
        }
    }

    private data class GroundingInfo(val queries: List<String>, val sourceCount: Int)
    private data class StreamResult(val functionCall: FunctionCallPart?, val grounding: GroundingInfo?)

    /**
     * Manda [contents] al modelo y consume el stream, emitiendo cada chunk de texto a [onText]. Si
     * el modelo pide la función en vez de responder texto, o si hubo grounding con Google Search,
     * lo captura en el resultado (sin llamar a [onText] para el chunk del functionCall) — el
     * llamador decide qué hacer. Solo soporta UN pedido de función por turno.
     */
    private suspend fun streamRequest(
        model: com.google.firebase.ai.GenerativeModel,
        contents: List<Content>,
        onText: suspend (String) -> Unit,
    ): StreamResult {
        UsageQuota.record(QuotaService.GEMINI_FIREBASE)
        var functionCall: FunctionCallPart? = null
        var grounding: GroundingInfo? = null
        model.generateContentStream(contents).collect { response ->
            response.usageMetadata?.candidatesTokenCount?.let { lastResponseTokens = it }
            response.functionCalls.firstOrNull()?.let { functionCall = it }
            // `Candidate.groundingMetadata` verificado contra el .aar real de firebase-ai 17.17.0.
            response.candidates.firstOrNull()?.groundingMetadata?.let { metadata ->
                val sourceCount = metadata.groundingChunks.size
                if (metadata.webSearchQueries.isNotEmpty() || sourceCount > 0) {
                    grounding = GroundingInfo(metadata.webSearchQueries, sourceCount)
                }
            }
            val text = response.text
            Log.v(TAG, "chunk: \"$text\"")
            if (!text.isNullOrEmpty()) onText(text)
        }
        return StreamResult(functionCall, grounding)
    }

    private fun readImage(uri: android.net.Uri): Pair<ByteArray, String>? = try {
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }?.let { bytes ->
            bytes to (context.contentResolver.getType(uri) ?: "image/jpeg")
        }
    } catch (e: Exception) {
        Log.e(TAG, "readImage: no se pudo leer $uri", e)
        null
    }

    override fun lastResponseTokens(): Int? = lastResponseTokens

    override fun close() {
        // Sin estado persistente: cada turno crea su propio modelo y el SDK maneja sus conexiones.
    }
}
