package com.gabrieli2806.iphoneutilities.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Where what comes from the iPhone is left, and the copies on the way. */
class Storage(private val context: Context) {
    private val root = File(context.cacheDir, "transfers")

    init { root.deleteRecursively() }

    fun temporary() = File(root, UUID.randomUUID().toString().take(8)).apply { mkdirs() }

    fun stamped(name: String, extension: String) = "$name ${SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.ROOT).format(Date())}.$extension"

    suspend fun copyIn(uri: Uri, folder: File, name: String): File = withContext(Dispatchers.IO) {
        val file = File(folder, name.replace(Regex("""[/\\]"""), "_").ifBlank { "file" })
        (context.contentResolver.openInputStream(uri) ?: throw IOException("The file could not be read.")).use { from -> file.outputStream().use(from::copyTo) }
        file
    }

    suspend fun toDownloads(file: File) = keep(file, Environment.DIRECTORY_DOWNLOADS) { MediaStore.Downloads.EXTERNAL_CONTENT_URI }
    suspend fun toMovies(file: File) = keep(file, Environment.DIRECTORY_MOVIES) { MediaStore.Video.Media.EXTERNAL_CONTENT_URI }
    suspend fun toPictures(file: File) = keep(file, Environment.DIRECTORY_PICTURES) { MediaStore.Images.Media.EXTERNAL_CONTENT_URI }

    /** Leaves it in a public folder, or before Android 10, which asks for a permission for that, in the app's own. */
    private suspend fun keep(file: File, folder: String, collection: () -> Uri): String = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 29) {
            val target = File(context.getExternalFilesDir(folder), file.name)
            file.copyTo(target, overwrite = true)
            return@withContext target.path
        }
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/iPhone Utilities")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection(), values) ?: throw IOException("Android did not make the file.")
        try {
            (resolver.openOutputStream(uri) ?: throw IOException("Android did not open the file.")).use { to -> file.inputStream().use { it.copyTo(to) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        "$folder/iPhone Utilities/${file.name}"
    }
}
