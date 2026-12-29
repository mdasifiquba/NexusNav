package com.example.mycompose.mouse.live

/**
 * BUADive-inspired deterministic local command & mid-task steering router.
 * Detects instant stop/interrupt words and clear app-launch/navigation prefixes
 * from streaming partial speech (English, Hindi, Hinglish) in <1ms so apps open
 * while the user is still speaking and active runs stop immediately on voice interrupt.
 */
object LocalCommandRouter {

    sealed class LocalIntent {
        data class StopRun(val phrase: String) : LocalIntent()
        data class OpenAppFast(val appName: String, val hasTrailingClause: Boolean) : LocalIntent()
        data class PressKeyFast(val key: String, val hasTrailingClause: Boolean) : LocalIntent()
    }

    private val fillerPrefixes = listOf(
        "hey nexusnav",
        "hey nexus",
        "nexusnav",
        "nexus",
        "ok ",
        "okay ",
        "please ",
        "bro ",
        "bhai ",
        "yaar ",
        "sun ",
        "idhar suno ",
        "ek kaam karo ",
        "pehle ",
        "ab ",
        "abhi ",
        "just ",
        "can you ",
        "could you ",
        "अरे ",
        "सुनो ",
        "इधर सुनो ",
        "एक काम करो ",
        "पहले ",
        "अब ",
        "अभी ",
        "जरा ",
        "प्लीज ",
    )

    private val stopPhrases = setOf(
        "stop",
        "stop it",
        "cancel",
        "abort",
        "ruko",
        "ruk jao",
        "ruk ja",
        "band karo",
        "band kar do",
        "chhodo",
        "mat karo",
        "bas karo",
        "रुको",
        "रुक जाओ",
        "रुक जा",
        "बंद करो",
        "बंद कर दो",
        "छोड़ो",
        "मत करो",
        "बस करो",
    )

    private val trailingMarkers = listOf(
        " and ",
        " then ",
        " aur ",
        " fir ",
        " phir ",
        " uske baad ",
        " ke baad ",
        " karke ",
        " kar ke ",
        " और ",
        " फिर ",
        " उसके बाद ",
        " के बाद ",
        " करके ",
        " कर के ",
        ",",
    )

    private val knownAppAliases = mapOf(
        "picsart" to "PicsArt",
        "pics art" to "PicsArt",
        "पिक्सआर्ट" to "PicsArt",
        "पिक्स आर्ट" to "PicsArt",
        "youtube" to "YouTube",
        "यूट्यूब" to "YouTube",
        "chrome" to "Chrome",
        "क्रोम" to "Chrome",
        "whatsapp" to "WhatsApp",
        "व्हाट्सएप" to "WhatsApp",
        "वाट्सएप" to "WhatsApp",
        "settings" to "Settings",
        "सेटिंग्स" to "Settings",
        "सेटिंग" to "Settings",
        "camera" to "Camera",
        "कैमरा" to "Camera",
        "gallery" to "Gallery",
        "गैलरी" to "Gallery",
        "photos" to "Photos",
        "फोटो" to "Photos",
        "फोटोज" to "Photos",
        "files" to "Files",
        "फाइल्स" to "Files",
        "gmail" to "Gmail",
        "जीमेल" to "Gmail",
        "maps" to "Maps",
        "मैप्स" to "Maps",
        "calculator" to "Calculator",
        "कैलकुलेटर" to "Calculator",
        "notes" to "Notes",
        "नोट्स" to "Notes",
    )

    fun isStopCommand(rawTranscript: String): Boolean {
        val norm = normalize(rawTranscript)
        if (norm.isEmpty()) return false
        if (norm in stopPhrases) return true
        val lastClause = norm.split(',', '.', '!', '?').lastOrNull()?.trim().orEmpty()
        return lastClause in stopPhrases || stopPhrases.any { lastClause.endsWith(" $it") }
    }

