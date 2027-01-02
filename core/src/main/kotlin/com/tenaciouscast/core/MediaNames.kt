package com.tenaciouscast.core

/** [season] is null if the name has no season. [last] is different from [first] for a file with two episodes. */
data class EpisodeNumber(val season: Int?, val first: Int, val last: Int, val rest: String)

data class MediaTitle(val title: String, val year: Int?)

/** `Episode 2` comes before `Episode 10`. Upper case and lower case are the same. */
object NaturalOrder : Comparator<String> {
    private val parts = Regex("\\d+|\\D+")

    override fun compare(a: String, b: String): Int {
        val left = parts.findAll(a.lowercase()).map { it.value }.iterator()
        val right = parts.findAll(b.lowercase()).map { it.value }.iterator()
        while (left.hasNext() && right.hasNext()) {
            val x = left.next()
            val y = right.next()
            val result = if (x[0].isDigit() && y[0].isDigit()) {
                val m = x.trimStart('0')
                val n = y.trimStart('0')
                if (m.length != n.length) m.length - n.length else m.compareTo(n)
            } else {
                x.compareTo(y)
            }
            if (result != 0) return result
        }
        return when {
            left.hasNext() -> 1
            right.hasNext() -> -1
            else -> a.compareTo(b)
        }
    }
}

/** Reads titles, years and numbers from Italian and English names. */
object MediaNames {
    private val seasonFolder = Regex(
        "^(?:season|stagione|serie|series|stag\\.?|s)[ ._-]*(\\d{1,2})(?!\\d).*$|^(\\d{1,2})[ªa°]?[ ._-]+stagione$",
        RegexOption.IGNORE_CASE,
    )
    private val specials = setOf("special", "specials", "speciale", "speciali", "extra")
    private val ignored = setOf("sample", "samples", "trailer", "trailers", "featurettes", "extras", "contenuti speciali")
    private val extraWord = Regex("(?<![a-z0-9])(?:sample|trailer)(?![a-z0-9])", RegexOption.IGNORE_CASE)
    private val categories = setOf(
        "animation", "animazione", "anime", "cartoons", "cartoni", "cartoni animati", "live action", "documentaries",
        "documentary", "documentari", "documentario", "movies", "film", "kids", "bambini", "classics", "classici",
        "action", "azione", "comedy", "commedia", "commedie", "drama", "drammatici", "horror", "thriller", "sci-fi",
        "fantascienza", "fantasy", "western",
    )

    private val fullNumber = Regex(
        "(?<![a-z0-9])s(\\d{1,2})[ ._-]*e(\\d{1,3})(?:(?:-?e|-)(\\d{1,3})(?![\\dpi]))?", RegexOption.IGNORE_CASE,
    )
    private val crossNumber = Regex("(?<![a-z0-9])(\\d{1,2})x(\\d{2,3})(?:-(\\d{2,3})(?![\\dpi]))?(?!\\d)", RegexOption.IGNORE_CASE)
    private val episodeWord = Regex("(?<![a-z0-9])(?:episodio|episode|ep)[ ._-]*(\\d{1,3})(?!\\d)", RegexOption.IGNORE_CASE)
    private val episodeLetter = Regex("(?<![a-z0-9])e(\\d{1,3})(?![a-z0-9])", RegexOption.IGNORE_CASE)
    private val separateNumber = Regex("(?<![\\p{L}\\d.,])(\\d{1,3})(?![\\p{L}\\d]|[.,]\\d)")
    private val seasonOnly = Regex("(?<![a-z0-9])s(\\d{1,2})(?![a-z0-9])", RegexOption.IGNORE_CASE)

    private const val YEAR = "(?:19|20)\\d\\d"
    private val bracketYear = Regex("[(\\[]($YEAR)[)\\]]")
    private val startYear = Regex("^($YEAR)\\s+-\\s+")
    private val plainYear = Regex("(?<![\\p{L}\\d])($YEAR)(?![\\p{L}\\d])")
    private val tag = Regex(
        "(?<![\\p{L}\\d])(?:\\d{3,4}[pi]|4k|uhd|hdr(?:10)?|(?:blu-?ray|bd-?rip|br-?rip|bdmux|dvd-?rip|dvd-?mux|web-?dl|web-?rip|" +
            "web-?dlrip|web|dlmux|hdtv|hd-?rip|dsnp|amzn|hmax|xvid|divx|hevc|aac|e-?ac-?3|ac-?3|dts|ddp?\\d?|10-?bit|multi|" +
            "repack|remastered|remux|x\\.?26[45]|h\\.?26[45])(?:x26[45])?)(?![\\p{L}])",
        RegexOption.IGNORE_CASE,
    )
    private val languageTag = Regex("(?<![\\p{L}\\d])(?:ITA|ENG)(?![\\p{L}\\d])")
    private val siteTag = Regex("\\[[^\\]]*\\]|\\{[^}]*\\}")
    private val openBracket = Regex("[(\\[][^)\\]]*$")
    private val hevc = Regex("(?<![a-z0-9])(?:[xh]\\.?265|hevc)(?![a-z0-9])", RegexOption.IGNORE_CASE)
    private val disc = Regex("[ ._-]*[(\\[]?(?<![a-z0-9])(?:cd|dvd|disc|disk|disco)[ ._-]*([1-9])(?![a-z0-9])[)\\]]?", RegexOption.IGNORE_CASE)
    private val part = Regex("[ ._-]*[(\\[]?(?<![a-z0-9])(?:parte|part|pt)[ ._-]*([1-9])(?![a-z0-9])[)\\]]?", RegexOption.IGNORE_CASE)

