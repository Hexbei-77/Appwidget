package com.hexbei.appwidget.data

import com.hexbei.appwidget.PdfCourseParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/** Local extraction for DOCX and CSV; parsing rules are shared with the PDF text fallback. */
object CourseFileParser {
    private const val MAX_DOCX_XML_BYTES = 10 * 1024 * 1024

    fun parse(extension: String, bytes: ByteArray): List<Course> = when (extension.lowercase()) {
        "docx" -> PdfCourseParser.parseTextLines(docxToText(bytes))
        "csv" -> PdfCourseParser.parseTextLines(csvToText(bytes))
        else -> emptyList()
    }

    private fun docxToText(bytes: ByteArray): String {
        var xml: String? = null
        ZipInputStream(ByteArrayInputStream(bytes)).use { zin ->
            var entry = zin.nextEntry
            while (entry != null) {
                if (entry.name == "word/document.xml") {
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val count = zin.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_DOCX_XML_BYTES) throw IllegalArgumentException("DOCX 正文超过大小限制")
                        out.write(buffer, 0, count)
                    }
                    xml = out.toByteArray().toString(Charsets.UTF_8)
                    break
                }
                entry = zin.nextEntry
            }
        }
        val source = xml ?: throw IllegalArgumentException("文件不是有效的 DOCX 课表")
        return source.replace(Regex("</w:p>"), "\n")
            .replace(Regex("<[^>]+>"), "")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
    }

    private fun csvToText(bytes: ByteArray): String = bytes.toString(Charsets.UTF_8)
        .removePrefix("\uFEFF")
        .lineSequence()
        .joinToString("\n") { it.replace(Regex("[,;\\t]"), " ") }
}
