package com.m3ufinder.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class Channel(val name: String, val url: String, val group: String = "Public playlist")

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { M3UFinderApp() }
    }
}

private val http = OkHttpClient.Builder()
    .callTimeout(25, TimeUnit.SECONDS)
    .connectTimeout(12, TimeUnit.SECONDS)
    .readTimeout(20, TimeUnit.SECONDS)
    .build()

private suspend fun fetchText(url: String): String = withContext(Dispatchers.IO) {
    val req = Request.Builder().url(url).header("User-Agent", "M3U-Finder-Android/1.0").build()
    http.newCall(req).execute().use { response ->
        if (!response.isSuccessful) error("HTTP ${response.code}")
        response.body?.string() ?: error("Empty response")
    }
}

private fun parseM3u(text: String): List<Channel> {
    val lines = text.lineSequence().map { it.trim() }.toList()
    val out = mutableListOf<Channel>()
    var title = "Unknown channel"
    var group = "Public playlist"
    for (line in lines) {
        if (line.startsWith("#EXTINF", true)) {
            title = line.substringAfter(",", "Unknown channel").trim().ifBlank { "Unknown channel" }
            group = Regex("""group-title="([^"]*)"""").find(line)?.groupValues?.get(1) ?: "Public playlist"
        } else if (line.isNotBlank() && !line.startsWith("#") &&
            (line.startsWith("http://") || line.startsWith("https://"))) {
            out += Channel(title, line, group)
            title = "Unknown channel"
        }
    }
    return out
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun M3UFinderApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var channels by remember { mutableStateOf<List<Channel>>(emptyList()) }
    var status by remember { mutableStateOf("Ready / جاهز") }
    var busy by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Channel?>(null) }
    var customUrl by remember { mutableStateOf("") }
    var langArabic by remember { mutableStateOf(true) }
    var autoCheck by remember { mutableStateOf(false) }
    val player = remember { ExoPlayer.Builder(context).build() }

    fun loadPlaylist(url: String, label: String) {
        if (busy) return
        busy = true
        status = "Loading $label…"
        scope.launch {
            try {
                val parsed = parseM3u(fetchText(url))
                channels = (channels + parsed).distinctBy { it.url }
                status = "Loaded ${parsed.size} entries / تم تحميل ${parsed.size}"
            } catch (e: Exception) {
                status = "Failed: ${e.message ?: "network error"}"
            } finally { busy = false }
        }
    }

    fun testChannel(ch: Channel) {
        scope.launch {
            status = "Checking ${ch.name}…"
            try {
                val req = Request.Builder().url(ch.url).head().header("User-Agent", "M3U-Finder/1.0").build()
                val code = withContext(Dispatchers.IO) { http.newCall(req).execute().use { it.code } }
                status = "HTTP $code — ${if (code in 200..399) "server reachable; stream playback still needs verification" else "not reachable"}"
            } catch (e: Exception) { status = "Check failed: ${e.message}" }
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                status = "Playback error: ${error.errorCodeName} — ${error.message ?: "unsupported or unavailable stream"}"
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    val filtered = channels.filter { query.isBlank() || it.name.contains(query, true) || it.group.contains(query, true) }

    MaterialTheme(colorScheme = darkColorScheme()) {
        Scaffold(topBar = {
            TopAppBar(
                title = { Column { Text("M3U Finder", fontWeight = FontWeight.Bold); Text("Public playlists • عربي / English", style = MaterialTheme.typography.labelSmall) } },
                actions = { TextButton(onClick = { langArabic = !langArabic }) { Text(if (langArabic) "EN" else "عربي") } }
            )
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(if (langArabic) "ابحث عن قناة أو تصنيف" else "Search channel or category") },
                    leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy, onClick = {
                        // Public community playlist catalogue. This is a public source, not a guarantee of rights or uptime.
                        loadPlaylist("https://iptv-org.github.io/iptv/index.m3u", "iptv-org public index")
                    }, modifier = Modifier.weight(1f)) { Text(if (langArabic) "بحث بالمصادر العامة" else "Search public source") }
                    OutlinedButton(onClick = {
                        if (channels.isEmpty()) status = "Load a playlist first"
                        else {
                            val body = buildString {
                                appendLine("#EXTM3U")
                                channels.forEach { appendLine("""#EXTINF:-1 group-title="${it.group}",${it.name}"""); appendLine(it.url) }
                            }
                            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, body)
                            context.startActivity(Intent.createChooser(send, "Export M3U text"))
                        }
                    }) { Text("Export") }
                }
                OutlinedTextField(
                    value = customUrl, onValueChange = { customUrl = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Add public M3U / M3U8 URL") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    singleLine = true
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(enabled = !busy && customUrl.startsWith("https://"), onClick = { loadPlaylist(customUrl.trim(), "custom source") }) { Text("Load URL") }
                    FilterChip(selected = autoCheck, onClick = { autoCheck = !autoCheck }, label = { Text("Periodic check") })
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                Text("${filtered.size} channels", fontWeight = FontWeight.SemiBold)
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(filtered) { ch ->
                        Card {
                            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(ch.name, fontWeight = FontWeight.Bold)
                                Text(ch.group, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                                Text(ch.url, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = {
                                        selected = ch
                                        runCatching {
                                            val uri = Uri.parse(ch.url)
                                            require(uri.scheme == "http" || uri.scheme == "https") { "Invalid stream URL" }
                                            player.setMediaItem(MediaItem.fromUri(uri))
                                            player.prepare()
                                            player.play()
                                            status = "Opening ${ch.name}…"
                                        }.onFailure { error ->
                                            status = "Cannot play stream: ${error.message ?: "invalid URL"}"
                                        }
                                    }) { Icon(Icons.Default.PlayArrow, null); Text("Play") }
                                    OutlinedButton(onClick = { testChannel(ch) }) { Icon(Icons.Default.NetworkCheck, null); Text("Check") }
                                    IconButton(onClick = {
                                        val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, ch.url)
                                        context.startActivity(Intent.createChooser(share, "Share stream URL"))
                                    }) { Icon(Icons.Default.Share, null) }
                                }
                            }
                        }
                    }
                }
                if (selected != null) {
                    Text("Player: ${selected!!.name}", fontWeight = FontWeight.Bold)
                    AndroidView(
                        modifier = Modifier.fillMaxWidth().height(190.dp),
                        factory = { ctx -> PlayerView(ctx).apply { this.player = player; useController = true } },
                        update = { it.player = player }
                    )
                }
            }
        }
    }
}