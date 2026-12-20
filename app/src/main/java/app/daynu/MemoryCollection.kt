package app.daynu

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.daynu.data.Photo
import java.time.LocalDate

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MemoryCollection(
    title: String, detail: String, photos: List<Photo>, date: (Photo) -> String?,
    close: () -> Unit, add: (() -> Unit)? = null, remove: ((Photo) -> Unit)? = null,
    editNote: ((Photo, String) -> Unit)? = null, replace: ((Photo) -> Unit)? = null,
    today: String? = null
) {
    var viewing by rememberSaveable { mutableStateOf<String?>(null) }
    var action by rememberSaveable { mutableStateOf<String?>(null) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    val ordered = remember(photos, today, detail) {
        photos.sortedWith(compareByDescending<Photo> { date(it) }.thenByDescending { it.savedAt }.thenBy { it.id })
    }
    val scroll = rememberLazyListState()
    LaunchedEffect(ordered.firstOrNull()?.id) { if (ordered.isNotEmpty()) scroll.scrollToItem(0) }
    val current = photos.find { it.id == viewing }
    val editing = photos.find { it.id == editingId }
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(detail, color = Lavender)
            Text(pluralStringResource(R.plurals.memory_count, photos.size, photos.size), color = Muted)
            if (today != null && photos.any { it.memoryDay == today }) Text(stringResource(R.string.memory_saved_today), color = Gold)
            LazyColumn(Modifier.heightIn(max = 390.dp), state = scroll, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                items(ordered, key = { it.id }) { photo ->
                    val replacesToday = today != null && photo.memoryDay == today
                    StoryImage(photo, Modifier.fillMaxWidth().aspectRatio(1.6f), stringResource(R.string.memory_expand)) { viewing = photo.id }
                    Text(date(photo)?.let { localizedDate(androidx.compose.ui.platform.LocalContext.current, LocalDate.parse(it)) } ?: stringResource(R.string.memory_unrecorded_date),
                        color = Lavender, modifier = Modifier.padding(top = 6.dp))
                    if (photo.note.isNotBlank()) Text(photo.note)
                    if (editNote != null || replace != null || remove != null) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (editNote != null) TextButton(onClick = { editingId = photo.id; action = "note" }) { Text(stringResource(R.string.memory_edit_note)) }
                            if (replacesToday && replace != null)
                                TextButton(onClick = { editingId = photo.id; action = "replace" }) { Text(stringResource(R.string.memory_replace)) }
                            if (remove != null) TextButton(onClick = { editingId = photo.id; action = "delete" }) {
                                Text(stringResource(R.string.memory_remove), color = Muted)
                            }
                        }
                    }
                }
            }
        }
    }, confirmButton = {
        if (add != null) TextButton(onClick = add) { Text(stringResource(R.string.memory_save)) }
        else TextButton(onClick = close) { Text(stringResource(R.string.common_close)) }
    }, dismissButton = { if (add != null) TextButton(onClick = close) { Text(stringResource(R.string.common_close)) } })
    current?.let { PhotoViewer(it, stringResource(R.string.memory_title), { viewing = null }) }
    if (editing != null) key(editing.id, action) {
        if (action == "note") {
            var note by rememberSaveable { mutableStateOf(editing.note) }
            AlertDialog(onDismissRequest = { editingId = null }, title = { Text(stringResource(R.string.memory_edit_note)) },
                text = { OutlinedTextField(note, { note = it.take(2000) }, label = { Text(stringResource(R.string.common_note)) }) },
                confirmButton = { TextButton(onClick = {
                    editNote?.invoke(editing, note); editingId = null
                }) { Text(stringResource(R.string.common_save)) } },
                dismissButton = { TextButton(onClick = { editingId = null }) { Text(stringResource(R.string.common_back)) } })
        } else {
            val replacing = action == "replace"
            AlertDialog(onDismissRequest = { editingId = null },
                title = { Text(if (replacing) stringResource(R.string.memory_replace_today) else stringResource(R.string.memory_confirm_delete)) },
                text = { if (replacing) Text(stringResource(R.string.memory_keep_previous)) },
                confirmButton = { TextButton(onClick = {
                    editingId = null
                    if (replacing) replace?.invoke(editing) else remove?.invoke(editing)
                }) { Text(if (replacing) stringResource(R.string.memory_choose_new) else stringResource(R.string.common_delete)) } },
                dismissButton = { TextButton(onClick = { editingId = null }) { Text(stringResource(R.string.common_back)) } })
        }
    }
}
