package com.qweexam.app.data.parser

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Document
import org.xml.sax.InputSource

/**
 * XML / ZIP 解析安全辅助（v2.8）：
 * - 禁用 DOCTYPE 与外部实体，屏蔽外部实体解析（防 XXE / 实体扩展 / Billion Laughs）；
 * - ZIP 条目读取设上限（防 zip bomb 导致 OOM）。
 * 各 XML 实现支持的特性不同，逐个 try 设置，不支持的忽略。
 */
internal object SafeXml {

    /** 单个压缩条目解压后上限（题库表格 XML 远小于此值） */
    const val MAX_ENTRY_BYTES = 32 * 1024 * 1024

    fun parse(bytes: ByteArray): Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        runCatching { factory.isXIncludeAware = false }
        runCatching { factory.isExpandEntityReferences = false }
        val builder = factory.newDocumentBuilder()
        // 即使实现未支持上面的 feature，也通过空 EntityResolver 阻断外部实体读取
        builder.setEntityResolver { _, _ -> InputSource(ByteArrayInputStream(ByteArray(0))) }
        return builder.parse(ByteArrayInputStream(bytes))
    }

    /** 读取当前 ZIP 条目，超过 [maxBytes] 抛异常（防止解压炸弹） */
    fun readEntryLimited(zip: ZipInputStream, maxBytes: Int = MAX_ENTRY_BYTES): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = zip.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) {
                throw IllegalArgumentException("文件内容过大，已中止解析（上限 ${maxBytes / 1024 / 1024}MB）")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
