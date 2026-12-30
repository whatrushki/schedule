package app.what.schedule.core.pdf

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Minimal pure-Kotlin reader for vector Word-exported PDFs (PDF 1.4–1.7).
 * Supports classic xref tables, compressed xref streams, object streams (/ObjStm),
 * FlateDecode (with PNG predictors 10–15), ToUnicode CMaps, WinAnsiEncoding,
 * and grid table extraction from thin border rectangles / line strokes.
 *
 * Only zlib inflate is injected from the host platform (java.util.zip.Inflater on JVM/Android).
 */
class WordPdfExtractor(
    private val inflate: (ByteArray) -> ByteArray
) {
    fun readPages(bytes: ByteArray): List<PdfPage> {
        if (bytes.size < 16) return emptyList()
        val doc = PdfDocument(bytes, inflate)
        return doc.extractPages()
    }
}

private sealed class PdfObj {
    data object Null : PdfObj()
    data class Bool(val value: Boolean) : PdfObj()
    data class Num(val value: Double) : PdfObj() {
        fun toInt(): Int = value.toInt()
    }
    data class Name(val value: String) : PdfObj()
    data class Str(val bytes: ByteArray) : PdfObj()
    data class Ref(val objNum: Int, val gen: Int) : PdfObj()
    data class Arr(val items: List<PdfObj>) : PdfObj()
    data class Dict(val map: Map<String, PdfObj>) : PdfObj() {
        operator fun get(key: String): PdfObj? = map[key]
        fun name(key: String): String? = (map[key] as? Name)?.value
        fun num(key: String): Double? = (map[key] as? Num)?.value
        fun int(key: String): Int? = (map[key] as? Num)?.toInt()
        fun arr(key: String): List<PdfObj>? = (map[key] as? Arr)?.items
        fun dict(key: String): Dict? = map[key] as? Dict
        fun ref(key: String): Ref? = map[key] as? Ref
    }
    data class Stream(val dict: Dict, val rawData: ByteArray) : PdfObj()
}

private sealed interface XrefEntry {
    data class Uncompressed(val offset: Long) : XrefEntry
    data class Compressed(val objStmNum: Int, val index: Int) : XrefEntry
}

private class PdfLexer(private val data: ByteArray, var pos: Int = 0) {
    private val end = data.size

    fun skipWsAndComments() {
        while (pos < end) {
            val b = data[pos].toInt() and 0xFF
            when {
                b == 0 || b == 9 || b == 10 || b == 12 || b == 13 || b == 32 -> pos++
                b == '%'.code -> {
                    while (pos < end) {
                        val c = data[pos].toInt() and 0xFF
                        pos++
                        if (c == 10 || c == 13) break
                    }
                }
                else -> return
            }
        }
    }

    fun peekByte(): Int = if (pos < end) data[pos].toInt() and 0xFF else -1

    fun readKeyword(): String? {
        skipWsAndComments()
        val start = pos
        while (pos < end && !isDelimOrWs(data[pos].toInt() and 0xFF)) pos++
        return if (pos > start) asciiSlice(data, start, pos) else null
    }

    fun matchKeyword(kw: String): Boolean {
        val saved = pos
        val read = readKeyword()
        if (read == kw) return true
        pos = saved
        return false
    }

    fun parseObject(): PdfObj? {
        skipWsAndComments()
        if (pos >= end) return null
        val b = data[pos].toInt() and 0xFF
        return when (b) {
            '/'.code -> {
                pos++
                val sb = StringBuilder()
                while (pos < end) {
                    val c = data[pos].toInt() and 0xFF
                    if (isDelimOrWs(c)) break
                    if (c == '#'.code && pos + 2 < end) {
                        val h = asciiSlice(data, pos + 1, pos + 3).toIntOrNull(16)
                        if (h != null) {
                            sb.append(h.toChar())
                            pos += 3
                            continue
                        }
                    }
                    sb.append(c.toChar())
                    pos++
                }
                PdfObj.Name(sb.toString())
            }
            '('.code -> PdfObj.Str(readLiteralString())
            '<'.code -> {
                if (pos + 1 < end && data[pos + 1].toInt() == '<'.code) {
                    readDictOrStream()
                } else {
                    PdfObj.Str(readHexString())
                }
            }
            '['.code -> {
                pos++
                val list = mutableListOf<PdfObj>()
                while (pos < end) {
                    skipWsAndComments()
                    if (pos >= end) break
                    if (data[pos].toInt() == ']'.code) {
                        pos++
                        break
                    }
                    val item = parseObject() ?: break
                    list.add(item)
                }
                PdfObj.Arr(list)
            }
            else -> {
                if (b in '0'.code..'9'.code || b == '-'.code || b == '+'.code || b == '.'.code) {
                    val numStr = readToken()
                    val numVal = numStr.toDoubleOrNull() ?: return null
                    // Look ahead for indirect reference: "<int> <int> R"
                    if (numStr.all { it.isDigit() }) {
                        val saved = pos
                        val gStr = readToken()
                        val rKw = readToken()
                        val gInt = gStr.toIntOrNull()
                        if (gInt != null && rKw == "R") {
                            return PdfObj.Ref(numStr.toInt(), gInt)
                        }
                        pos = saved
                    }
                    PdfObj.Num(numVal)
                } else {
                    val tok = readToken()
                    when (tok) {
                        "true" -> PdfObj.Bool(true)
                        "false" -> PdfObj.Bool(false)
                        "null" -> PdfObj.Null
                        "" -> null
                        else -> PdfObj.Name(tok)
                    }
                }
            }
        }
    }

