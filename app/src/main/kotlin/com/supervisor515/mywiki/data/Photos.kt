package com.supervisor515.mywiki.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/** 글에 넣은 사진. 원본 그대로 앱 안에 복사해 두므로 사진첩에서 지워도 남는다. */
class Photos(private val folder: File, private val io: CoroutineDispatcher = Dispatchers.IO) {
    fun file(name: String) = File(folder, name)

    /** @return 저장한 파일 이름. 사진이 아니거나 읽지 못하면 null */
    suspend fun add(resolver: ContentResolver, uri: Uri): String? = withContext(io) {
        val name = "${UUID.randomUUID()}.img"
        val partial = file("$name.part")
        try {
            folder.mkdirs()
            val input = resolver.openInputStream(uri) ?: return@withContext null
            input.use { from ->
                FileOutputStream(partial).use { to ->
                    from.copyTo(to)
                    to.fd.sync()
                }
            }
            if (bounds(partial) == null || !partial.renameTo(file(name))) null else name
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } finally {
            partial.delete()
        }
    }

    /** 백업에 있던 사진을 같은 이름으로 되살린다. */
    fun save(name: String, input: InputStream) {
        folder.mkdirs()
        val partial = file("$name.part")
        try {
            FileOutputStream(partial).use { to ->
                input.copyTo(to)
                to.fd.sync()
            }
            if (!partial.renameTo(file(name))) throw IOException("rename")
        } finally {
            partial.delete()
        }
    }

    /** 가로가 [width]쯤 되게 줄여서 읽는다. */
    suspend fun load(name: String, width: Int): Bitmap? = withContext(io) {
        val file = file(name)
        val (fullWidth, _) = bounds(file) ?: return@withContext null
        var sample = 1
        while (fullWidth / (sample * 2) >= width) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return@withContext null
        val degrees = try {
            when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } catch (_: IOException) {
            0f
        }
        if (degrees == 0f) bitmap
        else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees) }, true)
    }

    private fun bounds(file: File): Pair<Int, Int>? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        return if (options.outWidth > 0) options.outWidth to options.outHeight else null
    }
}
