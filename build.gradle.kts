plugins {
    java
    application
    id("com.gradleup.shadow") version "9.6.1"
    // GraalVM native-image：字节码 → 本地二进制，./gradlew nativeCompile
    id("org.graalvm.buildtools.native") version "1.1.21"
}

group = "com.yumg"
version = "1.0.0-SNAPSHOT"

// 版本统一在这里管理：升级 Vert.x 时只改 vertxVersion。
val vertxVersion = "5.2.5"
val jacksonVersion = "2.21.9"
val logbackVersion = "1.5.32"
val micrometerVersion = "1.18.1"
val junitVersion = "5.14.0"

val launcherClass = "com.yumg.Application"

java {
    // Java 25：虚拟线程不再被 synchronized 钉住载体线程（JEP 491），业务代码可以放心使用阻塞 API。
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    // -parameters：保留方法参数名，反射和调试信息更友好。
    // -classfile：Vert.x 的 jar 引用了编译期注解（codegen），classpath 上没有时会刷屏警告，与业务无关。
    options.compilerArgs.addAll(listOf("-parameters", "-Xlint:all,-serial,-processing,-classfile"))
}

dependencies {
    // Vert.x 官方 BOM，锁定所有 vertx-* 模块的版本（也管理 Netty 的版本）。
    implementation(platform("io.vertx:vertx-stack-depchain:$vertxVersion"))
    implementation(platform("com.fasterxml.jackson:jackson-bom:$jacksonVersion"))
    implementation(platform("io.micrometer:micrometer-bom:$micrometerVersion"))

    // Web：路由、请求体解析、常用 handler。
    implementation("io.vertx:vertx-web")
    // 配置：多来源合并（yaml 文件 / 系统属性 / 环境变量）。
    implementation("io.vertx:vertx-config")
    implementation("io.vertx:vertx-config-yaml")
    // JSON 与 record / POJO 互转；jsr310 支持 LocalDate、OffsetDateTime 等 java.time 类型。
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    // 日志：Vert.x 会自动探测 SLF4J。
    implementation("ch.qos.logback:logback-classic:$logbackVersion")
    // 指标：Micrometer + Prometheus 输出格式（/metrics）。
    implementation("io.micrometer:micrometer-registry-prometheus")

    // Netty 原生传输（epoll），只在 Linux 上使用。每个 CPU 架构一个带原生库的 jar（约 100KB）。
    // macOS 上不用 kqueue：和 NIO 没有可测出的差别，加载原生库却让启动慢 0.2-0.8 秒（见 docs/performance.md）。
    listOf("linux-x86_64", "linux-aarch_64").forEach { runtimeOnly("io.netty:netty-transport-native-epoll::$it") }

    testImplementation(platform("org.junit:junit-bom:$junitVersion"))
    testImplementation("io.vertx:vertx-junit5")
    testImplementation("io.vertx:vertx-web-client")
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

application {
    mainClass.set(launcherClass)
    // Netty 加载 epoll 原生库要调用 System.loadLibrary，JDK 22+ 不声明会打印警告。
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

tasks.named<JavaExec>("run") {
    // ./gradlew run -Papp.profile=prod 可切换 profile。
    systemProperty("app.profile", project.findProperty("app.profile") ?: "dev")
    // 经 Gradle 转发的输出不是终端，无法自动检测，开发时默认开启颜色；-Pconsole.color=never 可关闭。
    systemProperty("console.color", project.findProperty("console.color") ?: "always")
}

// 把项目名和版本写入 build-info.properties，启动横幅里展示。
tasks.processResources {
    val buildInfo = mapOf("name" to rootProject.name, "version" to project.version.toString())
    inputs.properties(buildInfo)
    filesMatching("build-info.properties") {
        expand(buildInfo)
    }
}

tasks.test {
    useJUnitPlatform()
    // ConfigConsistencyTest 用来定位 .env.example 和 docs。
    systemProperty("project.dir", projectDir.absolutePath)
    // 在独立目录里运行测试，避免读到项目根目录下本地开发用的 .env 和 config/application.yaml。
    val testWorkDir = layout.buildDirectory.dir("test-work").get().asFile
    workingDir = testWorkDir
    doFirst { testWorkDir.mkdirs() }
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// ./gradlew shadowJar 产出可直接 java -jar 运行的 fat jar：build/libs/vertx-starter-java-fat.jar
tasks.shadowJar {
    archiveClassifier.set("fat")
    archiveVersion.set("")
    // Shadow 9 默认丢弃重复文件，需 INCLUDE 才能合并各依赖的 META-INF/services（vertx-config 等靠 SPI 加载）。
    duplicatesStrategy = DuplicatesStrategy.INCLUDE
    mergeServiceFiles()
    // java -jar 运行时允许 Netty 加载 epoll 原生库，不打印受限方法警告。
    manifest {
        attributes("Enable-Native-Access" to "ALL-UNNAMED")
    }
}

// ./gradlew nativeCompile 产出本地二进制：build/native/nativeCompile/vertx-starter-java
// 需要用 GraalVM 运行 Gradle（JAVA_HOME 或 GRAALVM_HOME 指向 GraalVM），详见 docs/native-image.md。
graalvmNative {
    // 直接使用运行 Gradle 的 GraalVM，不按 toolchain 另找 JDK。
    toolchainDetection.set(false)
    binaries {
        named("main") {
            imageName.set(rootProject.name)
            mainClass.set(launcherClass)
            buildArgs.addAll(
                // 构建失败时直接报错，不退回到依赖 JVM 的 fallback image。
                "--no-fallback",
                "-H:+ReportExceptionStackTraces",
                // Netty 4.2 在 JDK 22+ 上用 FFM 的 Arena.ofShared 释放直接内存，native image 默认不支持，不开启时停机会报错。
                "-H:+UnlockExperimentalVMOptions",
                "-H:+SharedArenaSupport",
                // Netty 加载 epoll 原生库要调用 System.loadLibrary，不声明会在启动时打印警告。
                "--enable-native-access=ALL-UNNAMED",
            )
        }
    }
    // 使用 GraalVM 官方的第三方库元数据仓库（Netty、Jackson、logback 等的反射配置）。
    metadataRepository {
        enabled.set(true)
    }
    // ./gradlew -Pagent test 用 tracing agent 跑测试，记录运行时用到的反射、资源、代理；
    // 再用 ./gradlew metadataCopy 合并到 src/main/resources/META-INF/native-image。
    agent {
        defaultMode.set("standard")
        accessFilterFiles.from("src/native-agent/access-filter.json")
        metadataCopy {
            inputTaskNames.add("test")
            outputDirectories.add("src/main/resources/META-INF/native-image/com.yumg/generated")
            mergeWithExisting.set(true)
        }
    }
}
