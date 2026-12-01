/*
 * Copyright 2020-present HiveMQ and the HiveMQ Community
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hivemq.tools.license.gradle.sbom

import com.fasterxml.jackson.databind.ObjectMapper
import com.hivemq.tools.license.gradle.FixtureRepository
import com.hivemq.tools.license.gradle.FixtureRepository.PomLicense
import org.assertj.core.api.Assertions.assertThat
import org.cyclonedx.Version
import org.cyclonedx.parsers.JsonParser
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

class GenerateSbomIntegrationTest {

    @TempDir
    lateinit var projectDir: File

    // supplied by the build (see build.gradle.kts); lazy, so only the test that applies Shadow needs the property
    private val shadowVersion by lazy {
        requireNotNull(System.getProperty("test.plugin.shadow.version")) {
            "System property 'test.plugin.shadow.version' is not set; run the tests through Gradle."
        }
    }

    private fun gradleRunner(vararg args: String) = GradleRunner.create()
        .withProjectDir(projectDir)
        .withPluginClasspath()
        .withArguments(*args)
        .withEnvironment(GitTestRepository.isolatedEnv(projectDir))

    /**
     * A project with two real dependencies, or with none for a test that does not need Maven Central;
     * [hivemqLicense] goes into the extension block.
     */
    private fun setup(hivemqLicense: String = "", externalDependencies: Boolean = true) {
        projectDir.resolve("settings.gradle.kts").writeText("""rootProject.name = "sbom-project"""")
        val buildScript = """
            import java.time.Instant

            plugins {
                java
                id("com.hivemq.tools.license")
            }
            hivemqLicense {
                thirdPartyLicenseDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
                $hivemqLicense
            }
            """.trimIndent()
        val dependencies = """
            repositories {
                mavenCentral()
            }
            dependencies {
                implementation("com.google.guava:guava:33.4.0-jre")
                implementation("org.slf4j:slf4j-api:2.0.16")
            }
            """.trimIndent()
        projectDir.resolve("build.gradle.kts")
            .writeText(if (externalDependencies) "$buildScript\n$dependencies" else buildScript)
    }

    /**
     * Puts `libs/vendored.jar` into [configuration] of the project in [dir] as a file dependency, like a jar checked
     * into a repository.
     */
    private fun addVendoredJar(dir: File = projectDir, configuration: String = "implementation") {
        val jar = dir.resolve("libs/vendored.jar")
        jar.parentFile.mkdirs()
        val manifest = Manifest().apply { mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0" }
        JarOutputStream(jar.outputStream(), manifest).close()
        dir.resolve("build.gradle.kts").appendText(
            "\n" + """
            dependencies {
                "$configuration"(files("libs/vendored.jar"))
            }
            """.trimIndent()
        )
    }

    private val fixedTimestamp = """sbomTimestamp.set(Instant.parse("2026-01-02T03:04:05Z"))"""

    private fun sbom() = projectDir.resolve("build/sbom/sbom-project.cdx.json")

    private val mapper = ObjectMapper()

    // --- Content ---

    @Test
    fun `declares the dependency graph incomplete with a file dependency`() {
        setup(fixedTimestamp, externalDependencies = false)
        addVendoredJar()

        val result = gradleRunner("generateSbom").build()

        // CycloneDX leaves the jar out without a warning, so the graph in the SBOM is not complete
        assertThat(sbom().readText()).doesNotContain("vendored")
        assertThat(mapper.readTree(sbom())["compositions"][0]["aggregate"].asText()).isEqualTo("incomplete")
        assertThat(result.output).contains(
            "The SBOM of project ':' declares its dependency graph incomplete: runtimeClasspath has file " +
                "dependencies: vendored.jar"
        )
    }

    @Test
    fun `declares the dependency graph incomplete with a file dependency in an additional configuration`() {
        setup("additionalConfigurations.add(\"extra\")\n$fixedTimestamp", externalDependencies = false)
        projectDir.resolve("build.gradle.kts").appendText("\nval extra by configurations.creating")
        addVendoredJar(configuration = "extra")

        val result = gradleRunner("generateSbom").build()

        assertThat(mapper.readTree(sbom())["compositions"][0]["aggregate"].asText()).isEqualTo("incomplete")
        // by the name the build script uses, not by the name of the configuration the plugin resolves in its place
        assertThat(result.output)
            .contains(
                "The SBOM of project ':' declares its dependency graph incomplete: extra has file dependencies: " +
                    "vendored.jar"
            )
            .doesNotContain("hivemqLicense_extra")
    }

    @Test
    fun `declares the dependency graph incomplete with a file dependency of a project dependency`() {
        projectDir.resolve("settings.gradle.kts").writeText(
            """
            rootProject.name = "multi-project"
            include("lib", "app")
            """.trimIndent()
        )
        projectDir.resolve("lib").mkdirs()
        // a project has no license, so lib takes an own group, which leaves it out, or generateSbom fails
        projectDir.resolve("lib/build.gradle.kts").writeText(
            """
            plugins {
                java
            }
            group = "com.hivemq"
            """.trimIndent()
        )
        addVendoredJar(projectDir.resolve("lib"))
        projectDir.resolve("app").mkdirs()
        projectDir.resolve("app/build.gradle.kts").writeText(
            """
            import java.time.Instant

            plugins {
                java
                id("com.hivemq.tools.license")
            }
            hivemqLicense {
                thirdPartyLicenseDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
                $fixedTimestamp
            }
            dependencies {
                implementation(project(":lib"))
            }
            """.trimIndent()
        )

        val result = gradleRunner(":app:generateSbom").build()

        // lib declares the jar, so app has no file dependency of its own, and CycloneDX leaves the jar out
        val sbom = projectDir.resolve("app/build/sbom/app.cdx.json")
        assertThat(sbom.readText()).doesNotContain("vendored")
        assertThat(mapper.readTree(sbom)["compositions"][0]["aggregate"].asText()).isEqualTo("incomplete")
        assertThat(result.output).contains(
            "The SBOM of project ':app' declares its dependency graph incomplete: runtimeClasspath has file " +
                "dependencies: vendored.jar"
        )
        // finding the file needs no jar of lib
        assertThat(result.task(":lib:jar")).isNull()
    }

    @Test
    fun `declares the dependency graph incomplete with a module that cannot be resolved`() {
        setup(fixedTimestamp)
        projectDir.resolve("build.gradle.kts").appendText(
            "\n" + """
            dependencies {
                implementation("org.example.missing:does-not-exist:1.0")
            }
            """.trimIndent()
        )

        val result = gradleRunner("generateSbom").build()

        // CycloneDX resolves leniently: it leaves the module out and only logs it
        assertThat(result.task(":generateDependencyBom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(":generateSbom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        val sbom = mapper.readTree(sbom())
        assertThat(sbom["components"].map { it["name"].asText() }).contains("guava").doesNotContain("does-not-exist")
        assertThat(sbom["compositions"][0]["aggregate"].asText()).isEqualTo("incomplete")
        assertThat(result.output).contains(
            "The SBOM of project ':' declares its dependency graph incomplete: runtimeClasspath could not resolve " +
                "org.example.missing:does-not-exist:1.0"
        )
    }

    @Test
    fun `declares the dependency graph incomplete with a reason the build declares`() {
        setup("sbomIncompleteReasons.add(\"bundles a frontend\")\n$fixedTimestamp", externalDependencies = false)

        val result = gradleRunner("generateSbom").build()

        // what the jar bundles outside dependency resolution is invisible to the plugin, so the build says so
        assertThat(mapper.readTree(sbom())["compositions"][0]["aggregate"].asText()).isEqualTo("incomplete")
        // the build knows its own gap, so nothing warns about it, but the output says why the SBOM is incomplete
        assertThat(result.output)
            .doesNotContain("declares its dependency graph incomplete")
            .contains("The SBOM of project ':' is incomplete for the reasons the build declares: bundles a frontend")
    }

    @Test
    fun `describes the dependencies with their files, licenses and creators`() {
        setup(fixedTimestamp)

        gradleRunner("generateSbom").build()

        val sbom = mapper.readTree(sbom())
        val guava = sbom["components"].first { it["name"].asText() == "guava" }
        assertThat(guava["properties"].map { it["name"].asText() to it["value"].asText() })
            .contains(
                "bsi:component:filename" to "guava-33.4.0-jre.jar",
                "bsi:component:executable" to "executable",
                "bsi:component:archive" to "archive",
                "bsi:component:structured" to "structured",
            )
        assertThat(guava["licenses"].map { it["license"]["id"].asText() to it["license"]["acknowledgement"].asText() })
            .containsExactly("Apache-2.0" to "declared", "Apache-2.0" to "concluded")
        // The creator reference comes from the <organization> and <scm> elements of a component's own POM. Guava's POM
        // has neither, only a project <url>, which is not used, so the creator is asserted on checker-qual instead.
        val checkerQual = sbom["components"].first { it["name"].asText() == "checker-qual" }
        assertThat(checkerQual["manufacturer"]["url"][0].asText())
            .startsWith("https://github.com/typetools/checker-framework")
        assertThat(sbom["metadata"]["manufacturer"]["name"].asText()).isEqualTo("HiveMQ GmbH")
        assertThat(sbom["metadata"]["manufacturer"]["contact"][0]["email"].asText()).isEqualTo("security@hivemq.com")
        assertThat(sbom["metadata"]["component"]["properties"].map { it["value"].asText() })
            .contains("sbom-project.jar")
        assertThat(sbom["compositions"][0]["aggregate"].asText()).isEqualTo("complete")
    }

    @Test
    fun `describes the files of the additional configurations`() {
        setup("additionalConfigurations.add(\"extra\")\n$fixedTimestamp", externalDependencies = false)
        // the plugin creates the configuration it resolves, hivemqLicense_extra, only after the build script ran
        projectDir.resolve("build.gradle.kts").appendText(
            "\n" + """
            val extra by configurations.creating
            repositories {
                mavenCentral()
            }
            dependencies {
                extra("org.slf4j:slf4j-api:2.0.16")
            }
            """.trimIndent()
        )

        gradleRunner("generateSbom").build()

        val slf4j = mapper.readTree(sbom())["components"].first { it["name"].asText() == "slf4j-api" }
        assertThat(slf4j["properties"].map { it["name"].asText() to it["value"].asText() })
            .contains("bsi:component:filename" to "slf4j-api-2.0.16.jar")
    }

    @Test
    fun `does not build the jar or the jars of project dependencies`() {
        projectDir.resolve("settings.gradle.kts").writeText(
            """
            rootProject.name = "multi-project"
            include("lib", "app")
            """.trimIndent()
        )
        projectDir.resolve("lib").mkdirs()
        // a project has no license, so an override gives lib one, or generateSbom fails
        projectDir.resolve("lib/build.gradle.kts").writeText(
            """
            plugins {
                java
            }
            group = "com.example"
            """.trimIndent()
        )
        projectDir.resolve("app").mkdirs()
        projectDir.resolve("app/build.gradle.kts").writeText(
            """
            import java.time.Instant

            plugins {
                java
                id("com.hivemq.tools.license")
            }
            hivemqLicense {
                thirdPartyLicenseDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
                overriddenLicenses.put("com.example:lib", "Apache-2.0")
                $fixedTimestamp
            }
            dependencies {
                implementation(project(":lib"))
            }
            """.trimIndent()
        )

        val result = gradleRunner(":app:generateSbom").build()

        assertThat(result.task(":app:generateSbom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(":app:jar")).isNull()
        assertThat(result.task(":lib:jar")).isNull()
        val sbom = mapper.readTree(projectDir.resolve("app/build/sbom/app.cdx.json"))
        assertThat(sbom["metadata"]["component"].path("properties").map { it["value"].asText() }).contains("app.jar")
        // lib's component gets no file: the artifact view keeps module artifacts only, so that no jar has to be built
        val lib = sbom["components"].first { it["name"].asText() == "lib" }
        assertThat(lib.path("properties").map { it["name"].asText() }).doesNotContain("bsi:component:filename")
    }

    @Test
    fun `fails on a blank reason the build declares`() {
        setup("sbomIncompleteReasons.add(\" \")\n$fixedTimestamp", externalDependencies = false)

        val result = gradleRunner("generateSbom").buildAndFail()

        assertThat(result.output).contains(
            "Task ':generateSbom' got a blank declared incomplete reason (hivemqLicense.sbomIncompleteReasons): [ ]"
        )
        assertThat(sbom()).doesNotExist()
    }

    @Test
    fun `keeps the file names and the incomplete graph when the configuration cache is reused`() {
        setup(fixedTimestamp)
        addVendoredJar()
        // Compiles the build script first: compiling it in a configuration-cache run records system properties that
        // change between TestKit runs, which would discard the entry.
        gradleRunner("help").build()
        val args = arrayOf("generateSbom", "--configuration-cache")
        val first = gradleRunner(*args).build()
        assertThat(first.output).contains("Configuration cache entry stored")
        // without its output the task runs again, with the inputs read from the stored entry
        projectDir.resolve("build/sbom").deleteRecursively()

        val result = gradleRunner(*args).build()

        assertThat(result.output)
            .contains("Reusing configuration cache")
            .contains("declares its dependency graph incomplete: runtimeClasspath has file dependencies: vendored.jar")
        assertThat(result.task(":generateSbom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        val sbom = mapper.readTree(sbom())
        val guava = sbom["components"].first { it["name"].asText() == "guava" }
        assertThat(guava["properties"].map { it["name"].asText() to it["value"].asText() })
            .contains("bsi:component:filename" to "guava-33.4.0-jre.jar")
        assertThat(sbom["compositions"][0]["aggregate"].asText()).isEqualTo("incomplete")
    }

    @Test
    fun `names a file dependency once when runtimeClasspath is an additional configuration too`() {
        setup("additionalConfigurations.add(\"runtimeClasspath\")\n$fixedTimestamp", externalDependencies = false)
        addVendoredJar()

        // the BOM task reads runtimeClasspath and the wrapper the plugin resolves in its place, which find the same jar
        val result = gradleRunner("generateSbom").build()

        assertThat(result.output).containsOnlyOnce("runtimeClasspath has file dependencies: vendored.jar")
    }

    @Test
    fun `names no file without the java plugin`() {
        projectDir.resolve("settings.gradle.kts").writeText("""rootProject.name = "plain-project"""")
        projectDir.resolve("build.gradle.kts").writeText(
            """
            import java.time.Instant

            plugins {
                base
                id("com.hivemq.tools.license")
            }
            hivemqLicense {
                thirdPartyLicenseDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
                $fixedTimestamp
            }
            """.trimIndent()
        )

        val result = gradleRunner("generateSbom").build()

        assertThat(result.task(":generateSbom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        val sbom = mapper.readTree(projectDir.resolve("build/sbom/plain-project.cdx.json"))
        assertThat(sbom["metadata"]["component"].path("properties").map { it["name"].asText() })
            .doesNotContain("bsi:component:filename")
    }

    // Shadow registers shadowJar only once it sees the java plugin, so with java last the task does not exist when
    // the plugin callbacks run; the last order applies Shadow's legacy id
    @ParameterizedTest
    @ValueSource(
        strings = ["java, license, shadow", "shadow, license, java", "license, shadow, java", "legacy, license, java"]
    )
    fun `names the shadow jar as the top-level file when the Shadow plugin is applied`(order: String) {
        val plugins = mapOf(
            "java" to "java",
            "license" to """id("com.hivemq.tools.license")""",
            "shadow" to """id("com.gradleup.shadow") version "$shadowVersion"""",
            // the last release published under that id
            "legacy" to """id("com.github.johnrengelman.shadow") version "8.1.1"""",
        )
        projectDir.resolve("settings.gradle.kts").writeText("""rootProject.name = "sbom-project"""")
        projectDir.resolve("build.gradle.kts").writeText(
            """
            import java.time.Instant

            plugins {
                ${order.split(", ").joinToString("\n                ") { plugins.getValue(it) }}
            }
            version = "1.2.3"
            hivemqLicense {
                thirdPartyLicenseDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
                $fixedTimestamp
            }
            """.trimIndent()
        )

        val result = gradleRunner("generateSbom").build()

        assertThat(result.task(":shadowJar")).isNull()
        val component = mapper.readTree(sbom())["metadata"]["component"]
        assertThat(component["properties"].map { it["name"].asText() to it["value"].asText() })
            .contains("bsi:component:filename" to "sbom-project-1.2.3-all.jar")
    }

    @Test
    fun `overriddenLicenses sets the concluded license of a dependency`() {
        setup("overriddenLicenses.put(\"com.google.guava:guava\", \"MIT\")\n$fixedTimestamp")

        gradleRunner("generateSbom").build()

        val guava = mapper.readTree(sbom())["components"].first { it["name"].asText() == "guava" }
        val concluded = guava["licenses"].filter { it["license"]["acknowledgement"].asText() == "concluded" }
        assertThat(concluded)
            .containsExactly(mapper.readTree("""{ "license": { "id": "MIT", "acknowledgement": "concluded" } }"""))
    }

    @Test
    fun `reads an additional configuration whose name contains a regular expression metacharacter`() {
        setup("additionalConfigurations.add(\"extra+libs\")\n$fixedTimestamp", externalDependencies = false)
        projectDir.resolve("build.gradle.kts").appendText(
            """

            repositories {
                mavenCentral()
            }
            configurations.create("extra+libs")
            dependencies {
                "extra+libs"("org.slf4j:slf4j-api:2.0.16")
            }
            """.trimIndent()
        )

        gradleRunner("generateSbom").build()

        assertThat(projectDir.resolve("build/license/bom.json").readText()).contains("slf4j-api")
        assertThat(sbom().readText()).contains("slf4j-api")
    }

    @Test
    fun `sbomCreator and sbomArtifactFileName override the defaults`() {
        setup("sbomCreator.set(\"security@example.com\")\nsbomArtifactFileName.set(\"hivemq.jar\")\n$fixedTimestamp")

        gradleRunner("generateSbom").build()

        val sbom = mapper.readTree(sbom())
        assertThat(sbom["metadata"]["manufacturer"]["contact"][0]["email"].asText()).isEqualTo("security@example.com")
        assertThat(sbom["metadata"]["component"]["properties"].map { it["value"].asText() }).contains("hivemq.jar")
    }

    @Test
    fun `warns about the detected reasons only, not about the ones the build declares`() {
        setup("sbomIncompleteReasons.add(\"bundles a frontend\")\n$fixedTimestamp", externalDependencies = false)
        addVendoredJar()

        val result = gradleRunner("generateSbom").build()

        assertThat(mapper.readTree(sbom())["compositions"][0]["aggregate"].asText()).isEqualTo("incomplete")
        assertThat(result.output)
            .contains(
                "The SBOM of project ':' declares its dependency graph incomplete: runtimeClasspath has file " +
                    "dependencies: vendored.jar"
            )
            .doesNotContain("vendored.jar; bundles a frontend")
            .contains("The SBOM of project ':' is incomplete for the reasons the build declares: bundles a frontend")
    }

    @Test
    fun `writes a document that is valid for the spec version it declares`() {
        setup(fixedTimestamp)

        gradleRunner("generateSbom").build()

        // What ships is CycloneDX's output for real dependencies, which the unit test fixtures only imitate, with the
        // enricher's fields and the normalizer's rewrite on top; that whole file has to fit the schema it names.
        val schema = Version.fromVersionString(mapper.readTree(sbom())["specVersion"].asText())
        val errors = JsonParser().validate(sbom().readBytes(), schema)
        assertThat(errors.map { it.message }).isEmpty()
    }

    @Test
    fun `writes a license decision as the concluded license and names it in the output of every license task`() {
        // a library under a license nobody approved, which the build decided to use under terms of its own
        val gpl = PomLicense("GNU General Public License v3.0", "https://www.gnu.org/licenses/gpl-3.0.txt")
        FixtureRepository.module(projectDir.resolve("repo"), "gpl-lib", "1.0.0", licenses = listOf(gpl))
        setup(
            """
            decide(
                "com.example:gpl-lib", "LicenseRef-example-commercial", "commercial license, contract 17",
                "https://example.com/terms",
            )
            $fixedTimestamp
            """.trimIndent(),
            externalDependencies = false,
        )
        projectDir.resolve("build.gradle.kts").appendText(
            "\n" + """
            repositories {
                maven { url = uri("repo") }
            }
            dependencies {
                implementation("com.example:gpl-lib:1.0.0")
            }
            """.trimIndent()
        )

        // with the configuration cache, which stores the decisions as task inputs
        val tasks = listOf("generateSbom", "checkApprovedLicenses", "updateThirdPartyLicenses")
        val result = gradleRunner(*tasks.toTypedArray(), "--configuration-cache").build()

        val licenses = mapper.readTree(sbom())["components"].first { it["name"].asText() == "gpl-lib" }["licenses"]
        // what the POM declares stays as CycloneDX wrote it, and the decision comes next to it
        assertThat(licenses.toList().dropLast(1)).isNotEmpty.allSatisfy { declared ->
            assertThat(declared["license"]["acknowledgement"].asText()).isEqualTo("declared")
        }
        val concluded = """{ "license": { "name": "LicenseRef-example-commercial", """ +
            """"url": "https://example.com/terms", "acknowledgement": "concluded" } }"""
        assertThat(licenses.last()).isEqualTo(mapper.readTree(concluded))
        val schema = Version.fromVersionString(mapper.readTree(sbom())["specVersion"].asText())
        assertThat(JsonParser().validate(sbom().readBytes(), schema).map { it.message }).isEmpty()
        val report = projectDir.resolve("build/tmp/third-party-licenses/licenses").readText()
        assertThat(report.lines().single { "com.example:gpl-lib" in it })
            .contains("| LicenseRef-example-commercial | https://example.com/terms")
        // the reason stays in the build, out of what ships
        assertThat(sbom().readText()).doesNotContain("contract 17")
        assertThat(report).doesNotContain("contract 17")
        val decided = "uses the license decisions the build declares: com.example:gpl-lib under " +
            "LicenseRef-example-commercial (commercial license, contract 17)"
        for (task in tasks) {
            assertThat(result.output).describedAs(task).contains("Task ':$task' $decided")
        }
        assertThat(result.output).contains("All 1 dependencies have approved licenses or license decisions.")
    }

    @Test
    fun `writes one concluded expression for a dependency offering a choice of licenses`() {
        // the two license elements of its POM, which CycloneDX maps to an id each, a choice the plugin has reviewed
        FixtureRepository.module(
            projectDir.resolve("repo"), "jakarta.annotation-api", "1.0.0",
            group = "jakarta.annotation", licenses = listOf(PomLicense("EPL 2.0"), PomLicense("GPL2 w/ CPE")),
        )
        setup(fixedTimestamp, externalDependencies = false)
        projectDir.resolve("build.gradle.kts").appendText(
            "\n" + """
            repositories {
                maven { url = uri("repo") }
            }
            dependencies {
                implementation("jakarta.annotation:jakarta.annotation-api:1.0.0")
            }
            """.trimIndent()
        )

        gradleRunner("generateSbom", "updateThirdPartyLicenses").build()

        val dualLib = mapper.readTree(sbom())["components"].first { it["name"].asText() == "jakarta.annotation-api" }
        val expected = """[ { "expression": "EPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0", """ +
            """"acknowledgement": "concluded" } ]"""
        assertThat(dualLib["licenses"]).isEqualTo(mapper.readTree(expected))
        val schema = Version.fromVersionString(mapper.readTree(sbom())["specVersion"].asText())
        assertThat(JsonParser().validate(sbom().readBytes(), schema).map { it.message }).isEmpty()
        // the report is our compliance record and keeps the alternative this plugin elected
        val report = projectDir.resolve("build/tmp/third-party-licenses/licenses").readText()
        assertThat(report.lines().single { "jakarta.annotation:jakarta.annotation-api" in it })
            .contains("EPL-2.0")
            .doesNotContain("GPL")
    }

    // --- Defaults ---

    @Test
    fun `a build script adds to the detected reasons and the file names of generateSbom`() {
        setup(fixedTimestamp)
        addVendoredJar()
        projectDir.resolve("build.gradle.kts").appendText(
            "\n" + """
            tasks.named<com.hivemq.tools.license.gradle.sbom.GenerateSbomTask>("generateSbom") {
                incompleteReasons.add("bundles something else")
                componentFileNames.put("org.slf4j:slf4j-api:2.0.16", "slf4j.jar")
            }
            """.trimIndent()
        )

        val result = gradleRunner("generateSbom").build()

        // the add and the put extend what the plugin found, instead of discarding it; the put overrides slf4j-api only
        assertThat(result.output).contains(
            "declares its dependency graph incomplete: runtimeClasspath has file dependencies: vendored.jar; bundles " +
                "something else"
        )
        val sbom = mapper.readTree(sbom())
        fun fileNameOf(name: String) = sbom["components"].first { it["name"].asText() == name }["properties"]
            .first { it["name"].asText() == "bsi:component:filename" }["value"].asText()
        assertThat(fileNameOf("slf4j-api")).isEqualTo("slf4j.jar")
        assertThat(fileNameOf("guava")).isEqualTo("guava-33.4.0-jre.jar")
    }

    @Test
    fun `a build script adds to the license options of a second SBOM task`() {
        setup(
            """
            overriddenLicenses.set(mapOf("com.google.guava:guava" to "MIT"))
            $fixedTimestamp
            """.trimIndent()
        )
        projectDir.resolve("build.gradle.kts").appendText(
            "\n" + """
            tasks.register<com.hivemq.tools.license.gradle.sbom.GenerateSbomTask>("generateOtherSbom") {
                overriddenLicenses.put("com.google.guava:failureaccess", "MIT")
            }
            """.trimIndent()
        )

        gradleRunner("generateOtherSbom").build()

        // the task's entry and the extension's entry both apply, the put extended the extension's map
        val sbom = mapper.readTree(projectDir.resolve("build/sbom/generateOtherSbom/sbom-project.cdx.json"))
        for (name in listOf("guava", "failureaccess")) {
            val component = sbom["components"].first { it["name"].asText() == name }
            val concluded = component["licenses"].filter { it["license"]["acknowledgement"].asText() == "concluded" }
            assertThat(concluded.map { it["license"]["id"].asText() }).describedAs(name).containsExactly("MIT")
        }
    }

    @Test
    fun `a second SBOM task replaces the declared reasons with set`() {
        setup("sbomIncompleteReasons.add(\"bundles a frontend\")\n$fixedTimestamp", externalDependencies = false)
        projectDir.resolve("build.gradle.kts").appendText(
            "\n" + """
            tasks.register<com.hivemq.tools.license.gradle.sbom.GenerateSbomTask>("generateOtherSbom") {
                declaredIncompleteReasons.set(emptyList())
            }
            """.trimIndent()
        )

        gradleRunner("generateSbom", "generateOtherSbom").build()

        // the set runs after the plugin's, so it replaces the project's declared gap for this task only
        val other = mapper.readTree(projectDir.resolve("build/sbom/generateOtherSbom/sbom-project.cdx.json"))
        assertThat(other["compositions"][0]["aggregate"].asText()).isEqualTo("complete")
        assertThat(mapper.readTree(sbom())["compositions"][0]["aggregate"].asText()).isEqualTo("incomplete")
    }

    @Test
    fun `a value the build script sets wins over the conventions`() {
        // registered before the plugin is applied, so the plugin configures the task after the build script does
        projectDir.resolve("settings.gradle.kts").writeText("""rootProject.name = "sbom-project"""")
        projectDir.resolve("build.gradle.kts").writeText(
            """
            import com.hivemq.tools.license.gradle.HivemqLicenseExtension
            import com.hivemq.tools.license.gradle.sbom.GenerateSbomTask
            import java.time.Instant

            plugins {
                java
                id("com.hivemq.tools.license") apply false
            }
            tasks.register<GenerateSbomTask>("generateOtherSbom") {
                creatorName.set("Example GmbH")
                outputFile.set(layout.buildDirectory.file("other.cdx.json"))
            }
            apply(plugin = "com.hivemq.tools.license")
            configure<HivemqLicenseExtension> {
                thirdPartyLicenseDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
                $fixedTimestamp
            }
            repositories {
                mavenCentral()
            }
            dependencies {
                implementation("com.google.guava:guava:33.4.0-jre")
            }
            """.trimIndent()
        )

        val result = gradleRunner("generateOtherSbom").build()

        assertThat(result.task(":generateOtherSbom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(projectDir.resolve("build/sbom/generateOtherSbom")).doesNotExist()
        val sbom = mapper.readTree(projectDir.resolve("build/other.cdx.json"))
        assertThat(sbom["metadata"]["manufacturer"]["name"].asText()).isEqualTo("Example GmbH")
        // what the build script leaves out still comes from the defaults
        assertThat(sbom["metadata"]["timestamp"].asText()).isEqualTo("2026-01-02T03:04:05Z")
    }

    @Test
    fun `applies the defaults to a GenerateSbomTask the build registers`() {
        setup(fixedTimestamp)
        projectDir.resolve("build.gradle.kts").appendText(
            "\n" + """
            tasks.register<com.hivemq.tools.license.gradle.sbom.GenerateSbomTask>("generateInitImageSbom") {
                artifactFileName.set("init-app.jar")
            }
            """.trimIndent()
        )
        // makes the graph incomplete, which an SBOM task without the defaults would declare complete
        addVendoredJar()

        val result = gradleRunner("generateSbom", "generateInitImageSbom").build()

        assertThat(result.task(":generateInitImageSbom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        // the file keeps the component's name, the directory keeps it apart from the file of generateSbom
        val initImage = mapper.readTree(projectDir.resolve("build/sbom/generateInitImageSbom/sbom-project.cdx.json"))
        assertThat(initImage["metadata"]["component"]["properties"].map { it["name"].asText() to it["value"].asText() })
            .contains("bsi:component:filename" to "init-app.jar")
        val generateSbom = mapper.readTree(sbom())
        assertThat(initImage["components"]).isNotEmpty().isEqualTo(generateSbom["components"])
        assertThat(initImage["compositions"][0]["aggregate"].asText()).isEqualTo("incomplete")
    }

    // --- Output ---

    @Test
    fun `generateSbom is up to date when nothing changed`() {
        setup(fixedTimestamp)
        gradleRunner("generateSbom").build()

        val result = gradleRunner("generateSbom").build()

        assertThat(result.task(":generateSbom")?.outcome).isEqualTo(TaskOutcome.UP_TO_DATE)
    }

    @Test
    fun `generateSbom writes the file on Gradle 8`() {
        setup(fixedTimestamp)

        // the other tests run on the Gradle that builds the plugin, while the plugin supports Gradle 8 as well
        val result = gradleRunner("generateSbom").withGradleVersion("8.14").build()

        assertThat(result.task(":generateSbom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(sbom().readText())
            .contains(""""timestamp" : "2026-01-02T03:04:05Z"""")
            .contains("pkg:maven/org.slf4j/slf4j-api@2.0.16")
    }

    @Test
    fun `generateSbom writes the project name as file name`() {
        setup(fixedTimestamp)

        val result = gradleRunner("generateSbom").build()

        assertThat(result.task(":generateDependencyBom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(":generateSbom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(sbom().readText())
            .contains(""""timestamp" : "2026-01-02T03:04:05Z"""")
            .contains("pkg:maven/com.google.guava/guava@33.4.0-jre")
            .contains("pkg:maven/org.slf4j/slf4j-api@2.0.16")
            .doesNotContain("build-system")
    }

    @Test
    fun `rejects an sbomName that is not a file name`() {
        setup("sbomName.set(\"../x\")\n$fixedTimestamp", externalDependencies = false)

        val result = gradleRunner("generateSbom").buildAndFail()

        assertThat(result.output)
            .contains("hivemqLicense.sbomName must be a non-blank file name without '/' or '\\', but is '../x'")
        assertThat(projectDir.resolve("build/x.cdx.json")).doesNotExist()
    }

    @Test
    fun `reuses a configuration cache entry with the commit time on Gradle 8`() {
        setup(externalDependencies = false)
        GitTestRepository.commitAt(projectDir, "2024-05-06T07:08:09Z", "build.gradle.kts")
        // Compiles the build script first: compiling it during a configuration-cache run records system properties
        // the embedded Kotlin compiler reads, which change between TestKit runs and would discard the entry.
        gradleRunner("help").withGradleVersion("8.14").build()
        val args = arrayOf("generateSbom", "--configuration-cache")
        val first = gradleRunner(*args).withGradleVersion("8.14").build()
        assertThat(first.output).contains("Configuration cache entry stored")
        assertThat(sbom().readText()).contains(""""timestamp" : "2024-05-06T07:08:09Z"""")
        // git runs when the task runs, not when the entry is stored, so a later commit changes the timestamp
        GitTestRepository.commitAt(projectDir, "2024-06-07T08:09:10Z", "second.txt")

        val second = gradleRunner(*args).withGradleVersion("8.14").build()

        assertThat(second.output).contains("Reusing configuration cache")
        assertThat(sbom().readText()).contains(""""timestamp" : "2024-06-07T08:09:10Z"""")
    }

    @Test
    fun `sbomName changes the file name`() {
        setup("sbomName.set(\"hivemq-broker\")\n$fixedTimestamp")

        gradleRunner("generateSbom").build()

        assertThat(projectDir.resolve("build/sbom/hivemq-broker.cdx.json")).exists()
    }

    @Test
    fun `stores a configuration cache entry with a fixed timestamp on Gradle 8`() {
        setup(fixedTimestamp)

        // Gradle 8 stores an Instant task input by reflection, which the JDK forbids, so the task takes the text
        val result = gradleRunner("generateSbom", "--configuration-cache").withGradleVersion("8.14").build()

        assertThat(result.output).contains("Configuration cache entry stored")
        assertThat(sbom().readText()).contains(""""timestamp" : "2026-01-02T03:04:05Z"""")
    }

    // --- Reproducibility ---

    @Test
    fun `names the project when it has no vcs reference`() {
        setup(fixedTimestamp, externalDependencies = false)

        val result = gradleRunner("generateSbom", "--info").build()

        assertThat(result.output).contains("The SBOM of project ':' has no vcs reference: not in a git repository")
    }

    @Test
    fun `replaces the CI references with the project's origin remote`() {
        setup(fixedTimestamp)
        GitTestRepository.commitAt(projectDir, "2024-05-06T07:08:09Z", "build.gradle.kts")
        GitTestRepository.setRemote(projectDir, "git@github.com:hivemq/x.git")
        val ci = mapOf("BUILD_URL" to "https://ci.example.com/job/1/", "GIT_URL" to "git@github.com:other/wrong.git")

        gradleRunner("generateSbom").withEnvironment(GitTestRepository.isolatedEnv(projectDir, ci)).build()

        // CycloneDX wrote both references from the environment; on GitHub Actions its run URL wins over BUILD_URL
        assertThat(projectDir.resolve("build/license/bom.json").readText())
            .contains("build-system")
            .contains("other/wrong")
        assertThat(sbom().readText())
            .doesNotContain("build-system")
            .doesNotContain("ci.example.com")
            .doesNotContain("other/wrong")
            .contains(""""url" : "https://github.com/hivemq/x"""")
    }

    @Test
    fun `two machines write identical bytes`(@TempDir otherMachine: File) {
        setup()
        GitTestRepository.commitAt(projectDir, "2024-05-06T07:08:09Z", "build.gradle.kts")
        GitTestRepository.setRemote(projectDir, "git@github.com:hivemq/x.git")
        for (name in listOf("settings.gradle.kts", "build.gradle.kts", ".git")) {
            projectDir.resolve(name).copyRecursively(otherMachine.resolve(name))
        }
        // the other machine cloned the same commit over https and builds it in another CI job
        GitTestRepository.git(otherMachine, "remote", "set-url", "origin", "https://github.com/hivemq/x.git")
        val ci = mapOf("BUILD_URL" to "https://ci.example.com/job/1/", "GIT_URL" to "git@github.com:hivemq/x.git")
        val otherCi = mapOf("BUILD_URL" to "https://ci2.example.com/job/2/", "GIT_URL" to "https://github.com/hivemq/x")
        gradleRunner("generateSbom").withEnvironment(GitTestRepository.isolatedEnv(projectDir, ci)).build()

        gradleRunner("generateSbom")
            .withProjectDir(otherMachine)
            .withEnvironment(GitTestRepository.isolatedEnv(otherMachine, otherCi))
            .build()

        // CycloneDX wrote a different serial number, timestamp and references, the normalized files are the same
        val bom = "build/license/bom.json"
        assertThat(otherMachine.resolve(bom).readBytes()).isNotEqualTo(projectDir.resolve(bom).readBytes())
        assertThat(otherMachine.resolve("build/sbom/sbom-project.cdx.json").readBytes()).isEqualTo(sbom().readBytes())
    }

    @Test
    fun `warns when git refuses to open the repository`() {
        setup(fixedTimestamp, externalDependencies = false)
        GitTestRepository.commitAt(projectDir, "2024-05-06T07:08:09Z", "build.gradle.kts")
        GitTestRepository.setRemote(projectDir, "https://github.com/hivemq/x.git")
        // git's own test switch for a repository owned by another user, which it refuses to open
        val foreignOwner = mapOf("GIT_TEST_ASSUME_DIFFERENT_OWNER" to "1")

        val result = gradleRunner("generateSbom")
            .withEnvironment(GitTestRepository.isolatedEnv(projectDir, foreignOwner))
            .build()

        assertThat(result.output)
            .contains("The SBOM of project ':' has no vcs reference: git rev-parse --git-dir exited with 128")
            .contains("detected dubious ownership")
        assertThat(sbom().readText()).doesNotContain("\"vcs\"")
    }

    // --- Timestamp defaults ---

    @Test
    fun `a SOURCE_DATE_EPOCH beyond the last instant Java represents fails with a clear message`() {
        setup(externalDependencies = false)
        // a number, so a JDK that reads the variable in Properties.store accepts it, but one second past Instant.MAX
        val beyond = "31556889864403200"

        val result = gradleRunner("generateSbom")
            .withEnvironment(GitTestRepository.isolatedEnv(projectDir, mapOf("SOURCE_DATE_EPOCH" to beyond)))
            .buildAndFail()

        assertThat(result.output).contains("SOURCE_DATE_EPOCH must be the number of seconds")
    }

    @Test
    fun `a SOURCE_DATE_EPOCH in milliseconds fails with a clear message`() {
        setup(externalDependencies = false)

        val result = gradleRunner("generateSbom")
            .withEnvironment(GitTestRepository.isolatedEnv(projectDir, mapOf("SOURCE_DATE_EPOCH" to "1700000000000")))
            .buildAndFail()

        assertThat(result.output)
            .contains("is not a valid date")
            .contains("fix the SOURCE_DATE_EPOCH environment variable, which holds seconds since 1970-01-01")
        assertThat(sbom()).doesNotExist()
    }

    @Test
    fun `falls back to the current time with a warning outside a git repository`() {
        setup(externalDependencies = false)

        val result = gradleRunner("generateSbom").build()

        assertThat(result.output)
            .contains("project ':', the SBOM timestamp is the current time")
            .contains("exited with 128: fatal: not a git repository")
            // the missing vcs reference is logged at info level here, so there is no second warning
            .doesNotContain("has no vcs reference")
        assertThat(sbom()).exists()
    }

    @Test
    fun `sbomTimestamp beats SOURCE_DATE_EPOCH`() {
        setup(fixedTimestamp, externalDependencies = false)

        gradleRunner("generateSbom")
            .withEnvironment(GitTestRepository.isolatedEnv(projectDir, mapOf("SOURCE_DATE_EPOCH" to "1700000000")))
            .build()

        assertThat(sbom().readText()).contains(""""timestamp" : "2026-01-02T03:04:05Z"""")
    }

    @Test
    fun `SOURCE_DATE_EPOCH beats the commit time`() {
        setup(externalDependencies = false)
        GitTestRepository.commitAt(projectDir, "2024-05-06T07:08:09Z", "build.gradle.kts")

        gradleRunner("generateSbom")
            .withEnvironment(GitTestRepository.isolatedEnv(projectDir, mapOf("SOURCE_DATE_EPOCH" to "1700000000")))
            .build()

        assertThat(sbom().readText()).contains(""""timestamp" : "2023-11-14T22:13:20Z"""")
    }

    @Test
    fun `the configuration cache reads the commit time on reuse without a warning`() {
        setup(externalDependencies = false)
        GitTestRepository.commitAt(projectDir, "2024-05-06T07:08:09Z", "build.gradle.kts")
        // Compiles the build script first: compiling it during a configuration-cache run records system properties
        // the embedded Kotlin compiler reads, which change between TestKit runs and would discard the entry.
        gradleRunner("help").build()
        val args = arrayOf("generateSbom", "--configuration-cache")
        val first = gradleRunner(*args).build()
        assertThat(first.output).doesNotContain("SBOM timestamp is the current time")
        assertThat(sbom().readText()).contains(""""timestamp" : "2024-05-06T07:08:09Z"""")
        // git runs when the task runs, not when the entry is stored, so a later commit changes the timestamp
        GitTestRepository.commitAt(projectDir, "2024-06-07T08:09:10Z", "second.txt")

        val second = gradleRunner(*args).build()

        assertThat(second.output)
            .contains("Reusing configuration cache")
            .doesNotContain("SBOM timestamp is the current time")
        assertThat(sbom().readText()).contains(""""timestamp" : "2024-06-07T08:09:10Z"""")
    }

    @Test
    fun `the last commit time is the timestamp when SOURCE_DATE_EPOCH is not set`() {
        setup(externalDependencies = false)
        GitTestRepository.commitAt(projectDir, "2024-05-06T07:08:09Z", "build.gradle.kts")

        gradleRunner("generateSbom").build()

        assertThat(sbom().readText()).contains(""""timestamp" : "2024-05-06T07:08:09Z"""")
    }

    // --- Variant ---

    @Test
    fun `a producer without the java plugin keeps its default configuration`() {
        projectDir.resolve("settings.gradle.kts").writeText(
            """
            rootProject.name = "plain-project"
            include("plain", "app")
            """.trimIndent()
        )
        projectDir.resolve("plain").mkdirs()
        projectDir.resolve("plain/payload.txt").writeText("payload")
        projectDir.resolve("plain/build.gradle.kts").writeText(
            """
            plugins {
                base
                id("com.hivemq.tools.license")
            }
            hivemqLicense {
                thirdPartyLicenseDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
            }
            tasks.register<Zip>("payload") {
                from("payload.txt")
                archiveFileName.set("payload.zip")
            }
            artifacts {
                add("default", tasks.named("payload"))
            }
            """.trimIndent()
        )
        projectDir.resolve("app").mkdirs()
        projectDir.resolve("app/build.gradle.kts").writeText(
            """
            plugins {
                java
            }
            dependencies {
                runtimeOnly(project(":plain"))
            }
            tasks.register<Copy>("copyRuntime") {
                from(configurations.runtimeClasspath)
                into(layout.buildDirectory.dir("runtime"))
            }
            """.trimIndent()
        )

        val result = gradleRunner(":app:copyRuntime").build()

        assertThat(result.task(":app:copyRuntime")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(projectDir.resolve("app/build/runtime/payload.zip")).exists()
    }

    @Test
    fun `another project resolves the sbom variant`() {
        projectDir.resolve("settings.gradle.kts").writeText(
            """
            rootProject.name = "variant-project"
            include("lib", "collector")
            """.trimIndent()
        )
        projectDir.resolve("lib").mkdirs()
        projectDir.resolve("lib/build.gradle.kts").writeText(
            """
            import java.time.Instant

            plugins {
                java
                id("com.hivemq.tools.license")
            }
            hivemqLicense {
                thirdPartyLicenseDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
                $fixedTimestamp
            }
            repositories {
                mavenCentral()
            }
            dependencies {
                implementation("org.slf4j:slf4j-api:2.0.16")
            }
            """.trimIndent()
        )
        projectDir.resolve("collector").mkdirs()
        projectDir.resolve("collector/build.gradle.kts").writeText(
            """
            val sboms by configurations.creating {
                isCanBeConsumed = false
                isCanBeResolved = true
                attributes {
                    attribute(Category.CATEGORY_ATTRIBUTE, objects.named("sbom"))
                }
            }
            dependencies {
                sboms(project(":lib"))
            }
            tasks.register<Copy>("collectSboms") {
                from(sboms)
                into(layout.buildDirectory.dir("sboms"))
            }
            """.trimIndent()
        )

        val result = gradleRunner(":collector:collectSboms").build()

        assertThat(result.task(":lib:generateSbom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(projectDir.resolve("collector/build/sboms/lib.cdx.json")).exists()
    }

    @Test
    fun `assemble does not run generateSbom`() {
        setup(externalDependencies = false)

        // Gradle 8 builds the artifacts of every visible configuration as part of assemble
        // TestKit keeps the distribution in ~/.gradle/wrapper/dists, which CI caches: one download per cache key
        val result = gradleRunner("assemble", "--dry-run").withGradleVersion("8.14").build()

        assertThat(result.output).contains(":jar SKIPPED").doesNotContain(":generateSbom")
    }

    @Test
    fun `assemble does not run generateSbom on the current Gradle`() {
        setup(externalDependencies = false)

        val result = gradleRunner("assemble", "--dry-run").build()

        assertThat(result.output).contains(":jar SKIPPED").doesNotContain(":generateSbom")
    }

    @Test
    fun `the variant does not disturb a java project dependency`() {
        projectDir.resolve("settings.gradle.kts").writeText(
            """
            rootProject.name = "java-project"
            include("lib", "app")
            """.trimIndent()
        )
        projectDir.resolve("lib/src/main/java/lib").mkdirs()
        projectDir.resolve("lib/src/main/java/lib/Lib.java").writeText("package lib; public class Lib {}")
        projectDir.resolve("lib/build.gradle.kts").writeText(
            """
            plugins {
                java
                id("com.hivemq.tools.license")
            }
            hivemqLicense {
                thirdPartyLicenseDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
            }
            """.trimIndent()
        )
        projectDir.resolve("app/src/main/java/app").mkdirs()
        projectDir.resolve("app/src/main/java/app/App.java").writeText("package app; public class App { lib.Lib lib; }")
        projectDir.resolve("app/build.gradle.kts").writeText(
            """
            plugins {
                java
            }
            dependencies {
                implementation(project(":lib"))
            }
            """.trimIndent()
        )

        val result = gradleRunner(":app:compileJava").build()

        assertThat(result.task(":app:compileJava")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(":lib:generateSbom")).isNull()
        assertThat(result.task(":lib:generateDependencyBom")).isNull()
    }
}
