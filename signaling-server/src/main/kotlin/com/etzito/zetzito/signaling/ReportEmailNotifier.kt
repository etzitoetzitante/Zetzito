package com.etzito.zetzito.signaling

import jakarta.mail.Authenticator
import jakarta.mail.Message
import jakarta.mail.PasswordAuthentication
import jakarta.mail.Session
import jakarta.mail.Transport
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties

/**
 * Sends safety reports from the server. SMTP credentials are read only from
 * deployment environment variables and must never be bundled in the Android app.
 */
internal object ReportEmailNotifier {
    fun send(
        reportId: String,
        reporterUserId: String,
        targetUserId: String,
        targetDisplayName: String?,
        targetAge: Int?,
        targetCountry: String?,
        reason: String,
        details: String?,
        submittedAt: Long
    ): Boolean {
        val host = System.getenv("SMTP_HOST")?.takeIf { it.isNotBlank() } ?: return false
        val username = System.getenv("SMTP_USERNAME")?.takeIf { it.isNotBlank() } ?: return false
        val password = System.getenv("SMTP_PASSWORD")?.takeIf { it.isNotBlank() } ?: return false
        val from = System.getenv("SMTP_FROM")?.takeIf { it.isNotBlank() } ?: username
        val to = System.getenv("REPORT_EMAIL_TO")?.takeIf { it.isNotBlank() }
            ?: "etzitoetzitante@gmail.com"
        val port = System.getenv("SMTP_PORT")?.toIntOrNull() ?: 587
        val reasonLabel = when (reason) {
            "HARASSMENT" -> "Acoso o amenazas"
            "SPAM" -> "Spam"
            "UNDERAGE" -> "Posible menor de edad"
            "IMPERSONATION" -> "Suplantación de identidad"
            "EXPLICIT_CONTENT" -> "Contenido sexual o inapropiado"
            else -> "Otro"
        }
        if (port !in 1..65535) return false

        return runCatching {
            val properties = Properties().apply {
                put("mail.smtp.host", host)
                put("mail.smtp.port", port.toString())
                put("mail.smtp.auth", "true")
                put("mail.smtp.starttls.enable", (port == 587).toString())
                put("mail.smtp.starttls.required", (port == 587).toString())
                put("mail.smtp.ssl.enable", (port == 465).toString())
                put("mail.smtp.connectiontimeout", "10000")
                put("mail.smtp.timeout", "15000")
                put("mail.smtp.writetimeout", "15000")
            }
            val session = Session.getInstance(properties, object : Authenticator() {
                override fun getPasswordAuthentication() = PasswordAuthentication(username, password)
            })
            val message = MimeMessage(session).apply {
                setFrom(InternetAddress(from))
                setRecipients(Message.RecipientType.TO, InternetAddress.parse(to, true))
                subject = "[Zetzito] Nueva denuncia: ${reasonLabel}"
                val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.ROOT).format(Date(submittedAt))
                setText(
                    """
                    Se recibió una nueva denuncia en Zetzito.

                    Folio: ${reportId}
                    Fecha: ${date}
                    Motivo: ${reasonLabel} (${reason})

                    Perfil denunciado:
                    Nombre visible: ${targetDisplayName ?: "No disponible"}
                    Edad: ${targetAge?.toString() ?: "No disponible"}
                    País: ${targetCountry ?: "No disponible"}
                    ID del dispositivo: ${targetUserId}

                    ID del dispositivo que reporta: ${reporterUserId}

                    Detalles proporcionados:
                    ${details?.takeIf { it.isNotBlank() } ?: "Sin detalles adicionales"}

                    Estado: PENDIENTE DE REVISIÓN

                    Este mensaje es una notificación automática. No implica que la denuncia ya haya sido revisada.
                    """.trimIndent(),
                    "UTF-8"
                )
            }
            Transport.send(message)
        }.onFailure {
            System.err.println("Could not send safety report email: ${it.javaClass.simpleName}")
        }.isSuccess
    }
}
