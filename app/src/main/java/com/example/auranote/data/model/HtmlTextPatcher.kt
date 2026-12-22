package com.example.auranote.data.model

private val BlockTagNames = setOf("p", "div", "li", "h1", "h2", "h3", "h4", "h5", "h6")

private data class HtmlToken(
    val raw: String,
    val isTag: Boolean,
    val tagName: String = "",
    val isClosing: Boolean = false,
    val visibleChar: Char? = null,
    val isBlockBreak: Boolean = false
)

fun String.htmlToEditablePlainText(): String {
    if (isEmpty()) return ""
    val tokens = tokenizeHtml(this)
    return buildString {
        for (token in tokens) {
            token.visibleChar?.let { append(it) }
        }
    }
}

object HtmlTextPatcher {

    fun plainTextToHtml(plain: String): String {
        if (plain.isEmpty()) return ""
        return "<p>${escapeHtml(plain)}</p>"
    }

    fun hasFormattingDifference(a: String, b: String): Boolean {
        return tagSignature(a) != tagSignature(b)
    }

    fun applyCrdtDiff(
        html: String,
        oldNodes: List<CrdtNode>,
        newNodes: List<CrdtNode>
    ): String {
        val oldVisible = oldNodes.filter { !it.deleted }
        val newVisible = newNodes.filter { !it.deleted }
        val oldPlain = buildString(oldVisible.size) { oldVisible.forEach { append(it.value) } }
        val newPlain = buildString(newVisible.size) { newVisible.forEach { append(it.value) } }

        if (html.isBlank()) return plainTextToHtml(newPlain)
        if (oldPlain == newPlain) return html

        val tokens = tokenizeHtml(html)
        val htmlPlain = buildString {
            tokens.forEach { it.visibleChar?.let { ch -> append(ch) } }
        }
        if (htmlPlain != oldPlain) {
            return patchTokensToPlainText(tokens, htmlPlain, newPlain)
        }

        val oldIndexById = HashMap<CrdtId, Int>(oldVisible.size)
        oldVisible.forEachIndexed { index, node -> oldIndexById[node.id] = index }
        val newIdSet = HashSet<CrdtId>(newVisible.size)
        newVisible.forEach { newIdSet.add(it.id) }

        val deletedOldPositions = HashSet<Int>()
        oldVisible.forEachIndexed { index, node ->
            if (node.id !in newIdSet) deletedOldPositions.add(index)
        }

        val insertionsByGap = HashMap<Int, StringBuilder>()
        var currentGap = 0
        for (node in newVisible) {
            val oldIndex = oldIndexById[node.id]
            if (oldIndex != null) {
                currentGap = oldIndex + 1
            } else {
                insertionsByGap.getOrPut(currentGap) { StringBuilder() }.append(node.value)
            }
        }

        return rebuildHtml(tokens, deletedOldPositions, insertionsByGap, newPlain)
    }

    fun patchToPlainText(html: String, targetPlain: String): String {
        if (html.isBlank()) return plainTextToHtml(targetPlain)
        val tokens = tokenizeHtml(html)
        val oldPlain = buildString {
            tokens.forEach { it.visibleChar?.let { ch -> append(ch) } }
        }
        if (oldPlain == targetPlain) return html
        return patchTokensToPlainText(tokens, oldPlain, targetPlain)
    }

    private fun patchTokensToPlainText(
        tokens: List<HtmlToken>,
        oldPlain: String,
        newPlain: String
    ): String {
        if (newPlain.isEmpty()) return ""

        var prefix = 0
        val minLen = minOf(oldPlain.length, newPlain.length)
        while (prefix < minLen && oldPlain[prefix] == newPlain[prefix]) {
            prefix++
        }
        if (prefix > 0 && prefix < oldPlain.length && prefix < newPlain.length &&
            oldPlain[prefix - 1].isHighSurrogate() &&
            (oldPlain[prefix].isLowSurrogate() || newPlain[prefix].isLowSurrogate())
        ) {
            prefix--
        }

        var suffix = 0
        val maxSuffix = minLen - prefix
        while (
            suffix < maxSuffix &&
            oldPlain[oldPlain.length - 1 - suffix] == newPlain[newPlain.length - 1 - suffix]
        ) {
            suffix++
        }
        if (suffix > 0) {
            val oldSuffixStart = oldPlain.length - suffix
            val newSuffixStart = newPlain.length - suffix
            if ((oldSuffixStart > 0 &&
                        oldPlain[oldSuffixStart].isLowSurrogate() &&
                        oldPlain[oldSuffixStart - 1].isHighSurrogate()) ||
                (newSuffixStart > 0 &&
                        newPlain[newSuffixStart].isLowSurrogate() &&
                        newPlain[newSuffixStart - 1].isHighSurrogate())
            ) {
                suffix--
            }
        }

        val deletedOldPositions = HashSet<Int>()
        for (i in prefix until (oldPlain.length - suffix)) {
            deletedOldPositions.add(i)
        }

        val inserted = newPlain.substring(prefix, newPlain.length - suffix)
        val insertionsByGap = if (inserted.isEmpty()) {
            emptyMap()
        } else {
            mapOf(prefix to StringBuilder(inserted))
        }

        return rebuildHtml(tokens, deletedOldPositions, insertionsByGap, newPlain)
    }

