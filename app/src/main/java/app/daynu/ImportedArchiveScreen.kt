package app.daynu

import android.graphics.BitmapFactory
import java.time.LocalDate
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.unit.dp
import app.daynu.data.ImportedArchives
import app.daynu.data.PersonalSpace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ImportedArchiveScreen(owner: PersonalSpace, close: () -> Unit, message: (String) -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { ImportedArchives(context) }
    val scope = rememberCoroutineScope()
    val errorMessage = stringResource(R.string.import_failed)
    var archives by remember { mutableStateOf(emptyList<String>()) }
    var preview by remember { mutableStateOf<ImportedArchives.Preview?>(null) }
    var opened by remember { mutableStateOf<Pair<String, ImportedArchives.Content>?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun work(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                message(errorMessage)
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(store, owner) { archives = store.list(owner) }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) work { preview = store.prepare(uri, owner) }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val id = opened?.first
        if (uri != null && id != null) work { store.export(owner, id, uri) }
    }

    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(enabled = !busy && preview == null, onClick = {
            if (opened != null) opened = null else close()
        }) { Text(stringResource(R.string.backup_cancel)) }
        SectionTitle(stringResource(R.string.imported_archives))
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        val selected = opened
        if (selected == null) {
            Text(stringResource(R.string.import_description))
            OutlinedButton(enabled = !busy, onClick = {
                choose.launch(arrayOf("application/zip", "application/octet-stream"))
            }) { Text(stringResource(R.string.import_choose)) }
            LazyColumn {
                items(archives, key = { it }) { id ->
                    TextButton(enabled = !busy, onClick = { work { opened = id to store.open(owner, id) } }) {
                        Text(stringResource(R.string.import_entry, id.take(8)))
                    }
                }
            }
        } else {
            val (id, content) = selected
            OutlinedButton(enabled = !busy, onClick = { export.launch("Daynu-archive-${id.take(8)}.zip") }) {
                Text(stringResource(R.string.export_archive))
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    Text(stringResource(R.string.import_counts, content.days.size,
                        content.goals.size + content.periods.size, content.photos.size))
                    content.profile?.let { Text(it.name); Text(it.bio) }
                    Text(pluralStringResource(R.plurals.streak_days, content.savedStreak.days, content.savedStreak.days))
                }
                items(content.days) { day ->
                    Text(localizedDate(context, LocalDate.parse(day.date)))
                    if (day.note.isNotBlank()) Text(day.note, color = Muted)
                }
                items(content.goals) { goal -> Text("${localizedDate(context, LocalDate.parse(goal.day))} · ${goal.title}") }
                items(content.periods) { period -> Text("${localizedDate(context, LocalDate.parse(period.start))} · ${period.title} · ${period.value}/${period.target}") }
                items(content.photos, key = { "photo:${it.id}" }) { photo ->
                    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, id, photo.id) {
                        value = withContext(Dispatchers.IO) {
                            val file = store.photo(owner, id, photo.id) ?: return@withContext null
                            BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = 4 })
                                ?.asImageBitmap()
                        }
                    }
                    bitmap?.let { Image(it, stringResource(R.string.import_photo), Modifier.heightIn(max = 260.dp)) }
                    content.highlights.firstOrNull { it.photoId == photo.id }?.let {
                        Text(stringResource(R.string.import_highlight, it.month))
                    }
                    if (photo.note.isNotBlank()) Text(photo.note)
                }
            }
        }
    }

    preview?.let { item ->
        fun discard() = work { store.discard(item); preview = null }
        AlertDialog(
            onDismissRequest = { discard() },
            title = { Text(stringResource(R.string.import_confirm_title)) },
            text = {
                Column {
                    Text(stringResource(if (owner == PersonalSpace.Local) R.string.local_space else R.string.active_account))
                    Text(stringResource(R.string.import_counts, item.content.days.size,
                        item.content.goals.size + item.content.periods.size, item.content.photos.size))
                }
            },
            confirmButton = { TextButton(enabled = !busy, onClick = { work {
                store.confirm(item)
                preview = null
                archives = store.list(owner)
            } }) { Text(stringResource(R.string.import_confirm)) } },
            dismissButton = { TextButton(enabled = !busy, onClick = { discard() }) { Text(stringResource(R.string.backup_cancel)) } },
        )
    }
}
