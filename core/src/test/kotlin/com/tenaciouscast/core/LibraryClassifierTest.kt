package com.tenaciouscast.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** All names are not real. Their forms come from real folders. */
class LibraryClassifierTest {
    private fun classify(kind: RootKind, vararg paths: String, corrections: Map<String, Correction> = emptyMap()) =
        LibraryClassifier.classify(kind, "Root", paths.map { LibraryFile(it, 1, 1) }, corrections)

    /** One line for each item, for example `Animation/Name (1999): 1x1 1x2 | 2x1`. */
    private fun LibraryItem.text(): String = listOfNotNull(category, title).joinToString("/") + (year?.let { " ($it)" } ?: "") + when (this) {
        is Series -> ": " + seasons.joinToString(" | ") { season ->
            season.episodes.joinToString(" ") { "${season.number}x${it.number}" + (if (it.lastNumber > it.number) "-${it.lastNumber}" else "") + if (it.isUncertain || season.isUncertain) "?" else "" }
        }
        is Movie -> if (videos.size > 1) " parts=${videos.size}" else ""
        is MovieCollection -> items.joinToString(", ", " [", "]") { it.text().substringAfter("/") }
    }

    private fun series(vararg paths: String, corrections: Map<String, Correction> = emptyMap()) =
        classify(RootKind.SERIES, *paths, corrections = corrections).items.map { it.text() }

    private fun movies(vararg paths: String, corrections: Map<String, Correction> = emptyMap()) =
        classify(RootKind.MOVIES, *paths, corrections = corrections).items.map { it.text() }

    private fun check(expected: List<String>, actual: List<String>) = assertEquals(expected.sorted().joinToString("\n"), actual.sorted().joinToString("\n"))

    @Test
    fun `the tree of the design has the expected classification`() {
        check(
            listOf("Animation/Series Name A: 1x1 1x2", "Live action/Series Name B: 0x1 | 1x1 | 2x1"),
            series(
                "Animation/Series Name A/Series Name A 01.mkv", "Animation/Series Name A/Series Name A 02.mkv",
                "Live action/Series Name B/Season 1/S01E01.mkv", "Live action/Series Name B/Season 2/S02E01.mkv",
                "Live action/Series Name B/Specials/S00E01.mkv",
            ),
        )
        check(
            listOf("Collection X [Collection X 1 (2001), Collection X 2 (2003)]", "Other movie (2004)", "Single movie (1999)"),
            movies(
                "Single movie (1999).mkv", "Other movie (2004)/Other movie.mp4",
                "Collection X/Collection X 2 (2003).mkv", "Collection X/Collection X 1 (2001).mkv",
            ),
        )
    }

    @Test
    fun `season folders have Italian and English names`() {
        val names = mapOf(
            "Season 02" to 2, "Stagione 2" to 2, "Serie 2" to 2, "S02" to 2, "s02" to 2, "Stag. 2" to 2, "Season 2 (2014)" to 2,
            "2a stagione" to 2, "Stagione 12" to 12, "Specials" to 0, "Speciali" to 0, "Extra" to 0,
            "Series" to null, "Serie" to null, "Series Name 2" to null, "S.W.A. 2" to null, "24" to null, "Saturn 3" to null,
        )
        names.forEach { (name, season) -> assertEquals(name, season, MediaNames.season(name)) }
    }

