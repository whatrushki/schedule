package app.what.schedule.sfedu

import app.what.schedule.sfedu.grade.SfeduProfileParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class SfeduProfileParserTest {

    @Test
    fun parsesStudentProfileHtml() {
        val html = """
            <html>
              <body>
                <div id="username">Иванов Иван Иванович</div>
                <div id="profileInfo">
                  <div class="clearFix">
                    <span class="label">Подразделение:</span>
                    <span class="content">Институт математики, механики и компьютерных наук</span>
                  </div>
                  <div class="clearFix">
                    <span class="label">Направление:</span>
                    <span class="content">Прикладная математика и информатика</span>
                  </div>
                  <div class="clearFix">
                    <span class="label">Курс и группа:</span>
                    <span class="content">Бакалавриат, 2 курс, 5 группа</span>
                  </div>
                  <div class="clearFix">
                    <span class="label">E-Mail:</span>
                    <span class="content">ivanov@sfedu.ru</span>
                  </div>
                </div>
              </body>
            </html>
        """.trimIndent()

        val parsed = SfeduProfileParser.parse(html)
        assertNotNull(parsed)
        assertEquals("Иванов Иван Иванович", parsed.fullName)
        assertEquals("Институт математики, механики и компьютерных наук", parsed.faculty)
        assertEquals("Прикладная математика и информатика", parsed.direction)
        assertEquals("Бакалавриат", parsed.degree)
        assertEquals(2, parsed.course)
        assertEquals("5 группа", parsed.group)
        assertEquals("ivanov@sfedu.ru", parsed.email)
    }
}
