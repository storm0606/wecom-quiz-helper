package com.qweexam.app.data.parser

import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import org.w3c.dom.Element

/**
 * .xlsx 解析（OOXML：sharedStrings + 全部工作表），返回二维表（含表头行）。
 * v2.8：
 * - 支持多工作表（按 sheetN 序号排序，不再依赖 zip 条目顺序 / 只看第一个）；
 * - 稀疏构建（跳过空单元格，只按有值的行列生成，避免格式化残留单元格导致稠密矩阵 OOM）；
 * - 安全 XML 解析 + 单条目解压上限（防 XXE / zip bomb）。
 */
object XlsxParser {

    /** 取行数最多的工作表（兼容旧调用） */
    fun parse(data: ByteArray): List<List<String>> = parseAll(data).maxByOrNull { it.size } ?: emptyList()

    /** 解析全部工作表： [工作表][行][列]（含表头行，跳过空表） */
    fun parseAll(data: ByteArray): List<List<List<String>>> {
        val shared = mutableListOf<String>()
        val sheets = mutableListOf<Pair<Int, ByteArray>>()

        ZipInputStream(ByteArrayInputStream(data)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val name = entry.name
                when {
                    name == "xl/sharedStrings.xml" -> {
                        shared.addAll(parseSharedStrings(SafeXml.readEntryLimited(zip)))
                    }
                    name.startsWith("xl/worksheets/") && name.endsWith(".xml") -> {
                        val idx = Regex("(\\d+)\\.xml$").find(name)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                        sheets.add(idx to SafeXml.readEntryLimited(zip))
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return sheets.sortedBy { it.first }
            .map { parseSheet(it.second, shared) }
            .filter { it.isNotEmpty() }
    }

    private fun parseSheet(bytes: ByteArray, shared: List<String>): List<List<String>> {
        val doc = SafeXml.parse(bytes)
        val rowsEl = doc.getElementsByTagName("row")
        // 只记录有非空内容的单元格（格式化产生的空 <c> 不计入行列范围）
        val grid = HashMap<Int, HashMap<Int, String>>()
        for (i in 0 until rowsEl.length) {
            val rowEl = rowsEl.item(i) as Element
            val r = rowEl.getAttribute("r").toIntOrNull() ?: (i + 1)
            val cells = rowEl.getElementsByTagName("c")
            for (j in 0 until cells.length) {
                val c = cells.item(j) as Element
                val ref = c.getAttribute("r")
                val col = if (ref.isEmpty()) (j + 1) else colIndex(ref)
                if (col <= 0) continue
                val type = c.getAttribute("t")
                val vEl = childElement(c, "v")
                val isEl = childElement(c, "is")
                val value = when {
                    type == "s" && vEl != null ->
                        shared.getOrElse(vEl.textContent.toIntOrNull() ?: -1) { "" }
                    type == "inlineStr" && isEl != null -> {
                        val ts = isEl.getElementsByTagName("t")
                        buildString { for (m in 0 until ts.length) append(ts.item(m).textContent) }
                    }
                    vEl != null -> vEl.textContent
                    else -> ""
                }
                if (value.isEmpty()) continue
                grid.getOrPut(r) { HashMap() }[col] = value
            }
        }
        if (grid.isEmpty()) return emptyList()
        val rowIdx = grid.keys.sorted()
        val maxCol = grid.values.maxOfOrNull { it.keys.maxOrNull() ?: 0 } ?: 0
        return rowIdx.map { r ->
            val rowMap = grid[r] ?: emptyMap()
            (1..maxCol).map { c -> rowMap[c] ?: "" }
        }
    }

    private fun parseSharedStrings(bytes: ByteArray): List<String> {
        val doc = SafeXml.parse(bytes)
        val shared = mutableListOf<String>()
        val sis = doc.getElementsByTagName("si")
        for (k in 0 until sis.length) {
            val si = sis.item(k) as Element
            val ts = si.getElementsByTagName("t")
            val sb = StringBuilder()
            for (m in 0 until ts.length) sb.append(ts.item(m).textContent)
            shared.add(sb.toString())
        }
        return shared
    }

    /** 列引用 "A".."ZZ" -> 1.. */
    private fun colIndex(ref: String): Int {
        var col = 0
        for (ch in ref) {
            if (ch.isLetter()) col = col * 26 + (ch.uppercaseChar() - 'A' + 1) else break
        }
        return col
    }

    private fun childElement(parent: Element, name: String): Element? {
        val children = parent.getElementsByTagName(name)
        return if (children.length > 0) children.item(0) as Element else null
    }
}
