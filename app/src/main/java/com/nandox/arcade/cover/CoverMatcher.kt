package com.nandox.arcade.cover

import java.text.Normalizer
import org.json.JSONObject

/**
 * Lógica pura (sem Android) para achar a capa de um jogo pelo nome: limpa o nome do arquivo e
 * escolhe, entre os nomes de capas conhecidos, o que tem mais palavras em comum.
 */
object CoverMatcher {
    private val marks = Regex("\\p{M}+")
    private val tags = Regex("\\(.*?\\)|\\[.*?]|\\{.*?}")
    private val stopWords = setOf("the", "a", "an", "of", "and", "in", "to")
    private val noise = setOf("rom", "usa", "eur", "jpn", "ntsc", "pal", "v1", "v2", "z64", "n64", "v64")
    const val MIN_SCORE = 0.55

    /** "Zelda_-_Ocarina.of.Time (U) [!].z64" -> "Zelda - Ocarina of Time". */
    fun cleanTitle(raw: String): String {
        var s = raw.trim()
        val ext = s.substringAfterLast('.', "")
        if (ext.length in 2..4 && ext.all { it.isLetterOrDigit() } && s.contains('.')) s = s.substringBeforeLast('.')
        s = s.replace(tags, " ")
        s = s.replace('_', ' ').replace(Regex("(?<=\\p{L})\\.(?=\\p{L})"), " ")
        s = s.replace(Regex("(?<=[a-z])(?=[A-Z])"), " ")
        return s.replace(Regex("\\s+"), " ").trim()
    }

    fun tokens(s: String): List<String> =
        Normalizer.normalize(s, Normalizer.Form.NFD)
            .replace(marks, "")
            .lowercase()
            .split(Regex("[^a-z0-9]+"))
            .filter { it.isNotEmpty() && it !in stopWords }

    private fun baseName(file: String): String = file.removeSuffix(".png").substringBefore(" (").trim()

    private fun regionBonus(name: String): Double {
        val lower = name.lowercase()
        var bonus = 0.0
        if ("(usa" in lower || "(world" in lower) bonus += 0.04 else if ("(europe" in lower) bonus += 0.02
        for (bad in listOf("beta", "proto", "demo", "debug", "sample", "gamecube", "hack", "unl", "redux", "pirate", "kiosk")) {
            if ("($bad" in lower || ", $bad" in lower || " $bad)" in lower) bonus -= 0.1
        }
        if (Regex("\\(rev ").containsMatchIn(lower)) bonus -= 0.005
        return bonus
    }

    /** Nota de 0 a ~1 de quanto [candidate] (nome de arquivo da capa) combina com [query]. */
    fun score(query: String, candidate: String): Double {
        val q = tokens(cleanTitle(query)).filter { it !in noise }.toSet()
        val c = tokens(baseName(candidate)).toSet()
        if (q.isEmpty() || c.isEmpty()) return 0.0
        val inter = q.intersect(c).size
        if (inter == 0) return 0.0
        var dice = 2.0 * inter / (q.size + c.size)
        if (q.all { it in c }) dice = minOf(1.0, dice + 0.15)
        // números diferentes (Mario Kart 64 x Mario Kart 8) não podem casar
        val qNums = q.filter { it.all(Char::isDigit) }.toSet()
        val cNums = c.filter { it.all(Char::isDigit) }.toSet()
        if (qNums.isNotEmpty() && cNums.isNotEmpty() && qNums.intersect(cNums).isEmpty()) dice -= 0.4
        return dice + regionBonus(candidate)
    }

    /** Melhor nome de capa para [query], ou null se nada passa de [MIN_SCORE]. */
    fun best(query: String, candidates: List<String>): String? {
        var bestName: String? = null
        var bestScore = MIN_SCORE
        for (c in candidates) {
            val sc = score(query, c)
            if (sc > bestScore || (sc == bestScore && bestName != null && c.length < bestName.length)) {
                bestName = c
                bestScore = sc
            }
        }
        return bestName
    }

