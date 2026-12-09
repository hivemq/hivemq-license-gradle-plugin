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

import org.assertj.core.api.Assertions.assertThat
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Covers generating a separate license report for a frontend from a pnpm license report: a second
 * `UpdateThirdPartyLicensesTask` is registered manually, its `dependencyLicense` input is a pnpm license report (not a
 * CycloneDX BOM), and it writes its own report via `outputFileNamePrefix`.
 *
 * This exercises the plugin surfaces that the CycloneDX-driven tests do not: the resolver's pnpm branch (a report
 * without a `components` array), the `outputFileNamePrefix` option, and manual task registration with a hand-provided
 * `dependencyLicense`.
 */
class PnpmFrontendLicensesIntegrationTest {

    @TempDir
    lateinit var projectDir: File

    /** Runs the frontend task, the only one these tests register. */
    private fun gradleRunner() = GradleRunner.create()
        .withProjectDir(projectDir)
        .withPluginClasspath()
        .withArguments("updateFrontendLicenses")

    @Test
    fun `manually registered task applies a decision of its own to a package`() {
        projectDir.resolve("settings.gradle.kts").writeText("""rootProject.name = "frontend-project"""")
        projectDir.resolve("frontend-licenses.json").writeText(
            """
            {
              "Proprietary": [
                { "name": "closed-pkg", "versions": ["2.0.0"], "license": "Proprietary" }
              ]
            }
            """.trimIndent()
        )
        projectDir.resolve("build.gradle.kts").writeText(
            """
            import com.hivemq.tools.license.gradle.UpdateThirdPartyLicensesTask

            plugins {
                java
                id("com.hivemq.tools.license")
            }

            tasks.register("updateFrontendLicenses", UpdateThirdPartyLicensesTask::class.java) {
                projectName.set("Frontend")
                outputFileNamePrefix.set("frontend-")
                dependencyLicense.set(layout.projectDirectory.file("frontend-licenses.json"))
                outputDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
                decide("closed-pkg", "LicenseRef-example", "bought for the frontend", "https://example.com/terms")
            }
            """.trimIndent()
        )

        val result = gradleRunner().build()

        assertThat(result.task(":updateFrontendLicenses")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        val line = projectDir.resolve("build/tmp/third-party-licenses/frontend-licenses").readLines()
            .single { "closed-pkg" in it }
        assertThat(line).contains("| LicenseRef-example | https://example.com/terms")
        assertThat(result.output).contains("closed-pkg under LicenseRef-example (bought for the frontend)")
    }

    @Test
    fun `manually registered task generates a prefixed report from a pnpm license file`() {
        projectDir.resolve("settings.gradle.kts").writeText("""rootProject.name = "frontend-project"""")
        projectDir.resolve("frontend-licenses.json").writeText(
            """
            {
              "MIT": [
                { "name": "react", "versions": ["18.2.0"], "license": "MIT" }
              ],
              "ISC": [
                { "name": "lru-cache", "versions": ["10.2.0"], "license": "ISC" }
              ],
              "internal": [
                { "name": "@example/internal-widget", "versions": ["1.0.0"], "license": "MIT" }
              ]
            }
            """.trimIndent()
        )
        projectDir.resolve("build.gradle.kts").writeText(
            """
            import com.hivemq.tools.license.gradle.UpdateThirdPartyLicensesTask

            plugins {
                java
                id("com.hivemq.tools.license")
            }

            tasks.register("updateFrontendLicenses", UpdateThirdPartyLicensesTask::class.java) {
                projectName.set("Frontend")
                outputFileNamePrefix.set("frontend-")
                dependencyLicense.set(layout.projectDirectory.file("frontend-licenses.json"))
                ignoredGroupPrefixes.set(setOf("@example/"))
                outputDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
            }
            """.trimIndent()
        )

        val result = gradleRunner().build()

        assertThat(result.task(":updateFrontendLicenses")?.outcome).isEqualTo(TaskOutcome.SUCCESS)

        val outputDir = projectDir.resolve("build/tmp/third-party-licenses")
        val plaintext = outputDir.resolve("frontend-licenses")
        val html = outputDir.resolve("frontend-licenses.html")
        assertThat(plaintext).exists()
        assertThat(html).exists()

        val text = plaintext.readText()
        assertThat(text)
            .contains("Frontend uses the following third party libraries")
            .contains("react")
            .contains("18.2.0")
            .contains("lru-cache")
            .contains("ISC")
        // a scoped package of the own prefix is left out without any list
        assertThat(text).doesNotContain("@example/internal-widget")
    }

    @Test
    fun `manually registered task gets neither the decisions nor the overrides of the extension`() {
        projectDir.resolve("settings.gradle.kts").writeText("""rootProject.name = "frontend-project"""")
        projectDir.resolve("frontend-licenses.json").writeText(
            """
            {
              "MIT": [
                { "name": "react", "versions": ["18.2.0"], "license": "MIT" }
              ]
            }
            """.trimIndent()
        )
        projectDir.resolve("build.gradle.kts").writeText(
            """
            import com.hivemq.tools.license.gradle.UpdateThirdPartyLicensesTask

            plugins {
                java
                id("com.hivemq.tools.license")
            }

            hivemqLicense {
                // for what the jar bundles: a package name, so an inherited decision would fail this report as unused
                decide("bundled-pkg", "LicenseRef-example", "reviewed for a frontend the jar bundles")
                overriddenLicenses.put("react", "Apache-2.0")
            }
            tasks.register("updateFrontendLicenses", UpdateThirdPartyLicensesTask::class.java) {
                projectName.set("Frontend")
                outputFileNamePrefix.set("frontend-")
                dependencyLicense.set(layout.projectDirectory.file("frontend-licenses.json"))
                outputDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
            }
            """.trimIndent()
        )

        val result = gradleRunner().build()

        // an inherited decision would fail the task as unused, and an inherited override would list react as Apache
        assertThat(result.task(":updateFrontendLicenses")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        val line = projectDir.resolve("build/tmp/third-party-licenses/frontend-licenses").readLines()
            .single { "react" in it }
        assertThat(line).contains("| MIT").doesNotContain("Apache")
        assertThat(result.output).doesNotContain("license decisions")
    }

    @Test
    fun `manually registered task leaves the own scope out without a list of its own`() {
        projectDir.resolve("settings.gradle.kts").writeText("""rootProject.name = "frontend-project"""")
        projectDir.resolve("frontend-licenses.json").writeText(
            """
            {
              "MIT": [
                { "name": "react", "versions": ["18.2.0"], "license": "MIT" },
                { "name": "@hivemq/ui-library", "versions": ["1.0.0"], "license": "MIT" }
              ]
            }
            """.trimIndent()
        )
        projectDir.resolve("build.gradle.kts").writeText(
            """
            import com.hivemq.tools.license.gradle.UpdateThirdPartyLicensesTask

            plugins {
                java
                id("com.hivemq.tools.license")
            }

            tasks.register("updateFrontendLicenses", UpdateThirdPartyLicensesTask::class.java) {
                projectName.set("Frontend")
                outputFileNamePrefix.set("frontend-")
                dependencyLicense.set(layout.projectDirectory.file("frontend-licenses.json"))
                ignoredGroupPrefixes.set(setOf("@hivemq/"))
                outputDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
            }
            """.trimIndent()
        )

        val result = gradleRunner().build()

        assertThat(result.task(":updateFrontendLicenses")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        // an own package is hidden in a task the build registers too, license or not
        val text = projectDir.resolve("build/tmp/third-party-licenses/frontend-licenses").readText()
        assertThat(text).contains("react").doesNotContain("@hivemq/ui-library")
    }

    @Test
    fun `manually registered task lists an own package its allowedArtifacts names`() {
        projectDir.resolve("settings.gradle.kts").writeText("""rootProject.name = "frontend-project"""")
        projectDir.resolve("frontend-licenses.json").writeText(
            """
            {
              "MIT": [
                { "name": "@hivemq/ui-library", "versions": ["1.0.0"], "license": "MIT" }
              ]
            }
            """.trimIndent()
        )
        projectDir.resolve("build.gradle.kts").writeText(
            """
            import com.hivemq.tools.license.gradle.UpdateThirdPartyLicensesTask

            plugins {
                java
                id("com.hivemq.tools.license")
            }

            tasks.register("updateFrontendLicenses", UpdateThirdPartyLicensesTask::class.java) {
                projectName.set("Frontend")
                outputFileNamePrefix.set("frontend-")
                dependencyLicense.set(layout.projectDirectory.file("frontend-licenses.json"))
                ignoredGroupPrefixes.set(setOf("@hivemq/"))
                allowedArtifacts.set(setOf("@hivemq/ui-library"))
                outputDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
            }
            """.trimIndent()
        )

        val result = gradleRunner().build()

        // the task's own list names the package, which the extension's defaults would hide
        assertThat(result.task(":updateFrontendLicenses")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        val text = projectDir.resolve("build/tmp/third-party-licenses/frontend-licenses").readText()
        assertThat(text).contains("@hivemq/ui-library")
    }

    @Test
    fun `manually registered task reports every version of a package`() {
        projectDir.resolve("settings.gradle.kts").writeText("""rootProject.name = "frontend-project"""")
        projectDir.resolve("frontend-licenses.json").writeText(
            """
            {
              "MIT": [
                { "name": "react-is", "versions": ["16.13.1", "18.3.1"], "license": "MIT" }
              ]
            }
            """.trimIndent()
        )
        projectDir.resolve("build.gradle.kts").writeText(
            """
            import com.hivemq.tools.license.gradle.UpdateThirdPartyLicensesTask

            plugins {
                java
                id("com.hivemq.tools.license")
            }

            tasks.register("updateFrontendLicenses", UpdateThirdPartyLicensesTask::class.java) {
                projectName.set("Frontend")
                outputFileNamePrefix.set("frontend-")
                dependencyLicense.set(layout.projectDirectory.file("frontend-licenses.json"))
                outputDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
            }
            """.trimIndent()
        )

        gradleRunner().build()

        val lines = projectDir.resolve("build/tmp/third-party-licenses/frontend-licenses").readLines()
            .filter { "react-is" in it }
        assertThat(lines).hasSize(2)
        assertThat(lines[0]).contains("| 16.13.1")
        assertThat(lines[1]).contains("| 18.3.1")
    }

    @Test
    fun `manually registered task tells that pnpm's license list is superseded`() {
        projectDir.resolve("settings.gradle.kts").writeText("""rootProject.name = "frontend-project"""")
        projectDir.resolve("frontend-licenses.json").writeText(
            """
            {
              "MIT": [
                { "name": "react", "versions": ["18.2.0"], "license": "MIT" }
              ]
            }
            """.trimIndent()
        )
        projectDir.resolve("build.gradle.kts").writeText(
            """
            import com.hivemq.tools.license.gradle.UpdateThirdPartyLicensesTask

            plugins {
                java
                id("com.hivemq.tools.license")
            }

            tasks.register("updateFrontendLicenses", UpdateThirdPartyLicensesTask::class.java) {
                projectName.set("Frontend")
                outputFileNamePrefix.set("frontend-")
                dependencyLicense.set(layout.projectDirectory.file("frontend-licenses.json"))
                outputDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
            }
            """.trimIndent()
        )

        val result = gradleRunner().build()

        val notices = result.output.lines().filter { "Task ':updateFrontendLicenses' reads pnpm's license list" in it }
        assertThat(notices).hasSize(1)
    }
}