    @Test
    fun `episode numbers have many forms`() {
        val names = mapOf(
            "Name S01E02.mkv" to "1 2 2", "name.s01e02.hdtv.x264-GRP.mp4" to "1 2 2", "Name - 1x02 - Title.avi" to "1 2 2",
            "1x02 - Name - Title_x264.mp4" to "1 2 2", "Name S01E01-E02 - Title.mp4" to "1 1 2", "Name 1x01-02 - Title.avi" to "1 1 2",
            "Name.S02E03-1080p.mkv" to "2 3 3", "Name 3x04 1920x1080 x265.mkv" to "3 4 4", "Name (07) S01E05 (1,35' 720p) 1972.mkv" to "1 5 5",
            "Ep_07.mkv" to "null 7 7", "Episodio 12.mkv" to "null 12 12", "Episode 3 - Title.mkv" to "null 3 3", "Name E04.mkv" to "null 4 4",
            "Name (1988) - 05 - Title!.avi" to "null 5 5", "Name 07 [1080p x265].mkv" to "null 7 7", "03 - Title.mkv" to "null 3 3",
            "Name-1999-S09 1080p WEBRip 10bit EAC3 5 1 x265-GRP.mkv" to null, "Name 1080p.mkv" to null, "Name.x264.mkv" to null,
            "Name 2049.mkv" to null, "Name 5.1.mkv" to null,
        )
        names.forEach { (name, value) -> assertEquals(name, value, MediaNames.episode(name, "Name")?.run { "$season $first $last" }) }
        // A number in the series name is not an episode number.
        assertEquals(8, MediaNames.episode("Station 7 (1993) 08.mkv", "Station 7 (1993)")!!.first)
        assertEquals("The long night", MediaNames.episodeTitle(MediaNames.episode("N.1x02.The.long.night.ITA.ENG.WEBRip.x264-G.mkv", "N")!!.rest))
        assertEquals("The girl", MediaNames.episodeTitle(" The girl [Mkv - 1080p H264 - Ita].mp4"))
        assertEquals("The race", MediaNames.episodeTitle(" - Long Name - The race", "Long Name"))
        assertNull(MediaNames.episodeTitle(MediaNames.episode("N.S01E02.720p.mkv", "N")!!.rest))
    }

    @Test
    fun `titles have no tags, and the year is separate`() {
        val names = mapOf(
            "Some Movie (1999).mkv" to "Some Movie|1999", "Some Movie [1994].avi" to "Some Movie|1994",
            "Some.Movie.2014.720p.BluRay.x264.GRP.mp4" to "Some Movie|2014", "Some Movie 1999 BRRip 720p x264.mp4" to "Some Movie|1999",
            "Some Movie (2013).ita.eng.sub.GRP.avi" to "Some Movie|2013", "1972 - Some Movie (Кино).avi" to "Some Movie (Кино)|1972",
            "Runner 2049.mkv" to "Runner 2049|null", "Runner 2049 (2017).mkv" to "Runner 2049|2017", "2001 Some Odyssey.mkv" to "2001 Some Odyssey|null",
            "Some Movie 1.11 - You (Not) There (2007).mkv" to "Some Movie 1.11 - You (Not) There|2007",
            "Some Movie (1998) 720p BRRiP x264 AAC [GRP](x).mp4" to "Some Movie|1998", "Some_Movie_DVDRip.avi" to "Some Movie|null",
            "Some Movie.mkv" to "Some Movie|null", "Mr. Some Movie.mkv" to "Mr. Some Movie|null",
            "Some.Movie.1984.720p.BluRayx264.GRP.mp4" to "Some Movie|1984",
        )
        names.forEach { (name, value) -> assertEquals(name, value, MediaNames.title(name).run { "$title|$year" }) }
    }

    @Test
    fun `one loose video does not change a category into a series`() = check(
        listOf("Live Action/A Special", "Live Action/Show: 1x1 1x2").map { if (it.endsWith("Special")) "$it: 1x1" else it },
        series("Live Action/A Special .mkv", "Live Action/Show/Show.1x01.mkv", "Live Action/Show/Show.1x02.mkv"),
    )

    @Test
    fun `the season folder is stronger than the name`() = check(
        // The pilot S00E01 is in the folder of season 1. It plays first. The loose files have their season in the name.
        listOf("Show: 1x1 1x1 1x2 | 2x1 | 3x1 3x2"),
        series(
            "Show/Stagione 01/Show (02) S01E01.mkv", "Show/Stagione 01/Show (01) S00E01.mkv", "Show/Stagione 01/Show (03) S01E02.mkv",
            "Show/Stagione 02/Show (04) S02E01.mkv", "Show/Show (05) S03E01.mkv", "Show/Show (06) S03E02.mkv",
        ),
    )

