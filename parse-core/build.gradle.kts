plugins {
    kotlin("jvm")
    application
}

repositories {
    mavenCentral()
}

dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    jvmToolchain(17)
}

application {
    mainClass.set("org.flowledger.parse.cli.ParseCliKt")
    applicationDefaultJvmArgs = listOf("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8")
}

tasks.named<JavaExec>("run") {
    // 允许把通知原文通过管道喂给解析测试器
    standardInput = System.`in`
}

tasks.test {
    useJUnitPlatform()
    // 黄金样本库在仓库根目录的 samples/，由使用者直接往里丢文件
    systemProperty("samples.dir", rootProject.file("samples").absolutePath)
    testLogging {
        events("failed")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
