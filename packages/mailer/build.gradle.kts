plugins { id("com.google.devtools.ksp") }   // generates MailerModule_Kest
description = "Kest mailer (nestjs-modules/mailer): send text/HTML mail with attachments over SMTP (Jakarta Mail), with Mustache templates (inline, or named files through any view engine)"
dependencies {
    api(project(":template"))
    api("jakarta.mail:jakarta.mail-api:2.1.3")
    api("org.eclipse.angus:angus-mail:2.0.3")
}
