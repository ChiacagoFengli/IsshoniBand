package com.isshoniband.v2.ui

import kotlinx.serialization.Serializable

@Serializable
internal data class HelpTopic(
    val id: String, val group: String, val title: String, val entry: String,
    val art: String, val caption: String, val steps: List<String>, val tip: String,
    val keywords: String, val related: List<String>
) {
    private fun normalize(text: String) = text.lowercase().replace(Regex("[\\s·、，。？「」/]+"), "")
        .replace("一拍", "1拍").replace("吉他谱", "gp谱")

    private val key by lazy { normalize(title + keywords) }
    private val body by lazy { normalize(group + entry + steps.joinToString("") + tip + caption) }
    private val exact by lazy { keywords.split(' ').map(::normalize).toSet() + normalize(title) }

    /** Prefer exact button and symptom matches, then words occurring in the explanation. */
    fun rank(parts: List<String>): Int {
        var score = if (normalize(parts.joinToString("")) in exact) 10 else 0
        for (part in parts) {
            val term = normalize(part)
            score += when {
                term in key -> 5
                term in body -> 1
                else -> return 0
            }
        }
        return score
    }
}

internal fun List<HelpTopic>.searchHelp(query: String): List<HelpTopic> {
    if (query.isBlank()) return this
    val parts = query.trim().split(Regex("\\s+"))
    return map { it to it.rank(parts) }.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
}
