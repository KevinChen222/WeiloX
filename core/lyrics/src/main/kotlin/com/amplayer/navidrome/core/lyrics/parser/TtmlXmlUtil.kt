package com.amplayer.navidrome.core.lyrics.parser

import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource

/**
 * Lightweight namespace-aware DOM helpers used by [TtmlLyricsParser].
 */
internal object TtmlXmlUtil {

    fun parseXmlDocument(xml: String): Document? = runCatching {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
    }.getOrNull()

    fun stripWrappingParens(text: String): String =
        if (text.startsWith("(") && text.endsWith(")") && text.length >= 2) {
            text.substring(1, text.length - 1).trim()
        } else {
            text
        }
}

internal fun Element.localOrTagName(): String =
    localName ?: tagName.substringAfter(':')

internal fun Element.attrByLocalName(local: String): String? {
    val attrs = attributes ?: return null
    for (i in 0 until attrs.length) {
        val attr = attrs.item(i)
        val name = attr.localName ?: attr.nodeName.substringAfter(':')
        if (name.equals(local, ignoreCase = true)) return attr.nodeValue
    }
    return null
}

internal fun Element.directChildElements(): List<Element> {
    val list = ArrayList<Element>()
    val children = childNodes
    for (i in 0 until children.length) {
        val child = children.item(i)
        if (child.nodeType == Node.ELEMENT_NODE) list.add(child as Element)
    }
    return list
}

internal fun Element.findElementsByLocalName(targetLocal: String): List<Element> {
    val result = ArrayList<Element>()
    fun walk(node: Node) {
        val children = node.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child.nodeType == Node.ELEMENT_NODE) {
                val el = child as Element
                if (el.localOrTagName().equals(targetLocal, ignoreCase = true)) result.add(el)
                walk(el)
            }
        }
    }
    walk(this)
    return result
}
