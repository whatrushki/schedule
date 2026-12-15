package app.what.schedule.dgtu.models

import app.what.schedule.core.utils.LocalDateSerializer
import app.what.schedule.core.utils.LocalDateTimeSerializer
import app.what.schedule.core.utils.parseMonth
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.datetime.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime


@Serializable
data class ApiResponse<T>(
    @SerialName("data") val _data: T? = null,
    val state: Int = 1,
    val msg: String? = null,
    val time: Float? = null
) {
    val data: T get() = _data!!
}

object DGTUApi {
    object Auth {
        @Serializable
        data class Login(
            val userName: String,
            val password: String,
            val fingerprint: String,
            val isParent: Boolean = false,
            val captchaKey: String = "",
            val captchaCode: String = "",
            val redirect: Boolean = false
        )
        
        @Serializable
        data class LoginResponse(
            val userName: String,
            val requertAt: String,
            val accessToken: String,
            val refreshToken: String,
            val uid_1c: String,
            val id: Int
        )
    }
    
    object Stats {
        @Serializable
        data class GetAvgMarkResponse(
            val avgMark: Float
        )
        
        @Serializable
        data class GetMarksCountResponse(
            val count: Int,
            val markCountStatistic: List<Models.MarkCountItem>
        )
    }
    
    object Events {
        @Serializable
        data class NamedRef(
            val name: String = ""
        )

        @Serializable
        data class EventDetailDto(
            @SerialName("eventID")
            val eventId: Long = 0,
            val name: String = "",
            val description: String = "",
            val target: String? = null,
            @Serializable(LocalDateTimeSerializer::class) val dateStart: LocalDateTime,
            @Serializable(LocalDateTimeSerializer::class) val dateEnd: LocalDateTime,
            val place: String? = null,
            val registration: Boolean = false,
            val isDelete: Boolean = false,
            val entryBefore: String? = null,
            val noCancelRecord: Boolean = false,
            @SerialName("contactDetailsFIO")
            val contactDetailsFio: String? = null,
            val contactDetailsPhone: String? = null,
            val linkOrganizer: String? = null,
            val isArchive: Boolean = false,
            val isRegistered: Boolean = false,
            val allowRegister: Boolean = true,
            val level: NamedRef? = null,
            val typeEvent: NamedRef? = null,
            val format: NamedRef? = null,
            val status: NamedRef? = null,
            val initiators: List<Initiator> = emptyList(),
            val levelName: String = "",
            val typeEventName: String = "",
            val typeName: String = "",
            val categoryName: String = "",
            val entryEnd: Boolean = false,
            val initiator: Initiator? = null,
        )

        @Serializable
        data class GetAllResponse(
            val events: List<Models.Event> = emptyList(),
            val levels: List<Models.Level> = emptyList(),
            val categories: List<Models.Category> = emptyList(),
            val types: List<Models.Type> = emptyList(),
            val typesEvents: List<Models.TypesEvent> = emptyList(),
            val allowAdd: Boolean = false,
        )

        @Serializable
        data class GetDetailEventInfo(
            val eventInfo: EventInfo,
            val accessArray: List<AccessItem> = emptyList(),
            val isRegistered: Boolean = false,
            val allowRegister: Boolean = true,
            val isOrg: Boolean = false,
            val isAuthor: Boolean = false,
        )
        
        @Serializable
        data class EventInfo(
            val entryEnd: Boolean = false,
            @SerialName("eventID")
            val eventId: Long,
            val name: String = "",
            @SerialName("levelID")
            val levelId: Long = 0,
            @SerialName("typeEventID")
            val typeEventId: Long = 0,
            @SerialName("categoryID")
            val categoryId: Long? = null,
            val description: String = "",
            val target: String = "",
            @Serializable(LocalDateTimeSerializer::class) val dateStart: LocalDateTime,
            @Serializable(LocalDateTimeSerializer::class) val dateEnd: LocalDateTime,
            val place: String = "",
            val registration: Boolean = false,
            val press: Boolean = false,
            val verified: Boolean = false,
            val refinement: Boolean = false,
            @SerialName("userID")
            val userId: Long = 0,
            val dateCreate: String = "",
            val dateEdit: String = "",
            val isDelete: Boolean = false,
            val dateVerification: String? = null,
            @SerialName("verificatorID")
            val verificatorId: Long = 0,
            val color: String? = null,
            @SerialName("contactDetailsFIO")
            val contactDetailsFio: String? = null,
            val contactDetailsPhone: String? = null,
            val linkOrganizer: String? = null,
            val photoPach: String = "",
            val allowEdit: Boolean = false,
            val isArchive: Boolean = false,
            val initiator: Initiator? = null,
            val levelName: String = "",
            val typeEventName: String = "",
            val typeName: String = "",
            val categoryName: String = "",
        )
        
