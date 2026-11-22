package com.nandox.arcade.cover

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.nandox.arcade.data.GameEntity
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Procura a capa de um jogo na internet (acervo público libretro-thumbnails, no GitHub) pelo nome
 * do arquivo e, se preciso, pelo título gravado na ROM. A capa é guardada em cache no aparelho:
 * depois da primeira vez o jogo abre sem rede.
 */
object CoverRepository {
    private const val INDEX_TTL_MS = 14L * 24 * 60 * 60 * 1000
    private const val MISS_TTL_MS = 3L * 24 * 60 * 60 * 1000
    private const val MAX_IMAGE_BYTES = 3 * 1024 * 1024
    private const val MAX_SIDE = 1024
    private const val OVERALL_TIMEOUT_MS = 25_000L

    private val lock = Mutex()

    /** Sobe a cada capa nova salva, para a interface se atualizar. */
    var version by mutableIntStateOf(0)
        private set

    private fun dir(context: Context) = File(context.cacheDir, "covers").apply { mkdirs() }

    private fun keyOf(game: GameEntity): String =
        game.platformId + "-" + Integer.toHexString((game.title + "|" + game.uri).hashCode())

    /** Capa já baixada (sem rede), ou null. */
    fun cached(context: Context, game: GameEntity): File? =
        File(dir(context), keyOf(game) + ".jpg").takeIf { it.isFile && it.length() > 0 }

    private sealed interface Outcome {
        class Found(val file: File) : Outcome
        data object NotFound : Outcome
        data object Offline : Outcome
    }

    /** Procura (e baixa, se faltar) a capa. Devolve o arquivo, ou null se não achou ou sem internet. */
    suspend fun fetch(context: Context, game: GameEntity): File? = withContext(Dispatchers.IO) {
        cached(context, game)?.let { return@withContext it }
        val repo = CoverMatcher.repoFor(game.platformId) ?: return@withContext null
        val miss = File(dir(context), keyOf(game) + ".miss")
        if (miss.isFile && System.currentTimeMillis() - miss.lastModified() < MISS_TTL_MS) return@withContext null

        val outcome = withTimeoutOrNull(OVERALL_TIMEOUT_MS) {
            lock.withLock { cached(context, game)?.let { Outcome.Found(it) } ?: search(context, game, repo) }
        } ?: Outcome.Offline
        when (outcome) {
            is Outcome.Found -> {
                version++
                outcome.file
            }
            Outcome.NotFound -> {
                runCatching { miss.writeText("x") }
                null
            }
            Outcome.Offline -> null // sem rede: tenta de novo na próxima vez, sem marcar como "não existe"
        }
    }

    private fun search(context: Context, game: GameEntity, repo: String): Outcome = try {
        val names = loadIndex(context, repo)
        var match = CoverMatcher.best(game.title, names)
        if (match == null) {
            val header = readHeaderTitle(context, game)
            if (header != null) match = CoverMatcher.best(header, names)
        }
        val bytes = match?.let { download(rawUrl(repo, it)) }
        val bmp = bytes?.let { decode(it) }
        if (bmp == null) {
            Outcome.NotFound
        } else {
            val out = File(dir(context), keyOf(game) + ".jpg")
            val tmp = File(dir(context), keyOf(game) + ".tmp")
            tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            bmp.recycle()
            if (tmp.renameTo(out)) Outcome.Found(out) else Outcome.NotFound
        }
    } catch (e: IOException) {
        Outcome.Offline
    }

    private fun rawUrl(repo: String, name: String): String {
        val enc = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        return "https://raw.githubusercontent.com/libretro-thumbnails/$repo/master/Named_Boxarts/$enc"
    }

    private fun loadIndex(context: Context, repo: String): List<String> {
        val file = File(dir(context), "index-$repo.txt")
        val fresh = file.isFile && System.currentTimeMillis() - file.lastModified() < INDEX_TTL_MS
        if (fresh) return file.readLines().filter { it.isNotBlank() }
        val body = download("https://api.github.com/repos/libretro-thumbnails/$repo/git/trees/master:Named_Boxarts", 4_000_000)
        if (body == null) {
            return if (file.isFile) file.readLines().filter { it.isNotBlank() } else throw IOException("índice indisponível")
        }
        val names = CoverMatcher.parseTree(String(body, Charsets.UTF_8))
        if (names.isNotEmpty()) file.writeText(names.joinToString("\n"))
        return names
    }

    private fun download(url: String, limit: Int = MAX_IMAGE_BYTES): ByteArray? {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 10_000
            conn.setRequestProperty("User-Agent", "NandoxArcade")
            conn.setRequestProperty("Accept", "*/*")
            val code = conn.responseCode
            if (code == 404) return null
            if (code !in 200..299) throw IOException("HTTP $code")
            conn.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > limit) throw IOException("resposta grande demais")
                }
                return out.toByteArray()
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun readHeaderTitle(context: Context, game: GameEntity): String? {
        val need = RomHeader.bytesNeeded(game.platformId)
        if (need == 0) return null
        return runCatching {
            context.contentResolver.openInputStream(Uri.parse(game.uri))?.use { input ->
                val buf = ByteArray(need)
                var read = 0
                while (read < need) {
                    val n = input.read(buf, read, need - read)
                    if (n < 0) break
                    read += n
                }
                RomHeader.title(game.platformId, buf.copyOf(read))
            }
        }.getOrNull()
    }
}
