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
package com.hivemq.tools.license.gradle

import com.fasterxml.jackson.databind.ObjectMapper
import com.hivemq.tools.license.gradle.FixtureRepository.PomLicense
import org.assertj.core.api.Assertions.assertThat
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File

class HivemqLicensePluginTest {

    @TempDir
    lateinit var projectDir: File

    private fun setup(buildExtra: String = "") {
        projectDir.resolve("settings.gradle.kts").writeText("""rootProject.name = "test-project"""")
        projectDir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                java
                id("com.hivemq.tools.license")
            }
            $buildExtra
            """.trimIndent()
        )
    }

    private fun gradleRunner(vararg args: String) = GradleRunner.create()
        .withProjectDir(projectDir)
        .withArguments(*args)
        .withPluginClasspath()

    @Test
    fun `plugin applies successfully`() {
        setup()

        val result = gradleRunner("tasks", "--group=hivemq license").build()

        assertThat(result.output).contains("checkApprovedLicenses")
        assertThat(result.output).contains("updateThirdPartyLicenses")
    }

    @Test
    fun `plugin registers generateDependencyBom without a group`() {
        setup()

        val all = gradleRunner("tasks", "--all").build()
        val grouped = gradleRunner("tasks").build()

        assertThat(all.output).contains("generateDependencyBom - Writes the CycloneDX BOM of the resolved dependencies")
        // generateSbom's description names it as well, so only an entry of its own counts
        assertThat(grouped.output).doesNotContain("generateDependencyBom -")
    }

    @Test
    fun `plugin adds no task or configuration of the CycloneDX plugin to the project or its subprojects`() {
        setup(
            """
            gradle.projectsEvaluated {
                for (p in allprojects) {
                    val tasks = p.tasks.names.filter { it.contains("bom", ignoreCase = true) }
                    val configurations = p.configurations.names.filter { it.contains("bom", ignoreCase = true) }
                    println(p.displayName + ": tasks=" + tasks + " configurations=" + configurations)
                }
            }
            """.trimIndent()
        )
        projectDir.resolve("settings.gradle.kts").appendText("\ninclude(\"sub\")")
        projectDir.resolve("sub").mkdirs()
        projectDir.resolve("sub/build.gradle.kts").writeText("plugins { java }")

        val result = gradleRunner("help").build()

        assertThat(result.output)
            .contains(
                "root project 'test-project': tasks=[generateDependencyBom, generateSbom] configurations=[sbomElements]"
            )
            .contains("project ':sub': tasks=[] configurations=[]")
    }

    @ParameterizedTest
    @ValueSource(strings = ["includeConfigs", "skipConfigs"])
    fun `a build script cannot change the configurations generateDependencyBom reads`(property: String) {
        setup(
            """
            tasks.named<org.cyclonedx.gradle.CyclonedxDirectTask>("generateDependencyBom") {
                $property.set(listOf("compileClasspath"))
            }
            """.trimIndent()
        )

        val result = gradleRunner("generateDependencyBom").buildAndFail()

        assertThat(result.output)
            .contains("The value for task ':generateDependencyBom' property '$property' cannot be changed any further")
    }

    @Test
    fun `a build script cannot turn off the metadata lookup of generateDependencyBom`() {
        setup(
            """
            tasks.named<org.cyclonedx.gradle.CyclonedxDirectTask>("generateDependencyBom") {
                includeMetadataResolution.set(false)
            }
            """.trimIndent()
        )

        val result = gradleRunner("generateDependencyBom").buildAndFail()

        // without the lookup no component would carry a license, and an unlisted public module would pass as internal
        assertThat(result.output).contains(
            "The value for task ':generateDependencyBom' property 'includeMetadataResolution' cannot be changed any " +
                "further"
        )
    }

    @Test
    fun `an action registered before the plugin cannot change the BOM settings the plugin owns`() {
        projectDir.resolve("settings.gradle.kts").writeText("""rootProject.name = "test-project"""")
        projectDir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                java
                id("com.hivemq.tools.license") apply false
            }
            // runs before the plugin configures the task, whose values must win over these
            tasks.withType<org.cyclonedx.gradle.CyclonedxDirectTask>().configureEach {
                skipConfigs.set(listOf("runtimeClasspath"))
                includeMetadataResolution.set(false)
            }
            apply(plugin = "com.hivemq.tools.license")
            repositories {
                maven { url = uri("repo") }
            }
            dependencies {
                implementation("com.example:lib:1.0")
            }
            """.trimIndent()
        )
        FixtureRepository.module(projectDir.resolve("repo"), "lib", "1.0", licenses = listOf(PomLicense("MIT License")))

