plugins { id("com.google.devtools.ksp") }   // generates SentryModule_Kest
description = "Kest error monitoring: report unhandled errors to Sentry (and any ErrorReporter you write)"
dependencies { api(project(":http-server")) }
