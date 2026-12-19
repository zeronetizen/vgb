plugins {
    id("java-library")
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.jar"))))
    // javapoet is vendored in libs so the processor build
    // does not depend on network artifact resolution.
    implementation(project(":black-reflection"))
}
