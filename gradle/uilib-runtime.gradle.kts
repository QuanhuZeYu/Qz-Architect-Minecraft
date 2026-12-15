// 运行下界与本次正式消费的宿主坐标一致，避免新API仍接受缺少能力的旧宿主。
val uilibRuntimeVersion = project.property("uilibHostVersion").toString()
val generatedUilibDependencyDir = layout.buildDirectory.dir("generated/sources/uilibDependency/java")
val generateUilibDependency = tasks.register("generateUilibDependency") {
    val hostVersion = uilibRuntimeVersion
    val outputDirectory = generatedUilibDependencyDir
    inputs.property("uilibHostVersion", hostVersion)
    outputs.dir(outputDirectory)
    doLast {
        val version = hostVersion
        require(version.matches(Regex("[0-9A-Za-z.+_-]+"))) { "非法 UILib 宿主版本：$version" }
        val major = version.substringBefore('.').toInt()
        val dependency = "required-after:qz_uilib@[$version,${major + 1}.0.0)"
        val packageDir = outputDirectory.get().asFile.resolve("club/heiqi/qz_architect")
        packageDir.mkdirs()
        packageDir.resolve("UilibRuntimeDependency.java").writeText(listOf(
            "package club.heiqi.qz_architect;",
            "",
            "/** 由实际 UILib 宿主依赖生成的 FML 运行约束。 */",
            "final class UilibRuntimeDependency {",
            "    static final String VALUE = " + '"' + dependency + '"' + ";",
            "    private UilibRuntimeDependency() {}",
            "}",
            ""
        ).joinToString(System.lineSeparator()))
    }
}
extensions.getByType<org.gradle.api.tasks.SourceSetContainer>().named("main") {
    java.srcDir(generateUilibDependency)
}
