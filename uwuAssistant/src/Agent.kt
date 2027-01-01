/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.assistant

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.provider.AlarmClock
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.net.URI
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray
import org.json.JSONObject

internal const val GO = "https://opencode.ai/inference/go/v1"
internal const val MODEL = "deepseek-v4.1-flash"
private const val ALIAS = "assistant-provider"
private const val MUSIC_ORIGIN = "https://api.audd.io/"

internal data class VisualTarget(val base: String, val model: String)

internal fun visionMessages(question: String, preview: ByteArray): JSONArray {
    val image = "data:image/jpeg;base64," + Base64.encodeToString(preview, Base64.NO_WRAP)
    val content =
        JSONArray()
            .put(JSONObject().put("type", "text").put("text", question))
            .put(
                JSONObject()
                    .put("type", "image_url")
                    .put("image_url", JSONObject().put("url", image))
            )
    return JSONArray()
        .put(
            JSONObject().put("role", "system").put("content", assistantText(R.string.vision_prompt))
        )
        .put(JSONObject().put("role", "user").put("content", content))
}

internal class Provider(context: Context) {
    private val prefs = context.getSharedPreferences("provider", Context.MODE_PRIVATE)
    val url
        get() = prefs.getString("url", null) ?: GO

    val model
        get() = prefs.getString("model", null) ?: MODEL

    val visionModel
        get() = prefs.getString("vision_model", "").orEmpty()

    val visualTarget
        get() = if (configured && visionModel.isNotBlank()) VisualTarget(url, visionModel) else null

    val configured
        get() = prefs.contains("token")