    fun isIgnoredFolder(name: String) = name.startsWith(".") || name.startsWith("$") || name.trim().lowercase() in ignored

    /** A series can have the word "trailer" in its name. Thus an episode number is stronger. */
    fun isExtra(fileName: String): Boolean {
        val name = stem(fileName)
        return extraWord.containsMatchIn(name) && !fullNumber.containsMatchIn(name) && !crossNumber.containsMatchIn(name)
    }

    fun isCategory(folderName: String) = folderName.trim().lowercase() in categories

    /** Null means that this is not a season folder. Special episodes are season 0. */
    fun season(folderName: String): Int? {
        val name = folderName.trim()
        if (name.lowercase() in specials) return 0
        val match = seasonFolder.find(name) ?: return null
        return match.groupValues.drop(1).first { it.isNotEmpty() }.toInt()
    }

    /** Only the season, for a name such as `Series S09 1080p`. */
    fun seasonInName(fileName: String) =
        explicitEpisode(fileName)?.season ?: seasonOnly.find(stem(fileName))?.groupValues?.get(1)?.toInt()

    /** The number has a letter or a word that identifies it. */
    fun explicitEpisode(fileName: String): EpisodeNumber? {
        val name = stem(fileName)
        for (pattern in listOf(fullNumber, crossNumber)) pattern.find(name)?.let {
            val first = it.groupValues[2].toInt()
            val last = it.groupValues[3].toIntOrNull()?.takeIf { end -> end > first } ?: first
            return EpisodeNumber(it.groupValues[1].toInt(), first, last, name.substring(it.range.last + 1))
        }
        for (pattern in listOf(episodeWord, episodeLetter)) pattern.find(name)?.let {
            val number = it.groupValues[1].toInt()
            return EpisodeNumber(null, number, number, name.substring(it.range.last + 1))
        }
        return null
    }

    /** Also accepts the first separate number. Years, resolutions and numbers in the series name do not count. */
    fun episode(fileName: String, seriesName: String): EpisodeNumber? {
        explicitEpisode(fileName)?.let { return it }
        var name = spaces(stem(fileName))
        val series = title(seriesName).title
        if (series.isNotEmpty() && name.startsWith(series, ignoreCase = true)) name = name.substring(series.length)
        name = name.replace(bracketYear, " ").replace(plainYear, " ")
        name = tag.find(name)?.let { name.substring(0, it.range.first) } ?: name
        val match = separateNumber.find(name) ?: return null
        val number = match.groupValues[1].toInt()
        return EpisodeNumber(null, number, number, name.substring(match.range.last + 1))
    }

    /** The title in an episode name, or null. */
    fun episodeTitle(rest: String, seriesName: String = ""): String? {
        var text = spaces(rest)
        text = text.substring(0, firstTag(text))
        text = trim(text.replace(siteTag, " ").replace(openBracket, ""))
        val series = title(seriesName).title
        if (series.isNotEmpty() && text.startsWith("$series - ", ignoreCase = true)) text = trim(text.substring(series.length))
        return text.takeIf { title -> title.any { it.isLetter() } }
    }

    fun title(fileOrFolderName: String): MediaTitle {
        val text = spaces(stem(fileOrFolderName))
        startYear.find(text)?.let { return MediaTitle(cut(text.substring(it.range.last + 1)), it.groupValues[1].toInt()) }
        bracketYear.findAll(text).lastOrNull()?.let { match ->
            val before = trim(text.substring(0, match.range.first))
            return MediaTitle(cut(before.ifEmpty { text.substring(match.range.last + 1) }), match.groupValues[1].toInt())
        }
        // A year without brackets is a year only if a tag follows it. A film title can end with a number.
        val end = firstTag(text)
        val year = plainYear.findAll(text.substring(0, end)).lastOrNull()
            ?.takeIf { end < text.length && it.range.first > 0 && trim(text.substring(it.range.last + 1, end)).isEmpty() }
        if (year != null) return MediaTitle(trim(text.substring(0, year.range.first)), year.groupValues[1].toInt())
        return MediaTitle(cut(text), null)
    }

    /** The name without the part number, and the number. Null means that this is not a part of a movie. */
    fun disc(fileName: String) = partOf(fileName, disc)

    fun part(fileName: String) = partOf(fileName, part)

    private fun partOf(fileName: String, pattern: Regex): Pair<String, Int>? {
        val name = stem(fileName)
        val match = pattern.findAll(name).lastOrNull() ?: return null
        return name.removeRange(match.range).trim().lowercase() to match.groupValues[1].toInt()
    }

    private fun cut(text: String): String {
        val end = firstTag(text)
        return trim(text.substring(0, end).replace(siteTag, " ")).ifEmpty { trim(text) }
    }

    private fun firstTag(text: String) =
        listOfNotNull(tag.find(text), languageTag.find(text)).minOfOrNull { it.range.first } ?: text.length

    private fun trim(text: String) = text.replace(Regex("\\s+"), " ").trim(' ', '-', '_', '.', ',', '(', '[')

    fun isHevc(fileName: String) = hevc.containsMatchIn(fileName)

    private fun stem(name: String) = if (VideoFiles.isVideo(name)) name.substringBeforeLast('.') else name

    /** A name with no spaces uses dots between the words. */
    private fun spaces(name: String): String {
        val text = name.replace('_', ' ')
        return if (text.trim().contains(' ') && text.count { it == '.' } < 3) text else text.replace('.', ' ')
    }
}
