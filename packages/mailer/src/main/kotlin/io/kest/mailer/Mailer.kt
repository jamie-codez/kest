package io.kest.mailer

import io.kest.core.DynamicModule
import io.kest.core.Module
import io.kest.core.ProviderDef
import jakarta.activation.DataHandler
import jakarta.mail.Message
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import jakarta.mail.util.ByteArrayDataSource
import java.util.Properties

class MailAttachment @JvmOverloads constructor(val filename: String, val bytes: ByteArray, val contentType: String = "application/octet-stream")

class Mail @JvmOverloads constructor(
    val to: List<String>,
    val subject: String,
    val text: String? = null,
    val html: String? = null,
    val cc: List<String> = emptyList(),
    val bcc: List<String> = emptyList(),
    val from: String? = null,
    val replyTo: String? = null,
    val attachments: List<MailAttachment> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
)

class MailerOptions {
    var host: String = "localhost"
    var port: Int = 25
    var user: String? = null
    var password: String? = null
    /** Upgrade the connection with STARTTLS (port 587). */
    var startTls: Boolean = false
    /** Implicit TLS (port 465). */
    var ssl: Boolean = false
    /** Default sender, e.g. "Shop <no-reply@shop.example>". */
    var from: String? = null
    var timeoutMillis: Int = 10_000
    /**
     * The engine for [MailerService.sendView]: templates named like `welcome` are looked up by it (`templates/welcome.html` on the classpath by default).
     * Use any [io.kest.template.ViewEngine], e.g. FreeMarker or Thymeleaf from the `views-*` packages.
     */
    var views: io.kest.template.ViewEngine = io.kest.template.MustacheEngine(io.kest.template.TemplateLoader.classpath("templates", ".html"))
    /** Engine for the plain-text part of [MailerService.sendView] (`templates/welcome.txt`). */
    var textViews: io.kest.template.ViewEngine = io.kest.template.MustacheEngine(io.kest.template.TemplateLoader.classpath("templates", ".txt"))
}

/**
 * Inline Mustache: `{{name}}` is replaced with the HTML-escaped value, `{{{name}}}` with the raw value, `{{a.b}}` reads nested maps,
 * `{{#list}}...{{/list}}` repeats, `{{^list}}...{{/list}}` shows when empty. See [io.kest.template.MustacheEngine] for everything it supports.
 */
object Template {
    private val engine = io.kest.template.MustacheEngine(io.kest.template.TemplateLoader.inMemory(emptyMap()))
    @JvmStatic fun render(template: String, values: Map<String, Any?>): String = engine.renderString(template, values)
}

@io.kest.core.Provided
class MailerService(private val o: MailerOptions) {
    private val session: Session = Session.getInstance(Properties().apply {
        put("mail.smtp.host", o.host); put("mail.smtp.port", o.port.toString())
        put("mail.smtp.connectiontimeout", o.timeoutMillis.toString()); put("mail.smtp.timeout", o.timeoutMillis.toString()); put("mail.smtp.writetimeout", o.timeoutMillis.toString())
        if (o.user != null) put("mail.smtp.auth", "true")
        if (o.startTls) put("mail.smtp.starttls.enable", "true")
        if (o.ssl) put("mail.smtp.ssl.enable", "true")
    })

    /** Sends the message; blocks until the SMTP server accepts it and throws if it refuses. */
    fun send(mail: Mail) {
        require(mail.text != null || mail.html != null) { "A mail needs a text or html body" }
        val msg = MimeMessage(session)
        msg.setFrom(InternetAddress(mail.from ?: o.from ?: throw IllegalArgumentException("No sender: set MailerOptions.from or Mail.from")))
        mail.to.forEach { msg.addRecipient(Message.RecipientType.TO, InternetAddress(it)) }
        mail.cc.forEach { msg.addRecipient(Message.RecipientType.CC, InternetAddress(it)) }
        mail.bcc.forEach { msg.addRecipient(Message.RecipientType.BCC, InternetAddress(it)) }
        mail.replyTo?.let { msg.replyTo = arrayOf(InternetAddress(it)) }
        mail.headers.forEach { (k, v) -> msg.setHeader(k, v) }
        msg.setSubject(mail.subject, "UTF-8")

        val body = MimeMultipart("alternative").also { alt ->
            mail.text?.let { alt.addBodyPart(MimeBodyPart().apply { setText(it, "UTF-8", "plain") }) }
            mail.html?.let { alt.addBodyPart(MimeBodyPart().apply { setText(it, "UTF-8", "html") }) }
        }
        if (mail.attachments.isEmpty()) msg.setContent(body)
        else msg.setContent(MimeMultipart("mixed").also { mixed ->
            mixed.addBodyPart(MimeBodyPart().apply { setContent(body) })
            mail.attachments.forEach { a -> mixed.addBodyPart(MimeBodyPart().apply { dataHandler = DataHandler(ByteArrayDataSource(a.bytes, a.contentType)); fileName = a.filename }) }
        })
        msg.saveChanges()
        session.getTransport(if (o.ssl) "smtps" else "smtp").use { t ->
            if (o.user != null) t.connect(o.host, o.port, o.user, o.password) else t.connect(o.host, o.port, null, null)
            t.sendMessage(msg, msg.allRecipients)
        }
    }

    /**
     * Sends the template file called [view] (HTML) rendered with [model], and `<view>.txt` as the text part when [withText] and it exists.
     * The subject is itself a template: `"Welcome, {{name}}"`. A broken or missing template throws before anything is sent.
     */
    @JvmOverloads
    fun sendView(to: List<String>, subject: String, view: String, model: Map<String, Any?>, withText: Boolean = true, attachments: List<MailAttachment> = emptyList()) {
        val html = o.views.render(view, model)
        val text = if (withText) runCatching { o.textViews.render(view, model) }.getOrNull() else null
        send(Mail(to, Template.render(subject, model), text = text, html = html, attachments = attachments))
    }

    /** Renders [template] (HTML) and [textTemplate] with [values], then sends. */
    @JvmOverloads
    fun sendTemplate(to: List<String>, subject: String, template: String, values: Map<String, Any?>, textTemplate: String? = null) =
        send(Mail(to, Template.render(subject, values), text = textTemplate?.let { Template.render(it, values) }, html = Template.render(template, values)))
}

@Module(global = true)
class MailerModule {
    companion object {
        @JvmStatic fun register(configure: MailerOptions.() -> Unit): DynamicModule = forRoot(configure)
        @JvmStatic fun register(configure: java.util.function.Consumer<MailerOptions>): DynamicModule = forRoot(configure)
        @JvmStatic fun registerAsync(configure: MailerOptions.(io.kest.core.Resolver) -> Unit): DynamicModule = forRootAsync(configure)
        @JvmStatic fun forRoot(configure: MailerOptions.() -> Unit): DynamicModule {
            val service = MailerService(MailerOptions().apply(configure))
            return DynamicModule(MailerModule::class, listOf(ProviderDef(type = MailerService::class, factory = { service })))
        }
        @JvmStatic fun forRootAsync(configure: MailerOptions.(io.kest.core.Resolver) -> Unit): DynamicModule =
            DynamicModule.async(MailerModule::class, listOf(MailerService::class)) { r -> forRoot { configure(r) } }
        @kotlin.jvm.JvmName("typedAsync")
        inline fun <reified A : Any> forRootAsync(crossinline configure: MailerOptions.(A) -> Unit): DynamicModule = forRootAsync { r -> configure(r.get(A::class)) }
        @JvmStatic fun forRoot(configure: java.util.function.Consumer<MailerOptions>): DynamicModule = forRoot { configure.accept(this) }
    }
}
