package app.what.schedule.core.pdf

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

class JvmPdfReader : PdfReader {
    private val extractor = WordPdfExtractor(::inflateZlib)

    override fun readPages(bytes: ByteArray): List<PdfPage> = extractor.readPages(bytes)

    private fun inflateZlib(input: ByteArray): ByteArray {
        val inflater = Inflater()
        inflater.setInput(input)
        val buffer = ByteArray(4096)
        val out = ByteArrayOutputStream(input.size * 3)
        try {
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count > 0) {
                    out.write(buffer, 0, count)
                } else if (inflater.needsDictionary() || inflater.needsInput()) {
                    break
                }
            }
        } finally {
            inflater.end()
        }
        return out.toByteArray()
    }
}
