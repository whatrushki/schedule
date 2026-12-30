package app.what.schedule.core.pdf

/**
 * Extracted table from a PDF page.
 * Coordinates use top-down screen space (y = 0 at top of page, increases downward).
 */
data class PdfTable(
    val topY: Double,
    val bottomY: Double,
    val leftX: Double,
    val rightX: Double,
    val rows: List<List<String>>
) {
    val colCount: Int get() = rows.maxOfOrNull { it.size } ?: 0
}

/**
 * Extracted text line outside table regions.
 * Coordinates use top-down screen space (y = 0 at top of page, increases downward).
 */
data class PdfTextLine(
    val topY: Double,
    val bottomY: Double,
    val leftX: Double,
    val rightX: Double,
    val text: String
)

data class PdfPage(
    val width: Double,
    val height: Double,
    val tables: List<PdfTable>,
    val linesOutsideTables: List<PdfTextLine>
)

interface PdfReader {
    fun readPages(bytes: ByteArray): List<PdfPage>
}

class NoOpPdfReader : PdfReader {
    override fun readPages(bytes: ByteArray): List<PdfPage> = emptyList()
}
