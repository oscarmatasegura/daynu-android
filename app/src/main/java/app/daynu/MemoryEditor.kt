package app.daynu

import androidx.compose.ui.res.stringResource
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private fun captureUri(context: Context, file: File): Uri =
    FileProvider.getUriForFile(context, context.packageName + ".capture", file)

@Composable
fun MemoryEditor(title: String, detail: String?, savePhoto: suspend (Uri, String) -> Unit,
    run: RunAction, close: () -> Unit, saved: () -> Unit, initialNote: String = "", replacing: Boolean = false) {
    val context = LocalContext.current
    var note by rememberSaveable { mutableStateOf(initialNote) }
    var image by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingCapture by rememberSaveable { mutableStateOf<String?>(null) }
    var capturePath by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            capturePath?.let { File(it).delete() }
            capturePath = null
            image = uri.toString()
        }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val path = pendingCapture
        pendingCapture = null
        if (success && path != null) {
            capturePath?.let { File(it).delete() }
            capturePath = path
            image = captureUri(context, File(path)).toString()
        } else {
            path?.let { File(it).delete() }
        }
    }
    fun dismiss() {
        if (busy) return
        pendingCapture?.let { File(it).delete() }
        capturePath?.let { File(it).delete() }
        close()
    }
    val preview by produceState<ImageBitmap?>(null, image) {
        value = withContext(Dispatchers.IO) {
            val uri = image?.let(Uri::parse) ?: return@withContext null
            runCatching {
                val resolver = context.contentResolver
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (maxOf(bounds.outHeight, bounds.outWidth) / sample > 640) sample *= 2
                resolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
                }?.asImageBitmap()
            }.getOrNull()
        }
    }
    AlertDialog(onDismissRequest = ::dismiss, title = { Text(if (replacing) stringResource(R.string.memory_replace_action) else stringResource(R.string.memory_save)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, color = Lavender)
            if (replacing) Text(stringResource(R.string.memory_keep_until_save), color = Muted)
            detail?.let { Text(it, color = Muted) }
            preview?.let { Image(it, stringResource(R.string.memory_selected), Modifier.fillMaxWidth().heightIn(max = 160.dp), contentScale = ContentScale.Fit) }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(enabled = !busy, onClick = {
                    run {
                        pendingCapture?.let { File(it).delete() }
                        val dir = File(context.cacheDir, "captures").apply { mkdirs() }
                        val file = File.createTempFile("camera-", ".jpg", dir)
                        pendingCapture = file.path
                        try { camera.launch(captureUri(context, file)) }
                        catch (e: android.content.ActivityNotFoundException) {
                            file.delete()
                            pendingCapture = null
                            error(context.getString(R.string.memory_no_camera))
                        }
                    }
                }) { Text(stringResource(R.string.memory_camera)) }
                OutlinedButton(enabled = !busy, onClick = {
                    pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }) { Text(stringResource(R.string.memory_gallery)) }
            }
            if (image != null) OutlinedTextField(note, { note = it.take(2000) }, label = { Text(stringResource(R.string.memory_optional_note)) },
                enabled = !busy, maxLines = 4, modifier = Modifier.fillMaxWidth())
        }
    }, confirmButton = {
        TextButton(enabled = image != null && !busy, onClick = {
            val uri = image?.let(Uri::parse) ?: return@TextButton
            busy = true
            run {
                try {
                    withContext(Dispatchers.IO) { savePhoto(uri, note) }
                    capturePath?.let { File(it).delete() }
                    close()
                    saved()
                } finally {
                    busy = false
                }
            }
        }) { Text(if (busy) stringResource(R.string.memory_saving) else stringResource(R.string.common_save)) }
    }, dismissButton = { TextButton(enabled = !busy, onClick = ::dismiss) { Text(stringResource(R.string.not_now)) } })
}