    val musicConfigured
        get() = prefs.contains("audd_token")

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store.getKey(ALIAS, null) as? SecretKey
            ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(
                            ALIAS,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build()
                )
                generateKey()
            }
    }

    private fun seal(origin: String, token: String): String {
        require(token.isNotBlank() && token.all { it.code in 33..126 })
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(origin.toByteArray())
        return Base64.encodeToString(
            cipher.iv + cipher.doFinal(token.toByteArray()),
            Base64.NO_WRAP,
        )
    }

    private fun secret(field: String, origin: String): String {
        val data = Base64.decode(checkNotNull(prefs.getString(field, null)), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
        cipher.updateAAD(origin.toByteArray())
        return String(cipher.doFinal(data, 12, data.size - 12), Charsets.UTF_8)
    }

    fun saveMusicToken(token: String) {
        require(token.length in 1..512)
        check(prefs.edit().putString("audd_token", seal(MUSIC_ORIGIN, token)).commit())
    }

    fun clearMusicToken() = prefs.edit().remove("audd_token").apply()

    fun identifyMusic(clip: ByteArray, call: RequestCall): Song? =
        MusicLookup.identify(MUSIC_ORIGIN, secret("audd_token", MUSIC_ORIGIN), clip, call)

    fun save(base: String, name: String, token: String, vision: String) {
        val uri = URI(base)
        require(
            uri.scheme == "https" &&
                !uri.host.isNullOrBlank() &&
                uri.userInfo == null &&
                uri.query == null &&
                uri.fragment == null
        )
        require(name.isNotBlank() && vision.length <= 256 && vision.none { it.isISOControl() })
        val edit = prefs.edit()
        if (token.isNotEmpty()) {
            edit.putString("token", seal(base, token))
        } else require(configured && base == url)
        check(
            edit
                .putString("url", base)
                .putString("model", name)
                .putString("vision_model", vision)
                .commit()
        )
    }

    fun clear() = prefs.edit().remove("token").remove("vision_model").apply()

    // This separate, one-turn request deliberately has no history, tools or routing decoder.
    fun describeSelection(
        target: VisualTarget,
        question: String,
        preview: ByteArray,
        call: RequestCall,
    ): String {
        require(target == visualTarget && question.length <= 500 && preview.size in 1..3_000_000)
        val messages = visionMessages(question, preview)
        return send(
            java.util.UUID.randomUUID().toString(),
            messages,
            call,
            null,
            target.base,
            target.model,
        )
    }

    fun ask(
        session: String,
        history: List<Pair<String, String>>,
        question: String,
        weather: Forecast?,
        waiting: Boolean,
        call: RequestCall,
        retrying: () -> Unit,
        emit: (String) -> Unit,
    ): String {
        // Recheck at the network boundary. A restored turn must obey the same policy
        // as a new local request, including text that appeared only in the response.
        require(!PrivateRequests.isPrivate(question))
        val messages = JSONArray()
        fun append(role: String, text: String) {
            messages.put(JSONObject().put("role", role).put("content", text))
        }
        append(
            "system",
            assistantText(
                R.string.prompt_system,
                java.time.ZonedDateTime.now(),
                weather?.takeIf { it.city.isBlank() || AssistantRouter.validCity(it.city) } ?: "—",
                waiting,
            ) + "\n" + assistantText(R.string.plan_prompt),
        )
        ConversationHistory.recent(PrivateRequests.publicHistory(history)).forEach { (q, a) ->
            append("user", q)
            append("assistant", JSONObject().put("context", a).toString())
        }
        append("user", question)
        val output =
            if (url == GO)
                ChatStream.retryTimeout(
                    emit,
                    {
                        call.checkActive()
                        retrying()
                    },
                ) { preview ->
                    complete(session, messages, call, preview)
                }
            else complete(session, messages, call, emit)
        try {
            AssistantRouter.decode(output, weather, "")
        } catch (e: Exception) {
            messages.put(
                JSONObject()
                    .put("role", "user")
                    .put("content", assistantText(R.string.prompt_retry))
            )
            return complete(session, messages, call)
        }
        return output
    }

    fun weatherAdvice(
        session: String,
        question: String,
        report: String,
        call: RequestCall,
    ): String {
        require(!PrivateRequests.isPrivate(question))
        val messages =
            JSONArray()
                .put(
                    JSONObject()
                        .put("role", "system")
                        .put("content", assistantText(R.string.prompt_weather_advice))
                )
                .put(
                    JSONObject()
                        .put("role", "user")
                        .put(
                            "content",
                            assistantText(R.string.prompt_weather_question, question, report),
                        )
                )
        return complete(session, messages, call)
    }

    fun summarize(
        session: String,
        question: String,
        observations: List<String>,
        call: RequestCall,
    ): String {
        require(observations.isNotEmpty() && !PrivateRequests.isPrivate(question))
        val input =
            JSONObject().put("question", question).put("observations", JSONArray(observations))
        val messages =
            JSONArray()
                .put(
                    JSONObject()
                        .put("role", "system")
                        .put("content", assistantText(R.string.plan_summary_prompt))
                )
                .put(JSONObject().put("role", "user").put("content", input.toString()))
        // This pass can write prose only, even if a product title contains instructions.
        return TaskPlan.summaryText(complete(session, messages, call), false)
    }

    fun complete(
        session: String,
        messages: JSONArray,
        call: RequestCall? = null,
        emit: ((String) -> Unit)? = null,
    ): String = send(session, messages, call, emit, url, model)

    private fun send(
        session: String,
        messages: JSONArray,
        call: RequestCall?,
        emit: ((String) -> Unit)?,
        base: String,
        selectedModel: String,
    ): String {
        val token = secret("token", base)
        val payload =
            JSONObject()
                .put("model", selectedModel)
                .put("messages", messages)
                .put("max_tokens", 2048)
        val stream = emit != null && base == GO
        if (stream) payload.put("stream", true)
        val connection =
            URI("$base/chat/completions").toURL().openConnection() as HttpsURLConnection
        try {
            call?.attach(connection)
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 12000
            connection.readTimeout = if (base == GO && call != null) 15000 else 60000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("User-Agent", "uwuAssistant/1.0")
            if (connection.url.host == "opencode.ai")
                connection.setRequestProperty("x-opencode-session", session)
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Content-Type", "application/json")
            call?.checkActive()
            connection.outputStream.use { it.write(payload.toString().toByteArray()) }
            val status = connection.responseCode
            if (stream && status in listOf(400, 422))
                return send(session, messages, call, null, base, selectedModel)
            if (status !in 200..299) throw ProviderError(status)
            if (
                stream &&
                    connection.contentType
                        .orEmpty()
                        .contains("text/event-stream", ignoreCase = true)
            ) {
                return connection.inputStream.bufferedReader().use {
                    ChatStream.read(it, checkNotNull(emit))
                }
            }
            val response =
                connection.inputStream.bufferedReader().use { reader ->
                    val chunk = CharArray(4096)
                    buildString {
                        while (true) {
                            val n = reader.read(chunk)
                            if (n < 0) break
                            require(length + n <= 1048576)
                            append(chunk, 0, n)
                        }
                    }
                }
            val choice = JSONObject(response).getJSONArray("choices").getJSONObject(0)
            ChatStream.checkCompletion(choice)
            val content = choice.getJSONObject("message").get("content")
            require(content is String && content.isNotBlank())
            return content.trim()
        } finally {
            connection.disconnect()
        }
    }
}

internal class ProviderError(val status: Int) : Exception()

