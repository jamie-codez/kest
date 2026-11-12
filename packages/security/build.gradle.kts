plugins { id("com.google.devtools.ksp") }   // generates SecurityModule_Kest
description = "Kest security (NestJS @nestjs/jwt + passport): JWT signing and verification (HS256/384/512, RS256), JwtAuthGuard, password hashing (PBKDF2, bcrypt, argon2id), strategies"
dependencies {
    api(project(":http-server"))
    compileOnly("org.bouncycastle:bcprov-jdk18on:1.78.1")   // bcrypt and argon2id; the application adds it when it uses them
}
