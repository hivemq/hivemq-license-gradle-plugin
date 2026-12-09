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

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.hivemq.tools.license.gradle.FixtureRepository
import com.hivemq.tools.license.gradle.NpmBomFixture
import org.assertj.core.api.Assertions.assertThat
import org.cyclonedx.Version
import org.cyclonedx.parsers.JsonParser
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Covers a frontend that `pnpm sbom` describes: bundled in the jar through `hivemqLicense.bundledBoms`, shipped as a
 * folder with an SBOM of its own, and reported from the same file; also how the build's license decisions meet it.
 */
class FrontendSbomIntegrationTest {

    @TempDir
    lateinit var projectDir: File

    private val mapper = ObjectMapper()

    /** A Gradle run of [tasks] in the project that [setupBundling] wrote. */
    private fun runner(vararg tasks: String) = GradleRunner.create()
        .withProjectDir(projectDir)
        .withPluginClasspath()
        .withArguments(*tasks)

    /**
     * A Java project without dependencies whose jar bundles the frontend that `frontend.cdx.json` describes, with
     * [frontend] as its content, or bundles nothing when [frontend] is null; [extra] follows the plugin settings.
     */
    private fun setupBundling(frontend: String? = NpmBomFixture.json(), extra: String = "") {
        projectDir.resolve("settings.gradle.kts").writeText("""rootProject.name = "app"""")
        frontend?.let { projectDir.resolve("frontend.cdx.json").writeText(it) }
        val bundling = if (frontend == null) "" else """bundledBoms.from("frontend.cdx.json")"""
        projectDir.resolve("build.gradle.kts").writeText(
            """
            import java.time.Instant

            plugins {
                java
                id("com.hivemq.tools.license")
            }
            hivemqLicense {
                ignoredGroupPrefixes.add("@hivemq/")
                thirdPartyLicenseDirectory.set(layout.buildDirectory.dir("third-party-licenses"))
                $bundling
            }
            """.trimIndent() + "\n" + extra
        )
    }

    /**
     * A project that ships the frontend `frontend.cdx.json`, with [frontend] as its content, describes as a folder,
     * with an SBOM task of its own, `generateFrontendSbom`, that gets [taskSettings] in its configuration;
     * [extensionSettings] go into `hivemqLicense`, [extra] follows the task.
     */
    private fun setupFolder(
        taskSettings: String,
        extensionSettings: String = "",
        extra: String = "",
        frontend: String = NpmBomFixture.json(),
    ) {
        projectDir.resolve("settings.gradle.kts").writeText("""rootProject.name = "app"""")
        projectDir.resolve("frontend.cdx.json").writeText(frontend)
        projectDir.resolve("build.gradle.kts").writeText(
            """
            import com.hivemq.tools.license.gradle.sbom.GenerateSbomTask
            import java.time.Instant

            plugins {
                java
                id("com.hivemq.tools.license")
            }
            hivemqLicense {
                ignoredGroupPrefixes.add("@hivemq/")
                $extensionSettings
            }
            tasks.register<GenerateSbomTask>("generateFrontendSbom") {
                dependencyLicense.set(layout.projectDirectory.file("frontend.cdx.json"))
                $taskSettings
            }
            """.trimIndent() + "\n" + extra
        )
    }

    /**
     * The recipe of A bundled frontend across projects: `frontend` writes the pnpm BOM in a task and offers it through
     * a consumable configuration with a `Category` of its own, and the jar project `app`, the root, resolves it into
     * `hivemqLicense.bundledBoms`.
     */
    private fun setupAcrossProjects() {
        projectDir.resolve("settings.gradle.kts").writeText(
            """
            rootProject.name = "app"
            include("frontend")
            """.trimIndent()
        )
        projectDir.resolve("frontend").mkdirs()
        projectDir.resolve("frontend/pnpm.cdx.json").writeText(NpmBomFixture.json())
        projectDir.resolve("frontend/build.gradle.kts").writeText(
            """
            abstract class WriteFrontendSbom : DefaultTask() {
                @get:InputFile
                abstract val source: RegularFileProperty

                @get:OutputFile
                abstract val outputFile: RegularFileProperty

                @TaskAction
                fun write() {
                    source.get().asFile.copyTo(outputFile.get().asFile, overwrite = true)
                }
            }

            val writeFrontendSbom by tasks.registering(WriteFrontendSbom::class) {
                source.set(layout.projectDirectory.file("pnpm.cdx.json"))
                outputFile.set(layout.buildDirectory.file("frontend.cdx.json"))
            }
            configurations.create("frontendSbomElements") {
                isCanBeConsumed = true
                isCanBeResolved = false
                attributes {
                    attribute(Category.CATEGORY_ATTRIBUTE, objects.named("frontend-sbom"))
                }
                outgoing.artifact(writeFrontendSbom.flatMap { it.outputFile })
            }
            """.trimIndent()
        )
        projectDir.resolve("build.gradle.kts").writeText(
            """
            import java.time.Instant

            plugins {
                java
                id("com.hivemq.tools.license")
            }
            val frontendSbom by configurations.creating {
                isCanBeConsumed = false
                isCanBeResolved = true
                attributes {
                    attribute(Category.CATEGORY_ATTRIBUTE, objects.named("frontend-sbom"))
                }
            }
            dependencies {
                frontendSbom(project(":frontend"))
            }
            hivemqLicense {
                ignoredGroupPrefixes.add("@hivemq/")
                bundledBoms.from(frontendSbom)
                $fixedTimestamp
            }
            """.trimIndent()
        )
    }

    /** The SBOM the build wrote at [path], relative to the project. */
    private fun sbom(path: String): JsonNode = mapper.readTree(projectDir.resolve(path))

    /** The messages of what the SBOM at [path] breaks in the CycloneDX schema of the spec version it declares. */
    private fun schemaErrors(path: String): List<String?> {
        val bytes = projectDir.resolve(path).readBytes()
        val schema = Version.fromVersionString(mapper.readTree(bytes)["specVersion"].asText())
        return JsonParser().validate(bytes, schema).map { it.message }
    }

    // sets hivemqLicense.sbomTimestamp, so that a second run finds the SBOM task up to date; both setups import
    // Instant, as java in a build script is the extension of the java plugin
    private val fixedTimestamp = """sbomTimestamp.set(Instant.parse("2026-01-02T03:04:05Z"))"""

    // the repository repo and a hivemqProvided configuration with the flags the HiveMQ extension plugin gives it,
    // holding the module com.example:provided:1.0.0, which the test writes into repo
    private val providedConfiguration = """
        repositories {
            maven { url = uri("repo") }
        }
        val hivemqProvided by configurations.creating {
            isCanBeResolved = true
            isCanBeConsumed = false
        }
        dependencies {
            hivemqProvided("com.example:provided:1.0.0")
        }
        """.trimIndent()

    /** The `bom-ref` of every component of [sbom]. */
    private fun refs(sbom: JsonNode) = sbom.get("components").map { it.get("bom-ref").asText() }

    /** The refs the dependency entry of [ref] in [sbom] lists. */
    private fun dependsOn(sbom: JsonNode, ref: String) =
        sbom.get("dependencies").single { it.get("ref").asText() == ref }.get("dependsOn").map { it.asText() }

    /** The ids of the licenses that [sbom] concludes for the component [ref]. */
    private fun concluded(sbom: JsonNode, ref: String) =
        sbom.get("components").single { it.get("bom-ref").asText() == ref }.get("licenses").map { it.path("license") }
            .filter { it.path("acknowledgement").asText() == "concluded" }.map { it.path("id").asText() }

    /** A project with a frontend report task and a frontend check, both reading the pnpm BOM [frontend]. */
    private fun setupFrontendTasks(frontend: String = NpmBomFixture.json()) {
        projectDir.resolve("settings.gradle.kts").writeText("""rootProject.name = "app"""")
        projectDir.resolve("frontend.cdx.json").writeText(frontend)
        projectDir.resolve("build.gradle.kts").writeText(
            """
            import com.hivemq.tools.license.gradle.CheckApprovedLicensesTask
            import com.hivemq.tools.license.gradle.UpdateThirdPartyLicensesTask

            plugins {
                java
                id("com.hivemq.tools.license")
            }
            tasks.register<UpdateThirdPartyLicensesTask>("updateThirdPartyLicensesFrontend") {
                projectName.set("Frontend")
                outputFileNamePrefix.set("frontend-")
                dependencyLicense.set(layout.projectDirectory.file("frontend.cdx.json"))
                ignoredGroupPrefixes.set(setOf("@hivemq/"))
                outputDirectory.set(layout.buildDirectory.dir("third-party-licenses"))
            }
            tasks.register<CheckApprovedLicensesTask>("checkApprovedLicensesFrontend") {
                projectName.set("Frontend")
                dependencyLicense.set(layout.projectDirectory.file("frontend.cdx.json"))
                ignoredGroupPrefixes.set(setOf("@hivemq/"))
            }
            """.trimIndent()
        )
    }

    // --- Bundled frontend ---

    @Test
    fun `a second SBOM task leaves the bundled BOM out after setFrom`() {
        setupBundling(
            extra = """
                tasks.register<com.hivemq.tools.license.gradle.sbom.GenerateSbomTask>("plainSbom") {
                    bundledBoms.setFrom()
                }
            """.trimIndent()
        )

        runner("plainSbom").build()

        assertThat(projectDir.resolve("build/sbom/plainSbom/app.cdx.json").readText()).doesNotContain("pkg:npm")
    }

    @Test
    fun `checkApprovedLicenses checks the packages of a bundled BOM`() {
        setupBundling()

        val result = runner("checkApprovedLicenses").build()

        assertThat(result.output).contains("All 4 dependencies have approved licenses")
    }

    @Test
    fun `checkApprovedLicenses fails on an unapproved license in a bundled BOM`() {
        setupBundling(NpmBomFixture.json(tslibLicense = "FSL-1.1-MIT"))

        val result = runner("checkApprovedLicenses").buildAndFail()

        assertThat(result.output).contains("License not on the approved list for 'tslib:2.8.1'")
    }

    @Test
    fun `generateSbom attaches the bundled packages to the jar`() {
        setupBundling()

        runner("generateSbom").build()

        val sbom = sbom("build/sbom/app.cdx.json")
        val top = sbom.path("metadata").path("component").path("bom-ref").asText()
        assertThat(refs(sbom)).contains(
            NpmBomFixture.CORE, NpmBomFixture.REACT_IS_16, NpmBomFixture.REACT_IS_18, NpmBomFixture.TSLIB,
        )
        // the internal ui-library brought react-is 16 in, so it moves up to the jar
        assertThat(dependsOn(sbom, top)).contains(NpmBomFixture.CORE, NpmBomFixture.REACT_IS_16)
        val text = mapper.writeValueAsString(sbom)
        assertThat(text).doesNotContain("hivemq-control-center", "ui-library", "ui-theme")
        assertThat(schemaErrors("build/sbom/app.cdx.json")).isEmpty()
    }

    @Test
    fun `generateSbom copies the tarball hash of a bundled package into its hashes`() {
        setupBundling()

        runner("generateSbom").build()

        val core = sbom("build/sbom/app.cdx.json").get("components")
            .single { it.get("bom-ref").asText() == NpmBomFixture.CORE }
        assertThat(core.get("hashes").single().get("content").asText()).isEqualTo(NpmBomFixture.HASH)
    }

    @Test
    fun `generateSbom declares the graph complete with a bundled BOM`() {
        setupBundling()

        runner("generateSbom").build()

        val compositions = sbom("build/sbom/app.cdx.json").get("compositions")
        assertThat(compositions.map { it.get("aggregate").asText() }).containsExactly("complete")
    }

    @Test
    fun `generateSbom fails on a bundled BOM that is pnpm's license list`() {
        setupBundling("""{ "MIT": [ { "name": "react", "versions": ["18.2.0"], "license": "MIT" } ] }""")

        val result = runner("generateSbom").buildAndFail()

        assertThat(result.output).contains("pnpm's license list")
    }

    @Test
    fun `generateSbom gives a bundled package a creator and a source reference from its vcs reference`() {
        setupBundling()

        runner("generateSbom").build()

        val core = sbom("build/sbom/app.cdx.json").get("components")
            .single { it.get("bom-ref").asText() == NpmBomFixture.CORE }
        assertThat(core.path("manufacturer").path("url").map { it.asText() })
            .containsExactly("https://github.com/clauderic/dnd-kit.git")
        assertThat(core.get("externalReferences").filter { it.get("type").asText() == "source-distribution" }
            .map { it.get("url").asText() }).containsExactly("git+https://github.com/clauderic/dnd-kit.git")
    }

    @Test
    fun `generateSbom reuses the configuration cache with a bundled BOM and runs again when the BOM changes`() {
        setupBundling(extra = "hivemqLicense { $fixedTimestamp }")
        // the build script compiles first: compiling it in a configuration-cache run would discard the entry
        runner("help").build()
        val args = arrayOf("generateSbom", "--configuration-cache")
        val first = runner(*args).build()
        assertThat(first.output).contains("Configuration cache entry stored")
        val second = runner(*args).build()
        assertThat(second.output).contains("Reusing configuration cache")
        assertThat(second.task(":generateSbom")?.outcome).isEqualTo(TaskOutcome.UP_TO_DATE)
        projectDir.resolve("frontend.cdx.json").writeText(NpmBomFixture.json(tslibLicense = "Apache-2.0"))

        val third = runner(*args).build()

        assertThat(third.output).contains("Reusing configuration cache")
        assertThat(third.task(":generateSbom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        val tslib = sbom("build/sbom/app.cdx.json").get("components")
            .single { it.get("bom-ref").asText() == NpmBomFixture.TSLIB }
        assertThat(tslib.get("licenses").map { it.path("license").path("id").asText() }).contains("Apache-2.0")
    }

    @Test
    fun `generateSbom runs again and fails when bundledBoms gets a path that does not exist`() {
        setupBundling(extra = "hivemqLicense { $fixedTimestamp }")
        runner("generateSbom").build()
        projectDir.resolve("build.gradle.kts")
            .appendText("\n" + """hivemqLicense { bundledBoms.from("missing.cdx.json") }""")

        val result = runner("generateSbom").buildAndFail()

        assertThat(result.task(":generateSbom")?.outcome).isEqualTo(TaskOutcome.FAILED)
        assertThat(result.output).contains("missing.cdx.json' does not exist or is not a file")
    }

    @Test
    fun `generateSbom runs the task of another project that writes the bundled BOM, with the configuration cache`() {
        setupAcrossProjects()
        // the build scripts compile first: compiling them in a configuration-cache run would discard the entry
        runner("help").build()
        val args = arrayOf("generateSbom", "--configuration-cache")
        val first = runner(*args).build()
        assertThat(first.output).contains("Configuration cache entry stored")
        assertThat(first.task(":frontend:writeFrontendSbom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)

        val second = runner(*args).build()

        assertThat(second.output).contains("Reusing configuration cache")
        assertThat(second.task(":frontend:writeFrontendSbom")?.outcome).isEqualTo(TaskOutcome.UP_TO_DATE)
        assertThat(refs(sbom("build/sbom/app.cdx.json"))).contains(NpmBomFixture.CORE, NpmBomFixture.TSLIB)
    }

    @Test
    fun `generateSbom writes the same bytes for a bundled BOM whose packages come in another order`() {
        setupBundling(extra = "hivemqLicense { $fixedTimestamp }")
        runner("generateSbom").build()
        val first = projectDir.resolve("build/sbom/app.cdx.json").readBytes()
        projectDir.resolve("frontend.cdx.json").writeText(NpmBomFixture.withComponentsReversed())

        val second = runner("generateSbom").build()

        assertThat(second.task(":generateSbom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(projectDir.resolve("build/sbom/app.cdx.json").readBytes()).isEqualTo(first)
    }

    @Test
    fun `updateThirdPartyLicenses leaves the bundled packages out of the report`() {
        setupBundling()

        runner("updateThirdPartyLicenses").build()

        assertThat(projectDir.resolve("build/third-party-licenses/licenses").readText()).doesNotContain("@dnd-kit")
    }

    // --- Frontend shipped as a folder ---

    @Test
    fun `a frontend SBOM carries the build's own license on the deliverable`() {
        setupFolder(
            """
            componentName.set("hivemq-kafka-extension-frontend")
            componentVersion.set("4.40.0")
            """.trimIndent(),
            extensionSettings = """
                sbomLicenseName.set("LicenseRef-HiveMQ-Subscription-Agreement")
                sbomLicenseUrl.set("https://www.hivemq.com/legal/subscription-agreement")
            """.trimIndent(),
        )

        runner("generateFrontendSbom").build()

        val path = "build/sbom/generateFrontendSbom/hivemq-kafka-extension-frontend.cdx.json"
        // the build's own license replaces the whole list, as on a jar's SBOM
        val licenses = sbom(path).path("metadata").path("component").path("licenses").map { it.path("license") }
        assertThat(licenses.map { it.path("acknowledgement").asText() }).containsExactly("declared", "concluded")
        assertThat(licenses.map { it.path("name").asText() }).containsOnly("LicenseRef-HiveMQ-Subscription-Agreement")
        assertThat(licenses.map { it.path("url").asText() })
            .containsOnly("https://www.hivemq.com/legal/subscription-agreement")
        assertThat(schemaErrors(path)).isEmpty()
    }

    @Test
    fun `a frontend SBOM does not resolve hivemqProvided, also not to store the configuration cache`() {
        FixtureRepository.module(projectDir.resolve("repo"), "provided", "1.0.0")
        setupFolder(
            """
            componentName.set("hivemq-kafka-extension-frontend")
            componentVersion.set("4.40.0")
            """.trimIndent(),
            extra = providedConfiguration + "\n" +
                """hivemqProvided.incoming.beforeResolve { throw GradleException("hivemqProvided resolved") }""",
        )

        val plain = runner("generateFrontendSbom").build()
        val cached = runner("generateFrontendSbom", "--configuration-cache").build()

        assertThat(plain.task(":generateFrontendSbom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(cached.output).contains("Configuration cache entry stored")
    }

    @Test
    fun `a frontend SBOM fails on a componentName that is no file name`() {
        setupFolder(
            """
            componentName.set("kafka/frontend")
            componentVersion.set("4.40.0")
            """.trimIndent()
        )

        val result = runner("generateFrontendSbom").buildAndFail()

        assertThat(result.output).contains("The componentName of task ':generateFrontendSbom'")
    }

    @Test
    fun `a frontend SBOM fails on a pnpm BOM written without --prod, naming the file`() {
        setupFolder(
            """
            componentName.set("hivemq-kafka-extension-frontend")
            componentVersion.set("4.40.0")
            """.trimIndent(),
            frontend = NpmBomFixture.json(tslibDevelopmentOnly = true),
        )

        val result = runner("generateFrontendSbom").buildAndFail()

        assertThat(result.output).contains("frontend.cdx.json' lists a package").contains("written without --prod")
            .doesNotContain("Cannot write an SBOM")
    }

    @Test
    fun `a frontend SBOM fails on a reference to the frontend's own package that the plugin does not rewrite`() {
        val frontend = NpmBomFixture.json().replace(
            """"purl": "${NpmBomFixture.TSLIB}", "bom-ref": "${NpmBomFixture.TSLIB}"""",
            """"purl": "${NpmBomFixture.TSLIB}", "bom-ref": "${NpmBomFixture.TSLIB}", """ +
                """"properties": [ { "name": "example:origin", "value": "${NpmBomFixture.ROOT}" } ]""",
        )
        setupFolder(
            """
            componentName.set("hivemq-kafka-extension-frontend")
            componentVersion.set("4.40.0")
            """.trimIndent(),
            frontend = frontend,
        )

        val result = runner("generateFrontendSbom").buildAndFail()

        assertThat(result.output)
            .contains("The BOM refers to something the SBOM leaves out")
            .contains("/properties/0/value (${NpmBomFixture.ROOT})")
    }

    @Test
    fun `a frontend SBOM fails on bundled BOMs of its own`() {
        setupFolder(
            """
            componentName.set("hivemq-kafka-extension-frontend")
            componentVersion.set("4.40.0")
            bundledBoms.from("frontend.cdx.json")
            """.trimIndent()
        )

        val result = runner("generateFrontendSbom").buildAndFail()

        assertThat(result.output)
            .contains("Task ':generateFrontendSbom' sets componentName, which names a frontend shipped as a folder")
            .contains("frontend.cdx.json")
            .contains("remove them from the task")
    }

    @Test
    fun `a frontend SBOM fails with a blank componentName and an explicit outputFile`() {
        // without an outputFile, its convention would reject the blank name before the task runs
        setupFolder(
            """
            componentName.set(" ")
            componentVersion.set("4.40.0")
            outputFile.set(layout.buildDirectory.file("sbom/frontend.cdx.json"))
            """.trimIndent()
        )

        val result = runner("generateFrontendSbom").buildAndFail()

        assertThat(result.output).contains("Task ':generateFrontendSbom' sets a blank componentName: ")
    }

    @Test
    fun `a frontend SBOM fails with a blank componentVersion`() {
        setupFolder(
            """
            componentName.set("hivemq-kafka-extension-frontend")
            componentVersion.set(" ")
            """.trimIndent()
        )

        val result = runner("generateFrontendSbom").buildAndFail()

        assertThat(result.output).contains("Task ':generateFrontendSbom' sets a blank componentVersion: ")
    }

    @Test
    fun `a frontend SBOM fails with only componentName`() {
        setupFolder("""componentName.set("hivemq-kafka-extension-frontend")""")

        val result = runner("generateFrontendSbom").buildAndFail()

        assertThat(result.output).contains("sets only one of componentName and componentVersion")
    }

    @Test
    fun `a frontend SBOM fails with only componentVersion`() {
        setupFolder("""componentVersion.set("4.40.0")""")

        val result = runner("generateFrontendSbom").buildAndFail()

        assertThat(result.output).contains("sets only one of componentName and componentVersion")
    }

    @Test
    fun `a frontend SBOM fails without componentName and componentVersion`() {
        setupFolder("")

        val result = runner("generateFrontendSbom").buildAndFail()

        assertThat(result.output).contains("hivemq-control-center").contains("componentName").contains("not what ships")
    }

    @Test
    fun `a frontend SBOM leaves out the bundled BOMs of the extension`() {
        setupFolder(
            """
            componentName.set("hivemq-kafka-extension-frontend")
            componentVersion.set("4.40.0")
            """.trimIndent(),
            extensionSettings = """bundledBoms.from("frontend.cdx.json")""",
            extra = """
                tasks.register("printBundledBoms") {
                    doLast {
                        val task = tasks.named<GenerateSbomTask>("generateFrontendSbom").get()
                        println("bundled=" + task.bundledBoms.files)
                    }
                }
            """.trimIndent(),
        )

        val result = runner("generateFrontendSbom", "printBundledBoms").build()

        assertThat(result.task(":generateFrontendSbom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.output).contains("bundled=[]")
    }

    @Test
    fun `a frontend SBOM names the deliverable and the folder it ships in`() {
        setupFolder(
            """
            componentName.set("hivemq-kafka-extension-frontend")
            componentVersion.set("4.40.0")
            artifactFileName.set("frontend/")
            """.trimIndent()
        )

        runner("generateFrontendSbom").build()

        val sbom = sbom("build/sbom/generateFrontendSbom/hivemq-kafka-extension-frontend.cdx.json")
        val top = sbom.path("metadata").path("component")
        assertThat(top.path("type").asText()).isEqualTo("application")
        assertThat(top.path("name").asText()).isEqualTo("hivemq-kafka-extension-frontend")
        assertThat(top.path("version").asText()).isEqualTo("4.40.0")
        assertThat(top.path("bom-ref").asText()).isEqualTo("hivemq-kafka-extension-frontend@4.40.0")
        assertThat(top.has("purl")).isFalse()
        val fileName = top.path("properties").single { it.path("name").asText() == "bsi:component:filename" }
        assertThat(fileName.path("value").asText()).isEqualTo("frontend/")
        assertThat(dependsOn(sbom, "hivemq-kafka-extension-frontend@4.40.0"))
            .contains(NpmBomFixture.CORE, NpmBomFixture.REACT_IS_16)
        assertThat(mapper.writeValueAsString(sbom)).doesNotContain("hivemq-control-center", "ui-library")
        assertThat(sbom.get("compositions").map { it.get("aggregate").asText() }).containsExactly("complete")
        assertThat(schemaErrors("build/sbom/generateFrontendSbom/hivemq-kafka-extension-frontend.cdx.json")).isEmpty()
    }

    @Test
    fun `a frontend SBOM reuses the configuration cache and is up to date on the second run`() {
        setupFolder(
            """
            componentName.set("hivemq-kafka-extension-frontend")
            componentVersion.set("4.40.0")
            """.trimIndent(),
            extensionSettings = fixedTimestamp,
        )
        // the build script compiles first: compiling it in a configuration-cache run would discard the entry
        runner("help").build()
        val args = arrayOf("generateFrontendSbom", "--configuration-cache")
        val first = runner(*args).build()
        assertThat(first.output).contains("Configuration cache entry stored")

        val second = runner(*args).build()

        assertThat(second.output).contains("Reusing configuration cache")
        assertThat(second.task(":generateFrontendSbom")?.outcome).isEqualTo(TaskOutcome.UP_TO_DATE)
    }

    @Test
    fun `a frontend SBOM runs no task that writes a bundled BOM of the extension`() {
        setupAcrossProjects()
        projectDir.resolve("folder.cdx.json").writeText(NpmBomFixture.json())
        projectDir.resolve("build.gradle.kts").appendText(
            "\n" + """
            tasks.register<com.hivemq.tools.license.gradle.sbom.GenerateSbomTask>("generateFrontendSbom") {
                dependencyLicense.set(layout.projectDirectory.file("folder.cdx.json"))
                componentName.set("hivemq-kafka-extension-frontend")
                componentVersion.set("4.40.0")
            }
            """.trimIndent()
        )

        val result = runner("generateFrontendSbom").build()

        assertThat(result.task(":generateFrontendSbom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(":frontend:writeFrontendSbom")).isNull()
    }

    @Test
    fun `a frontend SBOM stays up to date when a provided dependency is added`() {
        FixtureRepository.module(projectDir.resolve("repo"), "provided", "1.0.0")
        FixtureRepository.module(projectDir.resolve("repo"), "added", "1.0.0")
        setupFolder(
            """
            componentName.set("hivemq-kafka-extension-frontend")
            componentVersion.set("4.40.0")
            """.trimIndent(),
            extensionSettings = fixedTimestamp,
            extra = providedConfiguration,
        )
        runner("generateFrontendSbom").build()
        projectDir.resolve("build.gradle.kts")
            .appendText("\ndependencies { hivemqProvided(\"com.example:added:1.0.0\") }\n")

        val second = runner("generateFrontendSbom").build()

        assertThat(second.task(":generateFrontendSbom")?.outcome).isEqualTo(TaskOutcome.UP_TO_DATE)
    }

    @Test
    fun `a frontend SBOM takes neither the jar's file name nor the gaps of the jar`() {
        projectDir.resolve("libs").mkdirs()
        projectDir.resolve("libs/local.jar").writeText("")
        setupFolder(
            """
            componentName.set("hivemq-kafka-extension-frontend")
            componentVersion.set("4.40.0")
            """.trimIndent(),
            extensionSettings = """sbomIncompleteReasons.add("bundles content without a BOM")""",
            extra = """dependencies { implementation(files("libs/local.jar")) }""",
        )

        val result = runner("generateFrontendSbom").build()

        val sbom = sbom("build/sbom/generateFrontendSbom/hivemq-kafka-extension-frontend.cdx.json")
        assertThat(sbom.path("metadata").path("component").has("properties")).isFalse()
        assertThat(sbom.get("compositions").map { it.get("aggregate").asText() }).containsExactly("complete")
        assertThat(result.output).doesNotContain("local.jar", "bundles content without a BOM")
    }

    @Test
    fun `a frontend SBOM takes none of the file names of the jar's dependencies`() {
        FixtureRepository.module(projectDir.resolve("repo"), "lib", "1.0.0")
        setupFolder(
            """
            componentName.set("hivemq-kafka-extension-frontend")
            componentVersion.set("4.40.0")
            """.trimIndent(),
            extra = """
                repositories {
                    maven { url = uri("repo") }
                }
                dependencies {
                    implementation("com.example:lib:1.0.0")
                }
                tasks.register("printFileNames") {
                    doLast {
                        for (name in listOf("generateSbom", "generateFrontendSbom")) {
                            println(name + "=" + tasks.named<GenerateSbomTask>(name).get().componentFileNames.get())
                        }
                    }
                }
            """.trimIndent(),
        )

        val result = runner("printFileNames").build()

        assertThat(result.output)
            .contains("generateSbom={com.example:lib:1.0.0=lib-1.0.0.jar}")
            .contains("generateFrontendSbom={}")
    }

    @Test
    fun `a frontend SBOM takes none of the modules the host provides`() {
        FixtureRepository.module(projectDir.resolve("repo"), "provided", "1.0.0")
        setupFolder(
            """
            componentName.set("hivemq-kafka-extension-frontend")
            componentVersion.set("4.40.0")
            """.trimIndent(),
            extra = providedConfiguration + "\n" + """
                tasks.register("printProvidedModules") {
                    doLast {
                        for (name in listOf("generateSbom", "generateFrontendSbom")) {
                            println(name + "=" + tasks.named<GenerateSbomTask>(name).get().providedModules.get())
                        }
                    }
                }
            """.trimIndent(),
        )

        val result = runner("printProvidedModules").build()

        assertThat(result.output)
            .contains("generateSbom=[com.example:provided]")
            .contains("generateFrontendSbom=[]")
    }

    @Test
    fun `a frontend SBOM writes the same bytes for a pnpm BOM whose packages come in another order`() {
        setupFolder(
            """
            componentName.set("hivemq-kafka-extension-frontend")
            componentVersion.set("4.40.0")
            """.trimIndent(),
            extensionSettings = fixedTimestamp,
        )
        val sbomFile = projectDir.resolve("build/sbom/generateFrontendSbom/hivemq-kafka-extension-frontend.cdx.json")
        runner("generateFrontendSbom").build()
        val first = sbomFile.readBytes()
        projectDir.resolve("frontend.cdx.json").writeText(NpmBomFixture.withComponentsReversed())

        val second = runner("generateFrontendSbom").build()

        assertThat(second.task(":generateFrontendSbom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(sbomFile.readBytes()).isEqualTo(first)
    }

    @Test
    fun `a jar's BOM fails with componentName`() {
        setupBundling(
            extra = """
                tasks.named<com.hivemq.tools.license.gradle.sbom.GenerateSbomTask>("generateSbom") {
                    componentName.set("app-frontend")
                    componentVersion.set("1.0.0")
                }
            """.trimIndent()
        )

        val result = runner("generateSbom").buildAndFail()

        assertThat(result.output).contains("top-level component is an npm package").contains("remove them")
    }

    // --- Frontend report ---

    @Test
    fun `a frontend check fails on a pnpm BOM written without --prod`() {
        setupFrontendTasks(NpmBomFixture.json(tslibDevelopmentOnly = true))

        val result = runner("checkApprovedLicensesFrontend").buildAndFail()

        assertThat(result.output).contains("frontend.cdx.json' lists a package").contains("written without --prod")
    }

    @Test
    fun `a frontend check fails on an unapproved license in the pnpm BOM`() {
        setupFrontendTasks(NpmBomFixture.json(tslibLicense = "FSL-1.1-MIT"))

        val result = runner("checkApprovedLicensesFrontend").buildAndFail()

        assertThat(result.output).contains("License not on the approved list for 'tslib:2.8.1'")
    }

    @Test
    fun `a frontend report lists every package version of the pnpm BOM by package name`() {
        setupFrontendTasks()

        runner("updateThirdPartyLicensesFrontend").build()

        val report = projectDir.resolve("build/third-party-licenses/frontend-licenses").readText()
        assertThat(report).contains("@dnd-kit/core", "16.13.1", "18.3.1", "tslib")
        assertThat(report).doesNotContain("@hivemq/", "hivemq-control-center")
        assertThat(report.lines().filter { "react-is" in it }).hasSize(2)
    }

    // --- License decisions ---

    @Test
    fun `a frontend SBOM fails on an unused decision of its own, of either form`() {
        setupFolder(
            """
            componentName.set("hivemq-kafka-extension-frontend")
            componentVersion.set("4.40.0")
            decide("gone-pkg", "LicenseRef-example", "the package left the frontend")
            decide("org.example:gone", "LicenseRef-example", "a Java module id on the frontend's task")
            """.trimIndent()
        )

        val result = runner("generateFrontendSbom").buildAndFail()

        assertThat(result.output)
            .contains("2 license problems found")
            .contains("License decision for 'gone-pkg' matches no dependency whose license is checked")
            .contains("License decision for 'org.example:gone' matches no dependency whose license is checked")
    }

    @Test
    fun `a frontend SBOM takes neither the build's decisions nor its overrides, but its own, next to a bundled one`() {
        projectDir.resolve("bundled.cdx.json").writeText(NpmBomFixture.json(tslibLicense = "GPL-3.0-only"))
        setupFolder(
            """
            componentName.set("hivemq-kafka-extension-frontend")
            componentVersion.set("4.40.0")
            decide("folder-lib", "GPL-3.0-only", "reviewed for the folder")
            """.trimIndent(),
            extra = """
                hivemqLicense {
                    bundledBoms.from("bundled.cdx.json")
                    decide("tslib", "GPL-3.0-only", "reviewed for the bundled frontend")
                    overriddenLicenses.put("react-is", "Apache-2.0")
                }
            """.trimIndent(),
            frontend = NpmBomFixture.json(tslibLicense = "GPL-3.0-only").replace("tslib", "folder-lib"),
        )

        // the decision on tslib would match nothing in the folder's BOM, the override would change its react-is
        val result = runner("generateSbom", "generateFrontendSbom").build()

        assertThat(result.task(":generateSbom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(":generateFrontendSbom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        val folder = sbom("build/sbom/generateFrontendSbom/hivemq-kafka-extension-frontend.cdx.json")
        assertThat(concluded(folder, "pkg:npm/folder-lib@2.8.1")).containsExactly("GPL-3.0-only")
        assertThat(concluded(folder, NpmBomFixture.REACT_IS_18)).containsExactly("MIT")
        val jar = sbom("build/sbom/app.cdx.json")
        assertThat(concluded(jar, NpmBomFixture.TSLIB)).containsExactly("GPL-3.0-only")
        assertThat(concluded(jar, NpmBomFixture.REACT_IS_18)).containsExactly("Apache-2.0")
    }

    @Test
    fun `checkApprovedLicenses and updateThirdPartyLicenses pass with a decision on a bundled package`() {
        setupBundling(
            NpmBomFixture.json(tslibLicense = "GPL-3.0-only"),
            extra = """
                hivemqLicense {
                    decide("tslib", "GPL-3.0-only", "reviewed for the frontend")
                }
            """.trimIndent(),
        )

        // updateThirdPartyLicenses does not read the bundled BOM, so the decision matches nothing there
        val result = runner("checkApprovedLicenses", "updateThirdPartyLicenses").build()

        assertThat(result.task(":checkApprovedLicenses")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(":updateThirdPartyLicenses")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.output).contains(
            "Task ':checkApprovedLicenses' uses the license decisions the build declares: tslib under GPL-3.0-only"
        )
    }

    @Test
    fun `every license task fails on a colon-less decision that matches nothing in a project without bundled BOMs`() {
        setupBundling(
            frontend = null,
            extra = """
                hivemqLicense {
                    decide("com.example.lib", "LicenseRef-example", "a dot in place of the colon")
                }
            """.trimIndent(),
        )

        val tasks = listOf("checkApprovedLicenses", "updateThirdPartyLicenses", "generateSbom")
        val result = runner(*tasks.toTypedArray(), "--continue").buildAndFail()

        for (task in tasks) assertThat(result.task(":$task")?.outcome).isEqualTo(TaskOutcome.FAILED)
        assertThat(result.output)
            .contains("License decision for 'com.example.lib' matches no dependency whose license is checked")
    }

    @Test
    fun `generateSbom and a second SBOM task without the bundled BOM pass with a decision on a bundled package`() {
        setupBundling(
            NpmBomFixture.json(tslibLicense = "GPL-3.0-only"),
            extra = """
                hivemqLicense {
                    decide("tslib", "GPL-3.0-only", "reviewed for the frontend")
                }
                tasks.register<com.hivemq.tools.license.gradle.sbom.GenerateSbomTask>("plainSbom") {
                    bundledBoms.setFrom()
                }
            """.trimIndent(),
        )

        // plainSbom does not read the bundled BOM, so the decision matches nothing there
        val result = runner("generateSbom", "plainSbom").build()

        assertThat(result.task(":generateSbom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(":plainSbom")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    }

    @Test
    fun `updateThirdPartyLicenses fails on an unused decision on a Java module in a Java-only project`() {
        setupBundling(
            frontend = null,
            extra = """
                hivemqLicense {
                    decide("com.example:gone", "LicenseRef-example", "the module left the build")
                }
            """.trimIndent(),
        )

        val result = runner("updateThirdPartyLicenses").buildAndFail()

        assertThat(result.output)
            .contains("License decision for 'com.example:gone' matches no dependency whose license is checked")
    }
}
