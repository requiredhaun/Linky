package app.linky.mobile.net

import app.linky.mobile.data.SubtitleCue

object SubtitlesParser {
    private val tagRegex = Regex("<[^>]+>")

    private fun parseTs(raw: String): Double? {
        val clean = raw.trim().replace(',', '.')
        val parts = clean.split(':').mapNotNull { it.toDoubleOrNull() }
        return when (parts.size) {
            3 -> parts[0] * 3600.0 + parts[1] * 60.0 + parts[2]
            2 -> parts[0] * 60.0 + parts[1]
            else -> null
        }
    }

    fun parse(raw: String): List<SubtitleCue> {
        val norm = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val out = mutableListOf<SubtitleCue>()
        for (block in norm.split(Regex("\n{2,}"))) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val timingIdx = lines.indexOfFirst { it.contains("-->") }
            if (timingIdx < 0) continue
            val parts = lines[timingIdx].split("-->")
            if (parts.size < 2) continue
            val start = parseTs(parts[0]) ?: continue
            val end = parseTs(parts[1].trim().substringBefore(' ')) ?: continue
            if (end <= start) continue
            val text = lines.drop(timingIdx + 1)
                .joinToString("\n")
                .replace(tagRegex, "")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .trim()
            if (text.isNotEmpty()) out.add(SubtitleCue(start, end, text))
        }
        return out.sortedBy { it.start }
    }

    fun cueAt(cues: List<SubtitleCue>, sec: Double): String {
        if (cues.isEmpty()) return ""
        val active = mutableListOf<String>()
        for (c in cues) {
            if (c.start > sec) break
            if (sec in c.start..c.end && c.text !in active) active.add(c.text)
        }
        return active.joinToString("\n")
    }
}
