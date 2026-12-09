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
import com.fasterxml.jackson.databind.node.ObjectNode
import com.hivemq.tools.license.gradle.sbom.NpmBoms
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File

class LicenseResolverResolveLicensesTest {

    @TempDir
    lateinit var tempDir: File

    private val defaultIgnoredPrefixes = setOf("com.hivemq")
    private val defaultAllowedArtifacts = setOf("com.hivemq:hivemq-mqtt-client")

    private fun writeBom(json: String): File {
        val file = tempDir.resolve("bom.json")
        file.writeText(json)
        return file
    }

    /** The coordinates that [text], `group:name:version` or `name:version`, names, as the result keys an entry. */
    private fun key(text: String): Coordinates {
        val parts = text.split(':')
        return if (parts.size == 2) Coordinates("", parts[0], parts[1]) else Coordinates(parts[0], parts[1], parts[2])
    }

    /** A BOM with one component, `com.example:expr-lib:1.0.0`, declaring its license as [expression]. */
    private fun writeExpressionBom(expression: String) = writeBom(
        """
        {
          "components": [
            {
              "group": "com.example",
              "name": "expr-lib",
              "version": "1.0.0",
              "licenses": [
                { "expression": "$expression" }
              ]
            }
          ]
        }
        """.trimIndent()
    )

    /** A BOM with one component, `com.example:lib:1.0.0`, whose license list holds [entries], JSON objects. */
    private fun writeEntriesBom(vararg entries: String) = writeModuleBom("com.example", "lib", *entries)

    /** A BOM with one component, [group]:[name]:1.0.0, whose license list holds [entries], JSON objects. */
    private fun writeModuleBom(group: String, name: String, vararg entries: String) = writeBom(
        """
        {
          "components": [
            {
              "group": "$group",
              "name": "$name",
              "version": "1.0.0",
              "licenses": [
                ${entries.joinToString(",\n                ")}
              ]
            }
          ]
        }
        """.trimIndent()
    )

    /** `com.example:lib` as resolved from a BOM whose license list holds [entries]. */
    private fun libWith(vararg entries: String): ResolvedDependency =
        LicenseResolver.resolveLicenses(writeEntriesBom(*entries), defaultIgnoredPrefixes, defaultAllowedArtifacts)
            .getValue(key("com.example:lib:1.0.0"))

    private fun idEntry(spdxId: String) = """{ "license": { "id": "$spdxId" } }"""

    private fun nameEntry(name: String) = """{ "license": { "name": "$name" } }"""

    private fun expressionEntry(expression: String) = """{ "expression": "$expression" }"""

    /** A license entry for [spdxId] tagged [acknowledgement], as a BOM that is already enriched carries it. */
    private fun taggedIdEntry(spdxId: String, acknowledgement: String) =
        """{ "license": { "id": "$spdxId", "acknowledgement": "$acknowledgement" } }"""

    /**
     * The dependencies of [bom] resolved with the license [decisions], the [overrides] and the [provided] modules; with
     * [lenient], an unused decision is reported only when the BOM holds a module of its form, as for every license task
     * but `checkApprovedLicenses`, or, for a package name, when the build does not declare bundled BOMs
     * ([bundledBomsDeclared]).
     */
    private fun resolveDeciding(
        bom: File,
        vararg decisions: Pair<String, LicenseDecision>,
        overrides: Map<String, String> = emptyMap(),
        provided: Set<String> = emptySet(),
        lenient: Boolean = false,
        bundledBomsDeclared: Boolean = false,
    ) = LicenseResolver.resolveLicenses(
        bom, defaultIgnoredPrefixes, defaultAllowedArtifacts,
        overriddenLicenses = overrides,
        licenseDecisions = mapOf(*decisions),
        providedModules = provided,
        reportEveryUnusedDecision = !lenient,
        buildDeclaresBundledBoms = bundledBomsDeclared,
    )

    /** A decision for `com.example:lib` naming [license], with a reason and, when given, a [url]. */
    private fun decidingLib(license: String, url: String? = null) =
        "com.example:lib" to LicenseDecision(license, "reviewed for this module", url)

    /**
     * Eleven pairs of distinct approved licenses joined by AND: 2048 ways to be satisfied, none covering another, more
     * than the parser keeps.
     */
    private fun tooManyAlternatives(): String {
        val ids = LicenseResolver.SPDX_ID_MAP.keys.filter { ' ' !in it }.take(22)
        check(ids.size == 22) { "needs 22 approved licenses with an SPDX id, found ${ids.size}" }
        return ids.chunked(2).joinToString(" AND ") { (a, b) -> "($a OR $b)" }
    }

    @Test
    fun `resolves single dependency with SPDX ID`() {
        val bom = writeBom(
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

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result).hasSize(1)
        val entry = result[key("com.google.guava:guava:32.1.3-jre")]!!
        assertThat(entry.coordinates.group).isEqualTo("com.google.guava")
        assertThat(entry.coordinates.name).isEqualTo("guava")
        assertThat(entry.coordinates.version).isEqualTo("32.1.3-jre")
        assertThat(entry.licenses).containsExactly(KnownLicense.APACHE_2_0)
    }

    @Test
    fun `resolves multiple dependencies sorted by module ID`() {
        val bom = writeBom(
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
                  "group": "com.fasterxml.jackson.core",
                  "name": "jackson-databind",
                  "version": "2.15.0",
                  "licenses": [
                    { "license": { "id": "Apache-2.0" } }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result).hasSize(2)
        val keys = result.keys.toList()
        assertThat(keys[0]).isEqualTo(key("com.fasterxml.jackson.core:jackson-databind:2.15.0"))
        assertThat(keys[1]).isEqualTo(key("org.slf4j:slf4j-api:2.0.9"))
    }

    @Test
    fun `includes allowed artifact hivemq-mqtt-client`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.hivemq",
                  "name": "hivemq-mqtt-client",
                  "version": "1.3.0",
                  "licenses": [
                    { "license": { "id": "Apache-2.0" } }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result).hasSize(1)
        assertThat(result).containsKey(key("com.hivemq:hivemq-mqtt-client:1.3.0"))
    }

    @Test
    fun `skips components without group`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "name": "no-group-lib",
                  "version": "1.0.0",
                  "licenses": [
                    { "license": { "id": "MIT" } }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        assertThat(result).isEmpty()
    }

