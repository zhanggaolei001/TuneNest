package com.zgl.tunenest

import java.text.Normalizer

// Adapted from Alger (MIT, Copyright 2026 Alger): bilibiliCatalogueQuery,
// androidFallbackVersionTags and automaticBilibiliMetadataCandidate. See docs/REUSE-MATCH.md.
private val quotedSong = Regex("""[《「“"]([^》」”"]+)[》」”"]""")
private val qualityWords = Regex(
    """无损(?:音质|音質)?|無損(?:音質)?|高音质|高音質|高清(?:音质)?|完整版|完整音源|原版音源|歌词版?|歌詞版?|中英字幕|官方(?:音频|音頻|\s*MV)|修复版?|修復版?|超清|(?<![a-z0-9])(?:official(?:[\s_-]*(?:music\s*video|video|audio|mv))?|music\s*video|lyrics?|hi[\s-]*res|flac|hq|hd|[48]k|2160p|1080p|720p|\d{2,3}fps|mv)(?![a-z0-9])""",
    RegexOption.IGNORE_CASE
)
private val separators = Regex("""[\s\[\]()【】《》「」“”"|丨·—–]+|\s+-\s+""")
private val punctuation = Regex("""[^\p{L}\p{N}]+""")
private val editions = listOf(
    """现场|現場|演唱会|演唱會|音乐节|音樂節|音乐会|音樂會|\blive(?:\s+(?:at|in|from|version)\b|\s*[\])】]|$)|\bconcert\b""",
    """翻唱|翻弹|翻彈|翻奏|\bcover(?:ed)?(?:\s+by\b|\s*[\])】]|$)""",
    """伴奏|卡拉\s*ok|无人声|無人聲|\bkaraoke\b|\boff[\s-]*vocal\b""",
    """混音|加速版|慢速版|变调|變調|\bremix\b|\bdj\s*(?:版|version|mix)|\bsped\s*up\b|\bslowed\b""",
    """纯音乐|純音樂|\binstrumental\b|钢琴(?:版|演奏)|鋼琴(?:版|演奏)|\bpiano\s*(?:version|ver\.?)"""
).map { Regex(it, RegexOption.IGNORE_CASE) }
private fun normalized(text: String) = Normalizer.normalize(text.take(512), Normalizer.Form.NFKC)
private fun compact(text: String) = normalized(text).lowercase().replace(punctuation, "")
private fun cleanQuery(text: String) = normalized(text).replace(qualityWords, " ")
    .replace(separators, " ").trim().take(160)
private fun quotedTitle(hit: Hit) = quotedSong.find(hit.title)?.groupValues?.get(1)?.trim().orEmpty()

/** Editable prefill only. Never treat the uploader or a video title as a tag. */
fun biliQuery(hit: Hit, originalQuery: String): String {
    val typed = cleanQuery(originalQuery)
    val title = quotedTitle(hit)
    val video = cleanQuery(hit.title)
    if (typed.isBlank()) return video.ifBlank { title.ifBlank { originalQuery.trim().take(160) } }
    if (title.isNotBlank() && !compact(typed).contains(compact(title))) {
        // Artist-only searches should narrow down to the selected song, not a list of hits by that artist.
        if (compact(hit.title.substringBefore(title)).contains(compact(typed))) return "$typed $title".take(160)
    }
    if (title.isBlank() && video.startsWith("$typed ", ignoreCase = true) && !typed.contains(' ')) return video
    return typed
}

/** Rank catalogue choices only. Even an exact title match needs an explicit user selection. */
fun biliMatches(hit: Hit, originalQuery: String, songs: List<Song>): List<Song> {
    val query = compact(originalQuery)
    val video = compact(cleanQuery(hit.title))
    val quoted = compact(quotedTitle(hit))
    val wantedVersions = editions.filter { it.containsMatchIn(normalized(hit.title)) }
    return songs.distinctBy { it.id }.sortedByDescending { song ->
        val title = compact(song.title.substringBefore('(').substringBefore('（')).ifBlank { compact(song.title) }
        val artist = compact(song.artist)
        val exactQuery = query == title || query == artist + title || query == title + artist
        val exactVideo = title == quoted || video == artist + title || video == title + artist
        val artistMatch = song.artist.split(" / ").map(::compact).any {
            it.isNotBlank() && (query.contains(it) || video.contains(it))
        }
        val versions = editions.filter { it.containsMatchIn(normalized(song.title)) ||
            (it == editions.first() && it.containsMatchIn(normalized(song.album))) }
        val titleScore = when {
            title.isBlank() -> 0
            exactQuery -> 10
            exactVideo -> 8
            query.contains(title) || video.contains(title) -> 4
            else -> 0
        }
        titleScore + (if (artistMatch) 3 else 0) + (if (wantedVersions == versions) 2 else 0)
    }
}
