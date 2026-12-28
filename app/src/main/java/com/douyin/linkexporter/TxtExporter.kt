package com.douyin.linkexporter

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ExportedFileInfo(
    val displayName: String,
    val count: Int,
    val locationLabel: String,
    val uri: Uri?
)

object TxtExporter {

    private const val SUBFOLDER = "DouyinLinks"

    /**
     * Builds the space-separated link string so links never merge together when copied on mobile.
     */
    fun formatPureLinks(links: List<String>): String {
        return links
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(separator = " ")
    }

    /**
     * Exports separate pure .txt files for video works and image (图文) works.
     * Skips any category that has 0 links.
     */
    fun exportClassified(
        context: Context,
        videoLinks: List<String>,
        imageLinks: List<String>
    ): List<ExportedFileInfo> {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val results = mutableListOf<ExportedFileInfo>()

        val cleanVideos = videoLinks.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanVideos.isNotEmpty()) {
            val fileName = "视频作品_$timestamp.txt"
            results.add(savePureTxt(context, fileName, cleanVideos))
        }

        val cleanImages = imageLinks.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanImages.isNotEmpty()) {
            val fileName = "图文作品_$timestamp.txt"
            results.add(savePureTxt(context, fileName, cleanImages))
        }

        return results
    }

    private fun savePureTxt(
        context: Context,
        fileName: String,
        links: List<String>
    ): ExportedFileInfo {
        val bytes = formatPureLinks(links).toByteArray(Charsets.UTF_8)

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$SUBFOLDER")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("无法创建下载文件：$fileName")

            resolver.openOutputStream(uri)?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: throw IllegalStateException("无法写入文件：$fileName")

            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)

            ExportedFileInfo(
                displayName = fileName,
                count = links.size,
                locationLabel = "Download/$SUBFOLDER/$fileName",
                uri = uri
            )
        } else {
            val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: context.filesDir
            val targetDir = File(baseDir, SUBFOLDER).apply { mkdirs() }
            val file = File(targetDir, fileName)
            file.writeBytes(bytes)
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            ExportedFileInfo(
                displayName = fileName,
                count = links.size,
                locationLabel = file.absolutePath,
                uri = uri
            )
        }
    }

    /**
     * Writes a pure .txt file into app cache for direct sharing via Intent.ACTION_SEND.
     */
    fun createShareFile(context: Context, fileName: String, links: List<String>): Uri {
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(exportDir, fileName)
        file.writeBytes(formatPureLinks(links).toByteArray(Charsets.UTF_8))
        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
    }
}
