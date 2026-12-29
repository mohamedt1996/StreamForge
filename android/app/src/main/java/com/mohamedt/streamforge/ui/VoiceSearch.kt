package com.mohamedt.streamforge.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mohamedt.streamforge.BuildConfig
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.metadata.Tmdb
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/** What was said, down to the title: "search for Night Ferry on StreamForge" looks for "Night Ferry". */
object VoiceQuery {
    suspend fun title(said: String): String = clean(said) { t ->
        DispatcharrRepo.movieItems.any { it.title.equals(t, true) } || DispatcharrRepo.seriesItems.any { it.title.equals(t, true) } ||
            (Tmdb.configured && withTimeoutOrNull(3_000) { runCatching { Tmdb.search(t) }.getOrNull() }.orEmpty().any { it.title.equals(t, true) })
    }

    private val before = listOf(
        "search for", "search", "look for", "find me", "find", "play", "watch", "open", "show me", "put on",
        "cherche", "recherche", "chercher", "rechercher", "trouve", "regarder", "lance", "mets",
        "busca", "buscar", "encuentra", "reproduce", "ver", "pon",
        "ابحث عن", "ابحث", "شغل", "شغّل", "افتح", "اعرض",
    ).sortedByDescending { it.length }
    private val after = Regex("\\s+(?:on|in|sur|dans|en|على|في)\\s+stream\\s?forge$", RegexOption.IGNORE_CASE)

    /** [title]: whether the words are a title as they are ("Play Dirty", "Open Water"), which then keeps its first word. */
    suspend fun clean(said: String, title: suspend (String) -> Boolean = { false }): String {
        val text = said.trim().trimEnd('.', '?', '!', '؟').replace(after, "").trim()
        val command = before.firstOrNull { text.length > it.length + 1 && text.startsWith(it, ignoreCase = true) && text[it.length] == ' ' }
        return if (command == null || title(text)) text else text.drop(command.length).trim()
    }
}

/** Opens the search page and starts listening: the remote's search key. */
object VoiceSearch {
    var wanted by mutableStateOf(false)

    private fun screen(context: Context) = intent().takeIf { it.resolveActivity(context.packageManager) != null }

    /** Only the TV app asks for the microphone. Phones have a voice key on their keyboard. */
    fun available(context: Context) = BuildConfig.TV_BUILD && (SpeechRecognizer.isRecognitionAvailable(context) || screen(context) != null)

    fun intent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
}

@Composable
fun VoiceButton(onText: (String) -> Unit) {
    val context = LocalContext.current
    if (!remember { VoiceSearch.available(context) }) return
    var listening by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val done: (String) -> Unit = { said -> scope.launch { onText(VoiceQuery.title(said)) } }
    var refused by remember { mutableStateOf(false) }
    val own = remember { SpeechRecognizer.isRecognitionAvailable(context) }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) listening = true else refused = true }
    val system = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val said = r.data?.takeIf { _ -> r.resultCode == Activity.RESULT_OK }?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!said.isNullOrBlank()) done(said)
    }
    val start = {
        when {
            !own -> runCatching { system.launch(VoiceSearch.intent()) }
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> listening = true
            else -> microphone.launch(Manifest.permission.RECORD_AUDIO)
        }
        Unit
    }
    LaunchedEffect(VoiceSearch.wanted) { if (VoiceSearch.wanted) { VoiceSearch.wanted = false; start() } }
    SfButton(null, start, icon = Icons.Filled.Mic, contentDescription = "Search by voice")
    if (listening) Listening({ listening = false }) { listening = false; done(it) }
    if (refused) SfDialog(tr("The microphone is off"), { refused = false }, actions = { SfButton("OK", { refused = false }) }) {
        Text(tr("Allow the microphone for StreamForge in the TV's settings, under Apps."), color = Palette.secondary, fontSize = 18.sp)
    }
}

@Composable
private fun Listening(onClose: () -> Unit, onText: (String) -> Unit) {
    val context = LocalContext.current
    var heard by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf<String?>(null) }
    var level by remember { mutableFloatStateOf(0f) }
    var turn by remember { mutableStateOf(0) }
    val again = remember { FocusRequester() }
    DisposableEffect(turn) {
        val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
        fun text(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) { level = (rmsdB / 10f).coerceIn(0f, 1f) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { level = 0f }
            override fun onPartialResults(partialResults: Bundle?) { text(partialResults).takeIf { it.isNotBlank() }?.let { heard = it } }
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onResults(results: Bundle?) { val t = text(results).ifBlank { heard }; if (t.isBlank()) failed = "Nothing was heard." else onText(t) }
            override fun onError(error: Int) {
                level = 0f
                failed = when (error) {
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> "Voice search needs the internet, and it didn't answer."
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Nothing was heard."
                    else -> "This TV's voice service didn't start. Press OK on the search field and use the keyboard's microphone."
                }
            }
        })
        runCatching { recognizer.startListening(VoiceSearch.intent()) }.onFailure { failed = "This TV's voice service didn't start. Press OK on the search field and use the keyboard's microphone." }
        onDispose { recognizer.destroy() }
    }
    SfDialog(tr(if (failed == null) "Say what you want to watch" else "Search by voice"), onClose, actions = {
        if (failed != null) SfButton("Try again", { failed = null; heard = ""; turn++ }, kind = ButtonKind.PRIMARY, focusRequester = again)
        SfButton("Cancel", onClose)
    }) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            val size by animateFloatAsState(1f + level * 0.5f, label = "voice")
            Box(Modifier.size(150.dp), contentAlignment = Alignment.Center) {
                if (failed == null) Box(Modifier.size(100.dp).scale(size).background(Palette.accent.copy(alpha = 0.3f), CircleShape))
                Box(Modifier.size(84.dp).background(if (failed == null) Palette.gradient else androidx.compose.ui.graphics.SolidColor(Palette.surfaceHigh), CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Mic, null, tint = Color.White, modifier = Modifier.size(40.dp))
                }
            }
            Text(failed?.let { tr(it) } ?: heard.ifBlank { tr("A title or a channel") }, fontSize = 22.sp, textAlign = TextAlign.Center,
                fontWeight = if (heard.isNotBlank() && failed == null) FontWeight.SemiBold else FontWeight.Normal,
                color = if (heard.isNotBlank() && failed == null) Color.White else Palette.secondary)
            Spacer(Modifier.height(16.dp))
        }
    }
}