    private fun rebuildHtml(
        tokens: List<HtmlToken>,
        deletedOldPositions: Set<Int>,
        insertionsByGap: Map<Int, StringBuilder>,
        fallbackPlain: String
    ): String {
        val visibleTokenIndices = mutableListOf<Int>()
        tokens.forEachIndexed { index, token ->
            if (token.visibleChar != null) visibleTokenIndices.add(index)
        }

        if (visibleTokenIndices.isEmpty()) return plainTextToHtml(fallbackPlain)
        val survivingCount = visibleTokenIndices.size - deletedOldPositions.size
        if (survivingCount <= 0) return plainTextToHtml(fallbackPlain)

        val deletedTokenIndices = HashSet<Int>()
        for (visIdx in deletedOldPositions) {
            val tokIdx = visibleTokenIndices[visIdx]
            deletedTokenIndices.add(tokIdx)
            if (tokens[tokIdx].isBlockBreak) {
                val closedName = tokens[tokIdx].tagName
                var nextIdx = tokIdx + 1
                var fallbackOpenIdx = -1
                var matchedOpenIdx = -1
                while (nextIdx < tokens.size) {
                    val candidate = tokens[nextIdx]
                    if (candidate.isTag && !candidate.isClosing && candidate.tagName in BlockTagNames) {
                        if (fallbackOpenIdx == -1) fallbackOpenIdx = nextIdx
                        if (candidate.tagName == closedName) {
                            matchedOpenIdx = nextIdx
                            break
                        }
                    }
                    nextIdx++
                }
                val openToRemove = if (matchedOpenIdx >= 0) matchedOpenIdx else fallbackOpenIdx
                if (openToRemove >= 0) deletedTokenIndices.add(openToRemove)
            }
        }

        val visiblePosByTokenIdx = HashMap<Int, Int>(visibleTokenIndices.size)
        visibleTokenIndices.forEachIndexed { visIdx, tokIdx ->
            visiblePosByTokenIdx[tokIdx] = visIdx
        }

        val out = StringBuilder()
        var pendingAfterNextBlockOpen: String? = null

        for (i in tokens.indices) {
            val token = tokens[i]
            val visIdx = visiblePosByTokenIdx[i]

            if (visIdx == 0) {
                insertionsByGap[0]?.let { out.append(escapeHtml(it.toString())) }
            }

            if (i !in deletedTokenIndices) {
                out.append(token.raw)
                if (pendingAfterNextBlockOpen != null &&
                    token.isTag &&
                    !token.isClosing &&
                    token.tagName in BlockTagNames
                ) {
                    out.append(pendingAfterNextBlockOpen)
                    pendingAfterNextBlockOpen = null
                }
            }

            if (visIdx != null) {
                val afterText = insertionsByGap[visIdx + 1]?.toString()
                if (!afterText.isNullOrEmpty()) {
                    val escaped = escapeHtml(afterText)
                    if (token.isBlockBreak && i !in deletedTokenIndices) {
                        pendingAfterNextBlockOpen = (pendingAfterNextBlockOpen ?: "") + escaped
                    } else {
                        out.append(escaped)
                    }
                }
            }
        }

        if (pendingAfterNextBlockOpen != null) {
            out.append(pendingAfterNextBlockOpen)
        }
        return out.toString()
    }