    /** Lê a resposta da API de árvore do GitHub e devolve só os nomes .png. */
    fun parseTree(json: String): List<String> {
        val tree = JSONObject(json).optJSONArray("tree") ?: return emptyList()
        return List(tree.length()) { tree.getJSONObject(it).optString("path") }.filter { it.endsWith(".png") }
    }

    /** Nome do repositório de capas da Libretro para uma plataforma do app. */
    fun repoFor(platformId: String): String? = when (platformId) {
        "nes" -> "Nintendo_-_Nintendo_Entertainment_System"
        "snes" -> "Nintendo_-_Super_Nintendo_Entertainment_System"
        "gb" -> "Nintendo_-_Game_Boy"
        "gbc" -> "Nintendo_-_Game_Boy_Color"
        "gba" -> "Nintendo_-_Game_Boy_Advance"
        "genesis" -> "Sega_-_Mega_Drive_-_Genesis"
        "n64" -> "Nintendo_-_Nintendo_64"
        "nds" -> "Nintendo_-_Nintendo_DS"
        "3ds" -> "Nintendo_-_Nintendo_3DS"
        "gamecube" -> "Nintendo_-_GameCube"
        "wii" -> "Nintendo_-_Wii"
        "ps1" -> "Sony_-_PlayStation"
        "ps2" -> "Sony_-_PlayStation_2"
        "psp" -> "Sony_-_PlayStation_Portable"
        "dreamcast" -> "Sega_-_Dreamcast"
        else -> null
    }
}

/** Título gravado dentro da própria ROM (cabeçalho), quando a plataforma tem um. */
object RomHeader {
    private fun ascii(b: ByteArray, from: Int, len: Int): String? {
        if (from < 0 || from + len > b.size) return null
        val text = buildString {
            for (i in from until from + len) {
                val c = b[i].toInt() and 0xFF
                if (c == 0) break
                append(if (c in 32..126) c.toChar() else ' ')
            }
        }.replace(Regex("\\s+"), " ").trim()
        return text.takeIf { t -> t.count { it.isLetter() } >= 3 }
    }

    /** N64: normaliza z64 (big endian), v64 (pares trocados) e n64 (palavras little endian). */
    private fun n64BigEndian(b: ByteArray): ByteArray {
        if (b.size < 4) return b
        val out = b.copyOf()
        val first = b[0].toInt() and 0xFF
        when (first) {
            0x37 -> for (i in 0 until out.size - 1 step 2) { out[i] = b[i + 1]; out[i + 1] = b[i] }
            0x40 -> for (i in 0 until out.size - 3 step 4) {
                out[i] = b[i + 3]; out[i + 1] = b[i + 2]; out[i + 2] = b[i + 1]; out[i + 3] = b[i]
            }
        }
        return out
    }

    private fun snes(b: ByteArray): String? {
        val copier = if (b.size % 1024 == 512) 512 else 0
        for (base in intArrayOf(0x7FC0, 0xFFC0)) {
            val o = copier + base
            if (o + 0x20 > b.size) continue
            val checksum = (b[o + 0x1E].toInt() and 0xFF) or ((b[o + 0x1F].toInt() and 0xFF) shl 8)
            val complement = (b[o + 0x1C].toInt() and 0xFF) or ((b[o + 0x1D].toInt() and 0xFF) shl 8)
            if (checksum xor complement == 0xFFFF) return ascii(b, o, 21)
        }
        return null
    }

    /** Quantos bytes do início do arquivo [title] precisa para a plataforma. */
    fun bytesNeeded(platformId: String): Int = when (platformId) {
        "snes" -> 0x10200 + 0x40
        "genesis" -> 0x200
        "n64", "gba", "gb", "gbc", "nds" -> 0x200
        else -> 0
    }

    fun title(platformId: String, head: ByteArray): String? = when (platformId) {
        "n64" -> ascii(n64BigEndian(head), 0x20, 20)
        "gba" -> ascii(head, 0xA0, 12)
        "gb", "gbc" -> ascii(head, 0x134, 15)
        "nds" -> ascii(head, 0x00, 12)
        "genesis" -> ascii(head, 0x150, 48) ?: ascii(head, 0x120, 48)
        "snes" -> snes(head)
        else -> null
    }
}