    @Test
    fun `loose videos next to season folders are specials`() = check(
        listOf("Show: 0x1? 0x2? | 1x1"),
        series("Show/Show - The film_x264.mp4", "Show/Show - The return_x264.mp4", "Show/S01/1x01 - Show.mp4"),
    )

    @Test
    fun `one folder can have more than one season`() = check(
        listOf("Show: 0x1 | 1x1 | 2x1 2x2"),
        series("Show/0x01 - Film.avi", "Show/2x02 - B.avi", "Show/1x01 - A.avi", "Show/2x01 - A.avi"),
    )

    @Test
    fun `an episode without a number gets the first free number`() = check(
        listOf("Show: 9x1? 9x2 9x3"),
        series("Show/S09/Show-1999-S09 1080p WEBRip x265-G.mkv", "Show/S09/Show.S09E02.A.mkv", "Show/S09/Show.S09E03.B.mkv"),
    )

    @Test
    fun `natural order applies to names without numbers and to numbers without zeros`() {
        check(listOf("Show: 1x1? 1x2?"), series("Show/Beta.mkv", "Show/Alpha.mkv"))
        check(listOf("Show: 1x1 1x2 1x10"), series("Show/Show 10.mkv", "Show/Show 2.mkv", "Show/Show 1.mkv"))
        assertEquals(listOf("a1", "a02", "A10", "b"), listOf("b", "A10", "a02", "a1").sortedWith(NaturalOrder))
    }

    @Test
    fun `two versions of an episode are one episode`() {
        val library = classify(
            RootKind.SERIES, "Show/Show.S01E01.1080p.H265.mkv", "Show/Show.1x01.x264.mkv", "Show/Show.1x02.x264.mkv", "Show/Show.S01E02.H265.mkv",
        )
        check(listOf("Show: 1x1 1x2"), library.items.map { it.text() })
        assertEquals(listOf("Show/Show.1x01.x264.mkv", "Show/Show.1x02.x264.mkv"), library.queueFrom("Show/Show.1x01.x264.mkv")!!.map { it.file.path })
        // The user selected the other version.
        assertEquals(
            listOf("Show/Show.S01E01.1080p.H265.mkv", "Show/Show.1x02.x264.mkv"),
            library.queueFrom("Show/Show.S01E01.1080p.H265.mkv")!!.map { it.file.path },
        )
        val progress = mapOf("Show/Show.S01E01.1080p.H265.mkv" to Progress(0, null, true, 5, 1))
        assertEquals(1, WatchSummary.of(library.items[0].videos, progress::get).watched)
        assertEquals("Show/Show.1x02.x264.mkv", nextVideo(library.items[0].videos, progress::get)!!.path)
    }

    @Test
    fun `a folder for each episode is not a season`() = check(
        listOf("Show: 1x1 1x2"),
        series("Show/Season 1/Show.S01E01.720p/a.S01E01.mkv", "Show/Season 1/Show.S01E02.720p/a.S01E02.mkv"),
    )

    @Test
    fun `a folder with no season name is the next season`() = check(
        listOf("Show: 1x1 | 2x1? 2x2?"),
        series("Show/Season 1/01.mkv", "Show/Final part/01.mkv", "Show/Final part/02.mkv"),
    )

    @Test
    fun `samples, trailers, extras and hidden files are not in the library`() {
        check(
            listOf("Show: 1x1"),
            series("Show/Show 01.mkv", "Show/sample/Show 01.mkv", "Show/Show sample.mkv", "Show/.Show 02.mkv", "Show/Featurettes/a.mkv", "Show/a.srt"),
        )
        check(listOf("Trailer Town: 1x1"), series("Trailer Town/Trailer Town S01E01.mkv"))
        check(listOf("Movie"), movies("Movie/Movie.mkv", "Movie/Movie-trailer.mkv", "Movie/Extras/Making of.mkv"))
    }