    private fun tagSignature(html: String): List<Pair<Int, String>> {
        val tokens = tokenizeHtml(html)
        val result = mutableListOf<Pair<Int, String>>()
        var visibleOffset = 0
        for (token in tokens) {
            if (token.isTag && token.tagName != "br") {
                val normalized = token.raw
                    .lowercase()
                    .replace(WhitespaceTagRegex, " ")
                    .trim()
                    .removeSuffix("/>")
                    .removeSuffix(">")
                result.add(visibleOffset to normalized)
            }
            if (token.visibleChar != null) visibleOffset++
        }
        return result
    }

    private fun escapeHtml(text: String): String = buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '\n' -> append("<br>")
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }
}

private val WhitespaceTagRegex = Regex("\\s+")

private fun tokenizeHtml(html: String): List<HtmlToken> {
    val rawTokens = mutableListOf<HtmlToken>()
    var i = 0
    while (i < html.length) {
        val ch = html[i]
        when (ch) {
            '\r' -> i++
            '<' -> {
                val close = html.indexOf('>', i + 1)
                if (close == -1) {
                    rawTokens.add(HtmlToken(raw = "<", isTag = false, visibleChar = '<'))
                    i++
                } else {
                    val raw = html.substring(i, close + 1)
                    val inner = raw.substring(1, raw.length - 1).trim()
                    val isClosing = inner.startsWith("/")
                    val nameBody = if (isClosing) inner.substring(1).trim() else inner
                    val name = nameBody.takeWhile { !it.isWhitespace() && it != '/' }.lowercase()
                    val visibleChar = if (name == "br") '\n' else null
                    rawTokens.add(
                        HtmlToken(
                            raw = raw,
                            isTag = true,
                            tagName = name,
                            isClosing = isClosing,
                            visibleChar = visibleChar
                        )
                    )
                    i = close + 1
                }
            }

            '&' -> {
                val semi = html.indexOf(';', i + 1)
                if (semi != -1 && semi - i <= 10) {
                    val entity = html.substring(i, semi + 1)
                    val decoded = decodeHtmlEntity(entity)
                    if (decoded != null) {
                        if (decoded.length == 1) {
                            rawTokens.add(HtmlToken(raw = entity, isTag = false, visibleChar = decoded[0]))
                        } else {
                            for (c in decoded) {
                                rawTokens.add(HtmlToken(raw = c.toString(), isTag = false, visibleChar = c))
                            }
                        }
                        i = semi + 1
                    } else {
                        rawTokens.add(HtmlToken(raw = "&", isTag = false, visibleChar = '&'))
                        i++
                    }
                } else {
                    rawTokens.add(HtmlToken(raw = "&", isTag = false, visibleChar = '&'))
                    i++
                }
            }

            else -> {
                rawTokens.add(HtmlToken(raw = ch.toString(), isTag = false, visibleChar = ch))
                i++
            }
        }
    }

    val finalTokens = mutableListOf<HtmlToken>()
    var idx = 0
    while (idx < rawTokens.size) {
        val token = rawTokens[idx]
        if (token.isTag && token.isClosing && token.tagName in BlockTagNames) {
            var lookahead = idx + 1
            while (lookahead < rawTokens.size &&
                !rawTokens[lookahead].isTag &&
                rawTokens[lookahead].raw.all { it.isWhitespace() }
            ) {
                lookahead++
            }
            val next = rawTokens.getOrNull(lookahead)
            if (next != null && next.isTag && !next.isClosing && next.tagName in BlockTagNames) {
                finalTokens.add(token.copy(visibleChar = '\n', isBlockBreak = true))
                idx = lookahead
                continue
            }
        }
        finalTokens.add(token)
        idx++
    }
    return finalTokens
}

private fun decodeHtmlEntity(entity: String): String? = when {
    entity == "&nbsp;" -> " "
    entity == "&amp;" -> "&"
    entity == "&lt;" -> "<"
    entity == "&gt;" -> ">"
    entity == "&quot;" -> "\""
    entity == "&#39;" || entity == "&apos;" -> "'"
    entity.startsWith("&#x", ignoreCase = true) && entity.endsWith(";") -> {
        entity.substring(3, entity.length - 1).toIntOrNull(16)?.let { codePoint ->
            if (Character.isValidCodePoint(codePoint)) String(Character.toChars(codePoint)) else null
        }
    }
    entity.startsWith("&#") && entity.endsWith(";") -> {
        entity.substring(2, entity.length - 1).toIntOrNull(10)?.let { codePoint ->
            if (Character.isValidCodePoint(codePoint)) String(Character.toChars(codePoint)) else null
        }
    }
    else -> null
}