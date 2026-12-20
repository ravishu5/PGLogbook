package org.mdpeds.logbook.domain.logic

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mdpeds.logbook.domain.model.Role
import org.mdpeds.logbook.domain.model.SmtpConfig
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.Executors

class SmtpMailerTest {

    @Test
    fun sendsRfc5322WelcomeEmailOverSmtpPlainAuth() = runTest {
        val captured = mutableListOf<String>()
        val dataLines = mutableListOf<String>()
        val server = ServerSocket(0)
        val exec = Executors.newSingleThreadExecutor()
        try {
            val future = exec.submit<Unit> {
                server.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.US_ASCII))
                    val writer = OutputStreamWriter(sock.getOutputStream(), StandardCharsets.US_ASCII)
                    fun reply(msg: String) {
                        writer.write("$msg\r\n")
                        writer.flush()
                    }
                    reply("220 mock.smtp.local ESMTP")
                    while (true) {
                        val line = reader.readLine() ?: break
                        captured += line
                        when {
                            line.startsWith("EHLO") -> {
                                reply("250-mock.smtp.local Hello")
                                reply("250 AUTH PLAIN LOGIN")
                            }
                            line.startsWith("AUTH PLAIN ") -> reply("235 Authentication successful")
                            line.startsWith("MAIL FROM:") -> reply("250 OK")
                            line.startsWith("RCPT TO:") -> reply("250 OK")
                            line == "DATA" -> {
                                reply("354 Start mail input")
                                while (true) {
                                    val bodyLine = reader.readLine() ?: break
                                    if (bodyLine == ".") break
                                    dataLines += bodyLine
                                }
                                reply("250 Queued")
                            }
                            line == "QUIT" -> {
                                reply("221 Bye")
                                break
                            }
                        }
                    }
                }
            }

            val config = SmtpConfig(
                host = "127.0.0.1",
                port = server.localPort,
                username = "hod@college.edu",
                password = "app-password-123",
                fromEmail = "hod@college.edu",
                security = "PLAIN",
            )
            val draft = WelcomeEmailFormatter.format(
                toEmail = "student@college.edu",
                fullName = "Dr. Ananya Rao",
                role = Role.STUDENT,
                password = "studPass99",
                institutionName = "Demo Medical College",
                departmentName = "Department of Pediatrics",
            )

            SmtpMailer.send(config, draft)
            future.get()

            assertTrue(captured.any { it.startsWith("AUTH PLAIN ") })
            assertTrue(captured.contains("MAIL FROM:<hod@college.edu>"))
            assertTrue(captured.contains("RCPT TO:<student@college.edu>"))
            val rawData = dataLines.joinToString("\n")
            assertTrue(rawData.contains("From: <hod@college.edu>"))
            assertTrue(rawData.contains("To: <student@college.edu>"))
            val blankIdx = dataLines.indexOf("")
            val base64Body = dataLines.drop(blankIdx + 1).joinToString("")
            val decodedBody = String(Base64.getDecoder().decode(base64Body), StandardCharsets.UTF_8)
            assertEquals(draft.body, decodedBody)
            assertTrue(decodedBody.contains("student@college.edu"))
            assertTrue(decodedBody.contains("studPass99"))
        } finally {
            server.close()
            exec.shutdownNow()
        }
    }

    @Test
    fun throwsClearErrorOnInvalidSmtpCredentials() = runTest {
        val server = ServerSocket(0)
        val exec = Executors.newSingleThreadExecutor()
        try {
            val future = exec.submit<Unit> {
                server.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.US_ASCII))
                    val writer = OutputStreamWriter(sock.getOutputStream(), StandardCharsets.US_ASCII)
                    fun reply(msg: String) {
                        writer.write("$msg\r\n")
                        writer.flush()
                    }
                    reply("220 mock.smtp.local ESMTP")
                    while (true) {
                        val line = reader.readLine() ?: break
                        when {
                            line.startsWith("EHLO") -> reply("250 AUTH LOGIN")
                            line == "AUTH LOGIN" -> reply("334 VXNlcm5hbWU6")
                            line.startsWith("AUTH") -> reply("535 Error")
                            else -> {
                                // username or password line during AUTH LOGIN
                                reply(if (line == Base64.getEncoder().encodeToString("hod@college.edu".toByteArray())) "334 UGFzc3dvcmQ6" else "535 Bad credentials")
                                if (line != Base64.getEncoder().encodeToString("hod@college.edu".toByteArray())) break
                            }
                        }
                    }
                }
            }

            val config = SmtpConfig(
                host = "127.0.0.1",
                port = server.localPort,
                username = "hod@college.edu",
                password = "wrong-password",
                security = "PLAIN",
            )
            val draft = WelcomeEmailFormatter.format("s@college.edu", "Student", Role.STUDENT, "pass123")
            var failedMessage = ""
            try {
                SmtpMailer.send(config, draft)
            } catch (e: Exception) {
                failedMessage = e.message.orEmpty()
            }
            future.get()
            assertTrue("Expected 535 error message, got: $failedMessage", failedMessage.contains("535"))
        } finally {
            server.close()
            exec.shutdownNow()
        }
    }
}
