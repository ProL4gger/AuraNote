package com.example.auranote.data.model

import kotlinx.serialization.Serializable

@Serializable
data class CrdtId(
    val lamport: Long,
    val siteId: String
) : Comparable<CrdtId> {
    override fun compareTo(other: CrdtId): Int {
        val lamportCmp = lamport.compareTo(other.lamport)
        return if (lamportCmp != 0) lamportCmp else siteId.compareTo(other.siteId)
    }
}

@Serializable
data class CrdtNode(
    val id: CrdtId,
    val value: Char,
    val originLeft: CrdtId? = null,
    val deleted: Boolean = false
)

@Serializable
sealed interface CrdtOp {
    @Serializable
    data class Insert(
        val id: CrdtId,
        val value: Char,
        val originLeft: CrdtId? = null
    ) : CrdtOp

    @Serializable
    data class Delete(
        val targetId: CrdtId
    ) : CrdtOp
}

@Serializable
data class CrdtTextSnapshot(
    val nodes: List<CrdtNode> = emptyList(),
    val pendingDeletes: Set<CrdtId> = emptySet(),
    val pendingInserts: List<CrdtOp.Insert> = emptyList(),
    val maxLamport: Long = 0L
)

class CrdtText(initial: CrdtTextSnapshot = CrdtTextSnapshot()) {

    private data class MutableNode(
        val id: CrdtId,
        val value: Char,
        val originLeft: CrdtId?,
        var deleted: Boolean
    )

    private val nodes = mutableListOf<MutableNode>()
    private val pendingDeletes = initial.pendingDeletes.toMutableSet()
    private val pendingInserts = mutableListOf<CrdtOp.Insert>()
    private var maxLamport = initial.maxLamport

    init {
        for (node in initial.nodes.sortedBy { it.id }) {
            insertOrPark(node)
        }
        for (op in initial.pendingInserts.sortedBy { it.id }) {
            insertOrPark(CrdtNode(op.id, op.value, op.originLeft))
        }
        drainPendingInserts()
    }

    fun toPlainText(): String = buildString {
        for (node in nodes) {
            if (!node.deleted) append(node.value)
        }
    }

    fun snapshot(): CrdtTextSnapshot = CrdtTextSnapshot(
        nodes = nodes.map { CrdtNode(it.id, it.value, it.originLeft, it.deleted) },
        pendingDeletes = pendingDeletes.toSet(),
        pendingInserts = pendingInserts.toList(),
        maxLamport = maxLamport
    )

    fun captureCursor(visibleIndex: Int): CrdtId? {
        if (visibleIndex <= 0) return null
        var count = 0
        var lastVisible: CrdtId? = null
        for (node in nodes) {
            if (!node.deleted) {
                lastVisible = node.id
                if (count == visibleIndex - 1) return node.id
                count++
            }
        }
        return lastVisible
    }

    fun resolveCursor(anchor: CrdtId?): Int {
        if (anchor == null) return 0
        var visibleBefore = 0
        for (node in nodes) {
            if (node.id == anchor) {
                return if (node.deleted) visibleBefore else visibleBefore + 1
            }
            if (!node.deleted) visibleBefore++
        }
        return visibleBefore
    }

    fun applyLocalText(newText: String, siteId: String): List<CrdtOp> {
        val visibleNodes = nodes.filter { !it.deleted }
        val oldText = buildString(visibleNodes.size) {
            for (node in visibleNodes) append(node.value)
        }
        if (newText == oldText) return emptyList()

        var prefix = 0
        val minLen = minOf(oldText.length, newText.length)
        while (prefix < minLen && oldText[prefix] == newText[prefix]) {
            prefix++
        }
        if (prefix > 0 && prefix < oldText.length && prefix < newText.length &&
            oldText[prefix - 1].isHighSurrogate() &&
            (oldText[prefix].isLowSurrogate() || newText[prefix].isLowSurrogate())
        ) {
            prefix--
        }

        var suffix = 0
        val maxSuffix = minLen - prefix
        while (
            suffix < maxSuffix &&
            oldText[oldText.length - 1 - suffix] == newText[newText.length - 1 - suffix]
        ) {
            suffix++
        }
        if (suffix > 0) {
            val oldSuffixStart = oldText.length - suffix
            val newSuffixStart = newText.length - suffix
            if ((oldSuffixStart > 0 &&
                        oldText[oldSuffixStart].isLowSurrogate() &&
                        oldText[oldSuffixStart - 1].isHighSurrogate()) ||
                (newSuffixStart > 0 &&
                        newText[newSuffixStart].isLowSurrogate() &&
                        newText[newSuffixStart - 1].isHighSurrogate())
            ) {
                suffix--
            }
        }

        val ops = mutableListOf<CrdtOp>()
        val deleteEnd = oldText.length - suffix
        for (i in prefix until deleteEnd) {
            val targetId = visibleNodes[i].id
            if (applyDeleteInternal(targetId)) {
                ops.add(CrdtOp.Delete(targetId))
            }
        }

        var originLeft: CrdtId? = if (prefix == 0) null else visibleNodes[prefix - 1].id
        val insertEnd = newText.length - suffix
        for (i in prefix until insertEnd) {
            maxLamport += 1
            val newId = CrdtId(maxLamport, siteId)
            val ch = newText[i]
            insertNodeInternal(CrdtNode(newId, ch, originLeft))
            ops.add(CrdtOp.Insert(newId, ch, originLeft))
            originLeft = newId
        }

        return ops
    }

