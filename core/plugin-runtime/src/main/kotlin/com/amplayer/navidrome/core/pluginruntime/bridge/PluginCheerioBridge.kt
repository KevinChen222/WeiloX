package com.amplayer.navidrome.core.pluginruntime.bridge

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

@Serializable
internal data class CheerioCommand(
    val op: String,
    val docId: Int = 0,
    val html: String = "",
    val selector: String = "",
    val nodeIds: List<Int> = emptyList(),
    val arg: String = "",
)

@Serializable
internal data class CheerioResult(
    val docId: Int = 0,
    val nodeIds: List<Int> = emptyList(),
    val text: String? = null,
    val flag: Boolean = false,
    val attrs: Map<String, String> = emptyMap(),
)

/**
 * Lightweight Jsoup-backed DOM query bridge exposed to sandboxed JS as `require('cheerio')`.
 *
 * Scoped to a single sandbox evaluation session, enforcing both a document LRU bound
 * ([maxDocuments]) and a cumulative UTF-8 HTML byte budget ([maxCumulativeHtmlBytes], default
 * `16 MiB`) so scraping loops cannot exhaust heap memory.
 */
class PluginCheerioBridge(
    private val maxDocuments: Int = DEFAULT_MAX_DOCUMENTS,
    private val maxCumulativeHtmlBytes: Long = DEFAULT_MAX_CUMULATIVE_HTML_BYTES,
) {
    init {
        require(maxDocuments >= 1) { "maxDocuments must be >= 1" }
        require(maxCumulativeHtmlBytes >= 1024L) { "maxCumulativeHtmlBytes must be >= 1024" }
    }

    private class DocSession(val document: Document) {
        val nextNodeId = AtomicInteger(1)
        val nodeById = HashMap<Int, Element>()
        val idByNode = java.util.IdentityHashMap<Element, Int>()

        fun register(element: Element): Int {
            idByNode[element]?.let { return it }
            val id = nextNodeId.getAndIncrement()
            nodeById[id] = element
            idByNode[element] = id
            return id
        }

        fun resolve(ids: List<Int>): List<Element> = ids.mapNotNull { nodeById[it] }
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val nextDocId = AtomicInteger(1)
    private var cumulativeHtmlBytes: Long = 0L

    private val docs = object : LinkedHashMap<Int, DocSession>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, DocSession>?): Boolean =
            size > maxDocuments
    }

    internal fun cumulativeHtmlBytesLoaded(): Long = cumulativeHtmlBytes

    fun executeJson(commandJson: String): String {
        val cmd = json.decodeFromString(CheerioCommand.serializer(), commandJson)
        val result = execute(cmd)
        return json.encodeToString(CheerioResult.serializer(), result)
    }

    fun clear() {
        docs.clear()
        cumulativeHtmlBytes = 0L
    }

    private fun execute(cmd: CheerioCommand): CheerioResult {
        if (cmd.op == "load") {
            val htmlBytes = estimateUtf8ByteLength(cmd.html)
            val nextTotal = cumulativeHtmlBytes + htmlBytes
            require(htmlBytes <= maxCumulativeHtmlBytes && nextTotal <= maxCumulativeHtmlBytes) {
                "Cheerio cumulative HTML byte cap exceeded ($nextTotal bytes > $maxCumulativeHtmlBytes bytes limit)"
            }
            cumulativeHtmlBytes = nextTotal
            val document = Jsoup.parse(cmd.html)
            val docId = nextDocId.getAndIncrement()
            val session = DocSession(document)
            val rootId = session.register(document)
            docs[docId] = session
            return CheerioResult(docId = docId, nodeIds = listOf(rootId))
        }

        val session = docs[cmd.docId] ?: return CheerioResult()
        val nodes = if (cmd.nodeIds.isEmpty()) listOf(session.document) else session.resolve(cmd.nodeIds)

        return when (cmd.op) {
            "select" -> {
                val matched = LinkedHashSet<Element>()
                for (node in nodes) {
                    if (cmd.selector.isBlank()) continue
                    runCatching { node.select(cmd.selector) }.getOrNull()?.let { matched.addAll(it) }
                }
                CheerioResult(docId = cmd.docId, nodeIds = matched.map(session::register))
            }
            "children" -> {
                val matched = LinkedHashSet<Element>()
                for (node in nodes) {
                    for (child in node.children()) {
                        if (cmd.selector.isBlank() || runCatching { child.`is`(cmd.selector) }.getOrDefault(false)) {
                            matched.add(child)
                        }
                    }
                }
                CheerioResult(docId = cmd.docId, nodeIds = matched.map(session::register))
            }
            "parent" -> {
                val matched = LinkedHashSet<Element>()
                for (node in nodes) {
                    val parent = node.parent() ?: continue
                    if (cmd.selector.isBlank() || runCatching { parent.`is`(cmd.selector) }.getOrDefault(false)) {
                        matched.add(parent)
                    }
                }
                CheerioResult(docId = cmd.docId, nodeIds = matched.map(session::register))
            }
            "closest" -> {
                val matched = LinkedHashSet<Element>()
                for (node in nodes) {
                    if (cmd.selector.isBlank()) continue
                    runCatching { node.closest(cmd.selector) }.getOrNull()?.let { matched.add(it) }
                }
                CheerioResult(docId = cmd.docId, nodeIds = matched.map(session::register))
            }
            "next" -> {
                val matched = LinkedHashSet<Element>()
                for (node in nodes) {
                    val sibling = node.nextElementSibling() ?: continue
                    if (cmd.selector.isBlank() || runCatching { sibling.`is`(cmd.selector) }.getOrDefault(false)) {
                        matched.add(sibling)
                    }
                }
                CheerioResult(docId = cmd.docId, nodeIds = matched.map(session::register))
            }
            "prev" -> {
                val matched = LinkedHashSet<Element>()
                for (node in nodes) {
                    val sibling = node.previousElementSibling() ?: continue
                    if (cmd.selector.isBlank() || runCatching { sibling.`is`(cmd.selector) }.getOrDefault(false)) {
                        matched.add(sibling)
                    }
                }
                CheerioResult(docId = cmd.docId, nodeIds = matched.map(session::register))
            }
            "filter" -> {
                val matched = nodes.filter { el ->
                    cmd.selector.isBlank() || runCatching { el.`is`(cmd.selector) }.getOrDefault(false)
                }
                CheerioResult(docId = cmd.docId, nodeIds = matched.map(session::register))
            }
            "not" -> {
                val matched = nodes.filterNot { el ->
                    cmd.selector.isNotBlank() && runCatching { el.`is`(cmd.selector) }.getOrDefault(false)
                }
                CheerioResult(docId = cmd.docId, nodeIds = matched.map(session::register))
            }
            "text" -> {
                val sb = StringBuilder()
                for (node in nodes) sb.append(node.text())
                CheerioResult(docId = cmd.docId, text = sb.toString())
            }
            "html" -> {
                val first = nodes.firstOrNull()
                CheerioResult(docId = cmd.docId, text = first?.html())
            }
            "outerHtml" -> {
                val first = nodes.firstOrNull()
                CheerioResult(docId = cmd.docId, text = first?.outerHtml())
            }
            "attr" -> {
                val first = nodes.firstOrNull()
                if (cmd.arg.isEmpty()) {
                    val map = LinkedHashMap<String, String>()
                    first?.attributes()?.forEach { attr -> map[attr.key] = attr.value }
                    CheerioResult(docId = cmd.docId, attrs = map)
                } else {
                    val value = if (first != null && first.hasAttr(cmd.arg)) first.attr(cmd.arg) else null
                    CheerioResult(docId = cmd.docId, text = value)
                }
            }
            "val" -> {
                val first = nodes.firstOrNull()
                CheerioResult(docId = cmd.docId, text = first?.`val`())
            }
            "hasClass" -> {
                val flag = nodes.any { it.hasClass(cmd.arg) }
                CheerioResult(docId = cmd.docId, flag = flag)
            }
            "is" -> {
                val flag = cmd.selector.isNotBlank() && nodes.any {
                    runCatching { it.`is`(cmd.selector) }.getOrDefault(false)
                }
                CheerioResult(docId = cmd.docId, flag = flag)
            }
            "tagName" -> {
                val first = nodes.firstOrNull()
                CheerioResult(docId = cmd.docId, text = first?.tagName())
            }
            else -> CheerioResult(docId = cmd.docId)
        }
    }

    private fun estimateUtf8ByteLength(text: String): Long {
        var bytes = 0L
        var i = 0
        val len = text.length
        while (i < len) {
            val c = text[i]
            when {
                c.code < 0x80 -> bytes += 1L
                c.code < 0x800 -> bytes += 2L
                c.isHighSurrogate() && i + 1 < len && text[i + 1].isLowSurrogate() -> {
                    bytes += 4L
                    i += 1
                }
                else -> bytes += 3L
            }
            i += 1
        }
        return bytes
    }

    companion object {
        const val DEFAULT_MAX_DOCUMENTS: Int = 32
        const val DEFAULT_MAX_CUMULATIVE_HTML_BYTES: Long = 16L * 1024L * 1024L
    }
}
