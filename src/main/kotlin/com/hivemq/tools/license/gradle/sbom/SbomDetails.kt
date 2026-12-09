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

import com.hivemq.tools.license.gradle.Coordinates

/** What the build knows about the SBOM's component and its dependencies beyond what CycloneDX writes. */
internal data class SbomDetails(
    /** Name of the organisation that created the SBOM and ships the component, e.g. "HiveMQ GmbH". */
    val creatorName: String,
    /** Email address or URL of that organisation. */
    val creator: String,
    /** File name of the shipped top-level artifact, null when unknown. */
    val artifactFileName: String?,
    /**
     * File name of every resolved component, by the `group:name:version` that [Coordinates.toString] writes
     * (`name:version` for an npm package, which gets no file name), for example `org.slf4j:slf4j-api:2.0.16` to
     * `slf4j-api-2.0.16.jar`.
     */
    val componentFileNames: Map<String, String>,
    /**
     * Our reviewed license, keyed like [componentFileNames], of every version of each module the license tasks
     * resolve, and of every version of a module a license decision covers, except an identified component in a version
     * they did not resolve: the elected licenses, the one a license decision names, or one expression in place of the
     * declared licenses, see [ConcludedLicense.forComponents].
     */
    val concludedLicenses: Map<String, ConcludedLicense>,
    /**
     * Why the dependency graph is not complete, one reason per finding, such as a file dependency or a module that
     * could not be resolved, or a gap the build declares; empty when it is complete.
     */
    val incompleteReasons: List<String>,
    /**
     * The `bom-ref`s of the components the host provides and this SBOM only identifies: their file and their
     * dependencies are the host's to describe, so they get no file description and the graph is not complete for them.
     */
    val identifiedComponents: Set<String> = emptySet(),
    /** The license of the top-level component, the build's own; null to leave the licenses the BOM gives it. */
    val license: OwnLicense? = null,
)