    @Test
    fun `chooses the preferred license when a reviewed module declares several`() {
        val bom = writeModuleBom("org.eclipse.jetty", "jetty-util", idEntry("EPL-2.0"), idEntry("Apache-2.0"))

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result.getValue(key("org.eclipse.jetty:jetty-util:1.0.0")).licenses)
            .containsExactly(KnownLicense.APACHE_2_0)
    }

    @Test
    fun `throws on dependency with no licenses`() {
        val bom = writeBom(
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

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("No license found")
    }

    @Test
    fun `throws on dependency with only unapproved licenses`() {
        val bom = writeBom(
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

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list")
    }

    @Test
    fun `resolves empty BOM`() {
        val bom = writeBom("""{ "components": [] }""")

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        assertThat(result).isEmpty()
    }

    @Test
    fun `override applies when component has no licenses in BOM`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "javax.annotation",
                  "name": "javax.annotation-api",
                  "version": "1.3.2",
                  "licenses": []
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(
            bom,
            defaultIgnoredPrefixes,
            defaultAllowedArtifacts,
            overriddenLicenses = mapOf("javax.annotation:javax.annotation-api" to "CDDL-1.1"),
        )

        assertThat(result).hasSize(1)
        assertThat(result[key("javax.annotation:javax.annotation-api:1.3.2")]!!.licenses)
            .containsExactly(KnownLicense.CDDL_1_1)
    }

    @Test
    fun `override applies even when component has licenses`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "javax.annotation",
                  "name": "javax.annotation-api",
                  "version": "1.3.2",
                  "licenses": [
                    { "license": { "id": "Apache-2.0" } }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(
            bom,
            defaultIgnoredPrefixes,
            defaultAllowedArtifacts,
            overriddenLicenses = mapOf("javax.annotation:javax.annotation-api" to "CDDL-1.1"),
        )

        assertThat(result).hasSize(1)
        assertThat(result[key("javax.annotation:javax.annotation-api:1.3.2")]!!.licenses)
            .containsExactly(KnownLicense.CDDL_1_1)
    }

    @Test
    fun `override with unknown SPDX ID fails with clear error`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "javax.annotation",
                  "name": "javax.annotation-api",
                  "version": "1.3.2",
                  "licenses": []
                }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                bom,
                defaultIgnoredPrefixes,
                defaultAllowedArtifacts,
                overriddenLicenses = mapOf("javax.annotation:javax.annotation-api" to "UNKNOWN-LICENSE"),
            )
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("Overridden license 'UNKNOWN-LICENSE'")
            .hasMessageContaining("is not a known SPDX license ID")
    }

    @Test
    fun `reports an unknown overridden license together with the other problems`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "overridden-lib",
                  "version": "1.0.0",
                  "licenses": []
                },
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

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                bom,
                defaultIgnoredPrefixes,
                defaultAllowedArtifacts,
                overriddenLicenses = mapOf("com.example:overridden-lib" to "UNKNOWN-LICENSE"),
            )
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("2 license problems found in '${bom.absolutePath}':")
            .hasMessageContaining("Overridden license 'UNKNOWN-LICENSE' for 'com.example:overridden-lib' is not a known SPDX license ID")
            .hasMessageNotContaining("overridden-lib:1.0.0")
            .hasMessageContaining("No license found for 'com.example:no-license-lib:1.0.0'")
    }

    @Test
    fun `built-in license resolves when component has no licenses`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "javax.annotation",
                  "name": "javax.annotation-api",
                  "version": "1.3.2"
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result).hasSize(1)
        assertThat(result[key("javax.annotation:javax.annotation-api:1.3.2")]!!.licenses)
            .containsExactly(KnownLicense.CDDL_1_1)
    }

    @Test
    fun `built-in license resolves when component has empty licenses`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "javax.annotation",
                  "name": "javax.annotation-api",
                  "version": "1.3.2",
                  "licenses": []
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result).hasSize(1)
        assertThat(result[key("javax.annotation:javax.annotation-api:1.3.2")]!!.licenses)
            .containsExactly(KnownLicense.CDDL_1_1)
    }

    @Test
    fun `user override takes precedence over built-in license`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "javax.annotation",
                  "name": "javax.annotation-api",
                  "version": "1.3.2"
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(
            bom,
            defaultIgnoredPrefixes,
            defaultAllowedArtifacts,
            overriddenLicenses = mapOf("javax.annotation:javax.annotation-api" to "Apache-2.0"),
        )

        assertThat(result).hasSize(1)
        assertThat(result[key("javax.annotation:javax.annotation-api:1.3.2")]!!.licenses)
            .containsExactly(KnownLicense.APACHE_2_0)
    }

    @Test
    fun `resolves name-based license matching`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "some-lib",
                  "version": "1.0.0",
                  "licenses": [
                    { "license": { "name": "The Apache Software License, Version 2.0" } }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result).hasSize(1)
        assertThat(result[key("com.example:some-lib:1.0.0")]!!.licenses).containsExactly(KnownLicense.APACHE_2_0)
    }

    // --- own modules and nested components ---

    @ParameterizedTest
    @ValueSource(strings = ["1.0", "1.2", "1.2.1"])
    fun `fails for a BOM declaring a CycloneDX version too old for component properties`(specVersion: String) {
        val bom = writeBom(
            """
            {
              "bomFormat": "CycloneDX",
              "specVersion": "$specVersion",
              "components": [
                { "group": "com.hivemq", "name": "hivemq-brand-new", "version": "1.0.0" }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, OwnModules.PUBLIC_HIVEMQ_MODULES)
        }
            .isInstanceOf(IllegalStateException::class.java)
            // such a BOM cannot carry the marker of incomplete metadata, so the module above may be public or internal
            .hasMessageContaining("The BOM '${bom.absolutePath}'")
            .hasMessageContaining("declares CycloneDX specVersion $specVersion, which has no component properties, so ")
            .hasMessageContaining("cannot be told from an internal one; set the schemaVersion of ")
            .hasMessageContaining("generateDependencyBom, or of the task that writes it, to 1.3 or later")
    }

    @ParameterizedTest
    @ValueSource(strings = ["1.6", "null", "[\"1.6\"]"])
    fun `fails for a BOM whose specVersion is not text`(specVersion: String) {
        val bom = writeBom(
            """
            {
              "bomFormat": "CycloneDX",
              "specVersion": $specVersion,
              "components": [
                { "group": "com.hivemq", "name": "hivemq-brand-new", "version": "1.0.0" }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, OwnModules.PUBLIC_HIVEMQ_MODULES)
        }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("The BOM '${bom.absolutePath}' has a specVersion that is not text, $specVersion:")
    }

    @Test
    fun `fails for a provided own module that declares a license without being listed`() {
        // a new public SDK the broker provides must be listed, not disappear with the provided modules
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.hivemq",
                  "name": "hivemq-brand-new-sdk",
                  "version": "1.0.0",
                  "licenses": [
                    { "license": { "id": "Apache-2.0" } }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                bom,
                defaultIgnoredPrefixes,
                OwnModules.PUBLIC_HIVEMQ_MODULES,
                providedModules = setOf("com.hivemq:hivemq-brand-new-sdk"),
            )
        }
            .isInstanceOf(IllegalStateException::class.java)
            // once, although the filter and the resolver both see the module
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining("Own module 'com.hivemq:hivemq-brand-new-sdk' (ignored group prefix 'com.hivemq')")
    }

    @Test
    fun `fails for a published public HiveMQ module that declares an unapproved license`() {
        // the list says which modules are public, not which license they carry; a published POM is read like any other
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.hivemq",
                  "name": "hivemq-mqtt-client",
                  "version": "1.4.2",
                  "purl": "pkg:maven/com.hivemq/hivemq-mqtt-client@1.4.2?type=jar",
                  "licenses": [ { "license": { "id": "Proprietary-9.9" } } ]
                }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, OwnModules.PUBLIC_HIVEMQ_MODULES)
        }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(
                "License not on the approved list for 'com.hivemq:hivemq-mqtt-client:1.4.2': Proprietary-9.9"
            )
    }

    @Test
    fun `fails for a published public HiveMQ module without a license in the BOM`() {
        // only a project of the build has no POM; a published version without a license is a metadata problem
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.hivemq",
                  "name": "hivemq-mqtt-client",
                  "version": "1.4.2",
                  "purl": "pkg:maven/com.hivemq/hivemq-mqtt-client@1.4.2?type=jar",
                  "properties": [
                    { "name": "cdx:maven:package:metadata-unresolved", "value": "pom-unresolved" }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, OwnModules.PUBLIC_HIVEMQ_MODULES)
        }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("No license found for 'com.hivemq:hivemq-mqtt-client:1.4.2'")
            .hasMessageContaining("(its Maven metadata is incomplete: pom-unresolved)")
    }

    @Test
    fun `fails for a published public HiveMQ module without a license next to the project of the same module`() {
        // the project is what has no POM; the published version next to it is judged on its own
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.hivemq",
                  "name": "hivemq-extension-sdk",
                  "version": "4.57.0-SNAPSHOT",
                  "purl": "pkg:maven/com.hivemq/hivemq-extension-sdk@4.57.0-SNAPSHOT?project_path=%3Asdk"
                },
                {
                  "group": "com.hivemq",
                  "name": "hivemq-extension-sdk",
                  "version": "4.56.0",
                  "purl": "pkg:maven/com.hivemq/hivemq-extension-sdk@4.56.0?type=jar",
                  "properties": [
                    { "name": "cdx:maven:package:metadata-unresolved", "value": "pom-unresolved" }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, OwnModules.PUBLIC_HIVEMQ_MODULES)
        }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining("No license found for 'com.hivemq:hivemq-extension-sdk:4.56.0'")
    }

    @Test
    fun `fails for an unlisted own module naming the license its other version declares`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.hivemq",
                  "name": "hivemq-brand-new",
                  "version": "1.0.0",
                  "properties": [
                    { "name": "cdx:maven:package:metadata-unresolved", "value": "pom-unresolved" }
                  ]
                },
                {
                  "group": "com.hivemq",
                  "name": "hivemq-brand-new",
                  "version": "2.0.0",
                  "licenses": [ { "license": { "id": "Apache-2.0" } } ]
                }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, OwnModules.PUBLIC_HIVEMQ_MODULES)
        }
            .isInstanceOf(IllegalStateException::class.java)
            // whatever the order of the versions, the license is what tells a public module
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining("declares a license but is not in allowedArtifacts")
            .hasMessageNotContaining("Maven metadata")
    }

    @Test
    fun `fails for an unlisted own module that declares a license, with the other problems`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.hivemq",
                  "name": "hivemq-brand-new",
                  "version": "1.0.0",
                  "licenses": [
                    { "license": { "id": "Apache-2.0" } }
                  ]
                },
                {
                  "group": "com.example",
                  "name": "no-license-lib",
                  "version": "1.0.0"
                }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                bom,
                defaultIgnoredPrefixes,
                OwnModules.PUBLIC_HIVEMQ_MODULES,
            )
        }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("2 license problems found in")
            .hasMessageContaining(
                "Own module 'com.hivemq:hivemq-brand-new' (ignored group prefix 'com.hivemq') declares a license but " +
                    "is not in allowedArtifacts"
            )
            .hasMessageContaining("No license found for 'com.example:no-license-lib:1.0.0'")
    }

    @Test
    fun `fails for an unlisted own module with a license and incomplete metadata naming the license`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.hivemq",
                  "name": "hivemq-brand-new",
                  "version": "1.0.0",
                  "licenses": [ { "license": { "id": "Apache-2.0" } } ],
                  "properties": [
                    { "name": "cdx:maven:package:metadata-unresolved", "value": "parent-unresolved" }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, OwnModules.PUBLIC_HIVEMQ_MODULES)
        }
            .isInstanceOf(IllegalStateException::class.java)
            // the license is the stronger sign of a public module, so the message is about it
            .hasMessageContaining("declares a license but is not in allowedArtifacts")
            .hasMessageNotContaining("Maven metadata")
    }

    @Test
    fun `fails for an unlisted own module with incomplete Maven metadata, naming the reason`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.hivemq",
                  "name": "hivemq-brand-new",
                  "version": "1.0.0",
                  "properties": [
                    { "name": "cdx:maven:package:metadata-unresolved", "value": "pom-unresolved" }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, OwnModules.PUBLIC_HIVEMQ_MODULES)
        }
            .isInstanceOf(IllegalStateException::class.java)
            // CycloneDX writes no license when it cannot read the POM, which must not pass as an internal module; the
            // classification is the one problem, the missing license is not reported on top
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining(
                "Own module 'com.hivemq:hivemq-brand-new' (ignored group prefix 'com.hivemq') is not in " +
                    "allowedArtifacts and its Maven metadata is incomplete (pom-unresolved), so it may be a public " +
                    "module: list it there, or fix its POM or the repository it comes from"
            )
    }

    @Test
    fun `fails for an unlisted own module with the classification message even without a version`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.hivemq",
                  "name": "hivemq-brand-new",
                  "licenses": [
                    { "license": { "id": "Apache-2.0" } }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                bom,
                defaultIgnoredPrefixes,
                OwnModules.PUBLIC_HIVEMQ_MODULES,
            )
        }
            .isInstanceOf(IllegalStateException::class.java)
            // the classification is the only problem: the dropped component neither lacks a license nor fails binding
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining("Own module 'com.hivemq:hivemq-brand-new' (ignored group prefix 'com.hivemq')")
    }

    @Test
    fun `fails once for an unlisted own module in two versions`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.hivemq",
                  "name": "hivemq-brand-new",
                  "version": "1.0.0",
                  "licenses": [ { "license": { "id": "Apache-2.0" } } ]
                },
                {
                  "group": "com.hivemq",
                  "name": "hivemq-brand-new",
                  "version": "2.0.0",
                  "licenses": [ { "license": { "id": "Apache-2.0" } } ]
                }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, OwnModules.PUBLIC_HIVEMQ_MODULES)
        }
            .isInstanceOf(IllegalStateException::class.java)
            // the module is the problem, not each of its versions
            .hasMessageContaining("1 license problem found")
    }

    @Test
    fun `leaves a project of the build in an own group out without listing it`() {
        // with a license, so that only being a project of the build keeps the component internal
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.hivemq",
                  "name": "some-internal-project",
                  "version": "1.0.0",
                  "purl": "pkg:maven/com.hivemq/some-internal-project@1.0.0?project_path=%3Asome-internal-project",
                  "licenses": [ { "license": { "id": "Apache-2.0" } } ]
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, emptySet())

        assertThat(result).isEmpty()
    }

    @Test
    fun `leaves an own module without a license out and lists a public one`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.hivemq",
                  "name": "hivemq-internal-sdk",
                  "version": "4.0.0"
                },
                {
                  "group": "com.hivemq",
                  "name": "hivemq-extension-sdk",
                  "version": "4.0.0",
                  "licenses": [
                    { "license": { "id": "Apache-2.0" } }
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

        val result = LicenseResolver.resolveLicenses(
            bom,
            defaultIgnoredPrefixes,
            OwnModules.PUBLIC_HIVEMQ_MODULES,
        )

        assertThat(result)
            .containsOnlyKeys(key("com.google.guava:guava:32.1.3-jre"), key("com.hivemq:hivemq-extension-sdk:4.0.0"))
    }

    // 1.3 and later pass; another major is left to generateSbom, which rejects it
    @ParameterizedTest
    @ValueSource(strings = ["\"1.3\"", "\"1.10\"", "\"1.6.1\"", "\"2.0\""])
    fun `leaves an own module without a license out whatever specVersion the old-version check lets through`(
        specVersion: String,
    ) {
        val bom = writeBom(
            """
            {
              "bomFormat": "CycloneDX",
              "specVersion": $specVersion,
              "components": [
                { "group": "com.hivemq", "name": "hivemq-brand-new", "version": "1.0.0" }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, OwnModules.PUBLIC_HIVEMQ_MODULES)

        // without a license or the marker of incomplete metadata the module counts as internal
        assertThat(result).isEmpty()
    }

    @Test
    fun `leaves out a nested provided component but resolves what is nested in a hidden one`() {
        // a provided component nested in a kept one, and a third-party component nested in an internal one
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "org.example",
                  "name": "lib",
                  "version": "1.0",
                  "licenses": [ { "license": { "id": "MIT" } } ],
                  "components": [
                    {
                      "group": "org.example",
                      "name": "provided",
                      "version": "1.0",
                      "licenses": [ { "license": { "id": "MIT" } } ]
                    }
                  ]
                },
                {
                  "group": "com.hivemq",
                  "name": "hivemq-internal-sdk",
                  "version": "1.0",
                  "components": [
                    {
                      "group": "org.example",
                      "name": "below-internal",
                      "version": "1.0",
                      "licenses": [ { "license": { "id": "MIT" } } ]
                    }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(
            bom,
            defaultIgnoredPrefixes,
            OwnModules.PUBLIC_HIVEMQ_MODULES,
            providedModules = setOf("org.example:provided"),
        )

        // the hidden module ships with what is nested in it, the provided one does not ship at all
        assertThat(result).containsOnlyKeys(key("org.example:below-internal:1.0"), key("org.example:lib:1.0"))
    }

    @Test
    fun `leaves out a project of the build it recognises by its bom-ref alone`() {
        // with a license, so that only being a project of the build keeps the component internal
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.hivemq",
                  "name": "some-internal-project",
                  "version": "1.0.0",
                  "bom-ref": "pkg:maven/com.hivemq/some-internal-project@1.0.0?project_path=%3Asome-internal-project",
                  "licenses": [ { "license": { "id": "Apache-2.0" } } ]
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, emptySet())

        assertThat(result).isEmpty()
    }

    @Test
    fun `leaves out a provided component nested in the top-level component`() {
        val bom = writeBom(
            """
            {
              "metadata": {
                "component": {
                  "group": "com.hivemq", "name": "app", "version": "1.0.0",
                  "components": [
                    {
                      "group": "org.example",
                      "name": "provided",
                      "version": "1.0",
                      "licenses": [ { "license": { "id": "MIT" } } ]
                    }
                  ]
                }
              },
              "components": []
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(
            bom,
            defaultIgnoredPrefixes,
            defaultAllowedArtifacts,
            providedModules = setOf("org.example:provided"),
        )

        assertThat(result).isEmpty()
    }

    @Test
    fun `leaves out an internal component without a version`() {
        // the filter removes it before the typed model, which needs a version, is built
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.hivemq",
                  "name": "hivemq-internal-sdk"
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

        val result = LicenseResolver.resolveLicenses(
            bom,
            defaultIgnoredPrefixes,
            OwnModules.PUBLIC_HIVEMQ_MODULES,
        )

        assertThat(result).containsOnlyKeys(key("org.slf4j:slf4j-api:2.0.9"))
    }

    @Test
    fun `leaves out what is nested in a hidden provided module`() {
        // the hidden module is provided too, so what the BOM nests in it does not ship and is not listed either
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "org.example",
                  "name": "lib",
                  "version": "1.0",
                  "licenses": [ { "license": { "id": "MIT" } } ]
                },
                {
                  "group": "com.hivemq",
                  "name": "hivemq-internal-sdk",
                  "version": "1.0",
                  "components": [
                    {
                      "group": "org.example",
                      "name": "inner",
                      "version": "1.0",
                      "licenses": [ { "license": { "id": "MIT" } } ]
                    }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(
            bom,
            defaultIgnoredPrefixes,
            OwnModules.PUBLIC_HIVEMQ_MODULES,
            providedModules = setOf("com.hivemq:hivemq-internal-sdk"),
        )

        assertThat(result).containsOnlyKeys(key("org.example:lib:1.0"))
    }

    @Test
    fun `leaves out what is nested in a public module that a provided one carries`() {
        // the public SDK is provided by being part of a provided module, so what is nested in it does not ship either
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "org.example",
                  "name": "provided",
                  "version": "1.0",
                  "components": [
                    {
                      "group": "com.hivemq",
                      "name": "hivemq-extension-sdk",
                      "version": "4.0.0",
                      "licenses": [ { "license": { "id": "Apache-2.0" } } ],
                      "components": [
                        {
                          "group": "org.example",
                          "name": "embedded",
                          "version": "1.0"
                        }
                      ]
                    }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(
            bom,
            defaultIgnoredPrefixes,
            OwnModules.PUBLIC_HIVEMQ_MODULES,
            providedModules = setOf("org.example:provided"),
        )

        assertThat(result).containsOnlyKeys(key("com.hivemq:hivemq-extension-sdk:4.0.0"))
    }

    @Test
    fun `lists a public HiveMQ module built by this build under the Apache license although the BOM carries none`() {
        // a project of the build has no POM, so CycloneDX writes no license for it
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.hivemq",
                  "name": "hivemq-extension-sdk",
                  "version": "4.57.0-SNAPSHOT",
                  "purl": "pkg:maven/com.hivemq/hivemq-extension-sdk@4.57.0-SNAPSHOT?project_path=%3Asdk"
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, OwnModules.PUBLIC_HIVEMQ_MODULES)

        assertThat(result.getValue(key("com.hivemq:hivemq-extension-sdk:4.57.0-SNAPSHOT")).licenses)
            .containsExactly(KnownLicense.APACHE_2_0)
    }

    @Test
    fun `recognises a CycloneDX BOM without a top-level components array`() {
        val bom = writeBom(
            """
            {
              "bomFormat": "CycloneDX",
              "specVersion": "1.6",
              "metadata": {
                "component": {
                  "group": "com.hivemq", "name": "app", "version": "1.0.0",
                  "components": [
                    {
                      "group": "org.example",
                      "name": "part",
                      "version": "1.0",
                      "licenses": [ { "license": { "id": "MIT" } } ]
                    }
                  ]
                }
              }
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result).containsOnlyKeys(key("org.example:part:1.0"))
    }

    @Test
    fun `resolves a component nested in another one like a top-level one`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "org.example",
                  "name": "outer",
                  "version": "1.0",
                  "licenses": [ { "license": { "id": "MIT" } } ],
                  "components": [
                    {
                      "group": "org.example",
                      "name": "inner",
                      "version": "1.0",
                      "licenses": [ { "license": { "id": "Apache-2.0" } } ]
                    }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result).containsOnlyKeys(key("org.example:inner:1.0"), key("org.example:outer:1.0"))
    }

    @Test
    fun `resolves a component nested in the top-level component like a top-level one`() {
        val bom = writeBom(
            """
            {
              "metadata": {
                "component": {
                  "group": "com.hivemq", "name": "app", "version": "1.0.0",
                  "components": [
                    {
                      "group": "org.example",
                      "name": "part",
                      "version": "1.0",
                      "licenses": [ { "license": { "id": "MIT" } } ]
                    }
                  ]
                }
              },
              "components": []
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result).containsOnlyKeys(key("org.example:part:1.0"))
    }

    // --- license ids regardless of case ---

    @Test
    fun `matches a single license id regardless of case`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "lower-lib",
                  "version": "1.0.0",
                  "licenses": [
                    { "license": { "id": "mit" } }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:lower-lib:1.0.0")]!!.licenses).containsExactly(KnownLicense.MIT)
    }

    @Test
    fun `accepts an overridden license id regardless of case`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "lower-lib",
                  "version": "1.0.0",
                  "licenses": []
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(
            bom,
            defaultIgnoredPrefixes,
            defaultAllowedArtifacts,
            overriddenLicenses = mapOf("com.example:lower-lib" to "apache-2.0"),
        )

        assertThat(result[key("com.example:lower-lib:1.0.0")]!!.licenses).containsExactly(KnownLicense.APACHE_2_0)
    }

    // --- provided modules ---

    @Test
    fun `does not fail on the license problem of a provided module`() {
        val bom = writeBom(
            """
            {
              "components": [
                { "group": "com.example", "name": "provided-lib", "version": "1.0.0" },
                { "group": "com.google.guava", "name": "guava", "version": "33.4.0-jre",
                  "licenses": [ { "license": { "id": "Apache-2.0" } } ] }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(
            bom,
            defaultIgnoredPrefixes,
            defaultAllowedArtifacts,
            providedModules = setOf("com.example:provided-lib"),
        )

        assertThat(result.keys).containsExactly(key("com.google.guava:guava:33.4.0-jre"))
    }

    @Test
    fun `keeps a provided module that is public`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.hivemq",
                  "name": "hivemq-extension-sdk",
                  "version": "4.0.0",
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

        val result = LicenseResolver.resolveLicenses(
            bom,
            defaultIgnoredPrefixes,
            OwnModules.PUBLIC_HIVEMQ_MODULES,
            providedModules = setOf("com.hivemq:hivemq-extension-sdk", "org.slf4j:slf4j-api"),
        )

        assertThat(result).containsOnlyKeys(key("com.hivemq:hivemq-extension-sdk:4.0.0"))
    }

    @Test
    fun `keeps a public provided module nested in a provided one`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.hivemq",
                  "name": "hivemq-internal-sdk",
                  "version": "4.0.0",
                  "components": [
                    {
                      "group": "com.hivemq",
                      "name": "hivemq-extension-sdk",
                      "version": "4.0.0",
                      "licenses": [ { "license": { "id": "Apache-2.0" } } ]
                    }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(
            bom,
            defaultIgnoredPrefixes,
            OwnModules.PUBLIC_HIVEMQ_MODULES,
            providedModules = setOf("com.hivemq:hivemq-internal-sdk", "com.hivemq:hivemq-extension-sdk"),
        )

        assertThat(result).containsOnlyKeys(key("com.hivemq:hivemq-extension-sdk:4.0.0"))
    }

    @Test
    fun `leaves out a provided component without a version`() {
        val bom = writeBom(
            """
            {
              "components": [
                { "group": "com.example", "name": "provided-lib" },
                { "group": "com.google.guava", "name": "guava", "version": "33.4.0-jre",
                  "licenses": [ { "license": { "id": "Apache-2.0" } } ] }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(
            bom,
            defaultIgnoredPrefixes,
            defaultAllowedArtifacts,
            providedModules = setOf("com.example:provided-lib"),
        )

        assertThat(result.keys).containsExactly(key("com.google.guava:guava:33.4.0-jre"))
    }

    @Test
    fun `leaves out a provided third-party module whatever the public patterns match`() {
        val bom = writeBom(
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
                  "group": "com.hivemq",
                  "name": "hivemq-anything",
                  "version": "1.0.0",
                  "licenses": [
                    { "license": { "id": "Apache-2.0" } }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        // the public exception covers own modules only, so a pattern that matches everything keeps just our own
        val result = LicenseResolver.resolveLicenses(
            bom,
            defaultIgnoredPrefixes,
            setOf("*"),
            providedModules = setOf("org.slf4j:slf4j-api", "com.hivemq:hivemq-anything"),
        )

        assertThat(result).containsOnlyKeys(key("com.hivemq:hivemq-anything:1.0.0"))
    }

    @Test
    fun `leaves out what is nested in a public provided module`() {
        // the host provides the SDK whole, so a library the BOM nests in it does not ship, licensed or not
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.hivemq",
                  "name": "hivemq-extension-sdk",
                  "version": "4.0.0",
                  "licenses": [ { "license": { "id": "Apache-2.0" } } ],
                  "components": [
                    {
                      "group": "org.example",
                      "name": "embedded",
                      "version": "1.0"
                    }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(
            bom,
            defaultIgnoredPrefixes,
            OwnModules.PUBLIC_HIVEMQ_MODULES,
            providedModules = setOf("com.hivemq:hivemq-extension-sdk"),
        )

        assertThat(result).containsOnlyKeys(key("com.hivemq:hivemq-extension-sdk:4.0.0"))
    }

    @Test
    fun `skips a provided module`() {
        val bom = writeBom(
            """
            {
              "components": [
                { "group": "org.slf4j", "name": "slf4j-api", "version": "2.0.16",
                  "licenses": [ { "license": { "id": "MIT" } } ] },
                { "group": "com.google.guava", "name": "guava", "version": "33.4.0-jre",
                  "licenses": [ { "license": { "id": "Apache-2.0" } } ] }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(
            bom,
            defaultIgnoredPrefixes,
            defaultAllowedArtifacts,
            providedModules = setOf("org.slf4j:slf4j-api"),
        )

        assertThat(result.keys).containsExactly(key("com.google.guava:guava:33.4.0-jre"))
    }

    @Test
    fun `skips every version of a provided module`() {
        val bom = writeBom(
            """
            {
              "components": [
                { "group": "org.slf4j", "name": "slf4j-api", "version": "1.7.36",
                  "licenses": [ { "license": { "id": "MIT" } } ] },
                { "group": "org.slf4j", "name": "slf4j-api", "version": "2.0.16",
                  "licenses": [ { "license": { "id": "MIT" } } ] },
                { "group": "com.google.guava", "name": "guava", "version": "33.4.0-jre",
                  "licenses": [ { "license": { "id": "Apache-2.0" } } ] }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(
            bom,
            defaultIgnoredPrefixes,
            defaultAllowedArtifacts,
            providedModules = setOf("org.slf4j:slf4j-api"),
        )

        assertThat(result.keys).containsExactly(key("com.google.guava:guava:33.4.0-jre"))
    }

    @Test
    fun `still fails on the license problem of a module that is not provided`() {
        val bom = writeBom(
            """
            {
              "components": [
                { "group": "com.example", "name": "provided-lib", "version": "1.0.0" },
                { "group": "com.example", "name": "no-license-lib", "version": "1.0.0" }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                bom,
                defaultIgnoredPrefixes,
                defaultAllowedArtifacts,
                providedModules = setOf("com.example:provided-lib"),
            )
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining("No license found for 'com.example:no-license-lib:1.0.0'")
            .hasMessageNotContaining("provided-lib")
    }

    // --- SPDX expressions ---

    @Test
    fun `resolves a component that declares an SPDX expression`() {
        // what cyclonedx-gradle-plugin writes for javax.servlet:javax.servlet-api, whose POM names
        // "CDDL + GPLv2 with classpath exception"
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "dual-lib",
                  "version": "1.0.0",
                  "licenses": [
                    { "expression": "(CDDL-1.0 OR GPL-2.0-with-classpath-exception)" }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result).hasSize(1)
        assertThat(result[key("com.example:dual-lib:1.0.0")]!!.licenses).containsExactly(KnownLicense.CDDL_1_0)
    }

    @Test
    fun `chooses the preferred license from an SPDX expression`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "dual-lib",
                  "version": "1.0.0",
                  "licenses": [
                    { "expression": "EPL-2.0 OR Apache-2.0" }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:dual-lib:1.0.0")]!!.licenses).containsExactly(KnownLicense.APACHE_2_0)
    }

    @Test
    fun `resolves an SPDX conjunction when every license is approved`() {
        val bom = writeExpressionBom("MIT AND ISC")

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:expr-lib:1.0.0")]!!.licenses)
            .containsExactly(KnownLicense.MIT, KnownLicense.ISC)
    }

    @Test
    fun `rejects an SPDX conjunction with an unapproved license`() {
        val bom = writeExpressionBom("MIT AND GPL-3.0-only")

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': MIT AND GPL-3.0-only")
    }

    @Test
    fun `binds AND tighter than OR in an SPDX expression`() {
        val bom = writeExpressionBom("GPL-3.0-only OR MIT AND ISC")

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:expr-lib:1.0.0")]!!.licenses)
            .containsExactly(KnownLicense.MIT, KnownLicense.ISC)
    }

    @Test
    fun `rejects an SPDX conjunction whose grouped alternative is approved but whose other operand is not`() {
        val bom = writeExpressionBom("(GPL-3.0-only OR MIT) AND GPL-2.0-only")

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': (GPL-3.0-only OR MIT) AND GPL-2.0-only")
    }

    @Test
    fun `tolerates spaces inside the parentheses of an SPDX expression`() {
        val bom = writeExpressionBom("( MIT OR Apache-2.0 )")

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:expr-lib:1.0.0")]!!.licenses).containsExactly(KnownLicense.APACHE_2_0)
    }

    @Test
    fun `rejects an SPDX license with an exception`() {
        val bom = writeExpressionBom("GPL-2.0-only WITH Classpath-exception-2.0")

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': GPL-2.0-only WITH Classpath-exception-2.0")
    }

    @Test
    fun `resolves an SPDX disjunction with an unapproved alternative`() {
        val bom = writeExpressionBom("GPL-3.0-only OR MIT")

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:expr-lib:1.0.0")]!!.licenses).containsExactly(KnownLicense.MIT)
    }

    @Test
    fun `rejects an SPDX expression with a stray closing parenthesis`() {
        val bom = writeExpressionBom("MIT OR )")

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': MIT OR )")
    }

    @Test
    fun `rejects an SPDX expression with an operator in place of a license`() {
        val bom = writeExpressionBom("MIT OR AND")

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': MIT OR AND")
    }

    @Test
    fun `rejects an SPDX expression with a missing operand`() {
        val bom = writeExpressionBom("MIT OR")

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': MIT OR")
    }

    @Test
    fun `rejects an SPDX expression with an unclosed parenthesis`() {
        val bom = writeExpressionBom("(MIT OR Apache-2.0")

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': (MIT OR Apache-2.0")
    }

    @Test
    fun `rejects an SPDX expression with tokens after a complete expression`() {
        val bom = writeExpressionBom("MIT Apache-2.0")

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': MIT Apache-2.0")
    }

    @Test
    fun `prefers the SPDX alternative with the fewest obligations`() {
        val bom = writeExpressionBom("(Apache-2.0 AND ISC) OR MIT")

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:expr-lib:1.0.0")]!!.licenses).containsExactly(KnownLicense.MIT)
    }

    @Test
    fun `resolves an SPDX conjunction with a grouped disjunction`() {
        val bom = writeExpressionBom("MIT AND (ISC OR Apache-2.0)")

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:expr-lib:1.0.0")]!!.licenses)
            .containsExactly(KnownLicense.APACHE_2_0, KnownLicense.MIT)
    }

    @Test
    fun `prefers the SPDX alternative with fewer licenses when obligations are equal`() {
        val bom = writeExpressionBom("(Apache-2.0 AND MIT) OR MIT")

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:expr-lib:1.0.0")]!!.licenses).containsExactly(KnownLicense.MIT)
    }

    @Test
    fun `rejects an SPDX expression with a parenthesis in place of an exception`() {
        val bom = writeExpressionBom("Apache-2.0 OR MIT WITH (")

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': Apache-2.0 OR MIT WITH (")
    }

    @Test
    fun `rejects an SPDX expression with a bare WITH`() {
        val bom = writeExpressionBom("MIT WITH")

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': MIT WITH")
    }

    @Test
    fun `treats a license entry and an expression entry of a reviewed module as alternatives`() {
        val gpl = expressionEntry("GPL-2.0-only WITH Classpath-exception-2.0")
        val bom = writeModuleBom("jakarta.annotation", "jakarta.annotation-api", idEntry("EPL-2.0"), gpl)

        val lib = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
            .getValue(key("jakarta.annotation:jakarta.annotation-api:1.0.0"))

        assertThat(lib.licenses).containsExactly(KnownLicense.EPL_2_0)
        assertThat(lib.declaredExpression).isEqualTo("EPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0")
    }

    @Test
    fun `names every entry when neither a license entry nor an expression entry is approved`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "expr-lib",
                  "version": "1.0.0",
                  "licenses": [
                    { "license": { "name": "Some Proprietary License" } },
                    { "expression": "GPL-3.0-only" }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': Some Proprietary License, GPL-3.0-only")
    }

    @Test
    fun `ranks the alternatives of an SPDX expression only once it is complete`() {
        val bom = writeExpressionBom("MIT AND (Apache-2.0 OR MIT)")

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:expr-lib:1.0.0")]!!.licenses).containsExactly(KnownLicense.MIT)
    }

    @Test
    fun `ranks the alternatives of an SPDX expression with a shared operand once it is complete`() {
        val bom = writeExpressionBom("ISC AND (MIT OR ISC)")

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:expr-lib:1.0.0")]!!.licenses).containsExactly(KnownLicense.ISC)
    }

    @Test
    fun `rejects an SPDX expression with an id outside the SPDX character set`() {
        val bom = writeExpressionBom("MIT OR ???")

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': MIT OR ???")
    }

    @Test
    fun `rejects an SPDX expression with a slash in place of an operator`() {
        val bom = writeExpressionBom("MIT OR MIT/ISC")

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': MIT OR MIT/ISC")
    }

    @Test
    fun `keeps only the alternatives of an SPDX expression that no smaller alternative covers`() {
        val bom = writeExpressionBom("(Apache-2.0 OR MIT) AND (Apache-2.0 OR ISC) AND (Apache-2.0 OR BSD-3-Clause)")

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:expr-lib:1.0.0")]!!.licenses).containsExactly(KnownLicense.APACHE_2_0)
    }

    @Test
    fun `resolves an SPDX license reference as unknown rather than malformed`() {
        val bom = writeExpressionBom("MIT OR DocumentRef-spdx:LicenseRef-custom")

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:expr-lib:1.0.0")]!!.licenses).containsExactly(KnownLicense.MIT)
    }

    @Test
    fun `resolves an SPDX id with a plus suffix as unknown rather than malformed`() {
        val bom = writeExpressionBom("MIT OR GPL-2.0+")

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:expr-lib:1.0.0")]!!.licenses).containsExactly(KnownLicense.MIT)
    }

    @Test
    fun `rejects an SPDX expression with a lone plus as an id`() {
        val bom = writeExpressionBom("MIT OR +")

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': MIT OR +")
    }

    @Test
    fun `rejects an SPDX expression with a doubled plus suffix`() {
        val bom = writeExpressionBom("MIT OR GPL-2.0-only++")

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': MIT OR GPL-2.0-only++")
    }

    @Test
    fun `rejects an SPDX expression with a colon as an exception id`() {
        val bom = writeExpressionBom("MIT OR MIT WITH :")

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': MIT OR MIT WITH :")
    }

    @Test
    fun `rejects an SPDX expression with more distinct alternatives than it evaluates`() {
        val expression = tooManyAlternatives()
        val bom = writeExpressionBom(expression)

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': $expression")
    }

    @Test
    fun `matches SPDX ids in an expression regardless of case`() {
        val bom = writeExpressionBom("mit AND isc")

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:expr-lib:1.0.0")]!!.licenses)
            .containsExactly(KnownLicense.MIT, KnownLicense.ISC)
    }

    @Test
    fun `ranks SPDX alternatives regardless of the case of their ids`() {
        val bom = writeExpressionBom("MIT OR apache-2.0")

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:expr-lib:1.0.0")]!!.licenses).containsExactly(KnownLicense.APACHE_2_0)
    }

    @Test
    fun `rejects an SPDX license reference without a name`() {
        val bom = writeExpressionBom("MIT OR LicenseRef-")

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': MIT OR LicenseRef-")
    }

    @Test
    fun `rejects an SPDX license reference with a plus suffix`() {
        val bom = writeExpressionBom("MIT OR LicenseRef-custom+")

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': MIT OR LicenseRef-custom+")
    }

    @Test
    fun `gives up on an SPDX expression that would expand beyond its budget before pruning it`() {
        // ten pairs of distinct approved licenses, conjoined with themselves: a million candidates that prune back to
        // the same thousand alternatives
        val ids = LicenseResolver.SPDX_ID_MAP.keys.filter { ' ' !in it }.take(20)
        val group = ids.chunked(2).joinToString(" AND ") { (a, b) -> "($a OR $b)" }
        val expression = "($group) AND ($group)"
        val bom = writeExpressionBom(expression)

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': $expression")
    }

    @Test
    fun `resolves an SPDX expression nested in a few parentheses`() {
        val bom = writeExpressionBom("(((MIT)))")

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:expr-lib:1.0.0")]!!.licenses).containsExactly(KnownLicense.MIT)
    }

    @Test
    fun `rejects an SPDX expression nested deeper than it evaluates`() {
        // deep enough to overflow the stack if every parenthesis were parsed by recursion
        val expression = "(".repeat(10_000) + "MIT" + ")".repeat(10_000)
        val bom = writeExpressionBom(expression)

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(
                "License not on the approved list for 'com.example:expr-lib:1.0.0': $expression (SPDX expression too complex to evaluate)"
            )
    }

    @Test
    fun `says when an SPDX expression is malformed`() {
        val bom = writeExpressionBom("MIT OR )")

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:expr-lib:1.0.0': MIT OR ) (malformed SPDX expression)")
    }

    @Test
    fun `says when an SPDX expression is too complex to evaluate`() {
        val expression = tooManyAlternatives()
        val bom = writeExpressionBom(expression)

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(": $expression (SPDX expression too complex to evaluate)")
    }

    @Test
    fun `resolves an SPDX disjunction that repeats one license beyond the candidate budget`() {
        val bom = writeExpressionBom(List(20_000) { "MIT" }.joinToString(" OR "))

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:expr-lib:1.0.0")]!!.licenses).containsExactly(KnownLicense.MIT)
    }

    @Test
    fun `resolves an SPDX conjunction that repeats one license beyond the candidate budget`() {
        val bom = writeExpressionBom(List(20_000) { "(MIT)" }.joinToString(" AND "))

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:expr-lib:1.0.0")]!!.licenses).containsExactly(KnownLicense.MIT)
    }

    @Test
    @Timeout(10)
    fun `resolves an SPDX conjunction that repeats an operand its alternatives contain in bounded time`() {
        // ten pairs without MIT give 1024 alternatives; every further "AND MIT" must not rescan them all
        val ids = LicenseResolver.SPDX_ID_MAP.keys.filter { ' ' !in it && it != "MIT" }.take(20)
        val pairs = ids.chunked(2).joinToString(" AND ") { (a, b) -> "($a OR $b)" }
        val bom = writeExpressionBom("MIT AND $pairs AND " + List(1_000) { "MIT" }.joinToString(" AND "))

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:expr-lib:1.0.0")]!!.licenses).hasSize(11).contains(KnownLicense.MIT)
    }

    @Test
    @Timeout(10)
    fun `resolves an SPDX expression nested in many parentheses in bounded time`() {
        val ids = LicenseResolver.SPDX_ID_MAP.keys.filter { ' ' !in it }.take(20)
        val pairs = ids.chunked(2).joinToString(" AND ") { (a, b) -> "($a OR $b)" }
        val bom = writeExpressionBom("(".repeat(30) + pairs + ")".repeat(30))

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result[key("com.example:expr-lib:1.0.0")]!!.licenses).hasSize(10)
    }

    @Test
    fun `reports the SPDX expression when none of its licenses is approved`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "copyleft-lib",
                  "version": "1.0.0",
                  "licenses": [
                    { "expression": "(GPL-2.0-only OR GPL-3.0-only)" }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:copyleft-lib:1.0.0': (GPL-2.0-only OR GPL-3.0-only)")
    }

    // --- declared expressions ---

    @Test
    fun `declares a conjunction as an expression`() {
        val lib = libWith(expressionEntry("MIT AND ISC"))

        assertThat(lib.licenses).containsExactly(KnownLicense.MIT, KnownLicense.ISC)
        assertThat(lib.declaredExpression).isEqualTo("MIT AND ISC")
    }

    @Test
    fun `declares an expression entry in canonical form`() {
        val lib = libWith(expressionEntry("(CDDL-1.0 OR GPL-2.0-with-classpath-exception)"))

        assertThat(lib.licenses).containsExactly(KnownLicense.CDDL_1_0)
        assertThat(lib.declaredExpression).isEqualTo("CDDL-1.0 OR GPL-2.0-only WITH Classpath-exception-2.0")
    }

    @Test
    fun `declares no expression for a built-in license`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "javax.servlet",
                  "name": "javax.servlet-api",
                  "version": "4.0.1",
                  "licenses": [ { "expression": "(CDDL-1.0 OR GPL-2.0-with-classpath-exception)" } ]
                }
              ]
            }
            """.trimIndent()
        )

        val lib = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
            .getValue(key("javax.servlet:javax.servlet-api:4.0.1"))

        assertThat(lib.licenses).containsExactly(KnownLicense.CDDL_1_1)
        assertThat(lib.declaredExpression).isNull()
    }

    @Test
    fun `declares no expression for a project module without a license`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.hivemq",
                  "name": "hivemq-extension-sdk",
                  "version": "4.57.0-SNAPSHOT",
                  "purl": "pkg:maven/com.hivemq/hivemq-extension-sdk@4.57.0-SNAPSHOT?project_path=%3Asdk"
                }
              ]
            }
            """.trimIndent()
        )

        val sdk = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, OwnModules.PUBLIC_HIVEMQ_MODULES)
            .getValue(key("com.hivemq:hivemq-extension-sdk:4.57.0-SNAPSHOT"))

        assertThat(sdk.licenses).containsExactly(KnownLicense.APACHE_2_0)
        assertThat(sdk.declaredExpression).isNull()
    }

    @Test
    fun `declares no expression for a single license`() {
        val lib = libWith(idEntry("Apache-2.0"))

        assertThat(lib.licenses).containsExactly(KnownLicense.APACHE_2_0)
        assertThat(lib.declaredExpression).isNull()
    }

    @Test
    fun `declares no expression for an override`() {
        val bom = writeEntriesBom(idEntry("EPL-2.0"), idEntry("GPL-2.0-with-classpath-exception"))

        val lib = LicenseResolver.resolveLicenses(
            bom, defaultIgnoredPrefixes, defaultAllowedArtifacts,
            overriddenLicenses = mapOf("com.example:lib" to "MIT"),
        ).getValue(key("com.example:lib:1.0.0"))

        assertThat(lib.licenses).containsExactly(KnownLicense.MIT)
        assertThat(lib.declaredExpression).isNull()
    }

    @Test
    fun `declares no expression when two entries name the same license`() {
        val lib = libWith(idEntry("MIT"), idEntry("mit"))

        assertThat(lib.licenses).containsExactly(KnownLicense.MIT)
        assertThat(lib.declaredExpression).isNull()
    }

    @Test
    fun `declares the alternatives of a reviewed module's license entries as one expression`() {
        // the two license elements of the POM of jakarta.annotation-api, as CycloneDX writes them
        val gpl = idEntry("GPL-2.0-with-classpath-exception")
        val bom = writeModuleBom("jakarta.annotation", "jakarta.annotation-api", idEntry("EPL-2.0"), gpl)

        val lib = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
            .getValue(key("jakarta.annotation:jakarta.annotation-api:1.0.0"))

        assertThat(lib.licenses).containsExactly(KnownLicense.EPL_2_0)
        assertThat(lib.declaredExpression).isEqualTo("EPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0")
    }

    // --- built-in expressions ---

    @Test
    fun `applies an override before the built-in expression of a module`() {
        val bom = writeModuleBom(
            "net.logstash.logback", "logstash-logback-encoder", idEntry("Apache-2.0"), idEntry("MIT"),
        )

        val result = LicenseResolver.resolveLicenses(
            bom,
            defaultIgnoredPrefixes,
            defaultAllowedArtifacts,
            overriddenLicenses = mapOf("net.logstash.logback:logstash-logback-encoder" to "MIT"),
        )

        val lib = result.getValue(key("net.logstash.logback:logstash-logback-encoder:1.0.0"))
        assertThat(lib.licenses).containsExactly(KnownLicense.MIT)
        assertThat(lib.declaredExpression).isNull()
    }

    @Test
    fun `fails like any module without a license when one with a built-in expression declares none`() {
        val bom = writeModuleBom("net.logstash.logback", "logstash-logback-encoder")

        assertThatThrownBy { LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("No license found for 'net.logstash.logback:logstash-logback-encoder:1.0.0'")
            .hasMessageNotContaining("built-in expression")
    }

    @Test
    fun `fails when a module with a built-in expression declares an expression with a license without an SPDX id`() {
        val choice = expressionEntry("Public Domain OR MIT")
        val bom = writeModuleBom("net.logstash.logback", "logstash-logback-encoder", choice)

        assertThatThrownBy { LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("are 'Public Domain OR MIT', but the plugin's built-in expression 'Apache-2.0 AND")
    }

    @Test
    fun `fails when a module with a built-in expression declares the same licenses combined otherwise`() {
        val choice = expressionEntry("Apache-2.0 OR MIT")
        val bom = writeModuleBom("net.logstash.logback", "logstash-logback-encoder", choice)

        assertThatThrownBy { LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(
                "Declared licenses of 'net.logstash.logback:logstash-logback-encoder:1.0.0' are 'Apache-2.0 OR MIT', " +
                    "but the plugin's built-in expression 'Apache-2.0 AND MIT' was written for"
            )
    }

    @Test
    fun `fails when the declared licenses of a module with a built-in expression differ from the recorded ones`() {
        val bom = writeModuleBom(
            "net.logstash.logback", "logstash-logback-encoder", idEntry("Apache-2.0"), idEntry("BSD-3-Clause"),
        )

        assertThatThrownBy { LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(
                "Declared licenses of 'net.logstash.logback:logstash-logback-encoder:1.0.0' are 'Apache-2.0', " +
                    "'BSD-3-Clause', but the plugin's built-in expression 'Apache-2.0 AND MIT' was written for the " +
                    "list 'Apache-2.0', 'MIT' or a list that declares it: check the POM's <comments>, then add the " +
                    "list to the plugin's built-in expressions, or name the license in overriddenLicenses until a " +
                    "release has it"
            )
    }

    @Test
    fun `fails when the declared licenses of a module with several built-in expressions declare none of them`() {
        val bom = writeModuleBom("net.java.dev.jna", "jna", idEntry("EPL-2.0"), idEntry("Apache-2.0"))

        assertThatThrownBy { LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(
                "Declared licenses of 'net.java.dev.jna:jna:1.0.0' are 'EPL-2.0', 'Apache-2.0', but the plugin's " +
                    "built-in expressions 'LGPL-2.1-only OR Apache-2.0' or 'LGPL-2.1-or-later OR Apache-2.0' were " +
                    "written for a list that declares one of them: " +
                    "check the POM's <comments>, then add the list to the plugin's built-in expressions, or name " +
                    "the license in overriddenLicenses until a release has it"
            )
    }

    @Test
    fun `fails when the declared licenses of a reviewed choice differ from its built-in expression`() {
        val bom = writeModuleBom("org.eclipse.jetty", "jetty-util", idEntry("EPL-2.0"), idEntry("MIT"))

        assertThatThrownBy { LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(
                "Declared licenses of 'org.eclipse.jetty:jetty-util:1.0.0' are 'EPL-2.0', 'MIT', but the plugin's " +
                    "built-in expression 'EPL-2.0 OR Apache-2.0' was written for a list that declares it: " +
                    "check the POM's <comments>, then add the list to the plugin's built-in expressions, or name " +
                    "the license in overriddenLicenses until a release has it"
            )
    }

    @Test
    fun `ignores an entry that is neither a license nor an expression in a list with a built-in expression`() {
        val bom = writeModuleBom(
            "net.logstash.logback", "logstash-logback-encoder", idEntry("Apache-2.0"), idEntry("MIT"), "{ }",
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        val lib = result.getValue(key("net.logstash.logback:logstash-logback-encoder:1.0.0"))
        assertThat(lib.declaredExpression).isEqualTo("Apache-2.0 AND MIT")
    }

    @Test
    fun `resolves a module whose built-in expression adds the licenses of code its jar bundles`() {
        val gpl = nameEntry("The GNU General Public License (GPL), Version 2, With Classpath Exception")
        val bom = writeModuleBom(
            "org.glassfish.jersey.core", "jersey-common",
            idEntry("EPL-2.0"), gpl, nameEntry("Apache License, 2.0"), nameEntry("Public Domain"),
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        // Jersey's own choice, and the bundled code under Apache-2.0 and CC0-1.0 that applies whichever is chosen
        val lib = result.getValue(key("org.glassfish.jersey.core:jersey-common:1.0.0"))
        assertThat(lib.licenses)
            .containsExactlyInAnyOrder(KnownLicense.EPL_2_0, KnownLicense.APACHE_2_0, KnownLicense.CC0_1_0)
        assertThat(lib.declaredExpression)
            .isEqualTo("(EPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0) AND Apache-2.0 AND CC0-1.0")
    }

    @Test
    fun `resolves a module whose built-in expression narrows the list it inherits to what its jar holds`() {
        val project = listOf(
            "EPL-2.0", "GPL-2.0-with-classpath-exception", "BSD-3-Clause", "BSD-2-Clause", "Apache License, 2.0",
            "Public Domain", "Modified BSD", "jQuery license", "MIT", "W3C license",
        ).map { if (' ' in it) nameEntry(it) else idEntry(it) }
        val bom = writeModuleBom("org.glassfish.jersey.core", "jersey-client", *project.toTypedArray())

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        val lib = result.getValue(key("org.glassfish.jersey.core:jersey-client:1.0.0"))
        assertThat(lib.licenses).containsExactly(KnownLicense.EPL_2_0)
        assertThat(lib.declaredExpression).isEqualTo("EPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0")
    }

    @Test
    fun `resolves a module whose declared expression says what its built-in expression says`() {
        // the GPL entry as an SPDX expression, the list joined into one
        val gpl = "EPL-2.0 OR (GPL-2.0-only WITH Classpath-exception-2.0)"
        val bom = writeModuleBom("org.jboss.resteasy", "resteasy-tracing-api", expressionEntry(gpl))

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        val lib = result.getValue(key("org.jboss.resteasy:resteasy-tracing-api:1.0.0"))
        assertThat(lib.licenses).containsExactly(KnownLicense.EPL_2_0)
        assertThat(lib.declaredExpression).isEqualTo("EPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0")
    }

    @Test
    fun `resolves a module whose declared ids say what its built-in expression says`() {
        // the GPL entry as an SPDX id, in either order
        val bom = writeModuleBom("org.rocksdb", "rocksdbjni", idEntry("GPL-2.0-only"), idEntry("Apache-2.0"))

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        val lib = result.getValue(key("org.rocksdb:rocksdbjni:1.0.0"))
        assertThat(lib.licenses).containsExactly(KnownLicense.APACHE_2_0)
        assertThat(lib.declaredExpression).isEqualTo("Apache-2.0 OR GPL-2.0-only")
    }

    @Test
    fun `resolves a module whose list declares one of several built-in expressions`() {
        // the list of an older JNA version, before its LGPL entry became "or later"
        val bom = writeModuleBom("net.java.dev.jna", "jna", idEntry("LGPL-2.1-only"), idEntry("Apache-2.0"))

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        val lib = result.getValue(key("net.java.dev.jna:jna:1.0.0"))
        assertThat(lib.licenses).containsExactly(KnownLicense.APACHE_2_0)
        assertThat(lib.declaredExpression).isEqualTo("LGPL-2.1-only OR Apache-2.0")
    }

    @Test
    fun `resolves a module with a built-in expression as if its POM declared it`() {
        val bom = writeModuleBom(
            "net.logstash.logback", "logstash-logback-encoder", idEntry("Apache-2.0"), idEntry("MIT"),
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        // the POM says in a comment that the MIT entry covers copied code, so both apply and the report lists both
        val lib = result.getValue(key("net.logstash.logback:logstash-logback-encoder:1.0.0"))
        assertThat(lib.licenses).containsExactly(KnownLicense.APACHE_2_0, KnownLicense.MIT)
        assertThat(lib.declaredExpression).isEqualTo("Apache-2.0 AND MIT")
    }

    @Test
    fun `resolves a module with a built-in expression over a license given by name`() {
        val gpl = nameEntry("GNU General Public License, version 2")
        val bom = writeModuleBom("org.rocksdb", "rocksdbjni", idEntry("Apache-2.0"), gpl)

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        // the name has no SPDX form of its own; the expression names it, and the approved alternative is elected
        val lib = result.getValue(key("org.rocksdb:rocksdbjni:1.0.0"))
        assertThat(lib.licenses).containsExactly(KnownLicense.APACHE_2_0)
        assertThat(lib.declaredExpression).isEqualTo("Apache-2.0 OR GPL-2.0-only")
    }

    @Test
    fun `resolves a module with a built-in expression over a license without an SPDX id`() {
        val bom = writeModuleBom(
            "com.unboundid", "unboundid-ldapsdk",
            idEntry("Apache-2.0"),
            nameEntry("GNU General Public License version 2 (GPLv2)"),
            nameEntry("GNU Lesser General Public License version 2.1 (LGPLv2.1)"),
            nameEntry("UnboundID LDAP SDK Free Use License"),
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        val lib = result.getValue(key("com.unboundid:unboundid-ldapsdk:1.0.0"))
        assertThat(lib.licenses).containsExactly(KnownLicense.APACHE_2_0)
        assertThat(lib.declaredExpression)
            .isEqualTo("Apache-2.0 OR GPL-2.0-only OR LGPL-2.1-only OR LicenseRef-scancode-ldap-sdk-free-use")
    }

    @Test
    fun `resolves a module with a built-in expression that declares a single license as that license`() {
        // the table speaks for lists of several licenses only
        val bom = writeModuleBom("net.logstash.logback", "logstash-logback-encoder", idEntry("Apache-2.0"))

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        val lib = result.getValue(key("net.logstash.logback:logstash-logback-encoder:1.0.0"))
        assertThat(lib.licenses).containsExactly(KnownLicense.APACHE_2_0)
        assertThat(lib.declaredExpression).isNull()
    }

    @Test
    fun `resolves a module with a built-in expression whatever the case of its recorded entries`() {
        val bom = writeModuleBom(
            "net.logstash.logback", "logstash-logback-encoder", idEntry("apache-2.0"), idEntry("mit"),
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result.getValue(key("net.logstash.logback:logstash-logback-encoder:1.0.0")).declaredExpression)
            .isEqualTo("Apache-2.0 AND MIT")
    }

    @Test
    fun `resolves a module with a built-in expression whatever the order and URLs of its entries`() {
        val gpl = """{ "license": { "name": "GNU General Public License, version 2", "url": "https://gnu.org/gpl" } }"""
        val apache = """{ "license": { "id": "Apache-2.0", "url": "https://opensource.org/license/apache-2-0" } }"""
        val bom = writeModuleBom("org.rocksdb", "rocksdbjni", gpl, apache)

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        // neither OR nor AND depends on the order, and a URL CycloneDX writes differs between its versions
        assertThat(result.getValue(key("org.rocksdb:rocksdbjni:1.0.0")).declaredExpression)
            .isEqualTo("Apache-2.0 OR GPL-2.0-only")
    }

    // --- license lists without a built-in expression ---

    @Test
    fun `counts a license entry and an expression entry as several licenses`() {
        assertThatThrownBy { libWith(idEntry("EPL-2.0"), expressionEntry("MIT AND ISC")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("Declared licenses of 'com.example:lib:1.0.0' are 'EPL-2.0', 'MIT AND ISC', a list")
    }

    @Test
    fun `counts a license given only by name as a license of its own`() {
        assertThatThrownBy { libWith(idEntry("MIT"), nameEntry("GNU Lesser General Public License v2.1 only")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("has no built-in expression for")
    }

    @Test
    fun `counts an entry with only a URL as a license of its own`() {
        val url = """{ "license": { "url": "https://www.apache.org/licenses/LICENSE-2.0" } }"""

        assertThatThrownBy { libWith(idEntry("MIT"), url) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("has no built-in expression for")
    }

    @Test
    fun `counts an entry without an SPDX form next to an approved license as a license of its own`() {
        val entries = listOf(expressionEntry("MIT OR )"), expressionEntry(tooManyAlternatives()), idEntry("Apache 2.0"))
        for (entry in entries) {
            assertThatThrownBy { libWith(idEntry("MIT"), entry) }
                .describedAs(entry)
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("has no built-in expression for")
        }
    }

    @Test
    fun `counts an expression entry that names a license without an SPDX id as a license of its own`() {
        // the expression elects MIT, but it is not MIT alone
        assertThatThrownBy { libWith(idEntry("MIT"), expressionEntry("Public Domain OR MIT")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("are 'MIT', 'Public Domain OR MIT', a list the plugin reads as a choice")
    }

    @Test
    fun `counts an id and a name the plugin's patterns map to it as one license`() {
        // the patterns read "v2.1 only" as or-later, so the name adds no license of its own
        val lib = libWith(idEntry("LGPL-2.1-or-later"), nameEntry("GNU Lesser General Public License v2.1 only"))

        assertThat(lib.licenses).containsExactly(KnownLicense.LGPL_2_1_OR_LATER)
    }

    @Test
    fun `counts one license given by id and by a name the plugin recognises once`() {
        val lib = libWith(idEntry("Apache-2.0"), nameEntry("The Apache Software License, Version 2.0"))

        assertThat(lib.licenses).containsExactly(KnownLicense.APACHE_2_0)
        assertThat(lib.declaredExpression).isNull()
    }

    @Test
    fun `fails a module that declares several licenses without a built-in expression`() {
        assertThatThrownBy { libWith(idEntry("EPL-2.0"), idEntry("Apache-2.0")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(
                "Declared licenses of 'com.example:lib:1.0.0' are 'EPL-2.0', 'Apache-2.0', a list the plugin reads " +
                    "as a choice but has no built-in expression for: " +
                    "check the POM's <comments>, then add the list to the plugin's built-in expressions, or name " +
                    "the license in overriddenLicenses until a release has it"
            )
    }

    @Test
    fun `ignores an entry that names no license when counting licenses`() {
        val nothing = listOf("{ }", """{ "license": { } }""", """{ "license": { "name": " " } }""", expressionEntry(""))
        val lib = libWith(idEntry("MIT"), *nothing.toTypedArray())

        assertThat(lib.licenses).containsExactly(KnownLicense.MIT)
    }

    @Test
    fun `reports a list without an approved license as not approved rather than as a choice to review`() {
        assertThatThrownBy { libWith(nameEntry("Some Proprietary License"), expressionEntry("GPL-3.0-only")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:lib:1.0.0'")
            .hasMessageNotContaining("built-in expression")
    }

    @Test
    fun `resolves a single expression that offers a choice without a built-in expression`() {
        // the expression is declared as it stands, so the plugin claims no choice of its own
        val lib = libWith(expressionEntry("EPL-2.0 OR Apache-2.0"))

        assertThat(lib.licenses).containsExactly(KnownLicense.APACHE_2_0)
        assertThat(lib.declaredExpression).isEqualTo("EPL-2.0 OR Apache-2.0")
    }

    // --- licenses an enriched BOM concludes already ---

    @Test
    fun `approves a component by its declared license, leaving out a concluded one`() {
        val lib = libWith(taggedIdEntry("MIT", "declared"), taggedIdEntry("GPL-3.0-only", "concluded"))

        // counted, the concluded entry would make a list of two licenses that needs a review
        assertThat(lib.licenses).containsExactly(KnownLicense.MIT)
        assertThat(lib.declaredExpression).isNull()
    }

    @Test
    fun `fails on a component the BOM only concludes, saying so`() {
        val concluded = "EPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0"
        // as generateSbom writes a component concluded as one expression, without its declared entries
        val bom = writeEntriesBom("""{ "expression": "$concluded", "acknowledgement": "concluded" }""")

        assertThatThrownBy { LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(
                "No license found for 'com.example:lib:1.0.0' (the BOM only concludes '$concluded', which the " +
                    "license tasks do not read as declared)"
            )
    }

    @Test
    fun `fails on a component whose only approved license is a concluded one`() {
        val bom = writeEntriesBom(taggedIdEntry("GPL-3.0-only", "declared"), taggedIdEntry("MIT", "concluded"))

        assertThatThrownBy { LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:lib:1.0.0': GPL-3.0-only")
    }

    @Test
    fun `leaves out a concluded expression like a concluded license object`() {
        val concluded = """{ "expression": "Apache-2.0 OR GPL-3.0-only", "acknowledgement": "concluded" }"""

        val lib = libWith(idEntry("MIT"), concluded)

        assertThat(lib.licenses).containsExactly(KnownLicense.MIT)
        assertThat(lib.declaredExpression).isNull()
    }

    @Test
    fun `reads a license object without a tag of its own as declared, whatever its entry says`() {
        val lib = libWith("""{ "license": { "id": "MIT" }, "acknowledgement": "concluded" }""")

        // a license object carries its tag inside, as BomFilter.isConcluded reads it for the SBOM
        assertThat(lib.licenses).containsExactly(KnownLicense.MIT)
    }

    @Test
    fun `reads an entry tagged declared like an untagged one, also for a built-in expression`() {
        val bom = writeModuleBom(
            "org.locationtech.jts", "jts-core", taggedIdEntry("EPL-2.0", "declared"), idEntry("BSD-3-Clause"),
        )

        // the BOM the plugin's own task writes tags nothing, so an entry with a tag of declared counts the same
        val lib = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
            .getValue(key("org.locationtech.jts:jts-core:1.0.0"))

        assertThat(lib.licenses).containsExactly(KnownLicense.BSD_3_CLAUSE)
        assertThat(lib.declaredExpression).isEqualTo("EPL-2.0 OR BSD-3-Clause")
    }

    // --- license decisions ---

    @Test
    fun `accepts a declared license that a decision names by the id SPDX replaces it with`() {
        val bom = writeEntriesBom(idEntry("GPL-3.0"))

        val lib = resolveDeciding(bom, decidingLib("GPL-3.0-only")).getValue(key("com.example:lib:1.0.0"))

        assertThat(lib.licenses).containsExactly(DecidedLicense("GPL-3.0-only", null))
        assertThat(lib.declaredExpression).isNull()
    }

    @Test
    fun `accepts a declared license that a decision names in another letter case, in that of the SPDX license list`() {
        val bom = writeEntriesBom(idEntry("gpl-3.0-ONLY"))

        val lib = resolveDeciding(bom, decidingLib("Gpl-3.0-Only")).getValue(key("com.example:lib:1.0.0"))

        // the SBOM writes the id, and the CycloneDX schema takes SPDX ids in their own letter case only
        assertThat(lib.licenses).containsExactly(DecidedLicense("GPL-3.0-only", null))
    }

    @Test
    fun `accepts a license reference for a module that declares no license`() {
        val bom = writeEntriesBom()

        val lib = resolveDeciding(bom, decidingLib("LicenseRef-example")).getValue(key("com.example:lib:1.0.0"))

        assertThat(lib.licenses).containsExactly(DecidedLicense("LicenseRef-example", null))
    }

    @Test
    fun `accepts a license reference for terms of our own whatever the module declares`() {
        val bom = writeEntriesBom(idEntry("GPL-3.0"))
        val url = "https://example.com/terms"

        val lib = resolveDeciding(bom, decidingLib("LicenseRef-example-commercial-1.0", url))
            .getValue(key("com.example:lib:1.0.0"))

        assertThat(lib.licenses)
            .containsExactly(DecidedLicense("LicenseRef-example-commercial-1.0", url))
        assertThat(lib.declaredExpression).isNull()
    }

    @Test
    fun `accepts a license that a declared expression repeats, as it satisfies every operand`() {
        val bom = writeEntriesBom(expressionEntry("MIT AND MIT"))

        val lib = resolveDeciding(bom, decidingLib("MIT")).getValue(key("com.example:lib:1.0.0"))

        assertThat(lib.licenses).containsExactly(DecidedLicense("MIT", null))
    }

    @Test
    fun `accepts a license that one alternative of a declared expression names, whatever the others join with AND`() {
        val bom = writeEntriesBom(expressionEntry("(MIT AND BSD-3-Clause) OR GPL-3.0-only"))

        val lib = resolveDeciding(bom, decidingLib("GPL-3.0-only")).getValue(key("com.example:lib:1.0.0"))

        assertThat(lib.licenses).containsExactly(DecidedLicense("GPL-3.0-only", null))
    }

    @Test
    fun `accepts a license that satisfies a declared conjunction on its own`() {
        val bom = writeEntriesBom(expressionEntry("MIT AND (Apache-2.0 OR MIT)"))

        // MIT is one of the ways the expression allows, as the approval reads it too
        val lib = resolveDeciding(bom, decidingLib("MIT")).getValue(key("com.example:lib:1.0.0"))

        assertThat(lib.licenses).containsExactly(DecidedLicense("MIT", null))
    }

    @Test
    fun `applies a decision before a built-in expression, naming one of its alternatives`() {
        val bom = writeModuleBom("org.locationtech.jts", "jts-core", idEntry("EPL-2.0"), idEntry("BSD-3-Clause"))
        val decision = LicenseDecision("BSD-3-Clause", "reviewed for this module")

        val lib = resolveDeciding(bom, "org.locationtech.jts:jts-core" to decision)
            .getValue(key("org.locationtech.jts:jts-core:1.0.0"))

        assertThat(lib.licenses).containsExactly(DecidedLicense("BSD-3-Clause", null))
        assertThat(lib.declaredExpression).isNull()
    }

    @Test
    fun `applies a decision before a built-in license`() {
        val bom = writeModuleBom("javax.annotation", "javax.annotation-api", idEntry("CDDL-1.0"))
        val decision = LicenseDecision("CDDL-1.0", "reviewed for this module")

        val lib = resolveDeciding(bom, "javax.annotation:javax.annotation-api" to decision)
            .getValue(key("javax.annotation:javax.annotation-api:1.0.0"))

        assertThat(lib.licenses).containsExactly(DecidedLicense("CDDL-1.0", null))
    }

    @Test
    fun `applies a decision before a declared expression, naming one of its licenses`() {
        val bom = writeEntriesBom(expressionEntry("MIT OR GPL-3.0-only"))

        val lib = resolveDeciding(bom, decidingLib("GPL-3.0-only")).getValue(key("com.example:lib:1.0.0"))

        assertThat(lib.licenses).containsExactly(DecidedLicense("GPL-3.0-only", null))
        assertThat(lib.declaredExpression).isNull()
    }

    @Test
    fun `applies a license reference decision to a list of several licenses that has no built-in expression`() {
        val bom = writeEntriesBom(idEntry("MIT"), idEntry("GPL-3.0"))

        // terms of our own replace the whole list, whatever it means
        val lib = resolveDeciding(bom, decidingLib("LicenseRef-example")).getValue(key("com.example:lib:1.0.0"))

        assertThat(lib.licenses).containsExactly(DecidedLicense("LicenseRef-example", null))
    }

    @Test
    fun `fails for a blank license in a decision`() {
        val bom = writeEntriesBom(idEntry("GPL-3.0"))

        assertThatThrownBy { resolveDeciding(bom, decidingLib(" ")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining("License decision for 'com.example:lib' names no license")
    }

    @Test
    fun `fails for a blank reason in a decision`() {
        val bom = writeEntriesBom(idEntry("GPL-3.0"))
        val decision = LicenseDecision("LicenseRef-example", " ")

        assertThatThrownBy { resolveDeciding(bom, "com.example:lib" to decision) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining(
                "License decision for 'com.example:lib' gives no reason: a decision says why the module may be used " +
                    "under its license"
            )
    }

    @Test
    fun `fails for a decision and an override of the same module, resolving it no further`() {
        val bom = writeEntriesBom(idEntry("GPL-3.0"))

        assertThatThrownBy {
            resolveDeciding(bom, decidingLib("GPL-3.0-only"), overrides = mapOf("com.example:lib" to "MIT"))
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining(
                "'com.example:lib' has both a license decision and an overridden license: settle it with one of the two"
            )
    }

    @Test
    fun `fails for a decision keyed by the group and name of a scoped npm package, also when lenient`() {
        val decision = LicenseDecision("LicenseRef-example", "reviewed for this package")

        // the CycloneDX group and name of @dnd-kit/core; no Maven group starts with @
        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                writeBom(NpmBomFixture.json()), setOf("@hivemq/"), emptySet(),
                licenseDecisions = mapOf("@dnd-kit:core" to decision),
                reportEveryUnusedDecision = false,
            )
        }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License decision for '@dnd-kit:core'")
            .hasMessageContaining("'@dnd-kit/core'")
    }

    @Test
    fun `fails for a decision keyed with a dot in place of the colon, unless lenient in a build with bundled BOMs`() {
        val bom = writeEntriesBom(idEntry("MIT"))
        val decision = LicenseDecision("LicenseRef-example", "reviewed for this module")
        val unused = "License decision for 'com.example.lib' matches no dependency whose license is checked ("

        // read as a package name, which a lenient task skips in a BOM without npm packages if bundled BOMs may hold it
        assertThatThrownBy { resolveDeciding(bom, "com.example.lib" to decision) }.hasMessageContaining(unused)
        assertThatThrownBy { resolveDeciding(bom, "com.example.lib" to decision, lenient = true) }
            .hasMessageContaining(unused)
        assertThat(resolveDeciding(bom, "com.example.lib" to decision, lenient = true, bundledBomsDeclared = true).keys)
            .containsExactly(key("com.example:lib:1.0.0"))
    }

    @Test
    fun `fails for a decision keyed with a version, naming the form of a module id`() {
        val bom = writeEntriesBom(idEntry("GPL-3.0"))
        val decision = LicenseDecision("LicenseRef-example", "reviewed for this module")

        assertThatThrownBy { resolveDeciding(bom, "com.example:lib:1.0.0" to decision) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(
                "License decision for 'com.example:lib:1.0.0' matches no dependency whose license is checked (a " +
                    "module id is group:name, or the package name of an npm package, without a version)"
            )
    }

    @Test
    fun `fails for a decision naming a license that a declared expression joins to another with AND`() {
        val bom = writeEntriesBom(expressionEntry("MIT AND GPL-3.0-only"))

        // both licenses apply, so accepting one of them alone would drop the other from the reports and the SBOM
        assertThatThrownBy { resolveDeciding(bom, decidingLib("GPL-3.0-only")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(
                "License decision for 'com.example:lib:1.0.0' names 'GPL-3.0-only', which is not one of the ways its " +
                    "declared licenses 'MIT AND GPL-3.0-only' allow it to be used"
            )
    }

    @Test
    fun `fails for a decision naming a license that a declared expression offers only together with another`() {
        val bom = writeEntriesBom(expressionEntry("(MIT OR GPL-3.0-only) AND BSD-3-Clause"))

        // BSD-3-Clause applies whichever alternative is used, so GPL-3.0-only alone would drop it
        assertThatThrownBy { resolveDeciding(bom, decidingLib("GPL-3.0-only")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("names 'GPL-3.0-only', which is not one of the ways its declared licenses")
    }

    @Test
    fun `fails for a decision naming a license that an enriched BOM only concludes`() {
        val bom = writeEntriesBom(taggedIdEntry("GPL-3.0-only", "declared"), taggedIdEntry("MIT", "concluded"))

        // what an earlier run or another tool concluded is no license the module declares
        assertThatThrownBy { resolveDeciding(bom, decidingLib("MIT")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(
                "License decision for 'com.example:lib:1.0.0' names 'MIT', which is not one of the ways its " +
                    "declared licenses 'GPL-3.0-only' allow it to be used"
            )
    }

    @Test
    fun `fails for a decision naming a license that one version of the module does not declare`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example", "name": "lib", "version": "1.0.0",
                  "licenses": [ { "license": { "id": "GPL-3.0" } } ]
                },
                {
                  "group": "com.example", "name": "lib", "version": "2.0.0",
                  "licenses": [ { "license": { "id": "MIT" } } ]
                }
              ]
            }
            """.trimIndent()
        )

        // a decision covers every version, so each has to declare the license it names
        assertThatThrownBy { resolveDeciding(bom, decidingLib("GPL-3.0-only")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining("License decision for 'com.example:lib:2.0.0' names 'GPL-3.0-only'")
    }

    @Test
    fun `fails for a decision naming a license that the built-in expression of the module joins to another with AND`() {
        val bom = writeModuleBom(
            "net.logstash.logback", "logstash-logback-encoder", idEntry("Apache-2.0"), idEntry("MIT"),
        )
        val decision = LicenseDecision("MIT", "reviewed for this module")

        // the built-in expression counts as declared, and says that both licenses apply
        assertThatThrownBy { resolveDeciding(bom, "net.logstash.logback:logstash-logback-encoder" to decision) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining(
                "License decision for 'net.logstash.logback:logstash-logback-encoder:1.0.0' names 'MIT', which is " +
                    "not one of the ways its declared licenses 'Apache-2.0', 'MIT', read as the plugin's built-in " +
                    "expression 'Apache-2.0 AND MIT', allow it to be used"
            )
    }

    @Test
    fun `fails for a decision naming a license that the module declares only with an exception`() {
        val bom = writeEntriesBom(expressionEntry("GPL-2.0-only WITH Classpath-exception-2.0"))

        assertThatThrownBy { resolveDeciding(bom, decidingLib("GPL-2.0-only")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("names 'GPL-2.0-only', which is not one of the ways its declared licenses")
    }

    @Test
    fun `fails for a decision naming a license that the module does not declare`() {
        val bom = writeEntriesBom(idEntry("MIT"))

        // otherwise the setting could invent a license, and an id nobody declares is checked against nothing
        assertThatThrownBy { resolveDeciding(bom, decidingLib("GPL-3.0-only")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(
                "License decision for 'com.example:lib:1.0.0' names 'GPL-3.0-only', which is not one of the ways its " +
                    "declared licenses 'MIT' allow it to be used: a decision accepts a license the module may be " +
                    "used under on its own, or names terms of our own as a LicenseRef-"
            )
    }

    @ParameterizedTest
    @ValueSource(strings = ["UNLICENSED", "Proprietary", "Some-License-1.0"])
    fun `fails for a decision naming an id that is not on the SPDX license list`(license: String) {
        val bom = writeEntriesBom(idEntry(license))

        // the reports would link a page that does not exist, and the CycloneDX schema takes no such license id
        assertThatThrownBy { resolveDeciding(bom, decidingLib(license)) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining(
                "License decision for 'com.example:lib' names '$license', which is not an SPDX license id: name " +
                    "terms of our own as a LicenseRef-"
            )
    }

    @Test
    fun `fails for a decision naming an SPDX id for a module that declares no license`() {
        val bom = writeEntriesBom()

        assertThatThrownBy { resolveDeciding(bom, decidingLib("MPL-2.0")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining(
                "License decision for 'com.example:lib:1.0.0' names 'MPL-2.0', but the module declares no license: " +
                    "name an approved license in overriddenLicenses instead, or terms of our own as a LicenseRef-"
            )
    }

    @Test
    fun `fails for a decision naming an SPDX license exception, also one the BOM gives as a license id`() {
        val bom = writeEntriesBom(idEntry("Classpath-exception-2.0"))

        // the ids CycloneDX takes as a license id include the exception ids, which name no license
        assertThatThrownBy { resolveDeciding(bom, decidingLib("Classpath-exception-2.0")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining(
                "License decision for 'com.example:lib' names 'Classpath-exception-2.0', which is an SPDX license " +
                    "exception, not a license: a decision names a license, or terms of our own as a LicenseRef-"
            )
    }

    @Test
    fun `fails for a decision of a module nested in one the host provides, saying so`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example", "name": "host-lib", "version": "1.0.0",
                  "licenses": [ { "license": { "id": "MIT" } } ],
                  "components": [
                    {
                      "group": "com.example", "name": "inner", "version": "1.0.0",
                      "licenses": [ { "license": { "id": "GPL-3.0" } } ]
                    }
                  ]
                }
              ]
            }
            """.trimIndent()
        )
        val decision = LicenseDecision("GPL-3.0-only", "reviewed for this module")

        assertThatThrownBy {
            resolveDeciding(bom, "com.example:inner" to decision, provided = setOf("com.example:host-lib"))
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(
                "License decision for 'com.example:inner' matches no dependency whose license is checked, as the " +
                    "host provides it (hivemqProvided): remove it"
            )
    }

    @Test
    fun `fails for a decision of a module that is not in the BOM`() {
        val bom = writeEntriesBom(idEntry("MIT"))
        val decision = LicenseDecision("LicenseRef-example", "reviewed for this module")

        assertThatThrownBy { resolveDeciding(bom, "com.example:gone" to decision) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining(
                "License decision for 'com.example:gone' matches no dependency whose license is checked (a module id " +
                    "is group:name, or the package name of an npm package, without a version): remove it, or correct " +
                    "the id"
            )
    }

    @Test
    fun `fails for a decision of a module the host provides, saying so`() {
        val bom = writeEntriesBom(idEntry("GPL-3.0"))

        assertThatThrownBy {
            resolveDeciding(bom, decidingLib("GPL-3.0-only"), provided = setOf("com.example:lib"))
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining(
                "License decision for 'com.example:lib' matches no dependency whose license is checked, as the host " +
                    "provides it (hivemqProvided): remove it"
            )
    }

    @Test
    fun `fails for a decision of an internal own module, saying so`() {
        val bom = writeModuleBom("com.hivemq", "internal-lib")
        val decision = LicenseDecision("LicenseRef-example", "reviewed for this module")

        assertThatThrownBy { resolveDeciding(bom, "com.hivemq:internal-lib" to decision) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining(
                "License decision for 'com.hivemq:internal-lib' matches no dependency whose license is checked, as " +
                    "it is an internal own module: remove it"
            )
    }

    @Test
    fun `fails for a decision of an own module that is neither listed nor internal, saying so also when provided`() {
        val bom = writeModuleBom("com.hivemq", "new-lib", idEntry("GPL-3.0"))
        val decision = LicenseDecision("LicenseRef-example", "reviewed for this module")

        // the failure names the module as unlisted, so the decision says the same, whether the host provides it or not
        for (provided in listOf(emptySet(), setOf("com.hivemq:new-lib"))) {
            assertThatThrownBy { resolveDeciding(bom, "com.hivemq:new-lib" to decision, provided = provided) }
                .describedAs("provided: $provided")
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("2 license problems found")
                .hasMessageContaining("Own module 'com.hivemq:new-lib'")
                .hasMessageContaining(
                    "License decision for 'com.hivemq:new-lib' matches no dependency whose license is checked, as it " +
                        "is an own module that is neither listed nor internal: list it in allowedArtifacts if it is " +
                        "public, otherwise remove the decision"
                )
        }
    }

    @Test
    fun `fails for a decision on one license of a list of several that has no built-in expression`() {
        val bom = writeEntriesBom(idEntry("MIT"), idEntry("GPL-3.0"))

        // the list may mean that both apply, as its POM's comments can say, so one of them alone could drop the other
        assertThatThrownBy { resolveDeciding(bom, decidingLib("GPL-3.0-only")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining(
                "License decision for 'com.example:lib:1.0.0' names 'GPL-3.0-only' for its declared licenses 'MIT', " +
                    "'GPL-3.0', a list of several licenses the plugin has not reviewed: add the list to the plugin's " +
                    "built-in expressions, or name terms of our own as a LicenseRef-"
            )
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "MIT OR GPL-3.0-only", "GPL-2.0-only WITH Classpath-exception-2.0", "GPL-2.0-with-classpath-exception",
            "Apache-2.0+", "GPL-2.0+", "LicenseRef-", "LicenseRef-a_b", "licenseref-example",
            "DocumentRef-x:LicenseRef-y",
            "Public Domain", "(MIT)",
        ]
    )
    fun `fails for a decision that does not name one license`(license: String) {
        val bom = writeEntriesBom(idEntry("GPL-2.0-with-classpath-exception"), idEntry("MIT"))

        assertThatThrownBy { resolveDeciding(bom, decidingLib(license)) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining(
                "License decision for 'com.example:lib' names '$license', which is not one license: a decision " +
                    "names an SPDX license id, without an exception or a '+', or LicenseRef- followed by letters, " +
                    "digits, '.' and '-'"
            )
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "", "not a url", "example.com/terms", "https:no-host", "ftp://example.com/terms",
            "https://example.com/\"terms\"", "https://example.com/<terms>",
        ]
    )
    fun `fails for a decision whose URL is not an absolute http or https URL`(url: String) {
        val bom = writeEntriesBom(idEntry("GPL-3.0"))

        // the reports link it and the SBOM writes it, so it has to lead somewhere
        assertThatThrownBy { resolveDeciding(bom, decidingLib("LicenseRef-example", url)) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining(
                "License decision for 'com.example:lib' gives '$url' as its URL, which is not an absolute http or " +
                    "https URL"
            )
    }

    @Test
    fun `fails for an unused decision of a Java module in a BOM of npm packages alone, unless lenient`() {
        val bom = writeBom(NpmBomFixture.json())
        val decisions = mapOf("org.example:lib" to LicenseDecision("LicenseRef-example", "reviewed"))
        val resolve = { strict: Boolean ->
            LicenseResolver.resolveLicenses(
                bom, setOf("@hivemq/"), emptySet(), licenseDecisions = decisions, reportEveryUnusedDecision = strict,
            )
        }

        assertThatThrownBy { resolve(true) }.hasMessageContaining(
            "License decision for 'org.example:lib' matches no dependency whose license is checked ("
        )
        assertThat(resolve(false).keys).contains(key("tslib:2.8.1"))
    }

    @Test
    fun `fails for an unused decision of a Java module when lenient and a component is no npm package`() {
        val bom = writeEntriesBom(idEntry("MIT"))
        val decision = LicenseDecision("LicenseRef-example", "reviewed for this module")

        assertThatThrownBy { resolveDeciding(bom, "com.example:gone" to decision, lenient = true) }
            .hasMessageContaining(
                "License decision for 'com.example:gone' matches no dependency whose license is checked ("
            )
    }

    @Test
    fun `fails for an unused decision of a Java module when lenient and the BOM has only a top-level component`() {
        val bom = writeBom(
            """{ "bomFormat": "CycloneDX", "specVersion": "1.6", "metadata": { "component": { "name": "app" } } }"""
        )
        val decision = LicenseDecision("LicenseRef-example", "reviewed for this module")

        assertThatThrownBy { resolveDeciding(bom, "com.example:gone" to decision, lenient = true) }
            .hasMessageContaining(
                "License decision for 'com.example:gone' matches no dependency whose license is checked ("
            )
    }

    @Test
    fun `reports every decision problem together with the other license problems`() {
        val bom = writeBom(
            """
            {
              "components": [
                { "group": "com.example", "name": "lib", "version": "1.0.0" },
                { "group": "com.example", "name": "no-license-lib", "version": "1.0.0" }
              ]
            }
            """.trimIndent()
        )
        val blank = LicenseDecision("", "")

        assertThatThrownBy { resolveDeciding(bom, "com.example:lib" to blank, "com.example:gone" to blank) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("6 license problems found")
            .hasMessageContaining("License decision for 'com.example:lib' names no license")
            .hasMessageContaining("License decision for 'com.example:lib' gives no reason")
            .hasMessageContaining("License decision for 'com.example:gone' names no license")
            .hasMessageContaining("License decision for 'com.example:gone' gives no reason")
            .hasMessageContaining("License decision for 'com.example:gone' matches no dependency")
            .hasMessageContaining("No license found for 'com.example:no-license-lib:1.0.0'")
            .hasMessageNotContaining("No license found for 'com.example:lib:1.0.0'")
    }

    // --- failure reporting ---

    @Test
    fun `reports every offending component in one failure`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "no-license-lib",
                  "version": "1.0.0",
                  "licenses": []
                },
                {
                  "group": "com.example",
                  "name": "proprietary-lib",
                  "version": "2.0.0",
                  "licenses": [
                    { "license": { "name": "Some Proprietary License" } }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("No license found for 'com.example:no-license-lib:1.0.0'")
            .hasMessageContaining("License not on the approved list for 'com.example:proprietary-lib:2.0.0': Some Proprietary License")
    }

    @Test
    fun `names the BOM file in the failure`() {
        val bom = writeBom(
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

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(bom.absolutePath)
    }

    @Test
    fun `names unresolved metadata recorded in the BOM`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "unreadable-lib",
                  "version": "1.0.0",
                  "licenses": [],
                  "properties": [
                    { "name": "cdx:maven:package:metadata-unresolved", "value": "pom-unparseable" }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("No license found for 'com.example:unreadable-lib:1.0.0' (its Maven metadata is incomplete: pom-unparseable)")
    }

    @Test
    fun `names unresolved metadata on a component whose licenses are not approved`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "partial-lib",
                  "version": "1.0.0",
                  "licenses": [
                    { "license": { "name": "Some Proprietary License" } }
                  ],
                  "properties": [
                    { "name": "cdx:maven:package:metadata-unresolved", "value": "parent-unresolved" }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'com.example:partial-lib:1.0.0' (its Maven metadata is incomplete: parent-unresolved): Some Proprietary License")
    }

    @Test
    fun `resolves a component with an approved license despite unresolved metadata`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "partial-lib",
                  "version": "1.0.0",
                  "licenses": [
                    { "license": { "id": "Apache-2.0" } }
                  ],
                  "properties": [
                    { "name": "cdx:maven:package:metadata-unresolved", "value": "model-incomplete" }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result).hasSize(1)
        assertThat(result[key("com.example:partial-lib:1.0.0")]!!.licenses).containsExactly(KnownLicense.APACHE_2_0)
    }

    @Test
    fun `lists one problem per line under a header that counts them`() {
        val bom = writeBom(
            """
            {
              "components": [
                {
                  "group": "com.example",
                  "name": "no-license-lib",
                  "version": "1.0.0",
                  "licenses": []
                },
                {
                  "group": "com.example",
                  "name": "proprietary-lib",
                  "version": "2.0.0",
                  "licenses": [
                    { "license": { "name": "Some Proprietary License" } }
                  ]
                }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessage(
                "2 license problems found in '${bom.absolutePath}':\n" +
                        "  No license found for 'com.example:no-license-lib:1.0.0'\n" +
                        "  License not on the approved list for 'com.example:proprietary-lib:2.0.0': Some Proprietary License"
            )
    }

    @Test
    fun `names the origin of the BOM when given`() {
        val bom = writeBom(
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

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                bom,
                defaultIgnoredPrefixes,
                defaultAllowedArtifacts,
                dependencyLicenseOrigin = { "restored from the build cache" },
            )
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found in '${bom.absolutePath}' (restored from the build cache):")
    }

    @Test
    fun `does not ask for the origin of a frontend's BOM or of pnpm's license list when every license resolves`() {
        val licenseList = """{ "MIT": [ { "name": "react", "versions": ["18.2.0"], "license": "MIT" } ] }"""

        for (content in listOf(NpmBomFixture.json(), licenseList)) {
            val result = LicenseResolver.resolveLicenses(
                writeBom(content), setOf("@hivemq/"), emptySet(),
                dependencyLicenseOrigin = { error("the origin must not be asked for when nothing fails") },
            )

            assertThat(result).isNotEmpty()
        }
    }

    @Test
    fun `does not ask for the origin of the BOM when every license resolves`() {
        // finding out the origin may wait for a build event, so it must only happen when the message is needed
        val bom = writeBom(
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

        val result = LicenseResolver.resolveLicenses(
            bom,
            defaultIgnoredPrefixes,
            defaultAllowedArtifacts,
            dependencyLicenseOrigin = { error("the origin must not be asked for when nothing fails") },
        )

        assertThat(result).hasSize(1)
    }

    @Test
    fun `counts a single problem in the singular`() {
        val bom = writeBom(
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

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found in '")
    }

    // --- pnpm reports (neither "bomFormat" nor "components") ---

    @Test
    fun `resolves pnpm licenses when the report has no components`() {
        val report = writeBom(
            """
            {
              "MIT": [
                { "name": "react", "versions": ["18.2.0"], "license": "MIT" }
              ],
              "ISC": [
                { "name": "lru-cache", "versions": ["10.2.0"], "license": "ISC" }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(report, emptySet(), emptySet())

        assertThat(result).hasSize(2)
        assertThat(result[key("react:18.2.0")]!!.coordinates.version).isEqualTo("18.2.0")
        assertThat(result[key("react:18.2.0")]!!.licenses.single().id).isEqualTo("MIT")
        assertThat(result[key("lru-cache:10.2.0")]!!.licenses.single().id).isEqualTo("ISC")
    }

    @Test
    fun `pnpm applies a decision on the license a package declares`() {
        val report = writeBom(
            """
            {
              "GPL-3.0": [
                { "name": "gpl-pkg", "versions": ["1.0.0"], "license": "GPL-3.0" }
              ],
              "Proprietary": [
                { "name": "closed-pkg", "versions": ["2.0.0"], "license": "Proprietary" }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(
            report, emptySet(), emptySet(),
            licenseDecisions = mapOf(
                "gpl-pkg" to LicenseDecision("GPL-3.0-only", "reviewed for this package"),
                "closed-pkg" to LicenseDecision("LicenseRef-closed", "bought", "https://example.com/terms"),
            ),
        )

        assertThat(result.getValue(key("gpl-pkg:1.0.0")).licenses)
            .containsExactly(DecidedLicense("GPL-3.0-only", null))
        assertThat(result.getValue(key("closed-pkg:2.0.0")).licenses)
            .containsExactly(DecidedLicense("LicenseRef-closed", "https://example.com/terms"))
    }

    @Test
    fun `pnpm applies a decision to every version of a package`() {
        val report = writeBom(
            """
            {
              "GPL-3.0": [
                { "name": "gpl-pkg", "versions": ["1.0.0", "2.0.0"], "license": "GPL-3.0" }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(
            report, emptySet(), emptySet(),
            licenseDecisions = mapOf("gpl-pkg" to LicenseDecision("GPL-3.0-only", "reviewed for this package")),
        )

        assertThat(result.keys).containsExactly(key("gpl-pkg:1.0.0"), key("gpl-pkg:2.0.0"))
        assertThat(result.values.map { it.licenses.single() }).containsOnly(DecidedLicense("GPL-3.0-only", null))
    }

    @ParameterizedTest
    @ValueSource(strings = ["UNLICENSED", "Proprietary"])
    fun `pnpm fails for a decision naming a license field that is not an SPDX id, declared or not`(license: String) {
        val report = writeBom(
            """
            {
              "$license": [
                { "name": "closed-pkg", "versions": ["1.0.0"], "license": "$license" }
              ]
            }
            """.trimIndent()
        )

        // the field is free text, which a decision may only take up as terms of our own
        for (packageName in listOf("closed-pkg", "other-pkg")) {
            assertThatThrownBy {
                LicenseResolver.resolveLicenses(
                    report, emptySet(), emptySet(),
                    licenseDecisions = mapOf(packageName to LicenseDecision(license, "reviewed for this package")),
                )
            }.describedAs(packageName).isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining(
                    "License decision for '$packageName' names '$license', which is not an SPDX license id"
                )
        }
    }

    @Test
    fun `pnpm fails for a decision naming an SPDX id for a package that declares no license`() {
        val report = writeBom(
            """
            {
              "Unknown": [
                { "name": "mystery-pkg", "versions": ["2.0.0"], "license": "Unknown" }
              ]
            }
            """.trimIndent()
        )

        // pnpm writes Unknown when a package declares nothing, so there is no license to accept
        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                report, emptySet(), emptySet(),
                licenseDecisions = mapOf("mystery-pkg" to LicenseDecision("MIT", "reviewed for this package")),
            )
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining(
                "License decision for 'mystery-pkg:2.0.0' names 'MIT', but the module declares no license"
            )
    }

    @Test
    fun `pnpm fails for a decision naming an SPDX license exception that a package gives as its license`() {
        val report = writeBom(
            """
            {
              "Classpath-exception-2.0": [
                { "name": "odd-pkg", "versions": ["1.0.0"], "license": "Classpath-exception-2.0" }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                report, emptySet(), emptySet(),
                licenseDecisions = mapOf(
                    "odd-pkg" to LicenseDecision("Classpath-exception-2.0", "reviewed for this package"),
                ),
            )
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License decision for 'odd-pkg' names 'Classpath-exception-2.0', which is an SPDX")
    }

    @Test
    fun `pnpm fails for a decision of a package that is not in the report`() {
        val report = writeBom(
            """
            {
              "MIT": [
                { "name": "react", "versions": ["18.2.0"], "license": "MIT" }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                report, emptySet(), emptySet(),
                licenseDecisions = mapOf("gone-pkg" to LicenseDecision("LicenseRef-x", "reviewed for this package")),
            )
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(
                "License decision for 'gone-pkg' matches no dependency whose license is checked (a package goes by " +
                    "its name, without a version)"
            )
    }

    @Test
    fun `pnpm fails for a decision of an internal own package, saying so`() {
        val report = writeBom(
            """
            {
              "MIT": [
                { "name": "@hivemq/ui-library", "versions": ["1.0.0"], "license": "MIT" }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                report, setOf("@hivemq/"), emptySet(),
                licenseDecisions = mapOf("@hivemq/ui-library" to LicenseDecision("MIT", "reviewed for this package")),
            )
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found")
            .hasMessageContaining(
                "License decision for '@hivemq/ui-library' matches no dependency whose license is checked, as it is " +
                    "an internal own module: remove it"
            )
    }

    @Test
    fun `pnpm fails for an unused decision of a Java module unless lenient, and of a package also when lenient`() {
        val report = writeBom("""{ "MIT": [ { "name": "react", "versions": ["18.2.0"], "license": "MIT" } ] }""")
        val resolve = { moduleId: String, strict: Boolean ->
            LicenseResolver.resolveLicenses(
                report, emptySet(), emptySet(),
                licenseDecisions = mapOf(moduleId to LicenseDecision("LicenseRef-example", "reviewed")),
                reportEveryUnusedDecision = strict, buildDeclaresBundledBoms = true,
            )
        }
        val unused = { moduleId: String -> "License decision for '$moduleId' matches no dependency whose license is" }

        // the list holds npm packages alone, like a BOM of a frontend
        assertThatThrownBy { resolve("org.example:lib", true) }.hasMessageContaining(unused("org.example:lib"))
        assertThat(resolve("org.example:lib", false).keys).containsExactly(key("react:18.2.0"))
        assertThatThrownBy { resolve("gone-pkg", false) }.hasMessageContaining(unused("gone-pkg"))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "", "null", "[]", """{ "spdxVersion": "SPDX-2.3", "packages": [ { "name": "react" } ] }""",
            """{ "MIT": [ { "versions": ["18.2.0"], "license": "MIT" } ] }""",
            """{ "MIT": [ { "name": "react", "license": "MIT" } ] }""",
            """{ "MIT": [ { "name": "react", "versions": [], "license": "MIT" } ] }""",
            """{ "MIT": [ { "name": "react", "versions": "18.2.0", "license": "MIT" } ] }""",
            """{ "MIT": [ { "name": "react", "versions": [18], "license": "MIT" } ] }""",
        ]
    )
    fun `pnpm fails on input that is neither its license list nor a CycloneDX BOM, naming the file`(content: String) {
        val file = writeBom(content)
        val notices = mutableListOf<String>()

        assertThatThrownBy { LicenseResolver.resolveLicenses(file, emptySet(), emptySet(), notice = notices::add) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("'${file.absolutePath}' is neither a CycloneDX BOM nor pnpm's license list")
        assertThat(notices).isEmpty()
    }

    @Test
    fun `pnpm leaves the packages of an own scope out, license or not`() {
        // internal frontend packages declare licenses, so a license is no sign of a public package here
        val report = writeBom(
            """
            {
              "MIT": [
                { "name": "react", "versions": ["18.2.0"], "license": "MIT" },
                { "name": "@example/internal-widget", "versions": ["1.0.0"], "license": "MIT" }
              ],
              "Unknown": [
                { "name": "@example/internal-theme", "versions": ["1.0.0"], "license": "Unknown" }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(report, setOf("@example/"), emptySet())

        assertThat(result).containsOnlyKeys(key("react:18.2.0"))
    }

    @Test
    fun `pnpm lists a scoped package allowedArtifacts names`() {
        val report = writeBom(
            """
            {
              "MIT": [
                { "name": "@example/public-widget", "versions": ["1.0.0"], "license": "MIT" }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(report, setOf("@example/"), setOf("@example/public-widget"))

        assertThat(result).containsOnlyKeys(key("@example/public-widget:1.0.0"))
    }

    @Test
    fun `pnpm lists every version of a package`() {
        val report = writeBom(
            """
            {
              "MIT": [
                { "name": "react-is", "versions": ["16.13.1", "18.3.1"], "license": "MIT" }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(report, emptySet(), emptySet())

        assertThat(result.keys).containsExactly(key("react-is:16.13.1"), key("react-is:18.3.1"))
        assertThat(result.values.map { it.licenses.single().id }).containsExactly("MIT", "MIT")
    }

    @Test
    fun `pnpm resolves compound SPDX expression`() {
        val report = writeBom(
            """
            {
              "bucket": [
                { "name": "some-pkg", "versions": ["1.0.0"], "license": "Apache-2.0 AND MIT" }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(report, emptySet(), emptySet())

        assertThat(result).hasSize(1)
        assertThat(result[key("some-pkg:1.0.0")]!!.licenses).containsExactly(KnownLicense.APACHE_2_0, KnownLicense.MIT)
    }

    @Test
    fun `pnpm rejects a compound SPDX expression with an unapproved license`() {
        val report = writeBom(
            """
            {
              "bucket": [
                { "name": "some-pkg", "versions": ["1.0.0"], "license": "MIT AND GPL-3.0-only" }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(report, emptySet(), emptySet())
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'some-pkg:1.0.0': MIT AND GPL-3.0-only")
    }

    @Test
    fun `pnpm resolves a license id that contains a space`() {
        val report = writeBom(
            """
            {
              "Public Domain": [
                { "name": "free-pkg", "versions": ["1.0.0"], "license": "Public Domain" }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(report, emptySet(), emptySet())

        assertThat(result[key("free-pkg:1.0.0")]!!.licenses).containsExactly(KnownLicense.PUBLIC_DOMAIN)
    }

    @Test
    fun `pnpm resolves a license id that contains a space inside a compound expression`() {
        val report = writeBom(
            """
            {
              "bucket": [
                { "name": "free-pkg", "versions": ["1.0.0"], "license": "Public Domain OR GPL-3.0-only" },
                { "name": "other-pkg", "versions": ["1.0.0"], "license": "MIT AND Public Domain" }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(report, emptySet(), emptySet())

        assertThat(result[key("free-pkg:1.0.0")]!!.licenses).containsExactly(KnownLicense.PUBLIC_DOMAIN)
        assertThat(result[key("other-pkg:1.0.0")]!!.licenses)
            .containsExactly(KnownLicense.MIT, KnownLicense.PUBLIC_DOMAIN)
    }

    @Test
    fun `pnpm rejects a license id that contains a space when an operator is glued to it`() {
        val report = writeBom(
            """
            {
              "bucket": [
                { "name": "glued-pkg", "versions": ["1.0.0"], "license": "MIT AND Public DomainOR GPL-3.0-only" }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(report, emptySet(), emptySet())
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'glued-pkg:1.0.0': MIT AND Public DomainOR GPL-3.0-only")
    }

    @Test
    fun `pnpm says when a license expression is malformed`() {
        val report = writeBom(
            """
            {
              "bucket": [
                { "name": "odd-pkg", "versions": ["1.0.0"], "license": "MIT OR )" }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(report, emptySet(), emptySet())
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'odd-pkg:1.0.0': MIT OR ) (malformed SPDX expression)")
    }

    @Test
    fun `pnpm reports an unknown overridden license and resolves the package no further`() {
        val report = writeBom(
            """
            {
              "MIT": [
                { "name": "odd-pkg", "versions": ["1.0.0"], "license": "MIT" }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                report,
                emptySet(),
                emptySet(),
                overriddenLicenses = mapOf("odd-pkg" to "NOT-A-LICENSE"),
            )
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("1 license problem found in '${report.absolutePath}':")
            .hasMessageContaining("Overridden license 'NOT-A-LICENSE' for 'odd-pkg' is not a known SPDX license ID")
    }

    @Test
    fun `pnpm applies overriddenLicenses`() {
        val report = writeBom(
            """
            {
              "Unknown": [
                { "name": "mystery-pkg", "versions": ["2.0.0"], "license": "Unknown" }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(
            report,
            emptySet(),
            emptySet(),
            overriddenLicenses = mapOf("mystery-pkg" to "MIT"),
        )

        assertThat(result).hasSize(1)
        assertThat(result[key("mystery-pkg:2.0.0")]!!.licenses.single().id).isEqualTo("MIT")
    }

    @Test
    fun `pnpm reports every offending package in one failure`() {
        val report = writeBom(
            """
            {
              "Unknown": [
                { "name": "mystery-pkg", "versions": ["2.0.0"], "license": "Unknown" }
              ],
              "Proprietary": [
                { "name": "closed-pkg", "versions": ["1.0.0"], "license": "Proprietary" }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(report, emptySet(), emptySet())
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(report.absolutePath)
            .hasMessageContaining("No license found for 'mystery-pkg:2.0.0'")
            .hasMessageContaining("License not on the approved list for 'closed-pkg:1.0.0': Proprietary")
    }

    @Test
    fun `pnpm reads a report with a license named like the BOM marker as a report`() {
        // pnpm keys the report by license text, so a license named "bomFormat" puts that key at the root
        val report = writeBom(
            """
            {
              "bomFormat": [
                { "name": "odd-pkg", "versions": ["1.0.0"], "license": "bomFormat" }
              ],
              "MIT": [
                { "name": "react", "versions": ["18.2.0"], "license": "MIT" }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(report, emptySet(), emptySet())
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("License not on the approved list for 'odd-pkg:1.0.0': bomFormat")
    }

    @Test
    fun `pnpm reads an empty object as a license list without packages`() {
        assertThat(LicenseResolver.resolveLicenses(writeBom("{}"), emptySet(), emptySet())).isEmpty()
    }

    @Test
    fun `pnpm tells that its license list is superseded`() {
        val report = writeBom("""{ "MIT": [ { "name": "react", "versions": ["18.2.0"], "license": "MIT" } ] }""")
        val notices = mutableListOf<String>()

        LicenseResolver.resolveLicenses(report, emptySet(), emptySet(), notice = notices::add)

        assertThat(notices.single()).contains("pnpm's license list").contains(NpmBoms.COMMAND)
    }

    // --- npm packages in a CycloneDX BOM ---

    /** A jar's BOM with one Maven library and a top-level component with a bom-ref, which bundled BOMs join. */
    private fun writeJarBom() = writeBom(
        """
        {
          "bomFormat": "CycloneDX",
          "specVersion": "1.6",
          "metadata": { "component": { "name": "app", "bom-ref": "app" } },
          "components": [
            { "group": "org.example", "name": "lib", "version": "1.0", "bom-ref": "lib",
              "licenses": [ { "license": { "id": "Apache-2.0" } } ] }
          ],
          "dependencies": [ { "ref": "app", "dependsOn": [ "lib" ] }, { "ref": "lib", "dependsOn": [] } ]
        }
        """.trimIndent()
    )

    /** Writes the frontend BOM that `pnpm sbom` would, to `frontend.cdx.json`, with [json] as its content. */
    private fun writeBundled(json: String = NpmBomFixture.json()) =
        tempDir.resolve("frontend.cdx.json").apply { writeText(json) }

    @Test
    fun `npm applies an override to a package by name`() {
        val result = LicenseResolver.resolveLicenses(
            writeBom(NpmBomFixture.json(tslibLicense = null)), setOf("@hivemq/"), emptySet(),
            overriddenLicenses = mapOf("tslib" to "MIT"),
        )

        assertThat(result.getValue(key("tslib:2.8.1")).licenses).containsExactly(KnownLicense.MIT)
    }

    @Test
    fun `npm checks a joined BOM like a file, its spec version and the shape of a frontend's BOM`() {
        val old = writeBom("""{ "bomFormat": "CycloneDX", "specVersion": "1.2", "components": [] }""")
        val withoutTopEntry = NpmBomFixture.json().replace(""""ref": "${NpmBomFixture.ROOT}"""", """"ref": "other"""")
        val frontend = writeBundled(withoutTopEntry)
        val resolveJoined = { file: File ->
            val joined = ObjectMapper().readTree(file) as ObjectNode
            LicenseResolver.resolveJoinedLicenses(joined, LicenseResolver.Settings(file, setOf("@hivemq/"), emptySet()))
        }

        assertThatThrownBy { resolveJoined(old) }
            .hasMessageContaining("declares CycloneDX specVersion 1.2, which has no component properties")
        assertThatThrownBy { resolveJoined(frontend) }
            .hasMessageContaining("has no dependency entry for its top-level component '${NpmBomFixture.ROOT}'")
    }

    @Test
    fun `npm does not report a decision on a package as unused when lenient in a build with bundled BOMs`() {
        // the decision serves a bundled frontend, which a task that bundledBoms does not reach never reads
        val result = LicenseResolver.resolveLicenses(
            writeJarBom(), setOf("@hivemq/"), emptySet(),
            licenseDecisions = mapOf("tslib" to LicenseDecision("LicenseRef-example", "reviewed for the frontend")),
            reportEveryUnusedDecision = false,
            buildDeclaresBundledBoms = true,
        )

        assertThat(result.keys).containsExactly(key("org.example:lib:1.0"))
    }

    @Test
    fun `npm fails for a decision on a package a bundled BOM does not list, also when lenient`() {
        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                writeJarBom(), setOf("@hivemq/"), emptySet(),
                licenseDecisions = mapOf("left-pad" to LicenseDecision("LicenseRef-example", "reviewed")),
                bundledBomFiles = listOf(writeBundled()),
                reportEveryUnusedDecision = false,
            )
        }.hasMessageContaining("License decision for 'left-pad' matches no dependency whose license is checked (")
    }

    @Test
    fun `npm fails for a decision on a package a frontend's BOM without packages does not list, also when lenient`() {
        val frontend = "pkg:npm/frontend@1.0.0"
        val bom = writeBom(
            """
            {
              "bomFormat": "CycloneDX",
              "specVersion": "1.6",
              "metadata": { "component": { "name": "frontend", "version": "1.0.0", "bom-ref": "$frontend",
                "purl": "$frontend" } },
              "dependencies": [ { "ref": "$frontend", "dependsOn": [] } ]
            }
            """.trimIndent()
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                bom, setOf("@hivemq/"), emptySet(),
                licenseDecisions = mapOf("left-pad" to LicenseDecision("LicenseRef-example", "reviewed")),
                reportEveryUnusedDecision = false,
            )
        }.hasMessageContaining("License decision for 'left-pad' matches no dependency whose license is checked (")
    }

    @Test
    fun `npm fails for a package without a license, naming it by package name`() {
        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                writeBom(NpmBomFixture.json(tslibLicense = null)), setOf("@hivemq/"), emptySet(),
            )
        }.hasMessageContaining("No license found for 'tslib:2.8.1'")
    }

    @Test
    fun `npm fails for an unused decision on a package when lenient in a build that declares no bundled BOMs`() {
        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                writeJarBom(), setOf("@hivemq/"), emptySet(),
                licenseDecisions = mapOf("tslib" to LicenseDecision("LicenseRef-example", "reviewed for the frontend")),
                reportEveryUnusedDecision = false,
            )
        }.hasMessageContaining("License decision for 'tslib' matches no dependency whose license is checked (")
    }

    @Test
    fun `npm fails on a package and a component of another kind with the same coordinates, naming both`() {
        val bom = writeBom(
            """
            {
              "bomFormat": "CycloneDX",
              "specVersion": "1.6",
              "components": [
                { "group": "", "name": "foo", "version": "1.0.0", "purl": "pkg:maven/foo@1.0.0",
                  "bom-ref": "pkg:maven/foo@1.0.0", "licenses": [ { "license": { "id": "MIT" } } ] },
                { "name": "foo", "version": "1.0.0", "purl": "pkg:npm/foo@1.0.0", "bom-ref": "pkg:npm/foo@1.0.0",
                  "licenses": [ { "license": { "id": "MIT" } } ] }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy { LicenseResolver.resolveLicenses(bom, emptySet(), emptySet()) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("'foo:1.0.0'")
            .hasMessageContaining("pkg:maven/foo@1.0.0")
            .hasMessageContaining("pkg:npm/foo@1.0.0")
    }

    @Test
    fun `npm fails on a package and a component of another kind without a group under its name, naming both`() {
        val bom = writeBom(
            """
            {
              "bomFormat": "CycloneDX",
              "specVersion": "1.6",
              "components": [
                { "name": "foo", "version": "1.0.0", "purl": "pkg:npm/foo@1.0.0", "bom-ref": "pkg:npm/foo@1.0.0",
                  "licenses": [ { "license": { "id": "MIT" } } ] },
                { "name": "foo", "version": "1.0.0", "purl": "pkg:generic/foo@1.0.0",
                  "bom-ref": "pkg:generic/foo@1.0.0" }
              ]
            }
            """.trimIndent()
        )

        assertThatThrownBy { LicenseResolver.resolveLicenses(bom, emptySet(), emptySet()) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("'foo:1.0.0'")
            .hasMessageContaining("pkg:npm/foo@1.0.0")
            .hasMessageContaining("pkg:generic/foo@1.0.0")
    }

    @Test
    fun `npm fails on a package and a provided component of another kind with the same coordinates, naming both`() {
        val bom = writeBom(
            """
            {
              "bomFormat": "CycloneDX",
              "specVersion": "1.6",
              "metadata": { "component": { "name": "app", "bom-ref": "app" } },
              "components": [
                { "group": "", "name": "foo", "version": "1.0.0", "purl": "pkg:maven/foo@1.0.0",
                  "bom-ref": "pkg:maven/foo@1.0.0", "licenses": [ { "license": { "id": "MIT" } } ] },
                { "name": "foo", "version": "1.0.0", "purl": "pkg:npm/foo@1.0.0", "bom-ref": "pkg:npm/foo@1.0.0",
                  "licenses": [ { "license": { "id": "MIT" } } ] }
              ],
              "dependencies": [
                { "ref": "app", "dependsOn": [ "pkg:maven/foo@1.0.0", "pkg:npm/foo@1.0.0" ] },
                { "ref": "pkg:maven/foo@1.0.0", "dependsOn": [] },
                { "ref": "pkg:npm/foo@1.0.0", "dependsOn": [] }
              ]
            }
            """.trimIndent()
        )

        // the license tasks drop the provided module, which the SBOM keeps as identified under the same key
        assertThatThrownBy {
            LicenseResolver.resolveLicenses(bom, emptySet(), emptySet(), providedModules = setOf(":foo"))
        }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(
                "'foo:1.0.0' names both the npm package 'pkg:npm/foo@1.0.0' and 'pkg:maven/foo@1.0.0'"
            )
    }

    @Test
    fun `npm fails on a pnpm BOM written without --prod, naming the file alone`() {
        val bom = writeBom(NpmBomFixture.json(tslibDevelopmentOnly = true))

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                bom, setOf("@hivemq/"), emptySet(), bundledBomFiles = listOf(writeBundled()),
            )
        }
            .hasMessageStartingWith("The BOM '${bom.absolutePath}' lists a package")
            .hasMessageContaining("written without --prod")
            .hasMessageContaining(NpmBoms.COMMAND)
            .hasMessageNotContaining("with the bundled")
    }

    @Test
    fun `npm fails on an unapproved license in a bundled BOM, naming the bundled BOM`() {
        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                writeJarBom(), setOf("@hivemq/"), emptySet(),
                bundledBomFiles = listOf(writeBundled(NpmBomFixture.json(tslibLicense = "FSL-1.1-MIT"))),
            )
        }
            .hasMessageContaining("License not on the approved list for 'tslib:2.8.1'")
            .hasMessageContaining("frontend.cdx.json")
    }

    @Test
    fun `npm fails on bundled BOMs next to pnpm's license list`() {
        val report = writeBom("""{ "MIT": [ { "name": "react", "versions": ["18.2.0"], "license": "MIT" } ] }""")

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(report, emptySet(), emptySet(), bundledBomFiles = listOf(writeBundled()))
        }
            .hasMessageContaining("pnpm's license list")
            .hasMessageContaining("Bundled BOMs join a CycloneDX BOM, but ")
            .hasMessageContaining("frontend.cdx.json")
            // the file the guard names is the main one alone, the bundled ones follow separately
            .hasMessageNotContaining("with the bundled")
    }

    @Test
    fun `npm leaves out an own package whatever it declares`() {
        val result = LicenseResolver.resolveLicenses(writeBom(NpmBomFixture.json()), setOf("@hivemq/"), emptySet())

        // ui-theme declares Apache-2.0 and ui-library nothing; both are internal, neither fails
        assertThat(result.keys).containsExactly(
            key("@dnd-kit/core:6.3.1"), key("react-is:16.13.1"), key("react-is:18.3.1"), key("tslib:2.8.1"),
        )
    }

    @Test
    fun `npm lists an own package that allowedArtifacts names`() {
        val result = LicenseResolver.resolveLicenses(
            writeBom(NpmBomFixture.json()), setOf("@hivemq/"), setOf("@hivemq/ui-theme"),
        )

        assertThat(result.getValue(key("@hivemq/ui-theme:1.4.6")).licenses).containsExactly(KnownLicense.APACHE_2_0)
    }

    @Test
    fun `npm names several bundled BOMs in the header of a failure`() {
        val other = tempDir.resolve("other.cdx.json").apply {
            writeText(
                """
                {
                  "bomFormat": "CycloneDX",
                  "specVersion": "1.6",
                  "metadata": { "component": { "name": "other-frontend", "version": "1.0.0",
                    "bom-ref": "pkg:npm/other-frontend@1.0.0", "purl": "pkg:npm/other-frontend@1.0.0" } },
                  "components": [
                    { "name": "left-pad", "version": "1.3.0", "bom-ref": "pkg:npm/left-pad@1.3.0",
                      "purl": "pkg:npm/left-pad@1.3.0", "licenses": [ { "license": { "id": "FSL-1.1-MIT" } } ] }
                  ],
                  "dependencies": [
                    { "ref": "pkg:npm/other-frontend@1.0.0", "dependsOn": [ "pkg:npm/left-pad@1.3.0" ] },
                    { "ref": "pkg:npm/left-pad@1.3.0", "dependsOn": [] }
                  ]
                }
                """.trimIndent()
            )
        }

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                writeJarBom(), setOf("@hivemq/"), emptySet(), bundledBomFiles = listOf(writeBundled(), other),
            )
        }
            .hasMessageContaining("with the bundled BOMs ")
            .hasMessageContaining("frontend.cdx.json', '")
            .hasMessageContaining("other.cdx.json'")
    }

    @Test
    fun `npm names the main file alone when its spec version is too old for a bundled BOM`() {
        val jar = writeBom(
            """{ "bomFormat": "CycloneDX", "specVersion": "1.2", "components": [], "dependencies": [] }"""
        )

        assertThatThrownBy {
            LicenseResolver.resolveLicenses(
                jar, setOf("@hivemq/"), emptySet(), bundledBomFiles = listOf(writeBundled()),
            )
        }
            .hasMessageContaining("declares CycloneDX specVersion 1.2")
            .hasMessageContaining("bom.json'")
            .hasMessageNotContaining("with the bundled")
    }

    @Test
    fun `npm resolves a joined BOM on a copy, leaving the tree it gets as it is`() {
        val file = writeJarBom()
        val bundled = listOf(writeBundled())
        val joined = (ObjectMapper().readTree(file) as ObjectNode).also { NpmBoms.joinFiles(it, bundled) }
        val before = joined.deepCopy()

        val result = LicenseResolver.resolveJoinedLicenses(
            joined, LicenseResolver.Settings(file, setOf("@hivemq/"), emptySet(), bundledBomFiles = bundled),
        )

        // the resolver leaves the internal @hivemq/ packages out of what it reads
        assertThat(result.keys).contains(key("tslib:2.8.1")).doesNotContain(key("@hivemq/ui-theme:1.4.6"))
        assertThat(joined).isEqualTo(before)
    }

    @Test
    fun `npm resolves the packages of a bundled BOM next to the jar's`() {
        val result = LicenseResolver.resolveLicenses(
            writeJarBom(), setOf("@hivemq/"), emptySet(), bundledBomFiles = listOf(writeBundled()),
        )

        assertThat(result.keys).containsExactly(
            key("@dnd-kit/core:6.3.1"), key("org.example:lib:1.0"), key("react-is:16.13.1"), key("react-is:18.3.1"),
            key("tslib:2.8.1"),
        )
    }

    // --- versions ---

    @Test
    fun `a decision covers every version of its module`() {
        val bom = writeBom(
            """
            {
              "components": [
                { "group": "com.example", "name": "lib", "version": "1.0.0",
                  "licenses": [ { "license": { "id": "GPL-3.0-only" } } ] },
                { "group": "com.example", "name": "lib", "version": "2.0.0",
                  "licenses": [ { "license": { "id": "GPL-3.0-only" } } ] }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(
            bom, defaultIgnoredPrefixes, defaultAllowedArtifacts,
            licenseDecisions = mapOf("com.example:lib" to LicenseDecision("GPL-3.0-only", "reviewed")),
        )

        assertThat(result.keys).containsExactly(key("com.example:lib:1.0.0"), key("com.example:lib:2.0.0"))
        assertThat(result.values.map { it.licenses.single() })
            .containsOnly(DecidedLicense("GPL-3.0-only", null))
    }

    @Test
    fun `lists every version of a module the BOM holds`() {
        val bom = writeBom(
            """
            {
              "components": [
                { "group": "com.example", "name": "lib", "version": "1.0.0",
                  "licenses": [ { "license": { "id": "MIT" } } ] },
                { "group": "com.example", "name": "lib", "version": "2.0.0",
                  "licenses": [ { "license": { "id": "Apache-2.0" } } ] }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        assertThat(result.getValue(key("com.example:lib:1.0.0")).licenses).containsExactly(KnownLicense.MIT)
        assertThat(result.getValue(key("com.example:lib:2.0.0")).licenses).containsExactly(KnownLicense.APACHE_2_0)
    }

    @Test
    fun `orders the result by module id, then version`() {
        val bom = writeBom(
            """
            {
              "components": [
                { "group": "com.example", "name": "lib-extra", "version": "1.0.0",
                  "licenses": [ { "license": { "id": "MIT" } } ] },
                { "group": "com.example", "name": "lib", "version": "2.0.0",
                  "licenses": [ { "license": { "id": "MIT" } } ] },
                { "group": "com.example", "name": "lib", "version": "1.0.0",
                  "licenses": [ { "license": { "id": "MIT" } } ] }
              ]
            }
            """.trimIndent()
        )

        val result = LicenseResolver.resolveLicenses(bom, defaultIgnoredPrefixes, defaultAllowedArtifacts)

        // by module id first, so a module listed once keeps the place it had in the report
        assertThat(result.keys)
            .containsExactly(
                key("com.example:lib:1.0.0"), key("com.example:lib:2.0.0"), key("com.example:lib-extra:1.0.0"),
            )
    }
}
