package app.what.schedule.features.insts.sfedu.domain.models

import app.what.domain.models.NewListItem
import app.what.foundation.data.RemoteState
import app.what.schedule.sfedu.grade.SfeduGradeDiscipline
import app.what.schedule.sfedu.grade.SfeduGradeDisciplineDetail
import app.what.schedule.sfedu.grade.SfeduGradeSemester

data class SfeduState(
    val token: String? = null,
    val isValidating: Boolean = false,
    val tokenError: String? = null,

    // Student profile info
    val studentName: String? = null,
    val studentGroup: String? = null,
    val studentDirection: String? = null,
    val facultyName: String? = null,
    val courseNum: Int? = null,
    val degree: String? = null,
    val email: String? = null,
    val recordBook: String? = null,

    // BRS Grades & Disciplines
    val disciplinesFetchState: RemoteState = RemoteState.Idle,
    val disciplines: List<SfeduGradeDiscipline> = emptyList(),
    val marks: Map<String, String> = emptyMap(),

    val semesters: List<SfeduGradeSemester> = emptyList(),
    val selectedSemesterId: Int? = null,
    val semesterDisciplines: Map<Int, List<SfeduGradeDiscipline>> = emptyMap(),
    val semesterMarks: Map<Int, Map<String, String>> = emptyMap(),

    val disciplineDetailFetchState: RemoteState = RemoteState.Idle,
    val disciplineDetail: SfeduGradeDisciplineDetail? = null,

    // News
    val newsFetchState: RemoteState = RemoteState.Idle,
    val news: List<NewListItem> = emptyList()
) {
    val isAuthorized: Boolean get() = !token.isNullOrBlank()

    val currentSemesterDisciplines: List<SfeduGradeDiscipline>
        get() {
            val semId = selectedSemesterId ?: return disciplines
            return semesterDisciplines[semId]
                ?: disciplines.filter { it.SemesterID == semId }
        }

    val currentSemesterMarks: Map<String, String>
        get() = selectedSemesterId?.let { semesterMarks[it] } ?: marks

    val displayStudentName: String
        get() = studentName?.takeIf { it.isNotBlank() } ?: "Студент ЮФУ"

    val displayShortName: String
        get() {
            val full = displayStudentName.trim()
            val parts = full.split("\\s+".toRegex()).filter { it.isNotBlank() }
            if (parts.size >= 3) {
                val p1 = parts[1].lowercase()
                val p2 = parts[2].lowercase()
                return when {
                    p1.endsWith("ич") || p1.endsWith("на") -> "${parts[0]} ${parts[2]}"
                    p2.endsWith("ич") || p2.endsWith("на") -> "${parts[1]} ${parts[0]}"
                    else -> "${parts[0]} ${parts[1]}"
                }
            } else if (parts.size == 2) {
                return "${parts[0]} ${parts[1]}"
            }
            return full
        }

    val displayDirection: String?
        get() = studentDirection?.takeIf { it.isNotBlank() }

    val displayGroup: String?
        get() = studentGroup?.takeIf { it.isNotBlank() }

    val displayFaculty: String?
        get() = facultyName?.takeIf { it.isNotBlank() }

    val displayCourse: Int?
        get() = courseNum

    val displayDegree: String?
        get() = when (degree?.trim()?.lowercase()) {
            "bachelor" -> "Бакалавриат"
            "master" -> "Магистратура"
            "specialist" -> "Специалитет"
            else -> degree?.takeIf { it.isNotBlank() }
        }

    val displayEmail: String?
        get() = email?.takeIf { it.isNotBlank() }

    val averageRate: Double?
        get() {
            val list = currentSemesterDisciplines.filter { it.MaxCurrentRate > 0 }
            if (list.isEmpty()) return null
            return list.sumOf { it.Rate }.toDouble() / list.size
        }

    val examCount: Int
        get() = currentSemesterDisciplines.count { it.Type == "exam" }

    val creditCount: Int
        get() = currentSemesterDisciplines.count {
            it.Type == "credit" || it.Type == "credit_grade" || it.Type == "grading_credit"
        }
}
