description = "Kest testing (NestJS Test.createTestingModule + supertest): build the app with overrides, start it on a free port, call it, assert"
dependencies {
    api(project(":http-server"))
    api(project(":http-server-jdk"))
}