    @Test
    fun `the selected root can be one series`() {
        check(listOf("Root: 1x1 | 2x1"), series("Season 1/S01E01.mkv", "Season 2/S02E01.mkv"))
        check(listOf("Root: 1x1 1x2"), series("Show 1x01.mkv", "Show 1x02.mkv"))
    }

    @Test
    fun `categories of movies are not collections`() = check(
        listOf(
            "Animazione/Alpha", "Animazione/Beta Saga [Beta Saga 1 (2001), Beta Saga 2 (2004)]", "Documentari/Gamma", "Documentari/Sigma",
            "Mixed/Delta (2014)", "Mixed/Epsilon [Epsilon 1, Epsilon 2]", "Mixed/Omega", "Zeta",
        ),
        movies(
            "Zeta.mkv", "Animazione/Alpha.mkv", "Animazione/Beta Saga/Beta Saga 1 (2001).mkv", "Animazione/Beta Saga/Beta Saga 2 (2004).mkv",
            "Documentari/Sigma.avi", "Documentari/Gamma.avi",
            "Mixed/Omega.mkv", "Mixed/Delta/Delta.2014.720p.BluRay.mp4", "Mixed/Epsilon/Epsilon 1.mkv", "Mixed/Epsilon/Epsilon 2.mkv",
        ),
    )

    @Test
    fun `parts are one movie only if there is no other video`() {
        check(listOf("Long Movie parts=2", "Short"), movies("Long Movie CD2.avi", "Long Movie CD1.avi", "Short.avi"))
        check(listOf("Long Movie (1999) parts=2"), movies("Long Movie (1999)/Long Movie Parte 1.avi", "Long Movie (1999)/Long Movie Parte 2.avi"))
        check(
            listOf("Saga [Saga 1, Saga 2 Part 1, Saga 2 Part 2]"),
            movies("Saga/Saga 1.mkv", "Saga/Saga 2 Part 1.mkv", "Saga/Saga 2 Part 2.mkv"),
        )
        check(listOf("Epic Part 1", "Epic Part 2"), movies("Epic Part 1.mkv", "Epic Part 2.mkv"))
    }

    @Test
    fun `corrections change a folder and its content`() {
        val paths = arrayOf("Arc/One/01.mkv", "Arc/Two/01.mkv", "Junk/a.mkv", "Show/Season 1/01.mkv", "Show/Odd/01.mkv")
        check(listOf("Arc/One: 1x1", "Arc/Two: 1x1", "Junk: 1x1?", "Show: 1x1 | 2x1?"), series(*paths))
        check(
            listOf("Arc: 1x1? | 2x1?", "Show: 1x1 | 5x1"),
            series(
                *paths,
                corrections = mapOf(
                    "Arc" to Correction(FolderKind.SERIES), "Junk" to Correction(FolderKind.IGNORE),
                    "Show/Odd" to Correction(FolderKind.SEASON, 5), "Show" to Correction(FolderKind.AUTO),
                ),
            ),
        )
        val films = arrayOf("Group/A.mkv", "Group/B.mkv", "Animation/C.mkv", "Animation/D.mkv")
        check(
            listOf("Animation [C, D]", "Group parts=2"),
            movies(*films, corrections = mapOf("Group" to Correction(FolderKind.MOVIE), "Animation" to Correction(FolderKind.COLLECTION))),
        )
        check(
            listOf("Animation/C", "Animation/D", "Group/A", "Group/B"),
            movies(*films, corrections = mapOf("Group" to Correction(FolderKind.CATEGORY))),
        )
    }

    private val show = classify(
        RootKind.SERIES, "Show/S01/1x01.mkv", "Show/S01/1x02 - Two.mkv", "Show/S02/2x01.mkv", "Show/Specials/0x01.mkv", "Show/Specials/0x02.mkv",
    )