    private fun readDictOrStream(): PdfObj {
        pos += 2 // skip <<
        val map = LinkedHashMap<String, PdfObj>()
        while (pos < end) {
            skipWsAndComments()
            if (pos + 1 < end && data[pos].toInt() == '>'.code && data[pos + 1].toInt() == '>'.code) {
                pos += 2
                break
            }
            val key = parseObject() as? PdfObj.Name ?: break
            val value = parseObject() ?: break
            map[key.value] = value
        }
        val dict = PdfObj.Dict(map)
        val saved = pos
        skipWsAndComments()
        if (pos + 6 <= end && asciiSlice(data, pos, pos + 6) == "stream") {
            pos += 6
            if (pos < end && data[pos].toInt() == 13) pos++
            if (pos < end && data[pos].toInt() == 10) pos++
            val dataStart = pos
            val declaredLen = dict.int("Length")
            val rawData = if (declaredLen != null && declaredLen >= 0 && dataStart + declaredLen <= end) {
                pos = dataStart + declaredLen
                data.copyOfRange(dataStart, dataStart + declaredLen)
            } else {
                val endIdx = findSubarray(data, "endstream".encodeToByteArray(), dataStart)
                if (endIdx >= 0) {
                    var trimmedEnd = endIdx
                    while (trimmedEnd > dataStart && (data[trimmedEnd - 1].toInt() == 10 || data[trimmedEnd - 1].toInt() == 13)) {
                        trimmedEnd--
                    }
                    pos = endIdx + 9
                    data.copyOfRange(dataStart, trimmedEnd)
                } else {
                    data.copyOfRange(dataStart, end)
                }
            }
            return PdfObj.Stream(dict, rawData)
        }
        pos = saved
        return dict
    }

    private fun readToken(): String {
        skipWsAndComments()
        val start = pos
        while (pos < end && !isDelimOrWs(data[pos].toInt() and 0xFF)) pos++
        return asciiSlice(data, start, pos)
    }

    private fun readLiteralString(): ByteArray {
        pos++ // skip '('
        val out = ArrayList<Byte>()
        var depth = 1
        while (pos < end && depth > 0) {
            val c = data[pos++].toInt() and 0xFF
            when (c) {
                '('.code -> {
                    depth++
                    out.add(c.toByte())
                }
                ')'.code -> {
                    depth--
                    if (depth > 0) out.add(c.toByte())
                }
                '\\'.code -> {
                    if (pos >= end) break
                    val next = data[pos++].toInt() and 0xFF
                    when (next) {
                        'n'.code -> out.add(10)
                        'r'.code -> out.add(13)
                        't'.code -> out.add(9)
                        'b'.code -> out.add(8)
                        'f'.code -> out.add(12)
                        '('.code, ')'.code, '\\'.code -> out.add(next.toByte())
                        13 -> if (pos < end && data[pos].toInt() == 10) pos++
                        10 -> Unit
                        in '0'.code..'7'.code -> {
                            var oct = next - '0'.code
                            repeat(2) {
                                if (pos < end) {
                                    val d = data[pos].toInt() and 0xFF
                                    if (d in '0'.code..'7'.code) {
                                        oct = oct * 8 + (d - '0'.code)
                                        pos++
                                    }
                                }
                            }
                            out.add((oct and 0xFF).toByte())
                        }
                        else -> out.add(next.toByte())
                    }
                }
                else -> out.add(c.toByte())
            }
        }
        return out.toByteArray()
    }

