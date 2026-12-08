plugins {
    `java-library`
}

java { toolchain { languageVersion.set(JavaLanguageVersion.of(17)) } }

// Pure Java: vendored Noise-Java (myst.noise), our crypto (myst.crypto), mesh/voice/net. Tests are JUnit 4.
dependencies {
    testImplementation("junit:junit:4.13.2")
}
