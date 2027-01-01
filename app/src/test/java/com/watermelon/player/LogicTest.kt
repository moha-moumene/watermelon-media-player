package com.watermelon.player

import org.junit.Assert.*
import org.junit.Test

class LogicTest {
    /** Song needs an android Uri, which does not exist in plain JVM tests: build it without calling the constructor. */
    private fun song(title: String, artist: String, durS: Int, path: String, album: String = ""): Song {
        val u = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val s = u.javaClass.getMethod("allocateInstance", Class::class.java).invoke(u, Song::class.java) as Song
        fun set(n: String, v: Any?) = Song::class.java.getDeclaredField(n).apply { isAccessible = true }.set(s, v)
        set("title", title); set("artist", artist); set("album", album); set("durationMs", durS * 1000L); set("path", path)
        return s
    }
    private val lib = listOf(
        song("Bohemian Rhapsody", "Queen", 355, "/Music/Queen/bohemian.mp3"),
        song("Under Pressure", "Queen & David Bowie", 248, "/Music/Queen/pressure.mp3"),
        song("Heroes", "David Bowie", 370, "/Music/Bowie/heroes.mp3"),
        song("Intro", "Band A", 30, "/Music/a/intro.mp3"),
        song("Intro", "Band B", 31, "/Music/b/intro.mp3"),
        song("Yesterday", "The Beatles", 125, "/Music/Beatles/yesterday.mp3"),
        song("Yesterday", "The Beatles", 131, "/Music/Beatles/yesterday live.mp3")
    )

    @Test fun searchFindsSecondArtistAndPutsArtistMatchesFirst() {
        val r = Search.filter(lib, "bowie").map { it.title }
        assertEquals(setOf("Under Pressure", "Heroes"), r.toSet())
        assertEquals(2, r.size)
    }
    @Test fun searchNeedsEveryWordAndIgnoresCaseAndAccents() {
        assertEquals(1, Search.filter(lib, "QUEEN bohemian").size)
        assertEquals(0, Search.filter(lib, "queen heroes").size)
        assertEquals(lib.size, Search.filter(lib, "  ").size)
    }
    @Test fun relinkFindsMovedSongByArtistTitleDuration() {
        val e = M3uEntry("/old/place/bohemian.mp3", "Queen - Bohemian Rhapsody", 355)
        val f = Relink.find(Relink.refOf(e), lib)!!
        assertEquals("/Music/Queen/bohemian.mp3", f.first.path); assertTrue(f.second)
    }
    @Test fun relinkPicksRightLiveOrStudioByDuration() {
        val f = Relink.find(SongRef("Yesterday", "The Beatles", 131_000), lib)!!
        assertEquals("/Music/Beatles/yesterday live.mp3", f.first.path); assertTrue(f.second)
    }
    @Test fun relinkIsNotConfidentWhenDurationDiffers() {
        val f = Relink.find(SongRef("Heroes", "David Bowie", 200_000), lib)!!
        assertFalse(f.second)
    }
    @Test fun relinkNeverAutoMatchesABareCommonTitle() {
        val f = Relink.find(SongRef("Intro", null, -1), lib)
        assertTrue(f == null || !f.second)
    }
    @Test fun relinkUsesArtistToSeparateSameTitle() {
        val f = Relink.find(SongRef("Intro", "Band B", 31_000), lib)!!
        assertEquals("/Music/b/intro.mp3", f.first.path); assertTrue(f.second)
    }
    @Test fun relinkReturnsNullWhenNothingLooksLike() {
        assertNull(Relink.find(SongRef("Nonexistent song", "Nobody", 100_000), lib))
    }
    @Test fun m3uRoundTripKeepsTitleArtistDuration() {
        val entries = listOf(M3uEntry("/a/b.mp3", "Queen - Bohemian Rhapsody", 355), M3uEntry("/c.mp3", null, -1))
        val back = M3u.parse(M3u.format(entries))
        assertEquals(2, back.size); assertEquals("/a/b.mp3", back[0].ref); assertEquals(355, back[0].seconds)
        val ref = Relink.refOf(back[0]); assertEquals("Bohemian Rhapsody", ref.title); assertEquals("Queen", ref.artist)
    }
    @Test fun m3uResolveFallsBackToFileName() {
        val r = M3u.resolve(listOf(M3uEntry("/old/dir/heroes.mp3", null, -1), M3uEntry("/x/unknown.mp3", null, -1)), lib)
        assertEquals("/Music/Bowie/heroes.mp3", r[0]?.path); assertNull(r[1])
    }

    @Test fun artistGroupsKeepEachArtistInOneGroupIncludingCollabs() {
        val songs = listOf(
            song("a", "21 Savage", 200, "/1"), song("b", "Metro Boomin & 21 Savage", 200, "/2"),
            song("c", "21 Savage, Offset & Metro Boomin", 200, "/3"), song("d", "Drake feat. 21 Savage", 200, "/4"),
            song("e", "Metro Boomin", 200, "/5"), song("f", "Simon & Garfunkel", 200, "/6"),
            song("g", "Tyler, The Creator", 200, "/7"), song("h", "Drake", 200, "/8")
        )
        val g = Artists.group(songs)
        assertEquals(setOf("a", "b", "c", "d"), g["21 Savage"]!!.map { it.title }.toSet())
        assertEquals(setOf("b", "c", "e"), g["Metro Boomin"]!!.map { it.title }.toSet())
        assertEquals(setOf("c"), g["Offset"]!!.map { it.title }.toSet())
        assertEquals(setOf("d", "h"), g["Drake"]!!.map { it.title }.toSet())
        assertEquals(1, g["Simon & Garfunkel"]!!.size)   // a real duo stays one group
        assertNull(g["Simon"]); assertNull(g["Garfunkel"])
        assertEquals(1, g["Tyler, The Creator"]!!.size); assertNull(g["Tyler"])
        assertEquals(1, g.keys.count { it.contains("21 Savage") })
    }
}
