plugins {
    kotlin("jvm")
}

/**
 * 这个模块不是 Android Gradle 模块。
 *
 * 它只是「用 Kotlin 编译器编译 Android 源码」的容器：
 * 运行期依赖由 android.jar 以 compileOnly 方式提供，打包交给 tools/build-apk.sh。
 * 而 AGP 只负责编排，真正必需的只有 aapt2 / d8 / apksigner 三个工具。
 */
repositories {
    // 可使用公开 Maven 镜像获取构建依赖。
    maven { url = uri("https://mirrors.cloud.tencent.com/nexus/repository/maven-public/") }
    mavenCentral()
}

val androidJar: String = run {
    // 不写死本机路径：优先环境变量，其次从 user.home 推导
    val home = (System.getProperty("user.home") ?: "").replace('\\', '/')
    val sdk = System.getenv("ANDROID_SDK_ROOT")
        ?: System.getenv("ANDROID_HOME")
        ?: "$home/AppData/Local/Android/Sdk"
    "$sdk/platforms/android-36/android.jar"
}

dependencies {
    implementation(project(":parse-core"))
    implementation(project(":merge-core"))
    implementation(project(":ledger-core"))
    compileOnly(files(androidJar))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    jvmToolchain(17)
    sourceSets["main"].kotlin.srcDir("../android/src")
}

/** 把所有运行期依赖打进一个 jar，交给 d8。 */
val fatJar = tasks.register<Jar>("fatJar") {
    archiveFileName.set("app-classes.jar")
    destinationDirectory.set(layout.buildDirectory.dir("fat"))
    from(sourceSets.main.get().output)
    from(provider {
        configurations.runtimeClasspath.get()
            .filter { it.name.endsWith(".jar") }
            .map { zipTree(it) }
    })
    exclude("META-INF/**", "META-INF/*.kotlin_module")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

tasks.named("build") { dependsOn(fatJar) }

tasks.test { useJUnitPlatform() }