        gradleRunner("generateDependencyBom").build()

        // the configuration is read, and the lookup gives the component the license its POM declares
        assertThat(projectDir.resolve("build/license/bom.json").readText())
            .contains(""""name" : "lib"""")
            .contains(""""licenses" : [""")
            .contains("MIT")
    }

    @Test
    fun `generateDependencyBom writes only the JSON BOM into the license build directory`() {
        setup()

        val result = gradleRunner("generateDependencyBom").build()

        assertThat(result.task(":generateDependencyBom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(projectDir.resolve("build/license").list()).containsExactly("bom.json")
        assertThat(projectDir.resolve("build").walk().filter { it.extension == "xml" }.toList()).isEmpty()
        assertThat(projectDir.resolve("build/license/bom.json").readText()).contains(""""bomFormat" : "CycloneDX"""")
    }

    @Test
    fun `extension defaults use project name`() {
        setup(
            """
            tasks.register("printExtension") {
                doLast {
                    val ext = project.extensions.getByType(com.hivemq.tools.license.gradle.HivemqLicenseExtension::class.java)
                    println("projectName=" + ext.projectName.get())
                    println("ignoredGroupPrefixes=" + ext.ignoredGroupPrefixes.get())
                    println("allowedArtifacts=" + ext.allowedArtifacts.get())
                }
            }
            """.trimIndent()
        )

        val result = gradleRunner("printExtension").build()

        assertThat(result.output)
            .contains("projectName=test-project")
            .contains("ignoredGroupPrefixes=[com.hivemq]")
            .contains("allowedArtifacts=[com.hivemq:")
            .contains("com.hivemq:hivemq-amazon-kinesis-extension-customization-sdk, ")
            .contains("com.hivemq:hivemq-extension-sdk, ")
            .contains("com.hivemq:hivemq-mqtt-client, ")
    }

    @Test
    fun `extension values can be customized`() {
        setup(
            """
            hivemqLicense {
                projectName.set("My Custom Project")
                ignoredGroupPrefixes.set(setOf("org.internal"))
                allowedArtifacts.set(setOf("org.internal:public-api"))
            }
            tasks.register("printExtension") {
                doLast {
                    val ext = project.extensions.getByType(com.hivemq.tools.license.gradle.HivemqLicenseExtension::class.java)
                    println("projectName=" + ext.projectName.get())
                    println("ignoredGroupPrefixes=" + ext.ignoredGroupPrefixes.get())
                    println("allowedArtifacts=" + ext.allowedArtifacts.get())
                }
            }
            """.trimIndent()
        )

        val result = gradleRunner("printExtension").build()

        assertThat(result.output)
            .contains("projectName=My Custom Project")
            .contains("ignoredGroupPrefixes=[org.internal]")
            .contains("allowedArtifacts=[org.internal:public-api]")
    }

    @Test
    fun `decide and overriddenLicenses reach the license tasks and every SBOM task but a frontend folder's`() {
        setup(
            """
            hivemqLicense {
                decide("org.example:lib", "LicenseRef-example", "commercial license", "https://example.com/terms")
                decide("org.example:other", "GPL-3.0-only", "reviewed for this module")
                overriddenLicenses.put("org.example:third", "MIT")
            }
            tasks.register<com.hivemq.tools.license.gradle.sbom.GenerateSbomTask>("generateOtherSbom")
            tasks.register<com.hivemq.tools.license.gradle.sbom.GenerateSbomTask>("generateFolderSbom") {
                componentName.set("app-frontend")
            }
            tasks.register("printDecisions") {
                doLast {
                    val type = com.hivemq.tools.license.gradle.LicenseResolvingTask::class.java
                    println("extension=" + hivemqLicense.licenseDecisions.get())
                    for (name in listOf(
                        "checkApprovedLicenses", "updateThirdPartyLicenses", "generateSbom", "generateOtherSbom",
                        "generateFolderSbom",
                    )) {
                        val task = tasks.named(name, type).get()
                        println(name + "=" + task.licenseDecisions.get() + " " + task.overriddenLicenses.get())
                    }
                }
            }
            """.trimIndent()
        )

        val result = gradleRunner("printDecisions").build()

        val decisions = "{org.example:lib=LicenseDecision(license=LicenseRef-example, reason=commercial license, " +
            "url=https://example.com/terms), org.example:other=LicenseDecision(license=GPL-3.0-only, " +
            "reason=reviewed for this module, url=null)}"
        val expected = "$decisions {org.example:third=MIT}"
        assertThat(result.output)
            .contains("extension=$decisions")
            .contains("checkApprovedLicenses=$expected")
            .contains("updateThirdPartyLicenses=$expected")
            .contains("generateSbom=$expected")
            .contains("generateOtherSbom=$expected")
            .contains("generateFolderSbom={} {}")
    }

    @Test
    fun `decide replaces an earlier decision for the same module`() {
        setup(
            """
            hivemqLicense {
                decide("org.example:lib", "LicenseRef-old", "first reason")
                decide("org.example:lib", "LicenseRef-new", "second reason", "https://example.com/terms")
            }
            tasks.register("printDecisions") {
                doLast { println("extension=" + hivemqLicense.licenseDecisions.get()) }
            }
            """.trimIndent()
        )

        val result = gradleRunner("printDecisions").build()

        assertThat(result.output).contains(
            "extension={org.example:lib=LicenseDecision(license=LicenseRef-new, reason=second reason, " +
                "url=https://example.com/terms)}"
        )
    }

    @Test
    fun `decide takes a URL or none from a Groovy build script`() {
        projectDir.resolve("settings.gradle").writeText("rootProject.name = 'test-project'")
        projectDir.resolve("build.gradle").writeText(
            """
            plugins {
                id 'java'
                id 'com.hivemq.tools.license'
            }
            hivemqLicense {
                decide('org.example:lib', 'LicenseRef-example', 'commercial license')
                decide('org.example:other', 'LicenseRef-other', 'reviewed', 'https://example.com/terms')
            }
            tasks.named('updateThirdPartyLicenses') {
                decide('org.example:task-lib', 'LicenseRef-task', 'reviewed for this task')
            }
            tasks.register('printDecisions') {
                doLast {
                    println('extension=' + hivemqLicense.licenseDecisions.get())
                    println('task=' + tasks.updateThirdPartyLicenses.licenseDecisions.get())
                    println('built=' + new com.hivemq.tools.license.gradle.LicenseDecision('LicenseRef-x', 'why'))
                }
            }
            """.trimIndent()
        )

        val result = gradleRunner("printDecisions").build()

        // Groovy prints a map as [key:value, ...]
        val extension = result.output.lines().single { it.startsWith("extension=") }
        assertThat(extension)
            .contains(
                "org.example:lib:LicenseDecision(license=LicenseRef-example, reason=commercial license, url=null)"
            )
            .contains(
                "org.example:other:LicenseDecision(license=LicenseRef-other, reason=reviewed, " +
                    "url=https://example.com/terms)"
            )
        assertThat(result.output.lines().single { it.startsWith("task=") })
            .contains("org.example:task-lib:LicenseDecision(license=LicenseRef-task, reason=reviewed for this task")
        assertThat(result.output).contains("built=LicenseDecision(license=LicenseRef-x, reason=why, url=null)")
    }

    @Test
    fun `bundledBoms reaches checkApprovedLicenses and every SBOM task but not updateThirdPartyLicenses`() {
        setup(
            """
            hivemqLicense {
                bundledBoms.from("frontend.cdx.json")
            }
            tasks.register<com.hivemq.tools.license.gradle.sbom.GenerateSbomTask>("generateOtherSbom")
            tasks.register("printBundledBoms") {
                doLast {
                    val type = com.hivemq.tools.license.gradle.LicenseResolvingTask::class.java
                    for (name in listOf(
                        "checkApprovedLicenses", "updateThirdPartyLicenses", "generateSbom", "generateOtherSbom"
                    )) {
                        println(name + "=" + tasks.named(name, type).get().bundledBoms.files.map { it.name })
                    }
                }
            }
            """.trimIndent()
        )

        val result = gradleRunner("printBundledBoms").build()

        assertThat(result.output)
            .contains("checkApprovedLicenses=[frontend.cdx.json]")
            .contains("updateThirdPartyLicenses=[]")
            .contains("generateSbom=[frontend.cdx.json]")
            .contains("generateOtherSbom=[frontend.cdx.json]")
    }

    @Test
    fun `sbomLicense properties reach every GenerateSbomTask and no MergeSbomsTask`() {
        setup(
            """
            hivemqLicense {
                sbomLicenseName.set("LicenseRef-HiveMQ-Subscription-Agreement")
                sbomLicenseUrl.set("https://www.hivemq.com/legal/subscription-agreement")
                sbomLicenseText.set("HiveMQ Subscription Agreement")
            }
            val generateType = com.hivemq.tools.license.gradle.sbom.GenerateSbomTask::class.java
            val mergeType = com.hivemq.tools.license.gradle.sbom.MergeSbomsTask::class.java
            tasks.register("generateOtherSbom", generateType)
            tasks.register("generateFolderSbom", generateType) { componentName.set("app-frontend") }
            tasks.register("mergeProduct", mergeType)
            tasks.register("printLicenses") {
                doLast {
                    val ext = hivemqLicense
                    val values = listOf(ext.sbomLicenseName, ext.sbomLicenseUrl, ext.sbomLicenseText)
                    println("extension=" + values.map { it.get() })
                    for (name in listOf("generateSbom", "generateOtherSbom", "generateFolderSbom")) {
                        val task = tasks.named(name, generateType).get()
                        val inputs = listOf(task.licenseName, task.licenseUrl, task.licenseText)
                        println(name + "=" + inputs.map { it.get() })
                    }
                    val merge = tasks.named("mergeProduct", mergeType).get()
                    val inputs = listOf(merge.productLicenseName, merge.productLicenseUrl, merge.productLicenseText)
                    println("mergeProduct=" + inputs.map { it.orNull })
                }
            }
            """.trimIndent()
        )

        val result = gradleRunner("printLicenses").build()

        val expected = "[LicenseRef-HiveMQ-Subscription-Agreement, " +
            "https://www.hivemq.com/legal/subscription-agreement, HiveMQ Subscription Agreement]"
        assertThat(result.output)
            .contains("extension=$expected")
            .contains("generateSbom=$expected")
            .contains("generateOtherSbom=$expected")
            // the frontend folder a task describes is the build's own deliverable too
            .contains("generateFolderSbom=$expected")
            // a product may be under other terms than the project that assembles it
            .contains("mergeProduct=[null, null, null]")
    }

    @Test
    fun `generateSbom fails on the URL or the text of sbomLicense without sbomLicenseName`() {
        val cases = mapOf(
            """sbomLicenseUrl.set("https://www.hivemq.com/legal/subscription-agreement")""" to
                "Task ':generateSbom' got only one of licenseName (hivemqLicense.sbomLicenseName) and licenseUrl " +
                "(hivemqLicense.sbomLicenseUrl)",
            """sbomLicenseText.set("HiveMQ Subscription Agreement")""" to
                "Task ':generateSbom' got licenseText (hivemqLicense.sbomLicenseText) without licenseName " +
                "(hivemqLicense.sbomLicenseName)",
        )
        for ((setting, message) in cases) {
            setup(
                """
                hivemqLicense {
                    thirdPartyLicenseDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
                    $setting
                }
                """.trimIndent()
            )

            val result = gradleRunner("generateSbom").buildAndFail()

            // no name on the task and none on the project count as the same, so the project's URL or text arrives
            assertThat(result.output).describedAs(setting).contains(message)
        }
    }

    @Test
    fun `a GenerateSbomTask under other terms gets neither the URL nor the text of sbomLicense`() {
        setup(
            """
            hivemqLicense {
                thirdPartyLicenseDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
                sbomLicenseName.set("LicenseRef-HiveMQ-Subscription-Agreement")
                sbomLicenseUrl.set("https://www.hivemq.com/legal/subscription-agreement")
                sbomLicenseText.set("HiveMQ Subscription Agreement")
            }
            val generateType = com.hivemq.tools.license.gradle.sbom.GenerateSbomTask::class.java
            tasks.register("apacheSbom", generateType) {
                licenseName.set("Apache-2.0")
                licenseUrl.set("https://www.apache.org/licenses/LICENSE-2.0")
            }
            tasks.register("nameOnlySbom", generateType) { licenseName.set("Apache-2.0") }
            """.trimIndent()
        )

        // compiles the build script first: compiling it during a configuration-cache run records system properties the
        // embedded Kotlin compiler reads, which change between TestKit runs and would discard the entry
        gradleRunner("help").build()
        // with the configuration cache, which stores the providers that compare the task's license with the project's;
        // the second run reuses the entry and writes both SBOMs again from what it restored
        val args = arrayOf("generateSbom", "apacheSbom", "--configuration-cache")
        assertThat(gradleRunner(*args).build().output).contains("Configuration cache entry stored")
        projectDir.resolve("build/sbom").deleteRecursively()

        val result = gradleRunner(*args).build()

        assertThat(result.output).contains("Configuration cache entry reused")
        fun licenses(path: String) = ObjectMapper().readTree(projectDir.resolve("build/sbom/$path"))
            .get("metadata").get("component").get("licenses").map { it["license"] }
        // the project's own license, whose URL and text follow its name
        val own = licenses("test-project.cdx.json")
        assertThat(own.map { it["name"].asText() }).containsOnly("LicenseRef-HiveMQ-Subscription-Agreement")
        assertThat(own.map { it["url"].asText() }).containsOnly("https://www.hivemq.com/legal/subscription-agreement")
        assertThat(own.map { it["text"]["content"].asText() }).containsOnly("HiveMQ Subscription Agreement")
        // a task under other terms
        val other = licenses("apacheSbom/test-project.cdx.json")
        assertThat(other.map { it["id"].asText() }).containsExactly("Apache-2.0", "Apache-2.0")
        assertThat(other.map { it["url"].asText() }).containsOnly("https://www.apache.org/licenses/LICENSE-2.0")
        assertThat(other).noneMatch { it.has("text") }
        // nor does a task that names other terms alone get the project's URL
        assertThat(gradleRunner("nameOnlySbom").buildAndFail().output).contains(
            "Task ':nameOnlySbom' got only one of licenseName (hivemqLicense.sbomLicenseName) and licenseUrl " +
                "(hivemqLicense.sbomLicenseUrl)"
        )
    }

    @Test
    fun `checkApprovedLicenses succeeds with valid BOM`() {
        setup()

        // Create a fake BOM file in the expected CycloneDX output location
        val bomDir = projectDir.resolve("build/reports/cyclonedx")
        bomDir.mkdirs()
        val bomFile = bomDir.resolve("bom.json")
        bomFile.writeText(
            """
            {
              "components": [
                {
                  "group": "com.google.guava",
                  "name": "guava",
                  "version": "32.1.3-jre",
                  "licenses": [
                    { "license": { "id": "Apache-2.0" } }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        // Override the dependencyLicense to use our fake BOM
        projectDir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                java
                id("com.hivemq.tools.license")
            }
            tasks.named<com.hivemq.tools.license.gradle.CheckApprovedLicensesTask>("checkApprovedLicenses") {
                dependencyLicense.set(file("build/reports/cyclonedx/bom.json"))
            }
            """.trimIndent()
        )

        val result = gradleRunner("checkApprovedLicenses").build()

        assertThat(result.task(":checkApprovedLicenses")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.output).contains("1 dependencies have approved licenses")
    }

    @Test
    fun `checkApprovedLicenses fails with unapproved license`() {
        setup()

        val bomDir = projectDir.resolve("build/reports/cyclonedx")
        bomDir.mkdirs()
        bomDir.resolve("bom.json").writeText(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "proprietary-lib",
                  "version": "1.0.0",
                  "licenses": [
                    { "license": { "name": "Some Proprietary License" } }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        projectDir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                java
                id("com.hivemq.tools.license")
            }
            tasks.named<com.hivemq.tools.license.gradle.CheckApprovedLicensesTask>("checkApprovedLicenses") {
                dependencyLicense.set(file("build/reports/cyclonedx/bom.json"))
            }
            """.trimIndent()
        )

        val result = gradleRunner("checkApprovedLicenses").buildAndFail()

        assertThat(result.task(":checkApprovedLicenses")?.outcome).isEqualTo(TaskOutcome.FAILED)
        assertThat(result.output).contains("License not on the approved list")
    }

    @Test
    fun `additionalConfigurations creates transitive wrapper configuration`() {
        setup(
            """
            val myCustomConfig by configurations.creating {
                isTransitive = false
            }
            hivemqLicense {
                additionalConfigurations.add("myCustomConfig")
            }
            tasks.register("printWrapperConfig") {
                doLast {
                    val wrapper = project.configurations.findByName("hivemqLicense_myCustomConfig")
                    println("exists=" + (wrapper != null))
                    println("canBeResolved=" + wrapper?.isCanBeResolved)
                    println("canBeConsumed=" + wrapper?.isCanBeConsumed)
                    println("extendsFrom=" + wrapper?.extendsFrom?.map { it.name })
                }
            }
            """.trimIndent()
        )

        val result = gradleRunner("printWrapperConfig").build()

        assertThat(result.output)
            .contains("exists=true")
            .contains("canBeResolved=true")
            .contains("canBeConsumed=false")
            .contains("extendsFrom=[myCustomConfig]")
    }

    @Test
    fun `updateThirdPartyLicenses generates output files`() {
        setup()

        val bomDir = projectDir.resolve("build/reports/cyclonedx")
        bomDir.mkdirs()
        bomDir.resolve("bom.json").writeText(
            """
            {
              "components": [
                {
                  "group": "com.google.guava",
                  "name": "guava",
                  "version": "32.1.3-jre",
                  "licenses": [
                    { "license": { "id": "Apache-2.0" } }
                  ]
                },
                {
                  "group": "org.slf4j",
                  "name": "slf4j-api",
                  "version": "2.0.9",
                  "licenses": [
                    { "license": { "id": "MIT" } }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        projectDir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                java
                id("com.hivemq.tools.license")
            }
            hivemqLicense {
                thirdPartyLicenseDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
            }
            tasks.named<com.hivemq.tools.license.gradle.UpdateThirdPartyLicensesTask>("updateThirdPartyLicenses") {
                dependencyLicense.set(file("build/reports/cyclonedx/bom.json"))
            }
            """.trimIndent()
        )

        val result = gradleRunner("updateThirdPartyLicenses").build()

        assertThat(result.task(":updateThirdPartyLicenses")?.outcome).isEqualTo(TaskOutcome.SUCCESS)

        val outputDir = projectDir.resolve("build/tmp/third-party-licenses")
        val plaintextFile = outputDir.resolve("licenses")
        val htmlFile = outputDir.resolve("licenses.html")

        assertThat(plaintextFile).exists()
        assertThat(htmlFile).exists()

        val plaintext = plaintextFile.readText()
        assertThat(plaintext)
            .contains("com.google.guava:guava")
            .contains("org.slf4j:slf4j-api")
            .contains("Apache-2.0")
            .contains("MIT")
            .contains("test-project uses the following third party libraries")

        val html = htmlFile.readText()
        assertThat(html)
            .contains("com.google.guava:guava")
            .contains("org.slf4j:slf4j-api")
            .contains("Apache-2.0")
            .contains("<table>")
    }
}
