package com.saavndl.app.download

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.saavndl.app.data.FileNames
import com.saavndl.app.data.Song
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Saves files into Music/SaavnDL. Android 10+ uses MediaStore (no storage permission needed);
 * Android 8 and 9 (many car head units) use the classic storage permission and plain files.
 */
@Suppress("DEPRECATION")
object MediaSaver {
    const val ROOT = "Music/SaavnDL"

    private val legacy: Boolean get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    fun relPath(sub: String): String =
        ROOT + (if (sub.isBlank()) "" else "/" + FileNames.clean(sub)) + "/"

    // ------------------------------------------------------------------ legacy (Android 8 / 9) helpers
    private fun legacyDir(type: String, sub: String): File =
        File(Environment.getExternalStoragePublicDirectory(type), "SaavnDL" + (if (sub.isBlank()) "" else "/" + FileNames.clean(sub)))

    private fun requireLegacyWrite(ctx: Context) {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            throw IOException("Allow the Storage permission for SaavnDL (Android Settings → Apps → SaavnDL → Permissions), then try again.")
        }
    }

    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val base = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "")
        var i = 1
        while (f.exists()) {
            f = File(dir, "$base ($i)" + if (ext.isNotEmpty()) ".$ext" else "")
            i++
        }
        return f
    }

    private fun legacyDownload(ctx: Context, name: String, bytes: ByteArray) {
        requireLegacyWrite(ctx)
        val dir = legacyDir(Environment.DIRECTORY_DOWNLOADS, "")
        dir.mkdirs()
        uniqueFile(dir, name).writeBytes(bytes)
    }

    // ------------------------------------------------------------------ audio
    fun exists(ctx: Context, name: String, sub: String): Boolean {
        if (legacy) return File(legacyDir(Environment.DIRECTORY_MUSIC, sub), name).exists()
        val c = ctx.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Audio.Media._ID),
            "${MediaStore.Audio.Media.DISPLAY_NAME}=? AND ${MediaStore.Audio.Media.RELATIVE_PATH}=?",
            arrayOf(name, relPath(sub)), null
        )
        return c?.use { it.count > 0 } ?: false
    }

    fun saveAudio(ctx: Context, src: File, name: String, mime: String, sub: String, m: Meta): Uri {
        if (legacy) return saveAudioLegacy(ctx, src, name, mime, sub, m)
        val r = ctx.contentResolver
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relPath(sub))
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            put(MediaStore.Audio.Media.TITLE, m.title)
            put(MediaStore.Audio.Media.ARTIST, m.artist)
            put(MediaStore.Audio.Media.ALBUM, m.album)
        }
        val uri = r.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v)
            ?: throw IOException("Could not create file in Music/SaavnDL")
        try {
            r.openOutputStream(uri)!!.use { o -> src.inputStream().use { it.copyTo(o) } }
            r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            r.delete(uri, null, null)
            throw e
        }
        return uri
    }

    private fun saveAudioLegacy(ctx: Context, src: File, name: String, mime: String, sub: String, m: Meta): Uri {
        requireLegacyWrite(ctx)
        val dir = legacyDir(Environment.DIRECTORY_MUSIC, sub)
        dir.mkdirs()
        if (!dir.isDirectory) throw IOException("Could not create the folder ${dir.absolutePath}")
        val f = uniqueFile(dir, name)
        src.copyTo(f, overwrite = true)
        val v = ContentValues().apply {
            put(MediaStore.Audio.Media.DATA, f.absolutePath)
            put(MediaStore.Audio.Media.DISPLAY_NAME, f.name)
            put(MediaStore.Audio.Media.MIME_TYPE, mime)
            put(MediaStore.Audio.Media.TITLE, m.title)
            put(MediaStore.Audio.Media.ARTIST, m.artist)
            put(MediaStore.Audio.Media.ALBUM, m.album)
            put(MediaStore.Audio.Media.SIZE, f.length())
            put(MediaStore.Audio.Media.IS_MUSIC, 1)
        }
        return ctx.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v)
            ?: throw IOException("Could not add the file to the music library")
    }

    // ------------------------------------------------------------------ cover, csv, backup
    fun saveCover(ctx: Context, bytes: ByteArray, name: String, sub: String) {
        if (legacy) {
            try {
                requireLegacyWrite(ctx)
                val dir = legacyDir(Environment.DIRECTORY_PICTURES, "")
                dir.mkdirs()
                val f = uniqueFile(dir, name)
                f.writeBytes(bytes)
                MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), null, null)
            } catch (e: Exception) { }
            return
        }
        val r = ctx.contentResolver
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/SaavnDL/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = r.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v) ?: return
        try {
            r.openOutputStream(uri)?.use { it.write(bytes) }
            r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            r.delete(uri, null, null)
        }
    }

    fun saveToDownloads(ctx: Context, name: String, mime: String, bytes: ByteArray) {
        if (legacy) { legacyDownload(ctx, name, bytes); return }
        val r = ctx.contentResolver
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/SaavnDL/")
        }
        val uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw IOException("Cannot create $name")
        r.openOutputStream(uri)?.use { it.write(bytes) }
    }

    /** Exports a song list as CSV into Download/SaavnDL. Returns the file name. */
    fun exportCsv(ctx: Context, songs: List<Song>): String {
        val name = "saavn-export-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".csv"
        fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
        val sb = StringBuilder("Title,Artists,Album,Year,Duration,Language,Id,Url\n")
        songs.forEach {
            sb.append(listOf(it.name, it.artists, it.album, it.year, it.duration.toString(), it.language, it.id, it.url)
                .joinToString(",") { x -> q(x) }).append('\n')
        }
        saveToDownloads(ctx, name, "text/csv", ("\uFEFF" + sb).toByteArray(Charsets.UTF_8))
        return name
    }
}
