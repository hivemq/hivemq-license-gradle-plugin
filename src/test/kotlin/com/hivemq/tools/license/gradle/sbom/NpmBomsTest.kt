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
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.hivemq.tools.license.gradle.NpmBomFixture
import com.hivemq.tools.license.gradle.NpmBomFixture.CORE
import com.hivemq.tools.license.gradle.NpmBomFixture.ROOT
import com.hivemq.tools.license.gradle.NpmBomFixture.UI_LIBRARY
import com.hivemq.tools.license.gradle.NpmBomFixture.UI_THEME
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class NpmBomsTest {

    @TempDir
    lateinit var tempDir: File

    private val mapper = ObjectMapper()

    private val app = "pkg:maven/com.example/app@1.0?project_path=%3A"
    private val lib = "pkg:maven/org.example/lib@1.0?type=jar"

    /** A jar's BOM as generateDependencyBom writes it, with one Maven library. */
    private fun jarBom(): ObjectNode = mapper.readTree(
        """
        {
          "bomFormat": "CycloneDX",
          "specVersion": "1.6",
          "metadata": { "component": { "type": "application", "name": "app", "bom-ref": "$app" } },
          "components": [
            { "group": "org.example", "name": "lib", "version": "1.0", "purl": "$lib", "bom-ref": "$lib" }
          ],
          "dependencies": [
            { "ref": "$app", "dependsOn": [ "$lib" ] },
            { "ref": "$lib", "dependsOn": [] }
          ]
        }
        """.trimIndent()
    ) as ObjectNode

    private fun file(json: String = NpmBomFixture.json()) =
        tempDir.resolve("frontend.cdx.json").apply { writeText(json) }

    private fun npmBom(json: String = NpmBomFixture.json()) = mapper.readTree(json) as ObjectNode

    /**
     * The pnpm BOM in which the package [from] also depends on the frontend's own package: `@dnd-kit/core` by default,
     * a cycle back to the root, or the frontend's own package itself.
     */
    private fun npmBomWithEdgeToRoot(from: String = CORE): ObjectNode = npmBom().apply {
        (get("dependencies") as ArrayNode).single { it.get("ref").asText() == from }
            .let { (it.get("dependsOn") as ArrayNode).add(ROOT) }
    }

    private fun joined(): ObjectNode = jarBom().also { NpmBoms.join(it, listOf(file() to npmBom())) }

    /** A second frontend's BOM, `other.cdx.json` in the temporary directory, with packages the fixture lacks. */
    private fun otherFrontend(): File = tempDir.resolve("other.cdx.json").apply {
        val top = "pkg:npm/other-frontend@1.0.0"
        val pad = "pkg:npm/left-pad@1.3.0"
        writeText(
            """
            {
              "bomFormat": "CycloneDX",
              "specVersion": "1.6",
              "metadata": { "component": { "name": "other-frontend", "purl": "$top", "bom-ref": "$top" } },
              "components": [ { "name": "left-pad", "version": "1.3.0", "purl": "$pad", "bom-ref": "$pad" } ],
              "dependencies": [ { "ref": "$top", "dependsOn": [ "$pad" ] }, { "ref": "$pad", "dependsOn": [] } ]
            }
            """.trimIndent()
        )
    }

    private fun dependsOn(root: ObjectNode, ref: String): List<String> = (root.get("dependencies") as ArrayNode)
        .single { it.get("ref").asText() == ref }.get("dependsOn").map { it.asText() }

    // --- Joining ---

    @Test
    fun `join accepts a package whose bom-ref something in the frontend's own package carries too`() {
        val bundled = npmBom().apply {
            (path("metadata").path("component") as ObjectNode).putArray("licenses").addObject()
                .putObject("license").put("id", "MIT").put("bom-ref", CORE)
        }

        val root = jarBom().also { NpmBoms.join(it, listOf(file() to bundled)) }

        assertThat(root.get("components").map { it.get("bom-ref").asText() }).contains(CORE)
    }

    @Test
    fun `join adds the bundled components after the jar's`() {
        val refs = joined().get("components").map { it.get("bom-ref").asText() }

        assertThat(refs.first()).isEqualTo(lib)
        assertThat(refs).contains(CORE, UI_LIBRARY, NpmBomFixture.TSLIB).doesNotContain(ROOT)
    }

    @Test
    fun `join adds the bundled components in the order of their bom-refs, whatever order the file has`() {
        val bundled = mapper.readTree(NpmBomFixture.withComponentsReversed()) as ObjectNode

        val root = jarBom().also { NpmBoms.join(it, listOf(file() to bundled)) }

        assertThat(root.get("components").drop(1).map { it.get("bom-ref").asText() }).isSorted()
    }

    @Test
    fun `join adds the components of several bundled BOMs in the order of their bom-refs, whatever their order`() {
        val other = otherFrontend()
        val bundled = listOf(file() to npmBom(), other to mapper.readTree(other) as ObjectNode)

        val inOrder = jarBom().also { NpmBoms.join(it, bundled) }
        val reversed = jarBom().also { NpmBoms.join(it, bundled.reversed()) }

        assertThat(reversed.get("components")).isEqualTo(inOrder.get("components"))
        assertThat(inOrder.get("components").drop(1).map { it.get("bom-ref").asText() }).isSorted()
    }

    @Test
    fun `join drops an edge from the frontend's own package to itself`() {
        val root = jarBom().also { NpmBoms.join(it, listOf(file() to npmBomWithEdgeToRoot(from = ROOT))) }

        assertThat(mapper.writeValueAsString(root)).doesNotContain(ROOT)
        assertThat(dependsOn(root, app)).containsExactly(lib, CORE, UI_LIBRARY, UI_THEME)
    }

    @Test
    fun `join drops an edge to the frontend's own package`() {
        val bundled = npmBomWithEdgeToRoot()
        val root = jarBom().also { NpmBoms.join(it, listOf(file() to bundled)) }

        assertThat(mapper.writeValueAsString(root)).doesNotContain(ROOT)
        assertThat(dependsOn(root, CORE)).containsExactly(NpmBomFixture.REACT_IS_18, NpmBomFixture.TSLIB)
    }

    @Test
    fun `join fails on a bom-ref the BOM holds already`() {
        val root = joined()

        assertThatThrownBy { NpmBoms.join(root, listOf(file() to npmBom())) }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("frontend.cdx.json")
            .hasMessageContaining(CORE)
    }

    @Test
    fun `join fails on a bom-ref two bundled BOMs share and names the second file`() {
        val second = tempDir.resolve("second.cdx.json").apply { writeText(NpmBomFixture.json()) }

        assertThatThrownBy { NpmBoms.join(jarBom(), listOf(file() to npmBom(), second to npmBom())) }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("second.cdx.json")
            .hasMessageContaining(CORE)
            // two frontend projects that list one package version are a limit of the plugin, not a mistake
            .hasMessageContaining(
                "a jar that bundles two frontend projects listing the same package version is not supported"
            )
            .hasMessageNotContaining("list one BOM per frontend project")
    }

    @Test
    fun `join fails on a package that refers to the frontend's own package or to something in it`() {
        val license = "license-of-the-frontend"
        val bundled = npmBom().apply {
            (path("metadata").path("component") as ObjectNode).putArray("licenses").addObject()
                .putObject("license").put("id", "MIT").put("bom-ref", license)
            (get("components").get(0) as ObjectNode).putArray("properties").apply {
                addObject().put("name", "a").put("value", ROOT)
                addObject().put("name", "b").put("value", license)
            }
        }

        assertThatThrownBy { NpmBoms.join(jarBom(), listOf(file() to bundled)) }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("frontend.cdx.json")
            .hasMessageContaining("refer to its top-level component, the frontend's own package, or to something in it")
            .hasMessageContaining(
                "/components/0/properties/0/value ($ROOT), /components/0/properties/1/value ($license);"
            )
    }

    @Test
    fun `join fails when the BOM has no dependency entry for its top-level component`() {
        val noEntry = jarBom().apply { (get("dependencies") as ArrayNode).remove(0) }
        val noGraph = jarBom().apply { remove("dependencies") }

        for (root in listOf(noEntry, noGraph)) {
            assertThatThrownBy { NpmBoms.join(root, listOf(file() to npmBom())) }
                .isInstanceOf(SbomException::class.java)
                .hasMessageContaining("has no dependency entry for its top-level component '$app'")
                .hasMessageContaining("cannot take bundled BOMs")
            assertThat(root.get("components").map { it.get("bom-ref").asText() }).containsExactly(lib)
        }
    }

    @Test
    fun `join fails when the top-level component of the BOM has no bom-ref`() {
        val root = jarBom().apply { (path("metadata").path("component") as ObjectNode).remove("bom-ref") }

        assertThatThrownBy { NpmBoms.join(root, listOf(file() to npmBom())) }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("metadata.component")
    }

    @Test
    fun `join gives the jar the direct dependencies of the frontend's own package`() {
        assertThat(dependsOn(joined(), app)).containsExactly(lib, CORE, UI_LIBRARY, UI_THEME)
    }

    @Test
    fun `join keeps the dependency entries sorted by ref`() {
        val bundled = npmBom()
        val reversed = bundled.get("dependencies").reversed()
        (bundled.get("dependencies") as ArrayNode).removeAll().addAll(reversed)
        val root = jarBom().also { NpmBoms.join(it, listOf(file() to bundled)) }

        assertThat(root.get("dependencies").map { it.get("ref").asText() }).isSorted()
    }

    @Test
    fun `join leaves no reference to the frontend's own package`() {
        assertThat(mapper.writeValueAsString(joined())).doesNotContain(ROOT)
    }

    @Test
    fun `join names three of the bom-refs the BOM holds already and counts the others`() {
        val root = joined()

        assertThatThrownBy { NpmBoms.join(root, listOf(file() to npmBom())) }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("has bom-refs the BOM holds already: $CORE, $UI_LIBRARY, $UI_THEME and 3 more;")
    }

    @Test
    fun `join shares no node with the bundled BOM`() {
        val bundled = npmBom()
        val root = jarBom().also { NpmBoms.join(it, listOf(file() to bundled)) }

        (bundled.get("components") as ArrayNode).forEach { (it as ObjectNode).put("name", "changed") }

        assertThat(root.get("components").map { it.get("name").asText() }).doesNotContain("changed")
    }

    @Test
    fun `join takes nothing from the metadata of the bundled BOM`() {
        assertThat(joined().path("metadata").has("tools")).isFalse()
    }

    @Test
    fun `joinFiles fails on a BOM that is no CycloneDX BOM`() {
        val licenseList = mapper.readTree("""{ "MIT": [ { "name": "react", "versions": ["18.2.0"] } ] }""")

        assertThatThrownBy { NpmBoms.joinFiles(licenseList as ObjectNode, listOf(file())) }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("Bundled BOMs join a CycloneDX BOM, but the BOM is pnpm's license list")
            .hasMessageContaining("frontend.cdx.json")
    }

    @Test
    fun `joinFiles fails on a specVersion of the BOM that is not text`() {
        val root = jarBom().apply { put("specVersion", 1.6) }

        assertThatThrownBy { NpmBoms.joinFiles(root, listOf(file())) }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("the BOM's specVersion, 1.6, is not text")
            .hasMessageContaining("frontend.cdx.json")
            .hasMessageNotContaining("declares no specVersion")
    }

    @Test
    fun `joinFiles joins the files in an order that depends on their content alone`() {
        val first = file()
        val second = otherFrontend()
        val inOrder = jarBom().also { NpmBoms.joinFiles(it, listOf(first, second)) }
        val reversed = jarBom().also { NpmBoms.joinFiles(it, listOf(second, first)) }

        assertThat(mapper.writeValueAsString(reversed)).isEqualTo(mapper.writeValueAsString(inOrder))
    }

    @Test
    fun `joinFiles reads the files with the spec version of the BOM`() {
        val root = jarBom().apply { put("specVersion", "1.5") }

        assertThatThrownBy { NpmBoms.joinFiles(root, listOf(file())) }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("declares CycloneDX specVersion 1.6, the BOM it joins 1.5")
    }

    // --- Reading ---

    @Test
    fun `read accepts a BOM that names no pnpm version`() {
        val noTools = NpmBomFixture.json(pnpmVersion = null)
        val noVersion = NpmBomFixture.json().replace(""", "version": "12.23.0"""", "")

        for (json in listOf(noTools, noVersion)) {
            assertThat(NpmBoms.read(file(json), "1.6").path("metadata").path("component").path("bom-ref").asText())
                .isEqualTo(ROOT)
        }
    }

    @Test
    fun `read accepts a BOM whose pnpm version it cannot read`() {
        val json = NpmBomFixture.json(pnpmVersion = "next")

        assertThat(NpmBoms.read(file(json), "1.6").path("metadata").path("component").path("bom-ref").asText())
            .isEqualTo(ROOT)
    }

    @Test
    fun `read accepts what pnpm sbom writes`() {
        assertThat(NpmBoms.read(file(), "1.6").path("metadata").path("component").path("bom-ref").asText())
            .isEqualTo(ROOT)
    }

    @Test
    fun `read fails on a BOM that pnpm 11 wrote`() {
        val json = NpmBomFixture.json(pnpmVersion = "11.28.12")

        assertThatThrownBy { NpmBoms.read(file(json), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("frontend.cdx.json' was written by pnpm 11.28.12")
            .hasMessageContaining("tree")
            .hasMessageContaining("pnpm 12 or later")
            .hasMessageContaining(NpmBoms.COMMAND)
    }

    @Test
    fun `read fails on a BOM that pnpm 11 wrote, named in the legacy tools list`() {
        val json = NpmBomFixture.json(pnpmVersion = null).replace(
            """"timestamp"""", """"tools": [ { "vendor": "pnpm", "name": "pnpm", "version": "11.0.0" } ], "timestamp""""
        )

        assertThatThrownBy { NpmBoms.read(file(json), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("was written by pnpm 11.0.0")
    }

    @Test
    fun `read fails on a BOM written without --prod`() {
        val json = NpmBomFixture.json(tslibDevelopmentOnly = true)

        assertThatThrownBy { NpmBoms.read(file(json), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("frontend.cdx.json")
            .hasMessageContaining("lists a package that only development dependencies bring in")
            .hasMessageContaining("tslib@2.8.1")
            .hasMessageContaining("written without --prod")
            .hasMessageContaining(NpmBoms.COMMAND)
    }

    @Test
    fun `read fails on a BOM written without --prod, naming three of its packages`() {
        val root = npmBom().apply { get("components").forEach { (it as ObjectNode).put("scope", "excluded") } }

        assertThatThrownBy { NpmBoms.read(file(mapper.writeValueAsString(root)), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining(
                "lists 6 packages that only development dependencies bring in (scope excluded): @dnd-kit/core@6.3.1, " +
                    "@hivemq/ui-library@2.0.7, @hivemq/ui-theme@1.4.6 and 3 more;"
            )
    }

    @Test
    fun `read fails on a component entry that is no JSON object, also a nested one`() {
        val root = npmBom().apply {
            (get("components") as ArrayNode).add("not an object")
            (get("components").get(0) as ObjectNode).putArray("components").add(1)
        }

        assertThatThrownBy { NpmBoms.read(file(mapper.writeValueAsString(root)), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining(
                "has malformed components: /components/0/components/0 is no JSON object, /components/6 is no JSON " +
                    "object;"
            )
            .hasMessageContaining(NpmBoms.COMMAND)
    }

    @Test
    fun `read fails on a component that is no npm package`() {
        val json = NpmBomFixture.json().replace(
            """"purl": "${NpmBomFixture.TSLIB}"""", """"purl": "pkg:maven/org.example/tslib@2.8.1""""
        )

        assertThatThrownBy { NpmBoms.read(file(json), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("without a pkg:npm purl")
            .hasMessageContaining("tslib@2.8.1")
            .hasMessageContaining(NpmBoms.COMMAND)
    }

    @Test
    fun `read fails on a component without a textual name or version`() {
        val noVersion = npmBom().apply { (get("components").get(5) as ObjectNode).remove("version") }
        val numericName = npmBom().apply { (get("components").get(5) as ObjectNode).put("name", 7) }

        for (bom in listOf(noVersion, numericName)) {
            assertThatThrownBy { NpmBoms.read(file(mapper.writeValueAsString(bom)), "1.6") }
                .isInstanceOf(SbomException::class.java)
                .hasMessageContaining("has components without a textual name or version: ")
                .hasMessageContaining(NpmBomFixture.TSLIB)
                .hasMessageContaining(NpmBoms.COMMAND)
        }
    }

    @Test
    fun `read fails on a dependency graph that names components the file does not list`() {
        val missing = "pkg:npm/missing@1.0.0"
        val noComponent = npmBom().apply { (get("components") as ArrayNode).remove(5) }
        val unknownTarget = npmBom().apply { (get("dependencies").get(0).get("dependsOn") as ArrayNode).add(missing) }
        val unknownRef = npmBom().apply { (get("dependencies") as ArrayNode).addObject().put("ref", missing) }

        val cases = listOf(noComponent to NpmBomFixture.TSLIB, unknownTarget to missing, unknownRef to missing)
        for ((bom, ref) in cases) {
            assertThatThrownBy { NpmBoms.read(file(mapper.writeValueAsString(bom)), "1.6") }
                .isInstanceOf(SbomException::class.java)
                .hasMessageContaining("has a dependency graph that names components it does not list: '$ref';")
                .hasMessageContaining(NpmBoms.COMMAND)
        }
    }

    @Test
    fun `read fails on a dependsOn that is no array of text values`() {
        val noArray = npmBom().apply { (get("dependencies").get(0) as ObjectNode).put("dependsOn", "x") }
        val noText = npmBom().apply { (get("dependencies").get(0).get("dependsOn") as ArrayNode).add(1) }

        for (bom in listOf(noArray, noText)) {
            assertThatThrownBy { NpmBoms.read(file(mapper.writeValueAsString(bom)), "1.6") }
                .isInstanceOf(SbomException::class.java)
                .hasMessageContaining("no array of text values")
        }
    }

    @Test
    fun `read fails on a file that does not exist`() {
        assertThatThrownBy { NpmBoms.read(tempDir.resolve("missing.cdx.json"), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("missing.cdx.json")
            .hasMessageContaining("does not exist or is not a file")
            .hasMessageContaining(NpmBoms.COMMAND)
    }

    @Test
    fun `read fails on a top-level component that is no npm package`() {
        val json = NpmBomFixture.json().replace(""""purl": "$ROOT", """, "")

        assertThatThrownBy { NpmBoms.read(file(json), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("top-level component")
    }

    @Test
    fun `read fails on a top-level component with components of its own`() {
        val root = npmBom().apply { (path("metadata").path("component") as ObjectNode).putArray("components") }

        assertThatThrownBy { NpmBoms.read(file(mapper.writeValueAsString(root)), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("nested in its top-level component")
    }

    @Test
    fun `read fails on an empty object as pnpm's license list without packages`() {
        assertThatThrownBy { NpmBoms.read(file("{}"), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("is pnpm's license list")
    }

    @Test
    fun `read fails on an object that is neither a CycloneDX BOM nor pnpm's license list`() {
        val json = """{ "spdxVersion": "SPDX-2.3", "packages": [ { "name": "react" } ] }"""

        assertThatThrownBy { NpmBoms.read(file(json), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("is no CycloneDX BOM")
            .hasMessageNotContaining("license list")
    }

    @Test
    fun `read fails on another spec version than the BOM's`() {
        assertThatThrownBy { NpmBoms.read(file(), "1.5") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("pnpm sbom --sbom-format cyclonedx --sbom-spec-version 1.5 --prod")
    }

    @Test
    fun `read fails on bom-refs that several components carry, also a nested one, naming three`() {
        val root = npmBom().apply {
            val components = get("components") as ArrayNode
            val byRef = components.associateBy { it.get("bom-ref").asText() }
            // the top-level component and three packages once more, one of them nested in another package
            components.add(path("metadata").path("component").deepCopy())
            components.add(byRef.getValue(CORE).deepCopy())
            components.add(byRef.getValue(UI_LIBRARY).deepCopy())
            (byRef.getValue(UI_THEME) as ObjectNode).putArray("components")
                .add(byRef.getValue(NpmBomFixture.TSLIB).deepCopy())
        }

        assertThatThrownBy { NpmBoms.read(file(mapper.writeValueAsString(root)), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("frontend.cdx.json")
            .hasMessageContaining("has bom-refs that several components carry: $CORE, $UI_LIBRARY, $ROOT and 1 more;")
    }

    @Test
    fun `read fails on components that are no JSON array`() {
        val root = npmBom().apply { putObject("components") }

        assertThatThrownBy { NpmBoms.read(file(mapper.writeValueAsString(root)), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("components that are no JSON array")
    }

    @Test
    fun `read fails on dependency entries with fields pnpm does not write`() {
        val bom = npmBom().apply { (get("dependencies").get(0) as ObjectNode).putArray("provides").add(CORE) }

        assertThatThrownBy { NpmBoms.read(file(mapper.writeValueAsString(bom)), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("has dependency entries that carry provides, which could name components the ")
            .hasMessageContaining("needs a release that reviews the field; until then, write the file with a pnpm ")
            .hasMessageContaining("whose output does not carry it")
    }

    @Test
    fun `read fails on dependency entries without a textual ref`() {
        val notAnObject = npmBom().apply { (get("dependencies") as ArrayNode).add("not an object") }
        val noRef = npmBom().apply { (get("dependencies") as ArrayNode).addObject().put("ref", 1) }

        for (bom in listOf(notAnObject, noRef)) {
            assertThatThrownBy { NpmBoms.read(file(mapper.writeValueAsString(bom)), "1.6") }
                .isInstanceOf(SbomException::class.java)
                .hasMessageContaining("no object with a textual ref")
        }
    }

    @Test
    fun `read fails on fields the plugin does not take from a bundled BOM`() {
        val json = NpmBomFixture.json().replaceFirst("\"version\": 1,", "\"version\": 1, \"compositions\": [],")

        assertThatThrownBy { NpmBoms.read(file(json), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("compositions")
            .hasMessageContaining("needs a release that reviews the field; until then, write the file with a pnpm ")
            .hasMessageContaining("whose output does not carry it")
            .hasMessageNotContaining("the fields")
    }

    @Test
    fun `read fails on nested components that are no JSON array`() {
        val root = npmBom().apply { (get("components").get(0) as ObjectNode).putObject("components") }

        assertThatThrownBy { NpmBoms.read(file(mapper.writeValueAsString(root)), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("has malformed components: /components/0/components is no JSON array;")
            .hasMessageContaining(NpmBoms.COMMAND)
    }

    @Test
    fun `read fails on pnpm's license list`() {
        val json = """{ "MIT": [ { "name": "react", "versions": ["18.2.0"], "license": "MIT" } ] }"""

        assertThatThrownBy { NpmBoms.read(file(json), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("pnpm's license list")
            .hasMessageContaining(NpmBoms.COMMAND)
    }

    @Test
    fun `read fails on several fields the plugin does not take and says so in the plural`() {
        val json = NpmBomFixture.json()
            .replaceFirst("\"version\": 1,", "\"version\": 1, \"compositions\": [], \"vulnerabilities\": [],")

        assertThatThrownBy { NpmBoms.read(file(json), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("compositions, vulnerabilities")
            .hasMessageContaining("reviews the fields; until then, write the file with a pnpm ")
            .hasMessageContaining("whose output does not carry them")
    }

    @Test
    fun `read fails when the BOM to join declares no specVersion`() {
        assertThatThrownBy { NpmBoms.read(file(), null) }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("declares no specVersion")
    }

    @Test
    fun `read fails without a dependency entry for the top-level component`() {
        val root = npmBom().apply { (get("dependencies") as ArrayNode).removeAll { it.get("ref").asText() == ROOT } }

        assertThatThrownBy { NpmBoms.read(file(mapper.writeValueAsString(root)), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("frontend.cdx.json")
            .hasMessageContaining("has no dependency entry for its top-level component '$ROOT'")
    }

    @Test
    fun `read fails without a dependency graph`() {
        val root = npmBom().apply { remove("dependencies") }

        assertThatThrownBy { NpmBoms.read(file(mapper.writeValueAsString(root)), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("dependency graph")
    }

    @Test
    fun `read fails without a textual specVersion`() {
        val missing = npmBom().apply { remove("specVersion") }
        val number = npmBom().apply { put("specVersion", 1.6) }

        for (bom in listOf(missing, number)) {
            assertThatThrownBy { NpmBoms.read(file(mapper.writeValueAsString(bom)), "1.6") }
                .isInstanceOf(SbomException::class.java)
                .hasMessageContaining("no textual specVersion")
        }
    }

    @Test
    fun `read names a component with only a name by that name`() {
        val root = npmBom().apply { (get("components") as ArrayNode).addObject().put("name", "lonely") }

        assertThatThrownBy { NpmBoms.read(file(mapper.writeValueAsString(root)), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("pkg:npm purl: lonely;")
    }

    @Test
    fun `read names a component without a name by its bom-ref`() {
        val root = npmBom().apply {
            (get("components") as ArrayNode).addObject().put("bom-ref", "orphan-ref")
        }

        assertThatThrownBy { NpmBoms.read(file(mapper.writeValueAsString(root)), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("orphan-ref")
    }

    @Test
    fun `read names the file in its message on content that is no JSON`() {
        assertThatThrownBy { NpmBoms.read(file("not json"), "1.6") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining("frontend.cdx.json")
            .hasMessageContaining("cannot be read: it is not valid JSON")
            .hasMessageContaining(NpmBoms.COMMAND)
    }

    // --- Top-level component ---

    @Test
    fun `hasNpmRoot tells a pnpm BOM from a jar's`() {
        assertThat(NpmBoms.hasNpmRoot(npmBom())).isTrue()
        assertThat(NpmBoms.hasNpmRoot(jarBom())).isFalse()
    }

    @Test
    fun `replaceTopLevel drops an edge from the frontend's own package to itself`() {
        val root = npmBomWithEdgeToRoot(from = ROOT)

        NpmBoms.replaceTopLevel(root, "hivemq-kafka-extension-frontend", "4.40.0")

        assertThat(dependsOn(root, "hivemq-kafka-extension-frontend@4.40.0"))
            .containsExactly(CORE, UI_LIBRARY, UI_THEME)
    }

    @Test
    fun `replaceTopLevel fails on a bom-ref a component has already`() {
        val root = npmBom()

        assertThatThrownBy { NpmBoms.replaceTopLevel(root, "pkg:npm/%40dnd-kit/core", "6.3.1") }
            .isInstanceOf(SbomException::class.java)
            .hasMessageContaining(CORE)
    }

    @Test
    fun `replaceTopLevel names the deliverable and moves its dependency entry`() {
        val root = npmBom()

        NpmBoms.replaceTopLevel(root, "hivemq-kafka-extension-frontend", "4.40.0")

        val top = root.path("metadata").path("component")
        assertThat(mapper.writeValueAsString(top)).isEqualTo(
            """{"type":"application","name":"hivemq-kafka-extension-frontend","version":"4.40.0",""" +
                """"bom-ref":"hivemq-kafka-extension-frontend@4.40.0"}"""
        )
        assertThat(dependsOn(root, "hivemq-kafka-extension-frontend@4.40.0"))
            .containsExactly(CORE, UI_LIBRARY, UI_THEME)
        assertThat(mapper.writeValueAsString(root)).doesNotContain(ROOT)
        assertThat(root.get("dependencies").map { it.get("ref").asText() }).isSorted()
    }

    @Test
    fun `replaceTopLevel rewrites a reference to the frontend's own package`() {
        val root = npmBomWithEdgeToRoot()

        NpmBoms.replaceTopLevel(root, "hivemq-kafka-extension-frontend", "4.40.0")

        assertThat(mapper.writeValueAsString(root)).doesNotContain(ROOT)
        assertThat(dependsOn(root, CORE)).contains("hivemq-kafka-extension-frontend@4.40.0")
    }

    // --- Order ---

    @Test
    fun `sortComponents puts the components of a pnpm BOM in the order of their bom-refs`() {
        val root = mapper.readTree(NpmBomFixture.withComponentsReversed()) as ObjectNode

        NpmBoms.sortComponents(root)

        assertThat(root.get("components").map { it.get("bom-ref").asText() }).isSorted()
    }
}