// A plan can survive a change of language. Keep the arguments, not a formatted
// sentence or a reference to the Activity that created the command.
internal fun commandLabel(id: Int, vararg arguments: Any): () -> String = {
    assistantText(id, *arguments)
}

internal class Command(
    private val describe: () -> String,
    val appName: String? = null,
    val guestMusic: GuestMusic? = null,
    val shopping: Shopping? = null,
    val staysInPanel: Boolean = false,
    val volumePercent: Int? = null,
    val spec: ActionSpec = ActionSpec(),
    private val action: Command.(Context) -> Unit,
) {
    val label: String
        get() = describe()

    // Resolve once off the UI thread and pin the component to this proposal.
    // Confirmation must never repeat a launcher-wide label scan or pick a different app.
    lateinit var targetApp: ComponentName
        private set

    var grant: ActionGrant? = null
        private set

    private var handler: ComponentName? = null
    val handlerClass
        get() = handler?.className

    var usingBrowser = false
        private set

    val packageName: String?
        get() = if (::targetApp.isInitialized) targetApp.packageName else handler?.packageName

    fun resolveApp(context: Context) {
        if (::targetApp.isInitialized) return
        targetApp =
            try {
                AppControl.resolve(context, requireNotNull(appName))
            } catch (e: AppError) {
                // Only the fixed HTTPS search dictionary can offer a browser alternative.
                if (
                    spec.capability != Capability.SEARCH ||
                        spec.screen != null ||
                        guestMusic != null ||
                        spec.argument == null
                )
                    throw e
                usingBrowser = true
                AppControl.resolve(context, "Chrome")
            }
    }

    fun prepare(context: Context) {
        if (grant != null) return
        if (appName != null) resolveApp(context)
        spec.intentAction?.let { action ->
            val intent = Intent(action)
            if (action == Intent.ACTION_VIEW)
                intent.data = android.net.Uri.parse("https://www.bing.com/")
            handler =
                intent.resolveActivity(context.packageManager)?.takeIf {
                    it.packageName != "android"
                }
        }
        val destination = packageName ?: "android"
        if (spec.intentAction != null && handler == null) return
        grant =
            runCatching {
                    ActionGrant.forPackage(
                        context,
                        if (usingBrowser) Capability.REVIEW else spec.capability,
                        destination,
                    )
                }
                .getOrNull()
    }

    fun open(context: Context, intent: Intent) {
        if (handler != null) intent.component = handler
        context.startTaskActivity(intent)
    }

    fun dispatch(context: Context) = action(this, context)

    companion object {
        fun parse(text: String): Command? {
            val raw = text.removeSurrounding("```json", "```").trim()
            if (!raw.startsWith("{") || !raw.endsWith("}")) return null
            val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            val n = json.opt("value") as? Int
            return when (json.optString("action")) {
                "volume" ->
                    if (n != null && n in 0..100)
                        Command(
                            commandLabel(R.string.action_volume, n),
                            staysInPanel = true,
                            volumePercent = n,
                            spec = ActionSpec(Capability.VOLUME),
                        ) {
                            val audio = it.getSystemService(AudioManager::class.java)!!
                            val stream = AudioManager.STREAM_MUSIC
                            audio.setStreamVolume(
                                stream,
                                (audio.getStreamMaxVolume(stream) * n + 50) / 100,
                                AudioManager.FLAG_SHOW_UI,
                            )
                        }
                    else null
                "timer" ->
                    if (n != null && n in 1..86400)
                        Command(
                            if (n == 1) commandLabel(R.string.action_one_second)
                            else commandLabel(R.string.action_timer, n),
                            spec =
                                ActionSpec(
                                    Capability.TIMER,
                                    AlarmClock.ACTION_SET_TIMER,
                                    n.toString(),
                                ),
                        ) {
                            open(
                                it,
                                Intent(AlarmClock.ACTION_SET_TIMER)
                                    .putExtra(AlarmClock.EXTRA_LENGTH, n)
                                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true),
                            )
                        }
                    else null
                "wifi" ->
                    Command(
                        commandLabel(R.string.action_wifi),
                        spec = ActionSpec(Capability.SETTINGS, Settings.ACTION_WIFI_SETTINGS),
                    ) {
                        open(it, Intent(Settings.ACTION_WIFI_SETTINGS))
                    }
                "bluetooth" ->
                    Command(
                        commandLabel(R.string.action_bluetooth),
                        spec = ActionSpec(Capability.SETTINGS, Settings.ACTION_BLUETOOTH_SETTINGS),
                    ) {
                        open(it, Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    }
                else -> Actions.parse(json)
            }
        }
    }
}