    private fun readHexString(): ByteArray {
        pos++ // skip '<'
        val hex = StringBuilder()
        while (pos < end) {
            val c = data[pos++].toInt() and 0xFF
            if (c == '>'.code) break
            if (!isWs(c)) hex.append(c.toChar())
        }
        if (hex.length % 2 == 1) hex.append('0')
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = hex[i * 2].digitToIntOrNull(16) ?: 0
            val lo = hex[i * 2 + 1].digitToIntOrNull(16) ?: 0
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun isWs(b: Int): Boolean =
        b == 0 || b == 9 || b == 10 || b == 12 || b == 13 || b == 32

    private fun isDelimOrWs(b: Int): Boolean =
        isWs(b) || b == '('.code || b == ')'.code || b == '<'.code || b == '>'.code ||
            b == '['.code || b == ']'.code || b == '{'.code || b == '}'.code ||
            b == '/'.code || b == '%'.code
}

private class PdfDocument(
    private val bytes: ByteArray,
    private val inflate: (ByteArray) -> ByteArray
) {
    private val xref = HashMap<Int, XrefEntry>()
    private val objCache = HashMap<Int, PdfObj>()
    private val objStmCache = HashMap<Int, Map<Int, PdfObj>>()
    private var rootRef: PdfObj.Ref? = null

    init {
        parseXrefChain()
        if (rootRef == null || xref.isEmpty()) {
            scanObjectsFallback()
        }
    }

    private fun parseXrefChain() {
        val tailStart = max(0, bytes.size - 2048)
        val idx = findLastSubarray(bytes, "startxref".encodeToByteArray(), tailStart)
        if (idx < 0) return
        val lexer = PdfLexer(bytes, idx + 9)
        var offset = lexer.readKeyword()?.toLongOrNull() ?: return
        val visited = HashSet<Long>()
        while (offset >= 0 && offset < bytes.size && visited.add(offset)) {
            val next = parseXrefAt(offset)
            offset = next ?: break
        }
    }

    private fun parseXrefAt(offset: Long): Long? {
        val lexer = PdfLexer(bytes, offset.toInt())
        lexer.skipWsAndComments()
        if (lexer.matchKeyword("xref")) {
            // Classic xref table
            while (true) {
                val tok = lexer.readKeyword() ?: break
                if (tok == "trailer") break
                val startObj = tok.toIntOrNull() ?: break
                val count = lexer.readKeyword()?.toIntOrNull() ?: break
                for (i in 0 until count) {
                    val offTok = lexer.readKeyword() ?: break
                    lexer.readKeyword() // gen
                    val typeTok = lexer.readKeyword() ?: break
                    if (typeTok == "n") {
                        val objOff = offTok.toLongOrNull()
                        if (objOff != null && (startObj + i) !in xref) {
                            xref[startObj + i] = XrefEntry.Uncompressed(objOff)
                        }
                    }
                }
            }
            val trailer = lexer.parseObject() as? PdfObj.Dict ?: return null
            if (rootRef == null) rootRef = trailer.ref("Root")
            trailer.num("XRefStm")?.toLong()?.let { parseXrefAt(it) }
            return trailer.num("Prev")?.toLong()
        } else {
            // Compressed xref stream object
            lexer.readKeyword() // objNum
            lexer.readKeyword() // gen
            if (!lexer.matchKeyword("obj")) return null
            val stream = lexer.parseObject() as? PdfObj.Stream ?: return null
            if (stream.dict.name("Type") != "XRef") return null
            if (rootRef == null) rootRef = stream.dict.ref("Root")
            val decoded = decodeStream(stream) ?: return null
            val wArr = stream.dict.arr("W")?.mapNotNull { (it as? PdfObj.Num)?.toInt() } ?: return null
            if (wArr.size < 3) return null
            val w0 = wArr[0]
            val w1 = wArr[1]
            val w2 = wArr[2]
            val rowSize = w0 + w1 + w2
            if (rowSize <= 0) return null

            val sizeVal = stream.dict.int("Size") ?: return null
            val indexPairs = stream.dict.arr("Index")?.mapNotNull { (it as? PdfObj.Num)?.toInt() }
                ?.chunked(2)?.filter { it.size == 2 }
                ?: listOf(listOf(0, sizeVal))

            var ptr = 0
            for ((startObj, count) in indexPairs) {
                for (i in 0 until count) {
                    if (ptr + rowSize > decoded.size) break
                    val f0 = if (w0 == 0) 1 else readBigEndianInt(decoded, ptr, w0)
                    val f1 = readBigEndianLong(decoded, ptr + w0, w1)
                    val f2 = readBigEndianInt(decoded, ptr + w0 + w1, w2)
                    ptr += rowSize
                    val objNum = startObj + i
                    when (f0) {
                        1 -> if (objNum !in xref) xref[objNum] = XrefEntry.Uncompressed(f1)
                        2 -> if (objNum !in xref) xref[objNum] = XrefEntry.Compressed(f1.toInt(), f2)
                    }
                }
            }
            return stream.dict.num("Prev")?.toLong()
        }
    }

    private fun scanObjectsFallback() {
        val marker = " obj".encodeToByteArray()
        var pos = 0
        while (pos < bytes.size) {
            val found = findSubarray(bytes, marker, pos)
            if (found < 0) break
            // walk back to parse "<num> <gen> obj"
            var lineStart = found - 1
            while (lineStart > 0 && bytes[lineStart].toInt() != 10 && bytes[lineStart].toInt() != 13) lineStart--
            val header = asciiSlice(bytes, lineStart, found).trim().split(Regex("\\s+"))
            if (header.size >= 2) {
                val objNum = header[header.size - 2].toIntOrNull()
                if (objNum != null && objNum !in xref) {
                    xref[objNum] = XrefEntry.Uncompressed((lineStart + 1).toLong())
                }
            }
            pos = found + marker.size
        }
    }

    private fun resolve(obj: PdfObj?): PdfObj? = when (obj) {
        is PdfObj.Ref -> getObject(obj.objNum)
        else -> obj
    }

    private fun getObject(objNum: Int): PdfObj? {
        objCache[objNum]?.let { return it }
        val entry = xref[objNum] ?: return null
        val parsed: PdfObj? = when (entry) {
            is XrefEntry.Uncompressed -> {
                if (entry.offset < 0 || entry.offset >= bytes.size) return null
                val lexer = PdfLexer(bytes, entry.offset.toInt())
                lexer.readKeyword() // objNum
                lexer.readKeyword() // gen
                if (!lexer.matchKeyword("obj")) null else lexer.parseObject()
            }
            is XrefEntry.Compressed -> {
                val stmMap = getObjectStream(entry.objStmNum)
                stmMap?.get(objNum)
            }
        }
        if (parsed != null) objCache[objNum] = parsed
        return parsed
    }

    private fun getObjectStream(objStmNum: Int): Map<Int, PdfObj>? {
        objStmCache[objStmNum]?.let { return it }
        val stm = getObject(objStmNum) as? PdfObj.Stream ?: return null
        val n = stm.dict.int("N") ?: return null
        val first = stm.dict.int("First") ?: return null
        val decoded = decodeStream(stm) ?: return null
        val headerLexer = PdfLexer(decoded, 0)
        val entries = mutableListOf<Pair<Int, Int>>()
        repeat(n) {
            val num = headerLexer.readKeyword()?.toIntOrNull() ?: return@repeat
            val off = headerLexer.readKeyword()?.toIntOrNull() ?: return@repeat
            entries.add(num to off)
        }
        val map = HashMap<Int, PdfObj>(entries.size)
        for ((num, relOff) in entries) {
            val absOff = first + relOff
            if (absOff in 0 until decoded.size) {
                val obj = PdfLexer(decoded, absOff).parseObject()
                if (obj != null) map[num] = obj
            }
        }
        objStmCache[objStmNum] = map
        return map
    }

    private fun decodeStream(stream: PdfObj.Stream): ByteArray? {
        val filterObj = resolve(stream.dict["Filter"])
        val filters = when (filterObj) {
            is PdfObj.Name -> listOf(filterObj.value)
            is PdfObj.Arr -> filterObj.items.mapNotNull { (resolve(it) as? PdfObj.Name)?.value }
            else -> emptyList()
        }
        var current = stream.rawData
        for (f in filters) {
            current = when (f) {
                "FlateDecode", "Fl" -> {
                    val inflated = runCatching { inflate(current) }.getOrNull() ?: return null
                    val parms = resolve(stream.dict["DecodeParms"])
                    val parmDict = when (parms) {
                        is PdfObj.Dict -> parms
                        is PdfObj.Arr -> parms.items.firstOrNull()?.let { resolve(it) as? PdfObj.Dict }
                        else -> null
                    }
                    val predictor = parmDict?.int("Predictor") ?: 1
                    if (predictor >= 10) {
                        val cols = parmDict?.int("Columns") ?: 1
                        val colors = parmDict?.int("Colors") ?: 1
                        val bpc = parmDict?.int("BitsPerComponent") ?: 8
                        applyPngPredictor(inflated, cols, colors, bpc)
                    } else {
                        inflated
                    }
                }
                else -> return null
            }
        }
        return current
    }

    fun extractPages(): List<PdfPage> {
        val root = (resolve(rootRef) as? PdfObj.Dict) ?: return emptyList()
        val pagesRoot = resolve(root["Pages"]) as? PdfObj.Dict ?: return emptyList()
        val result = mutableListOf<PdfPage>()
        collectPages(pagesRoot, inheritedResources = null, inheritedMediaBox = null, result)
        return result
    }

    private fun collectPages(
        node: PdfObj.Dict,
        inheritedResources: PdfObj.Dict?,
        inheritedMediaBox: List<Double>?,
        out: MutableList<PdfPage>
    ) {
        val resources = (resolve(node["Resources"]) as? PdfObj.Dict) ?: inheritedResources
        val mediaBox = (resolve(node["MediaBox"]) as? PdfObj.Arr)?.items
            ?.mapNotNull { (resolve(it) as? PdfObj.Num)?.value }
            ?.takeIf { it.size >= 4 }
            ?: inheritedMediaBox
        when (node.name("Type")) {
            "Pages" -> {
                val kids = (resolve(node["Kids"]) as? PdfObj.Arr)?.items ?: return
                for (kidRef in kids) {
                    val kid = resolve(kidRef) as? PdfObj.Dict ?: continue
                    collectPages(kid, resources, mediaBox, out)
                }
            }
            "Page" -> {
                val page = parsePage(node, resources, mediaBox ?: listOf(0.0, 0.0, 595.32, 841.92))
                if (page != null) out.add(page)
            }
        }
    }

    private fun parsePage(
        pageDict: PdfObj.Dict,
        resources: PdfObj.Dict?,
        mediaBox: List<Double>
    ): PdfPage? {
        val pageWidth = mediaBox[2] - mediaBox[0]
        val pageHeight = mediaBox[3] - mediaBox[1]
        val fonts = buildFontsMap(resources)

        val contentsObj = resolve(pageDict["Contents"]) ?: return null
        val contentStreams = when (contentsObj) {
            is PdfObj.Stream -> listOf(contentsObj)
            is PdfObj.Arr -> contentsObj.items.mapNotNull { resolve(it) as? PdfObj.Stream }
            else -> emptyList()
        }
        val combined = mutableListOf<Byte>()
        for (stm in contentStreams) {
            val decoded = decodeStream(stm) ?: continue
            for (b in decoded) combined.add(b)
            combined.add(' '.code.toByte())
        }
        if (combined.isEmpty()) return PdfPage(pageWidth, pageHeight, emptyList(), emptyList())

        val interpreter = ContentInterpreter(combined.toByteArray(), fonts, pageHeight)
        interpreter.run()

        val tables = extractTables(interpreter.hSegments, interpreter.vSegments, interpreter.textRuns, pageHeight)
        val tableBboxes = tables.map { listOf(it.leftX, it.topY, it.rightX, it.bottomY) }
        val outsideRuns = interpreter.textRuns.filter { run ->
            val cx = (run.x0 + run.x1) / 2.0
            val cy = (run.topY + run.bottomY) / 2.0
            tableBboxes.none { bb -> cx in (bb[0] - 1.5)..(bb[2] + 1.5) && cy in (bb[1] - 1.5)..(bb[3] + 1.5) }
        }
        val outsideLines = groupRunsIntoLines(outsideRuns)
        return PdfPage(pageWidth, pageHeight, tables, outsideLines)
    }

    private fun buildFontsMap(resources: PdfObj.Dict?): Map<String, PdfFont> {
        val map = HashMap<String, PdfFont>()
        val fontDict = resolve(resources?.get("Font")) as? PdfObj.Dict ?: return map
        for ((name, ref) in fontDict.map) {
            val fd = resolve(ref) as? PdfObj.Dict ?: continue
            val subtype = fd.name("Subtype") ?: ""
            val toUnicodeStm = resolve(fd["ToUnicode"]) as? PdfObj.Stream
            val toUnicode = toUnicodeStm?.let { decodeStream(it) }?.let { parseToUnicodeCMap(it) }
            val isTwoByte = subtype == "Type0" || fd.name("Encoding") == "Identity-H"
            map[name] = PdfFont(isTwoByte = isTwoByte, toUnicode = toUnicode)
        }
        return map
    }

    private fun parseToUnicodeCMap(bytes: ByteArray): Map<Int, String> {
        val text = asciiSlice(bytes, 0, bytes.size)
        val map = HashMap<Int, String>()

        // beginbfchar ... endbfchar
        val bfCharBlock = Regex("""beginbfchar(.*?)endbfchar""", setOf(RegexOption.DOT_MATCHES_ALL))
        val bfCharPair = Regex("""<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>""")
        for (block in bfCharBlock.findAll(text)) {
            for (m in bfCharPair.findAll(block.groupValues[1])) {
                val src = m.groupValues[1].toIntOrNull(16) ?: continue
                map[src] = decodeUtf16BeHex(m.groupValues[2])
            }
        }

        // beginbfrange ... endbfrange
        val bfRangeBlock = Regex("""beginbfrange(.*?)endbfrange""", setOf(RegexOption.DOT_MATCHES_ALL))
        val rangeSimple = Regex("""<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>""")
        val rangeArray = Regex("""<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>\s*\[(.*?)]""", setOf(RegexOption.DOT_MATCHES_ALL))
        val hexItem = Regex("""<([0-9A-Fa-f]+)>""")
        for (block in bfRangeBlock.findAll(text)) {
            val body = block.groupValues[1]
            for (m in rangeArray.findAll(body)) {
                val start = m.groupValues[1].toIntOrNull(16) ?: continue
                val targets = hexItem.findAll(m.groupValues[3]).map { decodeUtf16BeHex(it.groupValues[1]) }.toList()
                targets.forEachIndexed { idx, ch -> map[start + idx] = ch }
            }
            val bodyNoArr = rangeArray.replace(body, "")
            for (m in rangeSimple.findAll(bodyNoArr)) {
                val start = m.groupValues[1].toIntOrNull(16) ?: continue
                val end = m.groupValues[2].toIntOrNull(16) ?: continue
                val baseHex = m.groupValues[3]
                if (end < start || end - start > 4096) continue
                val baseCode = baseHex.toIntOrNull(16) ?: continue
                for (i in 0..(end - start)) {
                    val code = baseCode + i
                    if (baseHex.length <= 4) {
                        map[start + i] = code.toChar().toString()
                    } else {
                        val padded = code.toString(16).padStart(baseHex.length, '0')
                        map[start + i] = decodeUtf16BeHex(padded)
                    }
                }
            }
        }
        return map
    }
}

private class PdfFont(
    private val isTwoByte: Boolean,
    private val toUnicode: Map<Int, String>?
) {
    fun decode(bytes: ByteArray): String {
        val sb = StringBuilder()
        if (isTwoByte && toUnicode != null) {
            var i = 0
            while (i + 1 < bytes.size) {
                val code = ((bytes[i].toInt() and 0xFF) shl 8) or (bytes[i + 1].toInt() and 0xFF)
                val mapped = toUnicode[code]
                if (mapped != null) sb.append(mapped)
                else if (code in 0x20..0x7E) sb.append(code.toChar())
                i += 2
            }
            return sb.toString()
        }
        for (b in bytes) {
            val code = b.toInt() and 0xFF
            val mapped = toUnicode?.get(code)
            if (mapped != null) sb.append(mapped)
            else sb.append(WIN_ANSI_MAP[code] ?: code.toChar())
        }
        return sb.toString()
    }
}

private data class Segment(val fixed: Double, val start: Double, val end: Double)
private data class TextRun(
    val x0: Double,
    val x1: Double,
    val topY: Double,
    val bottomY: Double,
    val fontSize: Double,
    val text: String
)

private class ContentInterpreter(
    private val data: ByteArray,
    private val fonts: Map<String, PdfFont>,
    private val pageHeight: Double
) {
    val hSegments = mutableListOf<Segment>()
    val vSegments = mutableListOf<Segment>()
    val textRuns = mutableListOf<TextRun>()

    private data class Matrix(val a: Double, val b: Double, val c: Double, val d: Double, val e: Double, val f: Double) {
        fun transform(x: Double, y: Double): Pair<Double, Double> =
            (a * x + c * y + e) to (b * x + d * y + f)

        fun concat(m: Matrix): Matrix = Matrix(
            a = a * m.a + c * m.b,
            b = b * m.a + d * m.b,
            c = a * m.c + c * m.d,
            d = b * m.c + d * m.d,
            e = a * m.e + c * m.f + e,
            f = b * m.e + d * m.f + f
        )

        companion object {
            val IDENTITY = Matrix(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
        }
    }

    private data class GraphicsState(val ctm: Matrix, val fontName: String?, val fontSize: Double)

    private val stack = ArrayDeque<GraphicsState>()
    private var ctm = Matrix.IDENTITY
    private var fontName: String? = null
    private var fontSize = 10.0
    private var leading = 0.0
    private var tm = Matrix.IDENTITY
    private var tlm = Matrix.IDENTITY
    private var inText = false

    private val pendingRects = mutableListOf<DoubleArray>() // x, y, w, h in user space
    private val pendingLines = mutableListOf<DoubleArray>() // x1, y1, x2, y2 in user space
    private var curX = 0.0
    private var curY = 0.0

    fun run() {
        val lexer = PdfLexer(data, 0)
        val operands = mutableListOf<PdfObj>()
        while (lexer.pos < data.size) {
            lexer.skipWsAndComments()
            if (lexer.pos >= data.size) break
            val b = lexer.peekByte()
            if (b < 0) break
            if (b == '/'.code || b == '('.code || b == '<'.code || b == '['.code ||
                b in '0'.code..'9'.code || b == '-'.code || b == '+'.code || b == '.'.code
            ) {
                val obj = lexer.parseObject()
                if (obj != null) operands.add(obj)
                continue
            }
            val op = lexer.readKeyword() ?: break
            if (op == "true" || op == "false" || op == "null") {
                operands.add(if (op == "null") PdfObj.Null else PdfObj.Bool(op == "true"))
                continue
            }
            handleOperator(op, operands)
            operands.clear()
        }
    }

    private fun handleOperator(op: String, args: List<PdfObj>) {
        when (op) {
            "q" -> stack.addLast(GraphicsState(ctm, fontName, fontSize))
            "Q" -> if (stack.isNotEmpty()) {
                val prev = stack.removeLast()
                ctm = prev.ctm
                fontName = prev.fontName
                fontSize = prev.fontSize
            }
            "cm" -> if (args.size >= 6) {
                val m = Matrix(num(args, 0), num(args, 1), num(args, 2), num(args, 3), num(args, 4), num(args, 5))
                ctm = ctm.concat(m)
            }
            "BT" -> {
                inText = true
                tm = Matrix.IDENTITY
                tlm = Matrix.IDENTITY
            }
            "ET" -> inText = false
            "Tf" -> if (args.size >= 2) {
                fontName = (args[0] as? PdfObj.Name)?.value
                fontSize = num(args, 1).let { if (it <= 0) 10.0 else it }
            }
            "TL" -> if (args.isNotEmpty()) leading = num(args, 0)
            "Tm" -> if (args.size >= 6) {
                tm = Matrix(num(args, 0), num(args, 1), num(args, 2), num(args, 3), num(args, 4), num(args, 5))
                tlm = tm
            }
            "Td" -> if (args.size >= 2) {
                tlm = tlm.concat(Matrix(1.0, 0.0, 0.0, 1.0, num(args, 0), num(args, 1)))
                tm = tlm
            }
            "TD" -> if (args.size >= 2) {
                val ty = num(args, 1)
                leading = -ty
                tlm = tlm.concat(Matrix(1.0, 0.0, 0.0, 1.0, num(args, 0), ty))
                tm = tlm
            }
            "T*" -> {
                tlm = tlm.concat(Matrix(1.0, 0.0, 0.0, 1.0, 0.0, -leading))
                tm = tlm
            }
            "Tj" -> if (inText && args.isNotEmpty()) {
                val raw = (args[0] as? PdfObj.Str)?.bytes ?: return
                emitText(decodeWithFont(raw))
            }
            "TJ" -> if (inText && args.isNotEmpty()) {
                val arr = (args[0] as? PdfObj.Arr)?.items ?: return
                val sb = StringBuilder()
                for (item in arr) {
                    when (item) {
                        is PdfObj.Str -> sb.append(decodeWithFont(item.bytes))
                        is PdfObj.Num -> if (item.value < -180.0) sb.append(' ')
                        else -> Unit
                    }
                }
                emitText(sb.toString())
            }
            "'" -> if (inText && args.isNotEmpty()) {
                tlm = tlm.concat(Matrix(1.0, 0.0, 0.0, 1.0, 0.0, -leading))
                tm = tlm
                val raw = (args[0] as? PdfObj.Str)?.bytes ?: return
                emitText(decodeWithFont(raw))
            }
            "\"" -> if (inText && args.size >= 3) {
                tlm = tlm.concat(Matrix(1.0, 0.0, 0.0, 1.0, 0.0, -leading))
                tm = tlm
                val raw = (args[2] as? PdfObj.Str)?.bytes ?: return
                emitText(decodeWithFont(raw))
            }
            "re" -> if (args.size >= 4) {
                pendingRects.add(doubleArrayOf(num(args, 0), num(args, 1), num(args, 2), num(args, 3)))
            }
            "m" -> if (args.size >= 2) {
                curX = num(args, 0)
                curY = num(args, 1)
            }
            "l" -> if (args.size >= 2) {
                val nx = num(args, 0)
                val ny = num(args, 1)
                pendingLines.add(doubleArrayOf(curX, curY, nx, ny))
                curX = nx
                curY = ny
            }
            "f", "f*", "F", "B", "B*", "b", "b*", "S", "s" -> {
                flushPath(isStroke = op == "S" || op == "s" || op == "B" || op == "B*" || op == "b" || op == "b*")
            }
            "n", "W", "W*" -> {
                // Clipping or no-paint path — clear pending geometry so page clip rects don't become table borders
                if (op == "n") {
                    pendingRects.clear()
                    pendingLines.clear()
                }
            }
        }
    }

    private fun flushPath(isStroke: Boolean) {
        for (r in pendingRects) {
            val (x0, y0) = ctm.transform(r[0], r[1])
            val (x1, y1) = ctm.transform(r[0] + r[2], r[1] + r[3])
            val minX = min(x0, x1)
            val maxX = max(x0, x1)
            val minY = min(y0, y1)
            val maxY = max(y0, y1)
            val w = maxX - minX
            val h = maxY - minY
            if (isStroke && w > 8.0 && h > 6.0 && w < 580.0 && h < 820.0) {
                addHorizontal(minY, minX, maxX)
                addHorizontal(maxY, minX, maxX)
                addVertical(minX, minY, maxY)
                addVertical(maxX, minY, maxY)
            } else if (w <= 3.5 && h >= 8.0) {
                addVertical((minX + maxX) / 2.0, minY, maxY)
            } else if (h <= 3.5 && w >= 12.0) {
                addHorizontal((minY + maxY) / 2.0, minX, maxX)
            }
        }
        if (isStroke) {
            for (ln in pendingLines) {
                val (x0, y0) = ctm.transform(ln[0], ln[1])
                val (x1, y1) = ctm.transform(ln[2], ln[3])
                if (abs(y0 - y1) <= 1.5 && abs(x1 - x0) >= 12.0) {
                    addHorizontal((y0 + y1) / 2.0, min(x0, x1), max(x0, x1))
                } else if (abs(x0 - x1) <= 1.5 && abs(y1 - y0) >= 8.0) {
                    addVertical((x0 + x1) / 2.0, min(y0, y1), max(y0, y1))
                }
            }
        }
        pendingRects.clear()
        pendingLines.clear()
    }

    private fun addHorizontal(pdfY: Double, x0: Double, x1: Double) {
        val topY = pageHeight - pdfY
        if (topY in 2.0..(pageHeight - 2.0)) {
            hSegments.add(Segment(topY, x0, x1))
        }
    }

    private fun addVertical(x: Double, pdfY0: Double, pdfY1: Double) {
        val yTop = pageHeight - pdfY1
        val yBot = pageHeight - pdfY0
        if (yBot - yTop >= 6.0) {
            vSegments.add(Segment(x, yTop, yBot))
        }
    }

    private fun decodeWithFont(bytes: ByteArray): String {
        val f = fontName?.let { fonts[it] }
        return f?.decode(bytes) ?: bytes.decodeToString()
    }

    private fun emitText(text: String) {
        if (text.isEmpty()) return
        val combined = ctm.concat(tm)
        val effSize = max(1.0, fontSize * kotlin.math.hypot(combined.a, combined.b))
        val (x0, pdfY) = combined.transform(0.0, 0.0)
        // Approximate width (Word PDFs typically split runs closely; exact x1 comes from next run)
        val approxWidth = text.length * effSize * 0.48
        val baselineTopY = pageHeight - pdfY
        val topY = baselineTopY - effSize * 0.85
        val bottomY = baselineTopY + effSize * 0.2
        if (text.any { !it.isWhitespace() }) {
            textRuns.add(TextRun(x0, x0 + approxWidth, topY, bottomY, effSize, text))
        }
        tm = tm.concat(Matrix(1.0, 0.0, 0.0, 1.0, approxWidth / max(0.01, kotlin.math.hypot(combined.a, combined.b)), 0.0))
    }

    private fun num(args: List<PdfObj>, idx: Int): Double = (args[idx] as? PdfObj.Num)?.value ?: 0.0
}

private fun extractTables(
    hSegments: List<Segment>,
    vSegments: List<Segment>,
    allRuns: List<TextRun>,
    @Suppress("UNUSED_PARAMETER") pageHeight: Double
): List<PdfTable> {
    if (hSegments.size < 2 || vSegments.size < 2) return emptyList()

    // Merge touching/overlapping H segments at same Y (tol 2.2pt)
    val mergedH = mergeSegments(hSegments, coordTol = 2.2, gapTol = 4.0)
    val mergedV = mergeSegments(vSegments, coordTol = 2.2, gapTol = 4.0)

    // Connected components of intersecting H and V segments
    val hCount = mergedH.size
    val total = hCount + mergedV.size
    val parent = IntArray(total) { it }
    fun find(x: Int): Int {
        var r = x
        while (parent[r] != r) r = parent[r]
        var c = x
        while (parent[c] != r) {
            val n = parent[c]
            parent[c] = r
            c = n
        }
        return r
    }
    fun union(a: Int, b: Int) {
        val ra = find(a)
        val rb = find(b)
        if (ra != rb) parent[ra] = rb
    }

    val intersectTol = 4.5
    for (hi in mergedH.indices) {
        val h = mergedH[hi]
        for (vi in mergedV.indices) {
            val v = mergedV[vi]
            if (v.fixed in (h.start - intersectTol)..(h.end + intersectTol) &&
                h.fixed in (v.start - intersectTol)..(v.end + intersectTol)
            ) {
                union(hi, hCount + vi)
            }
        }
    }

    val compH = HashMap<Int, MutableList<Segment>>()
    val compV = HashMap<Int, MutableList<Segment>>()
    for (hi in mergedH.indices) compH.getOrPut(find(hi)) { mutableListOf() }.add(mergedH[hi])
    for (vi in mergedV.indices) compV.getOrPut(find(hCount + vi)) { mutableListOf() }.add(mergedV[vi])

    val tables = mutableListOf<PdfTable>()
    for ((root, hs) in compH) {
        val vs = compV[root] ?: continue
        val ys = clusterValues(hs.map { it.fixed }, tol = 3.0)
        val xs = clusterValues(vs.map { it.fixed }, tol = 3.0)
        if (ys.size < 3 || xs.size < 4) continue // at least 2 rows and 3 columns

        val rowCount = ys.size - 1
        val colCount = xs.size - 1
        val leftX = xs.first()
        val rightX = xs.last()
        val topY = ys.first()
        val bottomY = ys.last()

        // Filter runs belonging to this table
        val tableRuns = allRuns.filter { run ->
            val cx = (run.x0 + run.x1) / 2.0
            val cy = (run.topY + run.bottomY) / 2.0
            cx in (leftX - 1.5)..(rightX + 1.5) && cy in (topY - 1.5)..(bottomY + 1.5)
        }
        if (tableRuns.isEmpty()) continue

        // Map runs into (rowTop, colLeft) respecting merged cells (walk up/left if no border separates)
        val grid = Array(rowCount) { Array(colCount) { mutableListOf<TextRun>() } }
        for (run in tableRuns) {
            val cy = (run.topY + run.bottomY) / 2.0
            val cx = min(max(run.x0 + 1.0, leftX + 0.5), rightX - 0.5)
            var r = findBucket(ys, cy)
            val c = findBucket(xs, cx)
            if (r < 0 || c < 0) continue

            // Walk upward across merged rows when no horizontal border separates (r-1, c) and (r, c)
            val cellMidX = (xs[c] + xs[c + 1]) / 2.0
            while (r > 0 && !hasHorizontalBorder(hs, ys[r], cellMidX)) {
                r--
            }
            grid[r][c].add(run)
        }

        val rows = (0 until rowCount).map { r ->
            (0 until colCount).map { c ->
                val runs = grid[r][c]
                if (runs.isEmpty()) "" else groupRunsIntoLines(runs).joinToString("\n") { it.text }.trim()
            }
        }
        tables.add(PdfTable(topY, bottomY, leftX, rightX, rows))
    }

    return tables.sortedBy { it.topY }
}

private fun hasHorizontalBorder(hs: List<Segment>, targetY: Double, x: Double): Boolean =
    hs.any { abs(it.fixed - targetY) <= 3.5 && x in (it.start - 2.0)..(it.end + 2.0) }

private fun findBucket(sortedBounds: List<Double>, value: Double): Int {
    for (i in 0 until sortedBounds.size - 1) {
        if (value >= sortedBounds[i] - 1.5 && value <= sortedBounds[i + 1] + 1.5) return i
    }
    return -1
}

private fun clusterValues(values: List<Double>, tol: Double): List<Double> {
    if (values.isEmpty()) return emptyList()
    val sorted = values.sorted()
    val out = mutableListOf<Double>()
    var sum = sorted[0]
    var count = 1
    for (i in 1 until sorted.size) {
        if (sorted[i] - (sum / count) <= tol) {
            sum += sorted[i]
            count++
        } else {
            out.add(sum / count)
            sum = sorted[i]
            count = 1
        }
    }
    out.add(sum / count)
    return out
}

private fun mergeSegments(segments: List<Segment>, coordTol: Double, gapTol: Double): List<Segment> {
    if (segments.isEmpty()) return emptyList()
    val sorted = segments.sortedWith(compareBy({ it.fixed }, { it.start }))
    val result = mutableListOf<Segment>()
    for (s in sorted) {
        val last = result.lastOrNull()
        if (last != null && abs(last.fixed - s.fixed) <= coordTol && s.start <= last.end + gapTol) {
            result[result.lastIndex] = Segment(
                fixed = (last.fixed + s.fixed) / 2.0,
                start = min(last.start, s.start),
                end = max(last.end, s.end)
            )
        } else {
            result.add(s)
        }
    }
    return result
}

private fun groupRunsIntoLines(runs: List<TextRun>): List<PdfTextLine> {
    if (runs.isEmpty()) return emptyList()
    val sorted = runs.sortedWith(compareBy({ it.topY }, { it.x0 }))
    val lineGroups = mutableListOf<MutableList<TextRun>>()
    for (run in sorted) {
        val cy = (run.topY + run.bottomY) / 2.0
        val matching = lineGroups.firstOrNull { grp ->
            val ref = grp.first()
            val refCy = (ref.topY + ref.bottomY) / 2.0
            abs(cy - refCy) <= max(3.0, ref.fontSize * 0.45)
        }
        if (matching != null) matching.add(run)
        else lineGroups.add(mutableListOf(run))
    }

    return lineGroups.map { grp ->
        grp.sortBy { it.x0 }
        val sb = StringBuilder()
        var prevEnd = Double.NEGATIVE_INFINITY
        var prevFont = 10.0
        for (run in grp) {
            val cleaned = run.text
            if (sb.isNotEmpty() && !sb.last().isWhitespace() && !cleaned.first().isWhitespace()) {
                val gap = run.x0 - prevEnd
                if (gap > prevFont * 0.25 && cleaned.first() !in listOf(',', '.', ':', ';', ')', '-')) {
                    sb.append(' ')
                }
            }
            sb.append(cleaned)
            prevEnd = run.x1
            prevFont = run.fontSize
        }
        val text = sb.toString().replace('\u00A0', ' ').replace(Regex("""\s+"""), " ").trim()
        PdfTextLine(
            topY = grp.minOf { it.topY },
            bottomY = grp.maxOf { it.bottomY },
            leftX = grp.minOf { it.x0 },
            rightX = grp.maxOf { it.x1 },
            text = text
        )
    }.filter { it.text.isNotEmpty() }.sortedBy { it.topY }
}

private fun applyPngPredictor(raw: ByteArray, columns: Int, colors: Int, bpc: Int): ByteArray {
    val bytesPerPixel = max(1, (colors * bpc + 7) / 8)
    val rowLen = (columns * colors * bpc + 7) / 8
    val stride = rowLen + 1
    if (rowLen <= 0 || raw.size < stride) return raw
    val rows = raw.size / stride
    val out = ByteArray(rows * rowLen)
    for (r in 0 until rows) {
        val filter = raw[r * stride].toInt() and 0xFF
        val srcOff = r * stride + 1
        val dstOff = r * rowLen
        val prevOff = (r - 1) * rowLen
        for (i in 0 until rowLen) {
            val x = raw[srcOff + i].toInt() and 0xFF
            val a = if (i >= bytesPerPixel) out[dstOff + i - bytesPerPixel].toInt() and 0xFF else 0
            val b = if (r > 0) out[prevOff + i].toInt() and 0xFF else 0
            val c = if (r > 0 && i >= bytesPerPixel) out[prevOff + i - bytesPerPixel].toInt() and 0xFF else 0
            val decoded = when (filter) {
                0 -> x
                1 -> (x + a) and 0xFF
                2 -> (x + b) and 0xFF
                3 -> (x + ((a + b) ushr 1)) and 0xFF
                4 -> (x + paeth(a, b, c)) and 0xFF
                else -> x
            }
            out[dstOff + i] = decoded.toByte()
        }
    }
    return out
}

private fun paeth(a: Int, b: Int, c: Int): Int {
    val p = a + b - c
    val pa = abs(p - a)
    val pb = abs(p - b)
    val pc = abs(p - c)
    return when {
        pa <= pb && pa <= pc -> a
        pb <= pc -> b
        else -> c
    }
}

private fun decodeUtf16BeHex(hex: String): String {
    val clean = if (hex.length % 2 == 1) "0$hex" else hex
    if (clean.length == 2) return (clean.toInt(16) and 0xFF).toChar().toString()
    val sb = StringBuilder()
    var i = 0
    while (i + 3 < clean.length) {
        val codeUnit = clean.substring(i, i + 4).toIntOrNull(16) ?: 0
        sb.append(codeUnit.toChar())
        i += 4
    }
    return sb.toString()
}

private fun readBigEndianInt(data: ByteArray, offset: Int, len: Int): Int {
    var v = 0
    for (i in 0 until len) {
        v = (v shl 8) or (data[offset + i].toInt() and 0xFF)
    }
    return v
}

private fun readBigEndianLong(data: ByteArray, offset: Int, len: Int): Long {
    var v = 0L
    for (i in 0 until len) {
        v = (v shl 8) or (data[offset + i].toLong() and 0xFFL)
    }
    return v
}

private fun asciiSlice(data: ByteArray, start: Int, end: Int): String {
    val s = max(0, start)
    val e = min(data.size, end)
    if (e <= s) return ""
    val chars = CharArray(e - s) { (data[s + it].toInt() and 0xFF).toChar() }
    return chars.concatToString()
}

private fun findSubarray(haystack: ByteArray, needle: ByteArray, startIndex: Int): Int {
    if (needle.isEmpty()) return startIndex
    val limit = haystack.size - needle.size
    var i = max(0, startIndex)
    while (i <= limit) {
        var matched = true
        for (j in needle.indices) {
            if (haystack[i + j] != needle[j]) {
                matched = false
                break
            }
        }
        if (matched) return i
        i++
    }
    return -1
}

private fun findLastSubarray(haystack: ByteArray, needle: ByteArray, startIndex: Int): Int {
    if (needle.isEmpty()) return haystack.size
    val limit = haystack.size - needle.size
    val minIdx = max(0, startIndex)
    var i = limit
    while (i >= minIdx) {
        var matched = true
        for (j in needle.indices) {
            if (haystack[i + j] != needle[j]) {
                matched = false
                break
            }
        }
        if (matched) return i
        i--
    }
    return -1
}

private val WIN_ANSI_MAP: Map<Int, Char> = mapOf(
    0x80 to '\u20AC', 0x82 to '\u201A', 0x84 to '\u201E', 0x85 to '\u2026',
    0x8B to '\u2039', 0x91 to '\u2018', 0x92 to '\u2019', 0x93 to '\u201C',
    0x94 to '\u201D', 0x95 to '\u2022', 0x96 to '\u2013', 0x97 to '\u2014',
    0x9B to '\u203A', 0xA0 to ' ', 0xAB to '\u00AB', 0xBB to '\u00BB',
    0xB7 to '\u00B7', 0xB9 to '\u2116'
)