        @Serializable
        data class Initiator(
            val name: String = "",
            @SerialName("userID")
            val userId: Long = 0,
            val photo: String = "",
            val visible: Boolean = true,
        )
        
        @Serializable
        data class AccessItem(
            @SerialName("accessID")
            val accessId: Long = 0,
            @SerialName("siteEventID")
            val siteEventId: Long = 0,
            val students: Boolean = true,
            val teachers: Boolean = true,
            val users: Boolean = false,
            val forGraduates: Boolean = false,
            val forDorms: Boolean = false,
        )
    }
    
    object ZachBook {
        @Serializable
        data class GetResponse(
            val showVedButton: Boolean = false,
            val showPrintForm: Boolean = false,
            val hideZET: Boolean = false,
            val showPersonalCard: Boolean = false,
            val groupID: Int = 0,
            val markCountStatistic: List<Models.MarkCount> = emptyList(),
            val avgCourseStatistic: List<Models.AvgCourse> = emptyList(),
            val avg: Float? = null,
            val zachBook: List<Models.ZachItem> = emptyList(),
            val groupedZachBook: List<Models.ZachGroupedItem> = emptyList(),
            val studentName: String = "",
            val recordbook: String = "",
            val studentInfo: Models.StudentInfo? = null,
            val avgPoint: Float = 0f,
            val currentSem: Int = 1,
            val photo: String? = null,
            val isZaoch: Boolean = false,
            val studentZachBooks: List<Models.ZachBook> = emptyList(),
            val showDebts: Boolean = false
        )
    }
    
    object Profile {
        @Serializable
        data class GetStudentInfoResponse(
            val studentID: Int,
            val fullName: String = "",
            val showZachBook: Boolean = false,
            val domintoryNumber: String? = null,
//            val numberRoom: Any?,
            val fullNameT: String? = null,
            val name: String = "",
            val middleName: String = "",
            val migrRegistrationAddressProduction: String? = null,
            val migrRegistrationDateToMigration: String? = null,
            val migrRegistrationDateToStudyVisa: String? = null,
            val isAgreementPersonalData: Boolean = false,
            val agreementProcessingPersonalData: Boolean = false,
            val agreementTransferPersonalData: Boolean = false,
            val numRecordBook: String = "",
            val numberMobile: String? = null,
            val surname: String = "",
            @SerialName("birthday") val birthdayRaw: String? = null,
            val nationality: String = "",
            val group: Models.ProfileGroup? = null,
            val email: String = "",
            val login: String = "",
            val emailForTeams: String? = null,
            val admissionYear: String = "",
            @SerialName("lastEnterDate") val lastEnterDateRaw: String? = null,
            val course: String = "",
            val faculty: String = "",
            val plan: Models.ProfilePlan? = null,
            val conditionsEducation: Int = 0,
            val trainingDirection: String = "",
            var photoLink: String? = null,
            val verPhoto: String? = null,
            val activeSwapPhotoAndVerification: Boolean = false,
            val photoFormatAspectRatio: String? = null,
            val activeMigrationRegistration: Boolean = false,
            val isMigrStud: Boolean = false,
//            val scientificDirector: Any?,
            val allowChangePass: Boolean = false,
            val showRaspButton: Boolean = false,
//            val linkRaspButton: Any?,
            val showGraphButton: Boolean = false,
            val showVedButton: Boolean = false,
            val maxFileSize: String? = null,
            val showResultButton: Boolean = false,
            val isLocked: Boolean = false,
            val isLockedVed: Boolean = false,
//            val libraryСard: Any?,
            val online: Boolean = false,
            val hideLinks: Boolean = false,
            val message: String? = null,
            val htmlBlock: String = "",
            val activeSwapPhoto: Boolean = false,
            val status: Int = 0,
            val ratingActivation: Boolean = false,
            val linkPsychology: String? = null,
            val portfolioIncluded: Boolean = false,
            val debtsGraphIncluded: Boolean = false,
            val needDormitory: Boolean = false,
            val vkID: Int? = null,
            val googleID: Int? = null,
            val yandexID: Int? = null,
            val telegramID: Int? = null,
            val maxID: Int? = null,
            val allowChangePassStudent: Boolean = false,
            val hidePlan: Boolean = false,
            val chatLink: String? = null,
            val hideMoveStory: Boolean = false,
//            val eliteEducationID: Int?,
//            val scopusID: Any?,
            val isDstu: Boolean = true,
            val kaf: Models.ProfileKafedra? = null,
            val facul: Models.ProfileFacul? = null
        ) {
            @Transient
            val birthday: LocalDate = birthdayRaw?.split(" ")?.let {
                try {
                    LocalDate(it[2].toInt(), parseMonth(it[1]), it[0].toInt())
                } catch (_: Exception) {
                    Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
                }
            } ?: Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
            
            @Transient
            val lastEnterDate: LocalDate = lastEnterDateRaw?.split(" ")?.let {
                try {
                    LocalDate(it[2].toInt(), parseMonth(it[1]), it[0].toInt())
                } catch (_: Exception) {
                    Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
                }
            } ?: Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        }
        
