plugins {
    id("com.github.ElytraServers.elytra-conventions") version("v1.1.2")
    id("com.gtnewhorizons.gtnhconvention")
}

group = "asia.quanhuzeyu.architect"
apply(from = "gradle/git-version.gradle")
apply(from = "gradle/uilib-runtime.gradle.kts")
val architectCoreVersion = project.property("architectCoreVersion").toString()
val architectCoreRuntime by configurations.creating { isTransitive = false }
dependencies {
    add("devOnlyNonPublishable", "asia.quanhuzeyu.architect:core:$architectCoreVersion") { isTransitive = false }
    add(architectCoreRuntime.name, "asia.quanhuzeyu.architect:core:$architectCoreVersion") { isTransitive = false }
}
tasks.named<Jar>("jar") {
    from(provider { zipTree(architectCoreRuntime.singleFile) }) {
        exclude("META-INF/MANIFEST.MF", "META-INF/LICENSE", "LICENSE")
    }
}
val minecraftDevelopmentJar = tasks.register<Jar>("minecraftDevelopmentJar") {
    archiveClassifier.set("development-java8")
    from(sourceSets.main.get().output)
}
publishing {
    publications.create<MavenPublication>("minecraftDevelopment") {
        artifactId = "minecraft-host"
        artifact(minecraftDevelopmentJar)
        pom.licenses { license { name.set("MIT License"); url.set("https://opensource.org/license/mit/") } }
    }
    repositories.maven {
        name = "ArchitectWorkspace"
        url = uri(findProperty("architectPublicationRepository")?.toString()
            ?: layout.buildDirectory.dir("maven").get().asFile.toURI().toString())
    }
}
tasks.register("publishWorkspace") { dependsOn("publishMinecraftDevelopmentPublicationToArchitectWorkspaceRepository") }

// 桌面入口复用本仓生产输出，运行依赖按独立 source set 装配。
val desktop by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output + architectCoreRuntime
    runtimeClasspath += sourceSets.main.get().output + architectCoreRuntime
}
val commonUilibVersion = project.property("uilibVersion").toString()
val desktopUilibVersion = findProperty("uilibPlatformVersion")?.toString() ?: commonUilibVersion
dependencies {
    add(desktop.implementationConfigurationName, "asia.quanhuzeyu.uilib:desktop:$desktopUilibVersion")
    // 实例示例的背包格使用 MinecraftInventory。节点编辑器只依赖桌面与通用场景组件。
    add(
        desktop.implementationConfigurationName,
        "asia.quanhuzeyu.uilib:minecraft-host:${findProperty("uilibHostVersion") ?: commonUilibVersion}:development-java8"
    ) {
        isTransitive = false
    }
}
tasks.named<JavaCompile>(desktop.compileJavaTaskName) {
    javaCompiler.set(javaToolchains.compilerFor {
        languageVersion.set(JavaLanguageVersion.of(21))
    })
    options.release.set(21)
}
// Mod 构建检查生产 source set，desktopCheck 按需编译和检查桌面预览。
val modChecks = sourceSets.matching { it.name != desktop.name }
extensions.configure<org.gradle.api.plugins.quality.CheckstyleExtension> {
    setSourceSets(modChecks)
}
tasks.register("desktopCheck") {
    group = "verification"
    description = "编译并检查建筑师桌面预览"
    dependsOn(desktop.classesTaskName, "checkstyleDesktop")
}
tasks.register<JavaExec>("desktopGallery") {
    group = "application"
    description = "打开建筑师桌面工作台，编辑几何节点、查看实例示例和共享设置"
    classpath = desktop.runtimeClasspath
    mainClass.set("club.heiqi.qz_architect.client.ui.ArchitectDesktop")
    javaLauncher.set(javaToolchains.launcherFor {
        languageVersion.set(JavaLanguageVersion.of(21))
    })
    jvmArgs("-Dfile.encoding=UTF-8", "-Xmx1g")
    // 用户模型不能随 clean 一起删除。桌面运行时缓存仍归 build。
    val models = providers.gradleProperty("architectModels").getOrElse("run/architect-desktop/models")
    systemProperty("architect.models", project.file(models).absolutePath)
    val directory = layout.buildDirectory.dir("architect-desktop").get().asFile
    workingDir(directory)
    doFirst { directory.mkdirs() }
}
