package com.devoid.keysync.ui

import android.app.Activity
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.devoid.keysync.R
import com.devoid.keysync.data.local.ReplayStore
import com.devoid.keysync.model.ReplayEntryMeta
import com.devoid.keysync.service.ReplayCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 录制回放库。
 *
 * 列表来自 [ReplayStore]（filesDir/replays），点「回放」先加载完整轨迹，
 * 再交给 [ReplayCoordinator] 按原始时间轴重新注入游戏。倒计时用于留出切回游戏的时间。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReplayLibraryScreen(onNavigateBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val store = remember { ReplayStore(File(context.filesDir, "replays")) }
    var entries by remember { mutableStateOf<List<ReplayEntryMeta>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var pendingDelete by remember { mutableStateOf<ReplayEntryMeta?>(null) }
    val replayState by ReplayCoordinator.state.collectAsState()
    val prefs = remember { context.getSharedPreferences("replay_settings", Context.MODE_PRIVATE) }
    var countdownSeconds by remember { mutableIntStateOf(prefs.getInt(KEY_COUNTDOWN, 3)) }

    suspend fun refresh() {
        loading = true
        entries = store.list()
        loading = false
    }

    LaunchedEffect(Unit) { refresh() }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.replay_library_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.replay_back),
                        )
                    }
                },
                actions = {
                    TextButton(onClick = { scope.launch { refresh() } }) {
                        Text(stringResource(R.string.replay_refresh))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
        ) {
            Text(
                text = stringResource(R.string.replay_library_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.replay_countdown_label),
                    style = MaterialTheme.typography.labelLarge,
                )
                Spacer(Modifier.width(12.dp))
                listOf(0, 3, 5, 10).forEach { seconds ->
                    FilterChip(
                        selected = countdownSeconds == seconds,
                        onClick = {
                            countdownSeconds = seconds
                            prefs.edit().putInt(KEY_COUNTDOWN, seconds).apply()
                        },
                        label = {
                            Text(
                                if (seconds == 0) stringResource(R.string.replay_countdown_immediate)
                                else stringResource(R.string.replay_countdown_seconds, seconds)
                            )
                        },
                        modifier = Modifier.padding(end = 6.dp),
                    )
                }
            }

            if (replayState.phase != ReplayCoordinator.Phase.IDLE) {
                Card(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (replayState.phase == ReplayCoordinator.Phase.COUNTDOWN) {
                                stringResource(
                                    R.string.replay_countdown_seconds,
                                    ((replayState.countdownLeftMs + 999L) / 1000L).toInt(),
                                )
                            } else {
                                "${stringResource(R.string.replay_play)} " +
                                    "${formatDuration(replayState.progressMs)} / " +
                                    formatDuration(replayState.durationMs)
                            },
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        TextButton(onClick = { ReplayCoordinator.stop() }) {
                            Text(stringResource(R.string.replay_stop))
                        }
                    }
                }
            }

            when {
                loading -> Text(
                    text = "…",
                    modifier = Modifier.padding(24.dp),
                )
                entries.isEmpty() -> Text(
                    text = stringResource(R.string.replay_empty_list),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp),
                )
                else -> LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(entries, key = { it.id }) { meta ->
                        ReplayEntryCard(
                            meta = meta,
                            playing = replayState.entryName == meta.name &&
                                replayState.phase != ReplayCoordinator.Phase.IDLE,
                            onPlay = {
                                scope.launch {
                                    if (!ReplayCoordinator.isAvailable) {
                                        snackbar.showSnackbar(context.getString(R.string.replay_unavailable))
                                        return@launch
                                    }
                                    val entry = withContext(Dispatchers.IO) { store.load(meta.id) }
                                    if (entry == null) {
                                        snackbar.showSnackbar("录制文件已丢失")
                                        refresh()
                                        return@launch
                                    }
                                    val error = ReplayCoordinator.start(entry, countdownSeconds * 1000L)
                                    if (error != null) {
                                        snackbar.showSnackbar(error)
                                    } else {
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.replay_started_toast, countdownSeconds),
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                        // 回到上一个应用（通常是游戏），倒计时期间刚好切过去。
                                        (context as? Activity)?.moveTaskToBack(true)
                                    }
                                }
                            },
                            onDelete = { pendingDelete = meta },
                        )
                    }
                }
            }
        }
    }

    pendingDelete?.let { meta ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.replay_delete_title)) },
            text = { Text(stringResource(R.string.replay_delete_message, meta.name)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    scope.launch {
                        store.delete(meta.id)
                        refresh()
                    }
                }) { Text(stringResource(R.string.replay_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.replay_cancel))
                }
            },
        )
    }
}

@Composable
private fun ReplayEntryCard(
    meta: ReplayEntryMeta,
    playing: Boolean,
    onPlay: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = meta.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(
                        R.string.replay_item_meta,
                        formatDuration(meta.durationMs),
                        meta.pointerCount,
                        meta.keyCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = formatDate(meta.createdAt) +
                        if (meta.presetName.isNotBlank()) " · ${meta.presetName}" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onPlay, enabled = !playing) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = stringResource(R.string.replay_play))
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.replay_delete))
            }
        }
    }
}

private fun formatDuration(ms: Long): String {
    val total = (ms / 1000L).coerceAtLeast(0L)
    return "%d:%02d".format(total / 60L, total % 60L)
}

private fun formatDate(timestamp: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(timestamp))

private const val KEY_COUNTDOWN = "countdown_seconds"
