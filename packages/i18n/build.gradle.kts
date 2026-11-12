plugins { id("com.google.devtools.ksp") }   // generates I18nModule_Kest
description = "Kest internationalization: message bundles, Accept-Language, interpolation and plurals"
dependencies {
    api(project(":http-server"))
    implementation("com.fasterxml.jackson.core:jackson-databind:2.18.2")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.18.2")
}