        @Serializable
        data class GetStatisticsResponse(
            val markCountStatistic: List<Models.MarkCountItem>,
            val count: Int
        )
    }
    
    object Mails {
        @Serializable
        data class GetUnreadIdsResponse(
            val messagesIDs: List<Int> = emptyList(),
            val count: Int = 0
        )
        
        @Serializable
        data class GetAllRequest(
            val page: Int,
            val pageEl: Int = 25,
            val unreadMessages: Boolean = false,
            val modeParent: Int = 0,
            val searchQuery: String? = null,
            val senderIDs: List<Int>? = null,
            @Serializable(LocalDateSerializer::class)
            val dateFrom: LocalDate? = null,
            @Serializable(LocalDateSerializer::class)
            val dateTo: LocalDate? = null,
            val messageTypeIDs: List<Int>? = null,
            val folderID: Int? = null
        )
        
        @Serializable
        data class GetAllResponse(
            val page: Int = 1,
            val totalPages: Int = 1,
            val hiddenNextPage: Boolean = false,
            val showParent: Boolean = false,
            @SerialName("messages") val messageThreads: List<Models.MessageThread> = emptyList()
        )
    }
    
    object Feeds {
        @Serializable
        data class GetAllRequest(
            val userID: Int
        )
        
        @Serializable
        data class GetAllResponse(
//            val benchmark: Any?
            val categories: List<String>,
            val feed: List<Models.FeedItem>,
            val showMore: Boolean,
            val time: Float
        )
    }
    
    object Schedule {
        @Serializable
        data class ListYears(
            val years: List<String>
        )
        
        @Serializable
        data class Get(
            val isCyclicalSchedule: Boolean,
            val rasp: List<Models.DGTULesson>
        )
    }
    
    object Models {
        @Serializable
        data class Event(
            @SerialName("eventID")
            val eventId: Int,
            @Serializable(LocalDateTimeSerializer::class) val dateStart: LocalDateTime,
            @Serializable(LocalDateTimeSerializer::class) val dateEnd: LocalDateTime,
            val entryBefore: String? = null,
            val description: String = "",
            val name: String = "",
            val tags: String? = null,
            val color: String? = null,
            val place: String? = null,
            val aud: String? = null,
            val registration: Boolean = false,
            val limitParticipants: Long? = null,
            val minParticipants: Long? = null,
            @SerialName("statusID")
            val statusId: Int? = null,
            val status: String? = null,
            @SerialName("typeEventID")
            val typeEventId: Long = 0,
            val typeEvent: String? = null,
            val level: String? = null,
            val format: String? = null,
            val cycle: String? = null,
            val participant: Boolean = false,
            val initiators: List<Events.Initiator> = emptyList(),
            @SerialName("userID")
            val userId: Int? = null,
            @SerialName("categoryID")
            val categoryId: Int? = null,
            @SerialName("typeID")
            val typeId: Int? = null,
            val refinement: Boolean = false,
            val verified: Boolean = false,
            val isArchive: Boolean = false,
            val isDelete: Boolean = false,
        )
        
