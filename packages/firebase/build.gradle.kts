plugins { id("com.google.devtools.ksp") }   // generates FirebaseModule_Kest
description = "Kest Firebase (NestJS firebase-admin): Auth, Firestore, Storage, Cloud Messaging, Realtime Database and user management, with FirebaseAuthGuard, @FirebaseRoles and @FirebaseUser"
dependencies {
    api(project(":http-server"))
    api("com.google.firebase:firebase-admin:9.12.0")
    // @Public lives in the security package. The guard recognises it by name, so the module itself does not need security; the tests do.
    testImplementation(project(":security"))
}
