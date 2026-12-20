package org.mdpeds.logbook.domain.logic

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.mdpeds.logbook.domain.model.SmtpConfig
import org.mdpeds.logbook.domain.model.WelcomeEmailResult
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.UUID
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Lightweight RFC 5321/5322 SMTP client supporting implicit SSL (port 465) and STARTTLS (port 587)
 * without requiring external JavaMail dependencies.
 */
object SmtpMailer {
    private const val TIMEOUT_MS = 15_000

    suspend fun send(config: SmtpConfig, email: WelcomeEmailResult) {
        withContext(Dispatchers.IO) {
            sendBlocking(config, email.to, email.subject, email.body)
        }
    }

    internal fun sendBlocking(config: SmtpConfig, toEmail: String, subject: String, body: String) {
        require(config.isConfigured) { "SMTP is not configured" }
        val host = config.host.trim()
        val from = sanitizeHeader(config.effectiveFrom)
        val to = sanitizeHeader(toEmail)
        val security = config.security.trim().uppercase()

        val rawSocket: Socket = when (security) {
            "SSL" -> SSLSocketFactory.getDefault().createSocket().apply {
                connect(InetSocketAddress(host, config.port), TIMEOUT_MS)
                soTimeout = TIMEOUT_MS
                (this as SSLSocket).startHandshake()
            }
            else -> Socket().apply {
                connect(InetSocketAddress(host, config.port), TIMEOUT_MS)
                soTimeout = TIMEOUT_MS
            }
        }

        rawSocket.use { initial ->
            var activeSocket: Socket = initial
            var reader = newReader(activeSocket)
            var writer = newWriter(activeSocket)

            expect(readReply(reader), 220, "SMTP greeting")
            var ehlo = sendCommand(reader, writer, "EHLO pglogbook.local", 250, "EHLO")

            if (security == "STARTTLS") {
                sendCommand(reader, writer, "STARTTLS", 220, "STARTTLS")
                val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(
                    activeSocket,
                    host,
                    config.port,
                    true,
                ) as SSLSocket
                tls.soTimeout = TIMEOUT_MS
                tls.startHandshake()
                activeSocket = tls
                reader = newReader(activeSocket)
                writer = newWriter(activeSocket)
                ehlo = sendCommand(reader, writer, "EHLO pglogbook.local", 250, "EHLO after STARTTLS")
            }

            authenticate(reader, writer, ehlo, config.username.trim(), config.password)

            sendCommand(reader, writer, "MAIL FROM:<$from>", 250, "MAIL FROM")
            sendCommand(reader, writer, "RCPT TO:<$to>", setOf(250, 251), "RCPT TO")
            sendCommand(reader, writer, "DATA", 354, "DATA")

            val message = buildRfc5322Message(from, to, subject, body, host)
            writer.write(message)
            writer.write("\r\n.\r\n")
            writer.flush()
            expect(readReply(reader), 250, "Message delivery")

            runCatching { sendCommand(reader, writer, "QUIT", 221, "QUIT") }
        }
    }

    private fun authenticate(
        reader: BufferedReader,
        writer: OutputStreamWriter,
        ehloLines: List<String>,
        username: String,
        password: String,
    ) {
        val encoder = Base64.getEncoder()
        val authLine = ehloLines.firstOrNull { it.uppercase().contains("AUTH") }.orEmpty().uppercase()
        if ("PLAIN" in authLine) {
            val token = encoder.encodeToString("\u0000$username\u0000$password".toByteArray(StandardCharsets.UTF_8))
            sendCommand(reader, writer, "AUTH PLAIN $token", 235, "SMTP authentication")
        } else {
            sendCommand(reader, writer, "AUTH LOGIN", 334, "AUTH LOGIN")
            sendCommand(reader, writer, encoder.encodeToString(username.toByteArray(StandardCharsets.UTF_8)), 334, "SMTP username")
            sendCommand(reader, writer, encoder.encodeToString(password.toByteArray(StandardCharsets.UTF_8)), 235, "SMTP password")
        }
    }

    internal fun buildRfc5322Message(from: String, to: String, subject: String, body: String, domain: String = "gmail.com"): String {
        val encoder = Base64.getEncoder()
        val encodedSubject = "=?UTF-8?B?${encoder.encodeToString(sanitizeHeader(subject).toByteArray(StandardCharsets.UTF_8))}?="
        val encodedBody = Base64.getMimeEncoder(76, "\r\n".toByteArray(StandardCharsets.US_ASCII))
            .encodeToString(body.toByteArray(StandardCharsets.UTF_8))
        val date = DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC))
        val msgId = "<${UUID.randomUUID()}@${domain.ifBlank { "pglogbook.local" }}>"
        return buildString {
            append("From: <").append(from).append(">\r\n")
            append("To: <").append(to).append(">\r\n")
            append("Subject: ").append(encodedSubject).append("\r\n")
            append("Date: ").append(date).append("\r\n")
            append("Message-ID: ").append(msgId).append("\r\n")
            append("MIME-Version: 1.0\r\n")
            append("Content-Type: text/plain; charset=UTF-8\r\n")
            append("Content-Transfer-Encoding: base64\r\n")
            append("\r\n")
            append(encodedBody)
        }
    }

    private fun newReader(socket: Socket) =
        BufferedReader(InputStreamReader(BufferedInputStream(socket.getInputStream()), StandardCharsets.US_ASCII))

    private fun newWriter(socket: Socket) =
        OutputStreamWriter(BufferedOutputStream(socket.getOutputStream()), StandardCharsets.US_ASCII)

    private fun sanitizeHeader(value: String): String =
        value.replace("\r", " ").replace("\n", " ").trim()

    private fun sendCommand(
        reader: BufferedReader,
        writer: OutputStreamWriter,
        command: String,
        expectedCode: Int,
        stage: String,
    ): List<String> = sendCommand(reader, writer, command, setOf(expectedCode), stage)

    private fun sendCommand(
        reader: BufferedReader,
        writer: OutputStreamWriter,
        command: String,
        expectedCodes: Set<Int>,
        stage: String,
    ): List<String> {
        writer.write(command)
        writer.write("\r\n")
        writer.flush()
        return expect(readReply(reader), expectedCodes, stage)
    }

    private data class SmtpReply(val code: Int, val lines: List<String>)

    private fun readReply(reader: BufferedReader): SmtpReply {
        val lines = mutableListOf<String>()
        var code = -1
        while (true) {
            val line = reader.readLine() ?: error("SMTP server closed the connection unexpectedly")
            lines += line
            if (line.length >= 3) {
                code = line.take(3).toIntOrNull() ?: code
            }
            if (line.length < 4 || line[3] != '-') break
        }
        return SmtpReply(code, lines)
    }

    private fun expect(reply: SmtpReply, expected: Int, stage: String): List<String> =
        expect(reply, setOf(expected), stage)

    private fun expect(reply: SmtpReply, expected: Set<Int>, stage: String): List<String> {
        if (reply.code !in expected) {
            val detail = reply.lines.lastOrNull()?.drop(4)?.trim().orEmpty()
            error("$stage failed (${reply.code}${if (detail.isNotEmpty()) ": $detail" else ""})")
        }
        return reply.lines
    }
}