    /**
     * Parses a streaming partial or final speech transcript into a safe local fast-path intent.
     * Returns null when the intent is ambiguous or needs full AI planning.
     */
    fun detectFastIntent(
        rawTranscript: String,
        installedAppNames: Collection<String> = emptyList(),
    ): LocalIntent? {
        val norm = normalize(rawTranscript)
        if (norm.length < 3) return null

        if (isStopCommand(norm)) {
            return LocalIntent.StopRun(norm)
        }

        val cleaned = stripFillers(norm)
        if (cleaned.isEmpty()) return null

        if (cleaned in setOf("go home", "home screen", "home jao", "home pe jao", "होम जाओ", "होम स्क्रीन", "होम पर जाओ")) {
            return LocalIntent.PressKeyFast("home", hasTrailingClause = false)
        }
        if (cleaned in setOf("go back", "back jao", "peeche jao", "wapas jao", "बैक जाओ", "पीछे जाओ", "वापस जाओ")) {
            return LocalIntent.PressKeyFast("back", hasTrailingClause = false)
        }
        if (cleaned in setOf("split screen", "split screen karo", "do hisso me karo", "स्प्लिट स्क्रीन", "स्प्लिट स्क्रीन करो")) {
            return LocalIntent.PressKeyFast("split_screen", hasTrailingClause = false)
        }

        // English prefix: "open <app> [and ...]" / "launch <app> [and ...]"
        for (verb in listOf("open ", "launch ", "start ", "खोलो ", "चलाओ ")) {
            if (cleaned.startsWith(verb)) {
                val rest = cleaned.removePrefix(verb).trim()
                val (candidate, hasTrailing) = splitAtTrailing(rest)
                val resolved = resolveAppName(candidate, installedAppNames)
                if (resolved != null) {
                    return LocalIntent.OpenAppFast(resolved, hasTrailing)
                }
            }
        }

        // Hindi/Hinglish suffix: "<app> kholo [...]" / "<app> खोलो [...]"
        val hindiVerbs = listOf(
            " kholo",
            " open karo",
            " khol do",
            " chalu karo",
            " start karo",
            " खोलो",
            " खोल दो",
            " ओपन करो",
            " चालू करो",
            " चलाओ",
        )
        for (verb in hindiVerbs) {
            val idx = cleaned.indexOf(verb)
            if (idx > 1) {
                val candidate = cleaned.substring(0, idx).trim()
                val after = cleaned.substring(idx + verb.length).trim()
                val resolved = resolveAppName(candidate, installedAppNames)
                if (resolved != null) {
                    return LocalIntent.OpenAppFast(resolved, hasTrailingClause = after.isNotEmpty())
                }
            }
        }

        return null
    }

    private fun splitAtTrailing(text: String): Pair<String, Boolean> {
        var bestIdx = -1
        for (marker in trailingMarkers) {
            val idx = text.indexOf(marker)
            if (idx > 0 && (bestIdx < 0 || idx < bestIdx)) {
                bestIdx = idx
            }
        }
        return if (bestIdx > 0) {
            text.substring(0, bestIdx).trim() to true
        } else {
            text.trim() to false
        }
    }

    private fun resolveAppName(candidate: String, installedAppNames: Collection<String>): String? {
        val c = candidate.trim().lowercase()
        if (c.length < 2 || c.split(' ').size > 3) return null
        knownAppAliases[c]?.let { alias ->
            if (installedAppNames.isEmpty()) return alias
            val matched = installedAppNames.firstOrNull { it.equals(alias, ignoreCase = true) }
            if (matched != null) return matched
        }
        if (installedAppNames.isEmpty()) return null
        return installedAppNames.firstOrNull { it.equals(c, ignoreCase = true) }
            ?: installedAppNames.firstOrNull { it.lowercase().startsWith(c) && c.length >= 4 }
    }

    private fun stripFillers(text: String): String {
        var cur = text.trim()
        var changed = true
        while (changed) {
            changed = false
            for (prefix in fillerPrefixes) {
                if (cur.startsWith(prefix)) {
                    cur = cur.removePrefix(prefix).trimStart(',', ' ', '.', '?')
                    changed = true
                }
            }
        }
        return cur
    }

    private fun normalize(raw: String): String =
        raw.lowercase()
            .replace(Regex("[।?!]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
}