        @Serializable
        data class Level(
            @SerialName("levelID")
            val levelId: Long,
            val name: String,
        )
        
        @Serializable
        data class Category(
            val name: String,
            @SerialName("categoryID")
            val categoryId: Long,
            val color: String?,
        )
        
        @Serializable
        data class Type(
            val name: String?,
            @SerialName("typeID")
            val typeId: Long,
            @SerialName("categoryID")
            val categoryId: Long?,
        )
        
        @Serializable
        data class TypesEvent(
            @SerialName("typeID")
            val typeId: Long,
            val name: String,
            val available: Boolean,
//            val isCuratorial: Any?,
        )
        
        @Serializable
        data class ZachBook(
            val studentID: Int = 0,
            val zachBook: String = ""
        )
        
        @Serializable
        data class StudentInfo(
            val name: String = "",
            val group: String = "",
            val specialty: String = ""
        )
        
        @Serializable
        data class ZachGroupedItem(
            val key: String = "",
            val year: String = "",
            val session: Int = 0,
            val course: Int = 0,
            val sem: Int = 0,
            val controlForm: String = "",
            val marks: List<ZachItem> = emptyList(),
            val order: Int = 0
        )
        
        @Serializable
        data class ZachItem(
            val key: Int = 0,
            val course: Int = 0,
            val sem: Int = 0,
            val session: Int = 0,
            val dis: String = "",
            val mark: String = "",
            val hours: Int = 0,
            val vedID: Int = 0,
            val block: String = "",
            val controlForm: String = "",
            val date: String = "",
            val teacherName: String = "",
            val year: String = "",
            val markNumber: Int = 0,
            val zet: Float = 0f,
            val closed: Boolean = false
        )
        
        @Serializable
        data class AvgCourse(
            val course: Int = 0,
            val avg: Float = 0f
        )
        
        @Serializable
        data class MarkCount(
            val mark: String = "",
            val count: Int = 0,
            val percent: Float = 0f
        )
        
        @Serializable
        data class ProfileGroup(
            val item1: String = "",
            val item2: Int = 0,
            val formID: Int = 0
        )
        
        @Serializable
        data class ProfilePlan(
            val item1: String = "",
            val item2: Int = 0,
            val item3: Boolean = false
        )
        
        @Serializable
        data class ProfileKafedra(
            val kafID: Int = 0,
            val kafName: String = "",
            val aud: String = "",
            val phone: String = ""
        )
        
        @Serializable
        data class ProfileFacul(
            val faculID: Int = 0,
            val faculName: String = "",
            val aud: String = "",
            val phone: String = ""
        )
        
        @Serializable
        data class MarkCountItem(
            val mark: Int = 0,
            val markName: String = "",
            val count: Int = 0,
            val avg: Float = 0f
        )
        
        @Serializable
        data class MessageThread(
            val id: Int = 0,
            val folderID: Int? = null,
            val recipientID: Int = 0,
            val recipientsCount: Int = 0,
            val photoLinkRecipientID: String = "",
            val photoLinkUserID: String = "",
            val isDelete: Int? = null,
            @Serializable(LocalDateTimeSerializer::class)
            val dateRead: LocalDateTime? = null,
            val starMessage: Int? = null,
            val userIdFromMessage: String = "",
            val userIdGroupFromMessage: String = "",
            val userIdGroupToMessage: String = "",
            val userIdToMessage: String = "",
            val emailUserID: String = "",
            val emailRecipientID: String = "",
            val messageID: Int = 0,
            @Serializable(LocalDateTimeSerializer::class)
            val dispatchDate: LocalDateTime? = null,
            val userID: Int = 0,
            val typeID: Int? = null,
            val typeName: String = "",
            val theme: String = "",
            val messageName: String = "",
            val messageIsDelete: Int? = null,
//            val recipient: Any?,
            val message: Message = Message(),
//            val type: Any?,
            val files: List<File> = emptyList()
        )
        
