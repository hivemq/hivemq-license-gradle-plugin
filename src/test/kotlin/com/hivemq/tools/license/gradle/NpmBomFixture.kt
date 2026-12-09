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
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode

/**
 * A BOM as `pnpm sbom --sbom-format cyclonedx --sbom-spec-version 1.6 --prod` writes it for a frontend, cut down to
 * six packages: a scoped one with the tarball hash, two internal `@hivemq/` ones (one declaring a license), a package
 * in two versions and an unscoped one. The top-level component is the frontend's own package.
 */
internal object NpmBomFixture {
    // a SHA-512 digest in hex, as pnpm writes the tarball hash
    val HASH = "ab".repeat(64)
    const val ROOT = "pkg:npm/hivemq-control-center@0.0.0"
    const val CORE = "pkg:npm/%40dnd-kit/core@6.3.1"
    const val UI_LIBRARY = "pkg:npm/%40hivemq/ui-library@2.0.7"
    const val UI_THEME = "pkg:npm/%40hivemq/ui-theme@1.4.6"
    const val REACT_IS_16 = "pkg:npm/react-is@16.13.1"
    const val REACT_IS_18 = "pkg:npm/react-is@18.3.1"
    const val TSLIB = "pkg:npm/tslib@2.8.1"

    /**
     * The BOM, with [tslibLicense] as the license of `tslib`, null for none, and [specVersion] as its spec version;
     * with [tslibDevelopmentOnly], `tslib` has the scope `excluded`, which pnpm gives a package that only development
     * dependencies bring in when it runs without `--prod`. [pnpmVersion] is the version of pnpm the metadata names as
     * the tool that wrote the file, null for no tool at all.
     */
    @Suppress("HttpUrlsUsage")
    fun json(
        tslibLicense: String? = "MIT",
        specVersion: String = "1.6",
        tslibDevelopmentOnly: Boolean = false,
        pnpmVersion: String? = "12.23.0",
    ): String {
        val tslibLicenses = tslibLicense?.let { """, "licenses": [ { "license": { "id": "$it" } } ]""" }.orEmpty()
        val tslibScope = if (tslibDevelopmentOnly) """, "scope": "excluded"""" else ""
        val tools = pnpmVersion?.let {
            """"tools": { "components": [ { "type": "application", "name": "pnpm", "version": "$it" } ] },"""
        }.orEmpty()
        return $$"""
        {
          "$schema": "http://cyclonedx.org/schema/bom-1.6.schema.json",
          "bomFormat": "CycloneDX",
          "specVersion": "$$specVersion",
          "serialNumber": "urn:uuid:3e671687-395b-41f5-a30f-a58921a69b79",
          "version": 1,
          "metadata": {
            "timestamp": "2026-12-02T10:00:00.000Z",
            $$tools
            "component": {
              "type": "library", "name": "hivemq-control-center", "version": "0.0.0",
              "purl": "$$ROOT", "bom-ref": "$$ROOT"
            }
          },
          "components": [
            {
              "type": "library", "group": "@dnd-kit", "name": "core", "version": "6.3.1",
              "purl": "$$CORE", "bom-ref": "$$CORE",
              "licenses": [ { "license": { "id": "MIT" } } ],
              "externalReferences": [
                {
                  "type": "distribution",
                  "url": "https://registry.npmjs.org/@dnd-kit/core/-/core-6.3.1.tgz",
                  "hashes": [ { "alg": "SHA-512", "content": "$$HASH" } ]
                },
                { "type": "vcs", "url": "git+https://github.com/clauderic/dnd-kit.git" }
              ]
            },
            {
              "type": "library", "group": "@hivemq", "name": "ui-library", "version": "2.0.7",
              "purl": "$$UI_LIBRARY", "bom-ref": "$$UI_LIBRARY"
            },
            {
              "type": "library", "group": "@hivemq", "name": "ui-theme", "version": "1.4.6",
              "purl": "$$UI_THEME", "bom-ref": "$$UI_THEME",
              "licenses": [ { "license": { "id": "Apache-2.0" } } ]
            },
            {
              "type": "library", "name": "react-is", "version": "16.13.1",
              "purl": "$$REACT_IS_16", "bom-ref": "$$REACT_IS_16",
              "licenses": [ { "license": { "id": "MIT" } } ]
            },
            {
              "type": "library", "name": "react-is", "version": "18.3.1",
              "purl": "$$REACT_IS_18", "bom-ref": "$$REACT_IS_18",
              "licenses": [ { "license": { "id": "MIT" } } ]
            },
            {
              "type": "library", "name": "tslib", "version": "2.8.1",
              "purl": "$$TSLIB", "bom-ref": "$$TSLIB"$$tslibScope$$tslibLicenses
            }
          ],
          "dependencies": [
            { "ref": "$$CORE", "dependsOn": [ "$$REACT_IS_18", "$$TSLIB" ] },
            { "ref": "$$UI_LIBRARY", "dependsOn": [ "$$UI_THEME", "$$REACT_IS_16" ] },
            { "ref": "$$UI_THEME", "dependsOn": [] },
            { "ref": "$$ROOT", "dependsOn": [ "$$CORE", "$$UI_LIBRARY", "$$UI_THEME" ] },
            { "ref": "$$REACT_IS_16", "dependsOn": [] },
            { "ref": "$$REACT_IS_18", "dependsOn": [] },
            { "ref": "$$TSLIB", "dependsOn": [] }
          ]
        }
        """.trimIndent()
    }

    /** The BOM [bom] with its components in reverse order, as pnpm writes them in another order on every run. */
    fun withComponentsReversed(bom: String = json()): String {
        val root = ObjectMapper().readTree(bom) as ObjectNode
        val components = root.get("components") as ArrayNode
        val reversed = components.toList().reversed()
        components.removeAll()
        reversed.forEach(components::add)
        return root.toPrettyString()
    }
}
