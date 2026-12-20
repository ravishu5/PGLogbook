package org.mdpeds.logbook.data.demo

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.mdpeds.logbook.data.RepoEvent
import org.mdpeds.logbook.domain.logic.ReferenceData
import org.mdpeds.logbook.domain.model.BackendException
import org.mdpeds.logbook.domain.model.CertificationStatus
import org.mdpeds.logbook.domain.model.ReviewAction
import org.mdpeds.logbook.domain.model.Role
import org.mdpeds.logbook.domain.model.SaveRequest
import org.mdpeds.logbook.domain.model.StaffMember
import org.mdpeds.logbook.domain.model.SubmissionStatus
import org.mdpeds.logbook.ui.faculty.applyStaffRepoEvent
import org.mdpeds.logbook.ui.faculty.applyStudentRepoEvent
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class DemoBackendTest {

    private val reference: ReferenceData by lazy {
        val dir = listOf(File("../../reference-data"), File("../reference-data"), File("reference-data")).first { it.isDirectory }
        ReferenceData.parse(
            File(dir, "templates.json").readText(),
            File(dir, "competencies.json").readText(),
            File(dir, "targets.json").readText(),
            File(dir, "documents.json").readText(),
        )
    }

    private fun backend() = DemoBackend(reference, Clock.fixed(Instant.parse("2025-06-15T06:00:00Z"), ZoneOffset.UTC))

    private val pw = DemoBackend.DEMO_PASSWORD

    private suspend fun expectError(code: Int, block: suspend () -> Unit): BackendException {
        try {
            block()
        } catch (e: BackendException) {
            assertEquals("unexpected error: ${e.message}", code, e.code)
            return e
        }
        fail("Expected BackendException $code")
        error("unreachable")
    }

    private fun clinicalCase(facultyId: String) = mapOf(
        "date" to "2025-06-10",
        "case_ref" to "IP-2231",
        "age_sex" to "4 y / M",
        "setting" to "WARD",
        "unit" to "Unit I",
        "diagnosis" to "Severe pneumonia",
        "presentation" to "LONG_CASE",
        "presentation_detail" to "Case presentation discussed in pediatric ward rounds.",
        "role" to "PS",
        "key_learning" to "Early oxygen therapy and close monitoring.",
        "faculty" to facultyId,
    )

    @Test fun hodAddsAndRetiresCompetenciesAndSignoffSheetsFollow() = runTest {
        val b = backend()
        val s1 = b.signIn("student1@demo.org", pw).userId
        val s3 = b.signIn("student3@demo.org", pw).userId
        val completedBefore = b.signoffs(s3).size
        expectError(403) { b.addCompetency("PG-PED-23", "Palliative care", "Professionalism", null) }

        b.signIn("hod@demo.org", pw)
        expectError(409) { b.addCompetency("pg-ped-01", "Duplicate", "Core clinical", null) }
        expectError(422) { b.addCompetency("!", "Bad code", "Core clinical", null) }
        val added = b.addCompetency("pg-ped-23", "Pediatric palliative care", "Professionalism", "")
        assertEquals("PG-PED-23", added.code)
        assertEquals("PS → PI", added.progression)
        assertTrue(b.competencies().any { it.code == "PG-PED-23" })
        assertTrue("active resident gets the new sign-off", b.signoffs(s1).any { it.competencyCode == "PG-PED-23" })
        assertEquals("completed resident is not affected", completedBefore, b.signoffs(s3).size)

        b.setCompetencyActive("PG-PED-23", false)
        assertTrue(b.competencies().none { it.code == "PG-PED-23" })
        assertTrue("retired competency stays visible to HOD", b.allCompetencies().any { it.code == "PG-PED-23" && !it.active })
        b.setCompetencyActive("PG-PED-23", true)
        assertEquals(1, b.signoffs(s1).count { it.competencyCode == "PG-PED-23" })
        expectError(404) { b.setCompetencyActive("NOPE", false) }
    }

    @Test fun wrongPasswordIsRejected() = runTest {
        val b = backend()
        expectError(400) { b.signIn("student1@demo.org", "wrong") }
    }

    @Test fun logEntryWorkflowFromDraftToVerifiedUpdatesTargets() = runTest {
        val b = backend()
        val f1 = b.signIn("faculty1@demo.org", pw).userId
        val s1 = b.signIn("student1@demo.org", pw).userId
        val before = b.targetProgress(s1).first { it.targetKey == "GENERAL_ADMISSIONS" }.verified

        val draft = b.saveSubmission(SaveRequest(null, "CLINICAL_CASE", clinicalCase(f1), null, null, null))
        assertEquals(SubmissionStatus.DRAFT, draft.status)
        val submitted = b.submitSubmission(draft.id, draft.version)
        assertEquals(SubmissionStatus.SUBMITTED, submitted.status)
        expectError(409) { b.saveSubmission(SaveRequest(draft.id, "CLINICAL_CASE", clinicalCase(f1), submitted.version, null, null)) }

        b.signIn("faculty1@demo.org", pw)
        assertTrue(b.reviewQueue().any { it.id == draft.id })
        expectError(422) { b.reviewSubmission(draft.id, ReviewAction.RETURN, emptyMap(), " ", submitted.version) }
        expectError(409) { b.reviewSubmission(draft.id, ReviewAction.VERIFY, mapOf("faculty_feedback" to "Good"), null, submitted.version - 1) }
        val verified = b.reviewSubmission(draft.id, ReviewAction.VERIFY, mapOf("faculty_feedback" to "Well documented"), null, submitted.version)
        assertEquals(SubmissionStatus.VERIFIED, verified.status)
        assertEquals("Dr. Arjun Menon", verified.reviewedByName)

        b.signIn("student1@demo.org", pw)
        assertEquals(SubmissionStatus.VERIFIED, b.submission(draft.id).status)
        assertEquals(before + 1, b.targetProgress(s1).first { it.targetKey == "GENERAL_ADMISSIONS" }.verified)
        assertTrue(b.notifications().any { it.entityId == draft.id })
    }

    @Test fun incompleteRecordsCannotBeSubmitted() = runTest {
        val b = backend()
        val f1 = b.signIn("faculty1@demo.org", pw).userId
        b.signIn("student1@demo.org", pw)
        val draft = b.saveSubmission(SaveRequest(null, "CLINICAL_CASE", clinicalCase(f1) - "diagnosis", null, null, null))
        expectError(422) { b.submitSubmission(draft.id, draft.version) }
    }

    @Test fun accessIsLimitedToAssignedStudents() = runTest {
        val b = backend()
        b.signIn("hod@demo.org", pw)
        val all = b.studentOverviews()
        assertEquals(3, all.size)
        val s3 = all.first { it.email == "student3@demo.org" }.studentId

        b.signIn("faculty2@demo.org", pw)
        assertTrue(b.studentOverviews().none { it.studentId == s3 })
        expectError(404) { b.studentOverview(s3) }

        b.signIn("student1@demo.org", pw)
        expectError(403) { b.submissions(s3) }
        assertTrue(b.reviewQueue().isEmpty())
    }

    @Test fun certificateRequiresPrerequisitesAndIsIssuedOnce() = runTest {
        val b = backend()
        b.signIn("hod@demo.org", pw)
        val all = b.studentOverviews()
        val s2 = all.first { it.email == "student2@demo.org" }.studentId
        val s3 = all.first { it.email == "student3@demo.org" }.studentId

        val s2State = b.certificationStatus(s2)
        assertTrue(s2State.status in setOf(CertificationStatus.NOT_ELIGIBLE, CertificationStatus.AWAITING_FINAL_SIGNOFF))
        assertTrue(s2State.reasons.isNotEmpty())
        expectError(409) { b.issueCertificate(s2) }

        assertEquals(CertificationStatus.CERTIFICATE_ISSUED, b.certificationStatus(s3).status)
        expectError(409) { b.issueCertificate(s3) }

        b.signIn("faculty1@demo.org", pw)
        expectError(403) { b.revokeCertificate(s3, "test") }
    }

    @Test fun hodCanAddEditAndRemoveFaculty() = runTest {
        val b = backend()
        b.signIn("hod@demo.org", pw)
        val initialFacultyCount = b.staff().size

        // Add faculty with custom credentials
        val newFaculty = b.addFaculty("Dr. Suresh Kumar", "suresh@demo.org", "facultyPass1", "Assistant Professor", "Unit III", false)
        assertEquals("Dr. Suresh Kumar", newFaculty.fullName)
        assertEquals("suresh@demo.org", newFaculty.email)
        assertEquals(initialFacultyCount + 1, b.staff().size)

        // Edit faculty including name and email
        b.updateFacultyProfile(newFaculty.id, "Dr. Suresh K. Nair", "suresh.nair@demo.org", "Associate Professor", "Unit IV", true)
        val edited = b.staff().first { it.id == newFaculty.id }
        assertEquals("Dr. Suresh K. Nair", edited.fullName)
        assertEquals("suresh.nair@demo.org", edited.email)
        assertEquals("Associate Professor", edited.designation)
        assertEquals("Unit IV", edited.unit)
        assertEquals(true, edited.isUnitHead)

        // Newly added faculty can sign in with their own credentials
        val facultySession = b.signIn("suresh.nair@demo.org", "facultyPass1")
        assertEquals("Dr. Suresh K. Nair", facultySession.fullName)

        // Duplicate email fails
        b.signIn("hod@demo.org", pw)
        expectError(409) { b.addFaculty("Duplicate", "suresh.nair@demo.org", "pass123", null, null, false) }

        // Remove faculty
        b.removeFaculty(newFaculty.id)
        assertEquals(initialFacultyCount, b.staff().size)
        assertTrue(b.staff().none { it.id == newFaculty.id })

        // HOD cannot remove themselves
        val hodId = b.signIn("hod@demo.org", pw).userId
        expectError(400) { b.removeFaculty(hodId) }
    }

    @Test fun hodCanAddEditAndRemoveStudent() = runTest {
        val b = backend()
        b.signIn("hod@demo.org", pw)
        val initialStudentsCount = b.studentOverviews().size
        val batches = b.batches()
        val batchId = batches.first().id
        val facultyId = b.staff().first().id

        // Add student with custom credentials
        val newStudent = b.addStudent(
            name = "Dr. Vikram Seth",
            email = "vikram@demo.org",
            password = "studentPass1",
            regNo = "PED-2024-999",
            batchId = batchId,
            startDate = "2024-07-01",
            guideId = facultyId,
            currentPosting = "NICU",
        )
        assertEquals("Dr. Vikram Seth", newStudent.fullName)
        assertEquals("vikram@demo.org", newStudent.email)
        assertEquals(initialStudentsCount + 1, b.studentOverviews().size)

        // Student can sign in immediately with the credentials set by HOD
        val studentSession = b.signIn("vikram@demo.org", "studentPass1")
        assertEquals(newStudent.studentId, studentSession.userId)
        assertTrue(b.submissions(newStudent.studentId).isNotEmpty())

        // HOD can edit student name, email, password, and details
        b.signIn("hod@demo.org", pw)
        b.updateStudentDetails(
            newStudent.studentId,
            mapOf(
                "full_name" to "Dr. Vikram R. Seth",
                "email" to "vikram.r@demo.org",
                "password" to "updatedPass9",
                "current_posting" to "PICU",
            ),
        )
        val updated = b.studentOverview(newStudent.studentId)
        assertEquals("Dr. Vikram R. Seth", updated.fullName)
        assertEquals("vikram.r@demo.org", updated.email)
        assertEquals("PICU", updated.currentPosting)

        // Student can sign in with updated credentials
        val updatedSession = b.signIn("vikram.r@demo.org", "updatedPass9")
        assertEquals("Dr. Vikram R. Seth", updatedSession.fullName)

        // Duplicate email fails
        b.signIn("hod@demo.org", pw)
        expectError(409) {
            b.addStudent("Duplicate", "vikram.r@demo.org", "pass123", "PED-2", batchId, "2024-07-01", null, null)
        }

        // Remove student
        b.removeStudent(newStudent.studentId)
        assertEquals(initialStudentsCount, b.studentOverviews().size)
        assertTrue(b.studentOverviews().none { it.studentId == newStudent.studentId })
        expectError(404) { b.studentOverview(newStudent.studentId) }
    }

    @Test fun facultyCannotAddOrRemoveUsers() = runTest {
        val b = backend()
        b.signIn("faculty1@demo.org", pw)

        expectError(403) { b.addFaculty("Dr. Test", "test@demo.org", "pass123", null, null, false) }
        expectError(403) { b.removeFaculty("any-id") }
        expectError(403) { b.addStudent("Test", "test2@demo.org", "pass123", "REG1", null, "2024-01-01", null, null) }
        expectError(403) { b.removeStudent("any-id") }
    }

    @Test fun persistedChangesSurviveRestartAndCleanUpRelatedState() = runTest {
        val stateFile = File.createTempFile("demo-state-", ".json").apply { delete() }
        try {
            val clock = Clock.fixed(Instant.parse("2025-11-10T09:00:00Z"), ZoneOffset.UTC)
            val b1 = DemoBackend(reference, clock, stateFile = stateFile)
            b1.signIn("hod@demo.org", pw)
            val existingStudents = b1.studentOverviews()
            val removedTarget = existingStudents.first()
            val batchId = b1.batches().first().id

            // Add faculty + student, then remove an existing student
            val addedFaculty = b1.addFaculty("Dr. Meera Sen", "meera@demo.org", "facPass1", "Professor", "Unit 3", true)
            val addedStudent = b1.addStudent(
                name = "Dr. Kabir Rao",
                email = "kabir@demo.org",
                password = "studPass1",
                regNo = "PED-2025-888",
                batchId = batchId,
                startDate = "2025-07-01",
                guideId = addedFaculty.id,
                currentPosting = "PICU",
            )
            b1.removeStudent(removedTarget.studentId)

            // Restart backend from persisted state file
            val b2 = DemoBackend(reference, clock, stateFile = stateFile)
            assertNotNull(b2.restoreSession())
            assertTrue(b2.studentOverviews().none { it.studentId == removedTarget.studentId })
            assertTrue(b2.reviewQueue().none { it.studentId == removedTarget.studentId })
            assertTrue(b2.notifications().none { it.studentId == removedTarget.studentId })
            assertTrue(b2.studentOverviews().any { it.studentId == addedStudent.studentId && it.guideId == addedFaculty.id })
            assertTrue(b2.staff().any { it.id == addedFaculty.id && it.unit == "Unit 3" })

            // Newly added student can sign in after restart with persisted credentials
            val s2 = b2.signIn("kabir@demo.org", "studPass1")
            assertEquals(addedStudent.studentId, s2.userId)

            // Removing faculty persists and clears guide reference across restarts
            b2.signIn("hod@demo.org", pw)
            b2.removeFaculty(addedFaculty.id)
            val b3 = DemoBackend(reference, clock, stateFile = stateFile)
            assertTrue(b3.staff().none { it.id == addedFaculty.id })
            val reloadedStudent = b3.studentOverview(addedStudent.studentId)
            assertNull(reloadedStudent.guideId)
            assertNull(reloadedStudent.guideName)
        } finally {
            stateFile.delete()
        }
    }

    @Test fun realtimeRepoEventsPatchStudentAndStaffListsImmediately() = runTest {
        val b = backend()
        b.signIn("hod@demo.org", pw)
        val initialStudents = b.studentOverviews()
        val initialStaff = b.staff()
        val targetStudent = initialStudents.first()
        val targetFaculty = initialStaff.first { it.role == Role.FACULTY }

        val afterRemoveStudent = initialStudents.applyStudentRepoEvent(RepoEvent.StudentRemoved(targetStudent.studentId))
        assertEquals(initialStudents.size - 1, afterRemoveStudent.size)
        assertTrue(afterRemoveStudent.none { it.studentId == targetStudent.studentId })

        val afterUpdateStudent = initialStudents.applyStudentRepoEvent(
            RepoEvent.StudentUpdated(targetStudent.studentId, mapOf("full_name" to "Updated Student", "current_posting" to "Emergency")),
        )
        assertEquals("Updated Student", afterUpdateStudent.first { it.studentId == targetStudent.studentId }.fullName)
        assertEquals("Emergency", afterUpdateStudent.first { it.studentId == targetStudent.studentId }.currentPosting)

        val addedStaff = StaffMember("new-f", "Dr. New", "new@demo.org", Role.FACULTY, "Assistant Professor", true, "NICU", false)
        val withNewStaff = initialStaff.applyStaffRepoEvent(RepoEvent.FacultyAdded(addedStaff))
        assertTrue(withNewStaff.any { it.id == "new-f" })
        val afterRemoveFaculty = withNewStaff.applyStaffRepoEvent(RepoEvent.FacultyRemoved(targetFaculty.id))
        assertTrue(afterRemoveFaculty.none { it.id == targetFaculty.id })
    }

    @Test fun welcomeEmailContainsUsernamePasswordAndMessage() = runTest {
        val b = backend()
        b.signIn("hod@demo.org", pw)
        val faculty = b.addFaculty("Dr. Asha Rao", "asha@demo.org", "facSecret9", "Associate Professor", "PICU", false)
        val facMail = b.sendWelcomeEmail(faculty.email, faculty.fullName, Role.FACULTY, "facSecret9")
        assertEquals("asha@demo.org", facMail.to)
        assertTrue(facMail.subject.contains("Faculty"))
        assertTrue(facMail.body.contains("Dr. Asha Rao"))
        assertTrue(facMail.body.contains("asha@demo.org"))
        assertTrue(facMail.body.contains("facSecret9"))
        assertTrue(facMail.body.contains("Welcome to the MD Pediatrics PG Logbook"))

        val batchId = b.batches().first().id
        val student = b.addStudent("Dr. Rohan Das", "rohan@demo.org", "studSecret9", "PED-901", batchId, "2025-07-01", faculty.id, "NICU")
        val studMail = b.sendWelcomeEmail(student.email, student.fullName, Role.STUDENT, "studSecret9")
        assertEquals("rohan@demo.org", studMail.to)
        assertTrue(studMail.subject.contains("PG Student"))
        assertTrue(studMail.body.contains("rohan@demo.org"))
        assertTrue(studMail.body.contains("studSecret9"))

        // Student receives in-app notification & HOD action is audited
        assertTrue(b.auditLog(student.studentId).any { it.action == "WELCOME_EMAIL" })
        b.signIn("rohan@demo.org", "studSecret9")
        assertTrue(b.notifications().any { it.category == "WELCOME_EMAIL" })
    }

    @Test fun hodCanManuallyModifyStudentPgYearAndPatchInRealTime() = runTest {
        val stateFile = File.createTempFile("demo-pgy-", ".json").apply { delete() }
        try {
            val clock = Clock.fixed(Instant.parse("2025-11-10T09:00:00Z"), ZoneOffset.UTC)
            val b1 = DemoBackend(reference, clock, stateFile = stateFile)
            b1.signIn("hod@demo.org", pw)
            val batchId = b1.batches().first().id
            val student = b1.addStudent(
                name = "Dr. Ananya Roy",
                email = "ananya@demo.org",
                password = "pass123",
                regNo = "PED-2025-777",
                batchId = batchId,
                startDate = "2025-07-01",
                guideId = null,
                currentPosting = "NICU",
            )
            assertEquals(1, student.pgYear)
            assertEquals(5, student.currentMonth)

            // Real-time event patch changes PGY-1 Month 5 -> PGY-2 Month 17 immediately
            val patched = listOf(student).applyStudentRepoEvent(
                RepoEvent.StudentUpdated(student.studentId, mapOf("pg_year" to "2")),
            )
            assertEquals(2, patched.first().pgYear)
            assertEquals(17, patched.first().currentMonth)

            // Backend update shifts timeline and persists across restarts
            b1.updateStudentDetails(student.studentId, mapOf("pg_year" to "2"))
            val updated = b1.studentOverview(student.studentId)
            assertEquals(2, updated.pgYear)
            assertEquals(17, updated.currentMonth)

            val b2 = DemoBackend(reference, clock, stateFile = stateFile)
            assertEquals(2, b2.studentOverview(student.studentId).pgYear)
            assertEquals(17, b2.studentOverview(student.studentId).currentMonth)

            // Moving back to PGY-1 restores Month 5
            b2.updateStudentDetails(student.studentId, mapOf("pg_year" to "1"))
            assertEquals(1, b2.studentOverview(student.studentId).pgYear)
            assertEquals(5, b2.studentOverview(student.studentId).currentMonth)
            val patchedBack = patched.applyStudentRepoEvent(
                RepoEvent.StudentUpdated(student.studentId, mapOf("pg_year" to "1")),
            )
            assertEquals(1, patchedBack.first().pgYear)
            assertEquals(5, patchedBack.first().currentMonth)
        } finally {
            stateFile.delete()
        }
    }
}
