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

class UpdateThirdPartyLicensesTaskTest {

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

    private fun writeBom(json: String) {
        val bomDir = projectDir.resolve("build/reports/cyclonedx")
        bomDir.mkdirs()
        bomDir.resolve("bom.json").writeText(json)
    }

    private fun overrideDependencyLicense(reportDirectory: String = """layout.buildDirectory.dir("tmp/third-party-licenses")""") {
        projectDir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                java
                id("com.hivemq.tools.license")
            }
            hivemqLicense {
                thirdPartyLicenseDirectory.set($reportDirectory)
            }
            tasks.named<com.hivemq.tools.license.gradle.UpdateThirdPartyLicensesTask>("updateThirdPartyLicenses") {
                dependencyLicense.set(file("build/reports/cyclonedx/bom.json"))
            }
            """.trimIndent()
        )
    }

    private fun gradleRunner() = GradleRunner.create()
        .withProjectDir(projectDir)
        .withArguments("updateThirdPartyLicenses")
        .withPluginClasspath()

    // --- Plaintext output format ---

    @Test
    fun `plaintext output contains header with project name`() {
        setup()
        writeBom(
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
        overrideDependencyLicense()

        gradleRunner().build()

        val plaintext = projectDir.resolve("build/tmp/third-party-licenses/licenses").readText()
        assertThat(plaintext)
            .startsWith("Third Party Licenses")
            .contains("==============================")
            .contains("test-project uses the following third party libraries")
            .contains("Module")
            .contains("Version")
            .contains("License ID")
            .contains("License URL")
    }

    @Test
    fun `plaintext output contains formatted dependency line`() {
        setup()
        writeBom(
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
        overrideDependencyLicense()

        gradleRunner().build()

        val plaintext = projectDir.resolve("build/tmp/third-party-licenses/licenses").readText()
        assertThat(plaintext).contains(
            " com.google.guava:guava                                                     | 32.1.3-jre                                | Apache-2.0    | https://spdx.org/licenses/Apache-2.0.html\n"
        )
    }

    @Test
    fun `plaintext output lists every license of a dependency under several licenses at once`() {
        setup()
        writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "dual-lib",
                  "version": "1.0.0",
                  "licenses": [
                    { "expression": "MIT AND ISC" }
                  ]
                }
              ]
            }
            """.trimIndent()
        )
        overrideDependencyLicense()

        gradleRunner().build()

        val plaintext = projectDir.resolve("build/tmp/third-party-licenses/licenses").readText()
        assertThat(plaintext).contains(
            " com.example:dual-lib                                                       | 1.0.0                                     | MIT AND ISC   | https://spdx.org/licenses/MIT.html, https://spdx.org/licenses/ISC.html\n"
        )
    }

    @Test
    fun `plaintext output leaves out the URL of a license that has none`() {
        setup()
        writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "free-lib",
                  "version": "1.0.0",
                  "licenses": [
                    { "expression": "MIT AND Public Domain" }
                  ]
                }
              ]
            }
            """.trimIndent()
        )
        overrideDependencyLicense()

        gradleRunner().build()

        val plaintext = projectDir.resolve("build/tmp/third-party-licenses/licenses").readText()
        assertThat(plaintext).contains(
            " com.example:free-lib                                                       | 1.0.0                                     | MIT AND Public Domain | https://spdx.org/licenses/MIT.html\n"
        )
    }

    @Test
    fun `plaintext output contains footer with email`() {
        setup()
        writeBom(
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
        overrideDependencyLicense()

        gradleRunner().build()

        val plaintext = projectDir.resolve("build/tmp/third-party-licenses/licenses").readText()
        assertThat(plaintext).contains("legal@hivemq.com")
    }

    @Test
    fun `plaintext output sorts dependencies alphabetically`() {
        setup()
        writeBom(
            """
            {
              "components": [
                {
                  "group": "org.slf4j",
                  "name": "slf4j-api",
                  "version": "2.0.9",
                  "licenses": [
                    { "license": { "id": "MIT" } }
                  ]
                },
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
        overrideDependencyLicense()

        gradleRunner().build()

        val plaintext = projectDir.resolve("build/tmp/third-party-licenses/licenses").readText()
        val guavaIndex = plaintext.indexOf("com.google.guava:guava")
        val slf4jIndex = plaintext.indexOf("org.slf4j:slf4j-api")
        assertThat(guavaIndex).isLessThan(slf4jIndex)
    }

    // --- HTML output format ---

    @Test
    fun `html output contains table structure`() {
        setup()
        writeBom(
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
        overrideDependencyLicense()

        gradleRunner().build()

        val html = projectDir.resolve("build/tmp/third-party-licenses/licenses.html").readText()
        assertThat(html)
            .contains("<head>")
            .contains("<title>Third Party Licences</title>")
            .contains("<table>")
            .contains("<th>Module</th>")
            .contains("<th>Version</th>")
            .contains("<th>License ID</th>")
            .contains("<th>License URL</th>")
            .contains("</table>")
            .contains("</body>")
    }

    @Test
    fun `html output contains dependency row with link`() {
        setup()
        writeBom(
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
        overrideDependencyLicense()

        gradleRunner().build()

        val html = projectDir.resolve("build/tmp/third-party-licenses/licenses.html").readText()
        assertThat(html).contains(
            """
            |    <tr>
            |        <td>com.google.guava:guava</td>
            |        <td>32.1.3-jre</td>
            |        <td>Apache-2.0</td>
            |        <td>
            |            <a href="https://spdx.org/licenses/Apache-2.0.html">https://spdx.org/licenses/Apache-2.0.html</a>
            |        </td>
            |    </tr>
            |
            """.trimMargin()
        )
    }

    @Test
    fun `html output lists every license of a dependency under several licenses at once`() {
        setup()
        writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "dual-lib",
                  "version": "1.0.0",
                  "licenses": [
                    { "expression": "MIT AND ISC" }
                  ]
                }
              ]
            }
            """.trimIndent()
        )
        overrideDependencyLicense()

        gradleRunner().build()

        val html = projectDir.resolve("build/tmp/third-party-licenses/licenses.html").readText()
        assertThat(html).contains(
            """
            |    <tr>
            |        <td>com.example:dual-lib</td>
            |        <td>1.0.0</td>
            |        <td>MIT AND ISC</td>
            |        <td>
            |            <a href="https://spdx.org/licenses/MIT.html">https://spdx.org/licenses/MIT.html</a><br>
            |            <a href="https://spdx.org/licenses/ISC.html">https://spdx.org/licenses/ISC.html</a>
            |        </td>
            |    </tr>
            |
            """.trimMargin()
        )
    }

    @Test
    fun `html output leaves out the link of a license that has none`() {
        setup()
        writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "free-lib",
                  "version": "1.0.0",
                  "licenses": [
                    { "expression": "MIT AND Public Domain" }
                  ]
                }
              ]
            }
            """.trimIndent()
        )
        overrideDependencyLicense()

        gradleRunner().build()

        val html = projectDir.resolve("build/tmp/third-party-licenses/licenses.html").readText()
        assertThat(html).contains(
            """
            |        <td>MIT AND Public Domain</td>
            |        <td>
            |            <a href="https://spdx.org/licenses/MIT.html">https://spdx.org/licenses/MIT.html</a>
            |        </td>
            """.trimMargin()
        )
        assertThat(html).doesNotContain("""href=""""")
    }

    @Test
    fun `html output has an empty link cell for a license that has no URL`() {
        setup()
        writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "free-lib",
                  "version": "1.0.0",
                  "licenses": [
                    { "license": { "id": "Public Domain" } }
                  ]
                }
              ]
            }
            """.trimIndent()
        )
        overrideDependencyLicense()

        gradleRunner().build()

        val html = projectDir.resolve("build/tmp/third-party-licenses/licenses.html").readText()
        assertThat(html).contains(
            """
            |    <tr>
            |        <td>com.example:free-lib</td>
            |        <td>1.0.0</td>
            |        <td>Public Domain</td>
            |        <td>
            |        </td>
            |    </tr>
            |
            """.trimMargin()
        )
    }

    @Test
    fun `html output contains project name`() {
        setup()
        writeBom(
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
        overrideDependencyLicense()

        gradleRunner().build()

        val html = projectDir.resolve("build/tmp/third-party-licenses/licenses.html").readText()
        assertThat(html).contains("test-project uses the following third party libraries")
    }

    @Test
    fun `html output contains email footer`() {
        setup()
        writeBom(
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
        overrideDependencyLicense()

        gradleRunner().build()

        val html = projectDir.resolve("build/tmp/third-party-licenses/licenses.html").readText()
        assertThat(html).contains("""<a href="mailto:legal@hivemq.com">legal@hivemq.com</a>""")
    }

    @Test
    fun `html output escapes the project name, the module and the version`() {
        setup()
        writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example", "name": "odd&lib", "version": "1.0<beta>",
                  "licenses": [ { "license": { "id": "MIT" } } ]
                }
              ]
            }
            """.trimIndent()
        )
        overrideDependencyLicense()
        projectDir.resolve("build.gradle.kts").appendText("\nhivemqLicense { projectName.set(\"Tom & Jerry\") }\n")

        gradleRunner().build()

        val html = projectDir.resolve("build/tmp/third-party-licenses/licenses.html").readText()
        assertThat(html)
            .contains("<p>Tom &amp; Jerry uses the following third party libraries</p>")
            .contains("<td>com.example:odd&amp;lib</td>")
            .contains("<td>1.0&lt;beta&gt;</td>")
    }

    // --- Custom project name ---

    @Test
    fun `uses custom project name in output`() {
        setup()
        writeBom(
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
        projectDir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                java
                id("com.hivemq.tools.license")
            }
            hivemqLicense {
                projectName.set("My Custom Product")
                thirdPartyLicenseDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
            }
            tasks.named<com.hivemq.tools.license.gradle.UpdateThirdPartyLicensesTask>("updateThirdPartyLicenses") {
                dependencyLicense.set(file("build/reports/cyclonedx/bom.json"))
            }
            """.trimIndent()
        )

        gradleRunner().build()

        val plaintext = projectDir.resolve("build/tmp/third-party-licenses/licenses").readText()
        assertThat(plaintext).contains("My Custom Product uses the following third party libraries")
        val html = projectDir.resolve("build/tmp/third-party-licenses/licenses.html").readText()
        assertThat(html).contains("My Custom Product uses the following third party libraries")
    }

    // --- Empty BOM ---

    @Test
    fun `generates reports with header and footer for BOM with no dependencies`() {
        setup()
        writeBom("""{ "components": [] }""")
        overrideDependencyLicense()

        val result = gradleRunner().build()

        assertThat(result.task(":updateThirdPartyLicenses")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        val plaintext = projectDir.resolve("build/tmp/third-party-licenses/licenses").readText()
        assertThat(plaintext)
            .contains("Third Party Licenses")
            .contains("legal@hivemq.com")
            .doesNotContain("com.google.guava")
    }

    // --- Re-run overwrites previous output ---

    @Test
    fun `re-running task replaces previous output files`() {
        setup()
        writeBom(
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
        overrideDependencyLicense()

        gradleRunner().build()

        // Update BOM with a different dependency
        writeBom(
            """
            {
              "components": [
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

        gradleRunner().build()

        val plaintext = projectDir.resolve("build/tmp/third-party-licenses/licenses").readText()
        assertThat(plaintext)
            .doesNotContain("com.google.guava:guava")
            .contains("org.slf4j:slf4j-api")
    }

    // --- Multiple license types ---

    @Test
    fun `generates correct output for multiple license types`() {
        setup()
        writeBom(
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
                },
                {
                  "group": "org.eclipse.jetty",
                  "name": "jetty-util",
                  "version": "12.1.15",
                  "licenses": [
                    { "license": { "id": "EPL-2.0" } },
                    { "license": { "id": "Apache-2.0" } }
                  ]
                }
              ]
            }
            """.trimIndent()
        )
        overrideDependencyLicense()

        gradleRunner().build()

        val plaintext = projectDir.resolve("build/tmp/third-party-licenses/licenses").readText()
        assertThat(plaintext)
            .contains("com.google.guava:guava")
            .contains("org.slf4j:slf4j-api")
            .contains("org.eclipse.jetty:jetty-util")
        // a reviewed choice of two licenses lists the preferred one, Apache-2.0
        val lines = plaintext.lines()
        val dualLicenseLine = lines.find { it.contains("org.eclipse.jetty:jetty-util") }!!
        assertThat(dualLicenseLine).contains("Apache-2.0")
    }

    // --- Task fails with unapproved license ---

    @Test
    fun `task fails when dependency has unapproved license`() {
        setup()
        writeBom(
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
        overrideDependencyLicense()

        val result = gradleRunner().buildAndFail()

        assertThat(result.task(":updateThirdPartyLicenses")?.outcome).isEqualTo(TaskOutcome.FAILED)
    }

    @Test
    fun `keeps the existing reports when a license cannot be resolved`() {
        setup()
        writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "no-license-lib",
                  "version": "1.0.0",
                  "licenses": []
                }
              ]
            }
            """.trimIndent()
        )
        // checked-in reports live outside the build directory, where Gradle does not clean stale outputs
        overrideDependencyLicense(reportDirectory = """layout.projectDirectory.dir("third-party-licenses")""")
        val outputDir = projectDir.resolve("third-party-licenses")
        outputDir.mkdirs()
        outputDir.resolve("licenses").writeText("previous plaintext report")
        outputDir.resolve("licenses.html").writeText("previous html report")

        val result = gradleRunner().buildAndFail()

        assertThat(result.task(":updateThirdPartyLicenses")?.outcome).isEqualTo(TaskOutcome.FAILED)
        assertThat(outputDir.resolve("licenses")).hasContent("previous plaintext report")
        assertThat(outputDir.resolve("licenses.html")).hasContent("previous html report")
    }

    // --- Custom ignored prefixes ---

    @Test
    fun `fails for an own module that declares a license without being listed, writing no report`() {
        setup()
        writeBom(
            """
            {
              "components": [
                {
                  "group": "org.internal",
                  "name": "new-lib",
                  "version": "1.0.0",
                  "licenses": [
                    { "license": { "id": "Apache-2.0" } }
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
                ignoredGroupPrefixes.set(setOf("org.internal"))
                thirdPartyLicenseDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
            }
            tasks.named<com.hivemq.tools.license.gradle.UpdateThirdPartyLicensesTask>("updateThirdPartyLicenses") {
                dependencyLicense.set(file("build/reports/cyclonedx/bom.json"))
            }
            """.trimIndent()
        )

        val result = gradleRunner().buildAndFail()

        assertThat(result.task(":updateThirdPartyLicenses")?.outcome).isEqualTo(TaskOutcome.FAILED)
        assertThat(result.output).contains(
            "Own module 'org.internal:new-lib' (ignored group prefix 'org.internal') declares a license but is not " +
                "in allowedArtifacts: a public module has to be listed there, an internal one declares no license, " +
                "and a third-party group does not belong in ignoredGroupPrefixes"
        )
        assertThat(projectDir.resolve("build/tmp/third-party-licenses/licenses")).doesNotExist()
    }

    @Test
    fun `respects custom ignoredGroupPrefixes`() {
        setup()
        writeBom(
            """
            {
              "components": [
                {
                  "group": "org.internal",
                  "name": "internal-lib",
                  "version": "1.0.0"
                },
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
        projectDir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                java
                id("com.hivemq.tools.license")
            }
            hivemqLicense {
                ignoredGroupPrefixes.set(setOf("org.internal"))
                thirdPartyLicenseDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
            }
            tasks.named<com.hivemq.tools.license.gradle.UpdateThirdPartyLicensesTask>("updateThirdPartyLicenses") {
                dependencyLicense.set(file("build/reports/cyclonedx/bom.json"))
            }
            """.trimIndent()
        )

        gradleRunner().build()

        val plaintext = projectDir.resolve("build/tmp/third-party-licenses/licenses").readText()
        assertThat(plaintext)
            .doesNotContain("org.internal:internal-lib")
            .contains("com.google.guava:guava")
    }

    // --- License decisions ---

    /** A build reading the handwritten BOM, with [decision], a call of `decide`, in its extension block. */
    private fun setupDeciding(decision: String) {
        projectDir.resolve("settings.gradle.kts").writeText("""rootProject.name = "test-project"""")
        projectDir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                java
                id("com.hivemq.tools.license")
            }
            hivemqLicense {
                thirdPartyLicenseDirectory.set(layout.buildDirectory.dir("tmp/third-party-licenses"))
                $decision
            }
            tasks.named<com.hivemq.tools.license.gradle.UpdateThirdPartyLicensesTask>("updateThirdPartyLicenses") {
                dependencyLicense.set(file("build/reports/cyclonedx/bom.json"))
            }
            """.trimIndent()
        )
        writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "gpl-lib",
                  "version": "1.0.0",
                  "licenses": [
                    { "license": { "id": "GPL-3.0", "url": "https://www.gnu.org/licenses/gpl-3.0.txt" } }
                  ]
                }
              ]
            }
            """.trimIndent()
        )
    }

    @Test
    fun `html output escapes the URL of a decision in the link and in its text`() {
        val url = "https://example.com/terms?channel=stable&copy;=2026"
        setupDeciding("""decide("com.example:gpl-lib", "LicenseRef-example", "commercial license", "$url")""")

        gradleRunner().build()

        // unescaped, a browser would read &copy; as the copyright sign and link elsewhere than the other outputs
        val escaped = "https://example.com/terms?channel=stable&amp;copy;=2026"
        val html = projectDir.resolve("build/tmp/third-party-licenses/licenses.html").readText()
        assertThat(html).contains("""<a href="$escaped">$escaped</a>""").doesNotContain("stable&copy;")
        val plaintext = projectDir.resolve("build/tmp/third-party-licenses/licenses").readText()
        assertThat(plaintext).contains("| LicenseRef-example | $url\n")
    }

    @Test
    fun `html output lists a decided license by its id with the URL of the decision`() {
        setupDeciding(
            """decide("com.example:gpl-lib", "LicenseRef-example", "commercial license", "https://example.com/terms")"""
        )

        gradleRunner().build()

        val html = projectDir.resolve("build/tmp/third-party-licenses/licenses.html").readText()
        assertThat(html).contains(
            """
            |        <td>com.example:gpl-lib</td>
            |        <td>1.0.0</td>
            |        <td>LicenseRef-example</td>
            |        <td>
            |            <a href="https://example.com/terms">https://example.com/terms</a>
            |        </td>
            """.trimMargin()
        )
        assertThat(html).doesNotContain("GPL").doesNotContain("commercial license")
    }

    @Test
    fun `plaintext output lists a decided license by its id with the URL of the decision`() {
        setupDeciding(
            """decide("com.example:gpl-lib", "LicenseRef-example", "commercial license", "https://example.com/terms")"""
        )

        gradleRunner().build()

        val plaintext = projectDir.resolve("build/tmp/third-party-licenses/licenses").readText()
        val module = "%-74s".format("com.example:gpl-lib")
        val version = "%-41s".format("1.0.0")
        assertThat(plaintext).contains(" $module | $version | LicenseRef-example | https://example.com/terms\n")
        // the reason stays in the build file, the report is for customers
        assertThat(plaintext).doesNotContain("GPL").doesNotContain("commercial license")
    }

    @Test
    fun `plaintext output lists a decided SPDX id in canonical form with its SPDX page when the decision has no URL`() {
        setupDeciding("""decide("com.example:gpl-lib", "GPL-3.0", "reviewed for this module")""")

        val result = gradleRunner().build()

        val plaintext = projectDir.resolve("build/tmp/third-party-licenses/licenses").readText()
        val module = "%-74s".format("com.example:gpl-lib")
        val version = "%-41s".format("1.0.0")
        // the id SPDX replaces the deprecated GPL-3.0 with, and its text, as for an override
        val license = "GPL-3.0-only  | https://spdx.org/licenses/GPL-3.0-only.html"
        assertThat(plaintext).contains(" $module | $version | $license\n")
        assertThat(result.output).contains("com.example:gpl-lib under GPL-3.0-only (reviewed for this module)")
    }
}
