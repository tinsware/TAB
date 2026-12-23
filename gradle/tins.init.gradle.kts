// Tool used for preparing these Paper versions does not support Java 25, which makes the build fail unless the result
// is already cached. Usage: ./gradlew -I gradle/tins.init.gradle.kts build
allprojects {
    if (name != "paper_1_21_4" && name != "paper_1_21_9") return@allprojects
    plugins.withId("io.papermc.paperweight.userdev") {
        val java21 = extensions.getByType<JavaToolchainService>().launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }
        val paperweight = extensions.getByName("paperweight")
        @Suppress("UNCHECKED_CAST")
        (paperweight.javaClass.getMethod("getJavaLauncher").invoke(paperweight) as Property<JavaLauncher>).set(java21)
    }
}