    fun applyRemoteOps(ops: List<CrdtOp>): Boolean {
        var changed = false
        for (op in ops) {
            when (op) {
                is CrdtOp.Insert -> {
                    if (insertOrPark(CrdtNode(op.id, op.value, op.originLeft))) {
                        changed = true
                    }
                    if (drainPendingInserts()) {
                        changed = true
                    }
                }
                is CrdtOp.Delete -> {
                    if (applyDeleteInternal(op.targetId)) {
                        changed = true
                    }
                }
            }
        }
        return changed
    }

    fun mergeSnapshot(remote: CrdtTextSnapshot): Boolean {
        var changed = false
        maxLamport = maxOf(maxLamport, remote.maxLamport)
        for (delId in remote.pendingDeletes) {
            if (applyDeleteInternal(delId)) changed = true
        }
        for (node in remote.nodes.sortedBy { it.id }) {
            if (insertOrPark(node)) changed = true
        }
        for (op in remote.pendingInserts.sortedBy { it.id }) {
            if (insertOrPark(CrdtNode(op.id, op.value, op.originLeft))) changed = true
        }
        if (drainPendingInserts()) changed = true
        return changed
    }

    private fun insertOrPark(node: CrdtNode): Boolean {
        maxLamport = maxOf(maxLamport, node.id.lamport)
        if (nodes.any { it.id == node.id }) {
            return insertNodeInternal(node)
        }
        if (node.originLeft != null && nodes.none { it.id == node.originLeft }) {
            if (pendingInserts.none { it.id == node.id }) {
                pendingInserts.add(CrdtOp.Insert(node.id, node.value, node.originLeft))
            }
            if (node.deleted) {
                pendingDeletes.add(node.id)
            }
            return false
        }
        return insertNodeInternal(node)
    }

    private fun insertNodeInternal(node: CrdtNode): Boolean {
        maxLamport = maxOf(maxLamport, node.id.lamport)
        val existingIndex = nodes.indexOfFirst { it.id == node.id }
        if (existingIndex >= 0) {
            val existing = nodes[existingIndex]
            if (node.deleted && !existing.deleted) {
                existing.deleted = true
                return true
            }
            return false
        }

        val startIndex = if (node.originLeft == null) {
            0
        } else {
            val leftIndex = nodes.indexOfFirst { it.id == node.originLeft }
            if (leftIndex < 0) return false
            leftIndex + 1
        }

        var insertAt = startIndex
        while (insertAt < nodes.size && nodes[insertAt].id > node.id) {
            insertAt++
        }

        val isDeleted = node.deleted || pendingDeletes.remove(node.id)
        nodes.add(insertAt, MutableNode(node.id, node.value, node.originLeft, isDeleted))
        return true
    }

    private fun applyDeleteInternal(targetId: CrdtId): Boolean {
        val node = nodes.firstOrNull { it.id == targetId }
        if (node == null) {
            pendingDeletes.add(targetId)
            return false
        }
        if (node.deleted) return false
        node.deleted = true
        return true
    }

    private fun drainPendingInserts(): Boolean {
        var anyInserted = false
        var progressed = true
        while (progressed && pendingInserts.isNotEmpty()) {
            progressed = false
            val iterator = pendingInserts.iterator()
            while (iterator.hasNext()) {
                val op = iterator.next()
                val canPlace = op.originLeft == null || nodes.any { it.id == op.originLeft }
                if (canPlace) {
                    iterator.remove()
                    if (insertNodeInternal(CrdtNode(op.id, op.value, op.originLeft))) {
                        anyInserted = true
                    }
                    progressed = true
                }
            }
        }
        return anyInserted
    }

    companion object {
        const val SEED_SITE_ID = "__seed__"

        fun seed(text: String): CrdtTextSnapshot {
            if (text.isEmpty()) return CrdtTextSnapshot()
            val seededNodes = text.indices.map { i ->
                CrdtNode(
                    id = CrdtId((i + 1).toLong(), SEED_SITE_ID),
                    value = text[i],
                    originLeft = if (i == 0) null else CrdtId(i.toLong(), SEED_SITE_ID)
                )
            }
            return CrdtTextSnapshot(
                nodes = seededNodes,
                maxLamport = text.length.toLong()
            )
        }
    }
}