        @Serializable
        data class Message(
            val messageID: Int = 0,
            val userID: Int = 0,
            val typeID: Int = 0,
            val parentID: Int? = null,
            val parentFamilyID: Int? = null,
            val theme: String = "",
            val htmlMessage: String? = null,
            val markdownMessage: String? = null,
            val message: String = "",
            @Serializable(LocalDateTimeSerializer::class)
            val dispatchDate: LocalDateTime? = null,
            val messageImportant: Boolean? = null,
            val isDelete: Int? = null,
            val disciplineID: Int? = null,
        )
        
        @Serializable
        data class File(
            val attachmentID: Int = 0,
            val messageID: Int = 0,
            val fileName: String = "",
            val path: String = "",
            val size: Long = 0,
            val typeFile: String = "",
            val userID: Int = 0,
            val sessionID: Int? = null,
            val isDelete: Int? = null,
            val deletedUserID: Int? = null
        )
        
        @Serializable
        data class FeedItem(
            val notificationID: Int,
            val userID: Int,
            val objectID: Int,
            val text: String?,
            val html: String?,
            @Serializable(LocalDateTimeSerializer::class) val fullDate: LocalDateTime,
            val category: String,
            val link: String?,
            val linkText: String?,
            val isNew: Boolean,
            val date: String,
            val time: String,
            val questionaryID: Int?,
            val published: Boolean,
            val forStudents: Boolean,
            val forTeachers: Boolean,
//            val views: Any?,
            val color: String
        )
        
        @Serializable
        data class DGTUTeacher(
            val name: String,
            val id: Int
        )
        
        @Serializable
        data class DGTUGroup(
            val name: String,
            val id: Int,
            val kurs: Int?
        )
        
        @Serializable
        data class DGTULesson(
            @SerialName("код") val code: Int = 0,
            @SerialName("дата") @Serializable(LocalDateTimeSerializer::class)
            val date: LocalDateTime,
            @SerialName("датаНачала") @Serializable(LocalDateTimeSerializer::class)
            val startTime: LocalDateTime,
            @SerialName("датаОкончания") @Serializable(LocalDateTimeSerializer::class)
            val endTime: LocalDateTime,
            @SerialName("перерыв") val breakTime: Float? = null,
            @SerialName("начало") val start: String? = null,
            @SerialName("конец") val end: String? = null,
            @SerialName("деньНедели") val weekDays: Int? = null,
            @SerialName("день_недели") val weekDay: String? = null,
            @SerialName("почта") val email: String? = null,
            @SerialName("день") val day: String? = null,
            @SerialName("код_Семестра") val codeSemester: Int? = null,
            @SerialName("типНедели") val weekType: Int? = null,
            @SerialName("номерПодгруппы") val numberSubgroup: Int? = null,
            @SerialName("часов") val hoursOf: String? = null,
            @SerialName("дисциплина") val subject: String = "",
            @SerialName("преподаватель") val teacher: String? = null,
            @SerialName("должность") val position: String? = null,
            @SerialName("аудитория") val auditory: String? = null,
            @SerialName("учебныйГод") val studyYear: String? = null,
            @SerialName("группа") val group: String? = null,
            @SerialName("custom1") val custom1: String? = null,
            @SerialName("часы") val hours: String? = null,
            @SerialName("неделяНачала") val weekOfStart: Int? = null,
            @SerialName("неделяОкончания") val weekOfEnd: Int? = null,
            @SerialName("замена") val replacement: Boolean? = null,
            @SerialName("кодПреподавателя") val codeTeacher: Int? = null,
            @SerialName("кодГруппы") val codeGroup: Int? = null,
            @SerialName("фиоПреподавателя") val teacherName: String? = null,
            @SerialName("кодПользователя") val codeUser: Int? = null,
            @SerialName("элементЦиклРасписания") val cycleElement: Boolean = false,
            @SerialName("элементГрафика") val graphElement: Boolean = false,
            @SerialName("тема") val theme: String? = null,
            @SerialName("номерЗанятия") val number: Int = 0,
            @SerialName("ссылка") val link: String? = null,
            @SerialName("созданиеВебинара") val createWebinar: Boolean = false,
            @SerialName("кодВебинара") val codeWebinar: Int? = null,
            @SerialName("вебинарЗапущен") val webinarStarted: Boolean = false,
            @SerialName("показатьЖурнал") val showJournal: Boolean = false,
            @SerialName("кодыСтрок") val codeLines: List<Int> = emptyList(),
            @SerialName("цвет") val color: String? = null
        )
    }
}
