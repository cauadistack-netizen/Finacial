package com.aurora.cam.processing

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Grava fotos/vídeos/DNG na galeria (DCIM/AuroraCam) via MediaStore. */
object MediaSaver {
    const val FOLDER = "DCIM/AuroraCam"

    fun newName(prefix: String, suffix: String = ""): String =
        prefix + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date()) + suffix

    fun createImage(cr: ContentResolver, displayName: String, mime: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, FOLDER)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val coll = if (Build.VERSION.SDK_INT >= 29)
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        return cr.insert(coll, values)
    }

    fun createVideo(cr: ContentResolver, displayName: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, FOLDER)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        return cr.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
    }

    fun publish(cr: ContentResolver, uri: Uri) {
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        cr.update(uri, values, null, null)
    }

    /** Substitui o conteúdo de um item já publicado (ex.: anexar o vídeo da Live). */
    fun overwrite(cr: ContentResolver, uri: Uri, bytes: ByteArray, newName: String?) {
        cr.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
        if (newName != null) try {
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, newName) }, null, null)
        } catch (_: Exception) {}
    }

    fun discard(cr: ContentResolver, uri: Uri) {
        try { cr.delete(uri, null, null) } catch (_: Exception) {}
    }

    inline fun write(cr: ContentResolver, uri: Uri, block: (OutputStream) -> Unit) {
        cr.openOutputStream(uri)!!.use { block(it) }
    }
}
