package br.dg.editorvideo

import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Size
import androidx.core.content.FileProvider
import java.io.File

/** Um vídeo produzido pelo editor (álbum EditorDG). */
data class Exported(
    val uri: Uri,
    val name: String,
    val durMs: Long,
    val bytes: Long,
    val dateMs: Long,
    val path: String? = null, // só Android 8/9 (arquivo do app)
)

object Library {
    const val ALBUM = "EditorDG"

    fun legacyDir(ctx: Context): File =
        ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: File(ctx.filesDir, "Movies").also { it.mkdirs() }

    fun uriForFile(ctx: Context, f: File): Uri =
        FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)

    /** Vídeos exportados, do mais novo ao mais antigo. Roda fora da thread principal. */
    fun list(ctx: Context): List<Exported> {
        val out = mutableListOf<Exported>()
        if (Build.VERSION.SDK_INT >= 29) {
            val col = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            val proj = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DURATION,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.DATE_ADDED,
            )
            // Sem permissão de leitura, o Android só mostra ao app os vídeos que ele mesmo criou.
            val sel = "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?"
            val args = arrayOf(Environment.DIRECTORY_MOVIES + "/" + ALBUM + "%")
            try {
                ctx.contentResolver.query(col, proj, sel, args, MediaStore.Video.Media.DATE_ADDED + " DESC")?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        out += Exported(
                            ContentUris.withAppendedId(col, id),
                            c.getString(1) ?: "vídeo",
                            c.getLong(2),
                            c.getLong(3),
                            c.getLong(4) * 1000L,
                        )
                    }
                }
            } catch (e: Exception) {
                // lista vazia
            }
        } else {
            legacyDir(ctx).listFiles { f -> f.isFile && f.name.endsWith(".mp4") }
                ?.sortedByDescending { it.lastModified() }
                ?.forEach { f ->
                    out += Exported(uriForFile(ctx, f), f.name, durationOf(f), f.length(), f.lastModified(), f.absolutePath)
                }
        }
        return out
    }

    private fun durationOf(f: File): Long {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(f.absolutePath)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
            0L
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }

    fun thumbnail(ctx: Context, v: Exported): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 29) {
            ctx.contentResolver.loadThumbnail(v.uri, Size(320, 180), null)
        } else {
            v.path?.let { ThumbnailUtils.createVideoThumbnail(it, MediaStore.Images.Thumbnails.MINI_KIND) }
        }
    } catch (e: Exception) {
        null
    }

    /** Abre o vídeo no player/galeria do aparelho. Retorna falso se nenhum app abrir. */
    fun open(ctx: Context, uri: Uri): Boolean {
        val i = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return start(ctx, Intent.createChooser(i, "Abrir vídeo com").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun share(ctx: Context, uri: Uri): Boolean {
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return start(ctx, Intent.createChooser(i, "Compartilhar vídeo").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /**
     * Tenta abrir a pasta Filmes/EditorDG no gerenciador de arquivos do sistema.
     * Nem todo aparelho aceita abrir uma pasta direto; nesse caso retorna falso.
     */
    fun openFolder(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        val doc = DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents",
            "primary:" + Environment.DIRECTORY_MOVIES + "/" + ALBUM,
        )
        val i = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(doc, DocumentsContract.Document.MIME_TYPE_DIR)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return start(ctx, i)
    }

    private fun start(ctx: Context, i: Intent): Boolean = try {
        ctx.startActivity(i)
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }
}