    @Test
    fun `the queue continues in the next season and does not include specials`() {
        assertEquals(listOf("Show · S01E02 · Two", "Show · S02E01"), show.queueFrom("Show/S01/1x02 - Two.mkv")!!.map { it.label })
        assertEquals(listOf("Show/Specials/0x02.mkv"), show.queueFrom("Show/Specials/0x02.mkv")!!.map { it.file.path })
        assertNull(show.queueFrom("Other.mkv"))
    }

    @Test
    fun `the queue of movies contains only the collection or the parts`() {
        val library = classify(RootKind.MOVIES, "A.mkv", "B.mkv", "Saga/S 1.mkv", "Saga/S 2.mkv", "Long CD1.avi", "Long CD2.avi")
        assertEquals(listOf("A"), library.queueFrom("A.mkv")!!.map { it.label })
        assertEquals(listOf("S 1", "S 2"), library.queueFrom("Saga/S 1.mkv")!!.map { it.label })
        assertEquals(listOf("Long (1/2)", "Long (2/2)"), library.queueFrom("Long CD1.avi")!!.map { it.label })
    }

    @Test
    fun `the status comes from the videos`() {
        val videos = List(10) { LibraryFile("$it", 1, 1) }
        fun progress(vararg values: Pair<Int, Progress>) = values.associate { "${it.first}" to it.second }.let { map -> { path: String -> map[path] } }
        fun watched(time: Long) = Progress(0, null, true, time, 1)
        fun started(time: Long) = Progress(60_000, null, false, time, 1)
        assertEquals(WatchStatus.NOT_STARTED, WatchSummary.of(videos, progress()).status)
        val three = progress(0 to watched(5), 1 to watched(6), 2 to watched(7))
        assertEquals(WatchSummary(3, 0, 10, 7), WatchSummary.of(videos, three))
        assertEquals(WatchStatus.IN_PROGRESS, WatchSummary.of(videos, three).status)
        assertEquals("3", nextVideo(videos, three)!!.path)
        assertEquals("2", nextVideo(videos, progress(0 to watched(5), 2 to started(7)))!!.path)
        // The last watched episode is the last one of the list. Then the first open episode is next.
        assertEquals("0", nextVideo(videos, progress(9 to watched(5)))!!.path)
        assertEquals("0", nextVideo(videos, progress())!!.path)
        val all = { _: String -> watched(1) }
        assertEquals(WatchStatus.WATCHED, WatchSummary.of(videos, all).status)
        assertNull(nextVideo(videos, all))
        // "Not watched" has position 0.
        assertEquals(WatchStatus.NOT_STARTED, WatchSummary.of(videos, progress(0 to Progress(0, null, false, 9, 1))).status)
        assertEquals(0, WatchSummary.of(videos, progress(0 to Progress(0, null, false, 9, 1))).lastWatchedMs)
    }

    @Test
    fun `specials do not count for the status`() {
        val item = show.items.single() as Series
        assertEquals(3, item.videos.size)
        assertFalse(item.isUncertain)
        val onlySpecials = classify(RootKind.SERIES, "Show/Specials/0x01.mkv").items.single()
        assertEquals(1, onlySpecials.videos.size)
        assertTrue(show.categories.isEmpty())
    }

    /** Android stops the app for a bracket with no escape. The Java program on the PC accepts it. */
    @Test
    fun `Android accepts the patterns`() {
        val patterns = listOf(MediaNames, NaturalOrder).flatMap { owner ->
            owner.javaClass.declaredFields.filter { it.type == Regex::class.java }.map {
                it.isAccessible = true
                (it.get(owner) as Regex).pattern
            }
        }
        assertTrue(patterns.size > 10)
        val valid = Regex("""\\[pP]\{\w+\}|\\.|\[\^?(?:\\[pP]\{\w+\}|\\.|[^\]\[\\])+\]|\{\d+(?:,\d*)?\}""")
        assertEquals(emptyList<String>(), patterns.filter { pattern -> valid.replace(pattern, "").any { it in "[]{}" } })
    }
}
