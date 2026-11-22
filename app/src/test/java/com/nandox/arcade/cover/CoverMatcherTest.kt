package com.nandox.arcade.cover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverMatcherTest {
    private val n64 = listOf(
        "Legend of Zelda, The - Majora's Mask (USA).png",
        "Legend of Zelda, The - Ocarina of Time (Europe) (En,Fr,De).png",
        "Legend of Zelda, The - Ocarina of Time (USA) (Beta).png",
        "Legend of Zelda, The - Ocarina of Time (USA) (Rev 1).png",
        "Legend of Zelda, The - Ocarina of Time (USA).png",
        "Legend of Zelda, The - Ocarina of Time - Master Quest (USA) (GameCube).png",
        "Super Mario 64 (USA).png",
        "Mario Kart 64 (USA).png",
    )

    @Test
    fun cleanTitleDropsExtensionTagsAndSeparators() {
        assertEquals("Zelda - Ocarina of Time", CoverMatcher.cleanTitle("Zelda_-_Ocarina.of.Time (U) [!].z64"))
        assertEquals("Super Mario 64", CoverMatcher.cleanTitle("Super Mario 64 (USA)"))
    }

    @Test
    fun looseNameFindsTheRightBoxArt() {
        assertEquals(
            "Legend of Zelda, The - Ocarina of Time (USA).png",
            CoverMatcher.best("Zelda Ocarina of Time 64", n64),
        )
    }

    @Test
    fun sequelsDoNotMatchEachOther() {
        assertEquals("Mario Kart 64 (USA).png", CoverMatcher.best("Mario Kart 64", n64))
        assertEquals("Super Mario 64 (USA).png", CoverMatcher.best("super_mario_64.z64", n64))
    }

    @Test
    fun unrelatedNameFindsNothing() {
        assertNull(CoverMatcher.best("Jogo Inexistente Xyz", n64))
    }

    @Test
    fun parseTreeKeepsOnlyPngNames() {
        val json = """{"tree":[{"path":"A (USA).png"},{"path":"readme.txt"},{"path":"B.png"}]}"""
        assertEquals(listOf("A (USA).png", "B.png"), CoverMatcher.parseTree(json))
    }

    @Test
    fun everyPlatformWithCoversHasARepo() {
        for (p in listOf("nes", "snes", "gb", "gbc", "gba", "genesis", "n64", "nds", "ps1", "ps2", "psp", "dreamcast")) {
            assertTrue(p, CoverMatcher.repoFor(p) != null)
        }
        assertNull(CoverMatcher.repoFor("desconhecida"))
    }

    @Test
    fun readsN64TitleInAnyByteOrder() {
        val big = ByteArray(0x40)
        big[0] = 0x80.toByte(); big[1] = 0x37; big[2] = 0x12; big[3] = 0x40
        "THE LEGEND OF ZELDA".forEachIndexed { i, c -> big[0x20 + i] = c.code.toByte() }
        assertEquals("THE LEGEND OF ZELDA", RomHeader.title("n64", big))

        val swapped = big.copyOf()
        for (i in 0 until swapped.size - 1 step 2) { swapped[i] = big[i + 1]; swapped[i + 1] = big[i] }
        assertEquals("THE LEGEND OF ZELDA", RomHeader.title("n64", swapped))
    }

    @Test
    fun readsGbaTitle() {
        val rom = ByteArray(0x200)
        "ZELDAMINISH".forEachIndexed { i, c -> rom[0xA0 + i] = c.code.toByte() }
        assertEquals("ZELDAMINISH", RomHeader.title("gba", rom))
    }
}
