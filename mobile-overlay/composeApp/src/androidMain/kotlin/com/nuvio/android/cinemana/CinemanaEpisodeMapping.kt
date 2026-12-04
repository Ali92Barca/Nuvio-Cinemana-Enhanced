package com.nuvio.android.cinemana

import java.text.Normalizer
import java.util.Locale

/**
 * Pure normalization for merging Cinemana series/episodes with TMDB metadata.
 * Stream selection must always resolve to [videoId], never a TMDB ID.
 */
object CinemanaEpisodeMapping {
    data class EpisodeRef(
        val videoId: String,
        val season: Int,
        val episode: Int,
        val title: String
    )
    data class TmdbEpisode(val season: Int, val episode: Int, val title: String)

    fun merge(
        seasonEndpoint: List<EpisodeRef>,
        searchFallback: List<EpisodeRef>,
        tmdbEpisodes: List<TmdbEpisode> = emptyList()
    ): List<EpisodeRef> {
        val byVideoId = linkedMapOf<String, EpisodeRef>()
        for (entry in seasonEndpoint + searchFallback) {
            if (!validId(entry.videoId) || entry.season < 1 || entry.episode < 1) continue
            byVideoId.putIfAbsent(entry.videoId, entry)
        }
        val officialTitles = tmdbEpisodes.associateBy { it.season to it.episode }
        return byVideoId.values.map { item ->
            val official = officialTitles[item.season to item.episode]
            if (official != null && official.title.isNotBlank())
                item.copy(title = official.title)
            else item
        }.sortedWith(compareBy(EpisodeRef::season, EpisodeRef::episode, EpisodeRef::videoId))
    }

    /** Convert continuous episode numbering when source positions and verified
     * TMDB season boundaries agree. */
    fun normalizeContinuous(episodes: List<EpisodeRef>, seasonCounts: Map<Int, Int>): List<EpisodeRef> {
        if (episodes.isEmpty()) return episodes

        val counts = seasonCounts.filterKeys { it > 0 }.toSortedMap()
        if (counts.size < 2 ||
            counts.keys.toList() != (1..counts.size).toList() ||
            counts.values.any { it <= 0 } ||
            episodes.size > counts.values.sum()
        ) return episodes

        val numbers = episodes.map { it.episode }
        val absolute =
            numbers.toSet().size == numbers.size &&
            numbers.minOrNull() == 1 &&
            numbers.maxOrNull() == numbers.size

        val sourceGroups = episodes.groupBy { it.season }.toSortedMap()
        val sourceSeasons = sourceGroups.keys.toList()
        val orderedGroups = sourceGroups.values.toList()
        val officialBoundaries = counts.values
            .runningReduce { total, count -> total + count }
            .dropLast(1)
            .toSet()

        var cumulative = 0
        val resettingAligned =
            !absolute &&
            sourceSeasons.size >= 2 &&
            sourceSeasons == (1..sourceSeasons.size).toList() &&
            orderedGroups.first().size > counts.getValue(1) &&
            orderedGroups.all { group ->
                val groupNumbers = group.map { it.episode }
                groupNumbers.toSet().size == group.size &&
                groupNumbers.minOrNull() == 1 &&
                groupNumbers.maxOrNull() == group.size
            } &&
            orderedGroups.dropLast(1).all { group ->
                cumulative += group.size
                cumulative in officialBoundaries
            }

        if (!absolute && !resettingAligned) return episodes

        val positioned = if (absolute) {
            episodes.map { it to it.episode }
        } else {
            episodes.sortedWith(
                compareBy(EpisodeRef::season, EpisodeRef::episode, EpisodeRef::videoId)
            ).mapIndexed { index, entry -> entry to index + 1 }
        }

        if (positioned.maxOf { it.second } <= counts.getValue(1)) return episodes

        return positioned.map { (entry, absoluteNumber) ->
            var remaining = absoluteNumber
            var result = entry
            for ((season, count) in counts) {
                if (remaining <= count) {
                    result = entry.copy(season = season, episode = remaining)
                    break
                }
                remaining -= count
            }
            result
        }
    }

    fun rootlessSeriesKey(title: String, year: String?): String =
        normalizeTitle(title) + "|" + (year ?: "")

    fun normalizeTitle(title: String): String = Normalizer.normalize(title, Normalizer.Form.NFKD)
        .replace(Regex("[\\p{M}ـ]"), "")
        .lowercase(Locale.ROOT).replace('ı', 'i')
        .replace(Regex("[أإآٱ]"), "ا").replace('ى', 'ي').replace('ة', 'ه')
        .map { char ->
            when (char) {
                in '٠'..'٩' -> '0' + (char - '٠')
                in '۰'..'۹' -> '0' + (char - '۰')
                else -> char
            }
        }.joinToString("").replace("&", " and ")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
        .replace(Regex("\\s+"), " ")

    private fun validId(id: String) = id.isNotBlank() && id.all(Char::isDigit)
}
