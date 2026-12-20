package org.mdpeds.logbook.domain.logic

import org.mdpeds.logbook.domain.model.Role
import org.mdpeds.logbook.domain.model.WelcomeEmailResult

/** Formats the welcome email containing login credentials and onboarding guidance for new users. */
object WelcomeEmailFormatter {
    fun format(
        toEmail: String,
        fullName: String,
        role: Role,
        password: String,
        institutionName: String? = null,
        departmentName: String? = null,
    ): WelcomeEmailResult {
        val cleanEmail = toEmail.trim()
        val cleanName = fullName.trim().ifBlank { cleanEmail }
        val deptLine = listOfNotNull(
            departmentName?.trim()?.takeIf { it.isNotEmpty() },
            institutionName?.trim()?.takeIf { it.isNotEmpty() },
        ).joinToString(", ")
        val scope = if (deptLine.isNotEmpty()) " ($deptLine)" else ""
        val subject = "Your PG Logbook Login Credentials (${role.label})"
        val body = buildString {
            appendLine("Hello $cleanName,")
            appendLine()
            appendLine("Welcome to the MD Pediatrics PG Logbook$scope. Your ${role.label} account has been created by the Head of Department.")
            appendLine()
            appendLine("Login credentials:")
            appendLine("Username (Email): $cleanEmail")
            appendLine("Password: $password")
            appendLine()
            appendLine("Please open the PG Logbook app and sign in using the username and password above. We recommend updating your password after your first sign-in.")
            appendLine()
            append("Regards,\nHead of Department")
        }
        return WelcomeEmailResult(to = cleanEmail, subject = subject, body = body, sentByServer = false)
    }
}
