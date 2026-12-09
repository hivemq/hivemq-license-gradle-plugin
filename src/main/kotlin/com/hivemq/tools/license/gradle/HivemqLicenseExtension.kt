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

import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import java.time.Instant

interface HivemqLicenseExtension {
    val projectName: Property<String>
    val thirdPartyLicenseDirectory: DirectoryProperty
    /**
     * Group prefixes of the build's own modules, `com.hivemq` by default; an npm package, from a pnpm report or a BOM
     * with `pkg:npm` purls, is matched by its package name, `@hivemq/` for example. A module under them is listed when
     * [allowedArtifacts] matches it and left out otherwise, its dependencies attached to the dependant; one that may be
     * public (declares a license, or has incomplete Maven metadata) fails the build unless listed; npm packages and
     * projects never do.
     */
    val ignoredGroupPrefixes: SetProperty<String>

    /**
     * Own modules listed like third-party libraries, as `group:name` or a package name, where `*` matches anything;
     * HiveMQ's libraries on Maven Central by default. Add to the set, `set` replaces the defaults.
     */
    val allowedArtifacts: SetProperty<String>

    val additionalConfigurations: SetProperty<String>
    val overriddenLicenses: MapProperty<String, String>

    /**
     * The license each module is used under by the build's decision, by module id, `group:name` or the package name of
     * an npm package, for every version of the module; empty by default, filled by [decide]. A decided module passes
     * `checkApprovedLicenses`, the reports list the decided license and `generateSbom` writes it as the concluded one
     * (except for an identified component in a version the reports do not list), whatever the approved list, the
     * built-in licenses and expressions or the module's declared licenses would give. The license is an SPDX id on the
     * SPDX license list that the module declares as one way to use it, compared in canonical form, or a `LicenseRef-`
     * for terms of our own; anything else, a blank reason, a URL that is not an absolute http(s) one, an
     * [overriddenLicenses] entry for the same module and a decision for a module whose license is not checked fail
     * those tasks; `checkApprovedLicenses` reports every decision that matches nothing, the other tasks only one whose
     * form their input holds, an npm package for a package name and any other component for `group:name`, as
     * `updateThirdPartyLicenses` does not read [bundledBoms], and one on a package name also when [bundledBoms] names
     * nothing, so that a mistyped Java module id fails them. A `GenerateSbomTask` that sets `componentName`, a frontend
     * shipped as a folder, takes neither these decisions nor [overriddenLicenses]: the folder's go on its own tasks.
     */
    val licenseDecisions: MapProperty<String, LicenseDecision>

    /** Decides that the module [module] is used under [license] for [reason], see [decide] with a URL. */
    fun decide(module: String, license: String, reason: String)

    /**
     * Decides that the module [module], `group:name` or the package name of an npm package, is used under [license]
     * for [reason], with [url] as where its terms are; adds the decision to [licenseDecisions], replacing an earlier
     * one for the same module.
     */
    fun decide(module: String, license: String, reason: String, url: String?)

    /**
     * File name of the SBOM written by `generateSbom`, without the `.cdx.json` suffix; the project name by default. A
     * blank name, or one with `/` or `\`, fails the build.
     */
    val sbomName: Property<String>

    /**
     * `metadata.timestamp` of that SBOM and of the one every `MergeSbomsTask` writes, unless it sets its own
     * `timestamp`. Defaults to `SOURCE_DATE_EPOCH`, else the time of the repository's HEAD commit (`git log -1`), else
     * the current time with a warning. It needs a four-digit year.
     */
    val sbomTimestamp: Property<Instant>

    /**
     * Who creates the SBOM and ships the component, written as the manufacturer of that SBOM and of the one every
     * `MergeSbomsTask` writes, unless it sets its own `creatorName`; "HiveMQ GmbH" by default.
     */
    val sbomCreatorName: Property<String>

    /**
     * Email address or http(s) URL of that organisation, anything else fails `generateSbom` and every
     * `MergeSbomsTask`; `security@hivemq.com` by default.
     */
    val sbomCreator: Property<String>

    /**
     * The license of the build's own component, written as the declared and the concluded license of the top-level
     * component of the SBOM `generateSbom` writes, unless a `GenerateSbomTask` sets its own `licenseName`: an SPDX
     * license id such as `Apache-2.0`, or a `LicenseRef-` for terms of the build's own, such as
     * `LicenseRef-HiveMQ-Subscription-Agreement`. It needs [sbomLicenseUrl]; a blank name, an SPDX license exception or
     * a name of another form fails `generateSbom`, as does a BOM without a top-level component to carry it. No default:
     * without it the plugin writes no license on the top-level component. A `MergeSbomsTask` does not take it, as a
     * product may be under other terms than the project that assembles it.
     */
    val sbomLicenseName: Property<String>

    /**
     * Absolute http(s) URL of the terms [sbomLicenseName] names, anything else fails `generateSbom`, as does a URL
     * without a name; no default. A `GenerateSbomTask` takes it only while its `licenseName` is [sbomLicenseName]: a
     * task under other terms sets name and URL, and the text if any, itself.
     */
    val sbomLicenseUrl: Property<String>

    /**
     * The text of those terms, or a statement of them, written into both license objects as plain text; a text without
     * [sbomLicenseName], or a blank one, fails `generateSbom`. No default. A `GenerateSbomTask` takes it only while its
     * `licenseName` is [sbomLicenseName], like [sbomLicenseUrl].
     */
    val sbomLicenseText: Property<String>

    /**
     * File name of the shipped top-level artifact, left out of the SBOM without a value; the default, only with the
     * `java` plugin, is the archive file name of the `jar` task, or of `shadowJar` when the Shadow plugin is applied.
     * A `GenerateSbomTask` that sets `componentName`, a frontend shipped as a folder, does not take it.
     */
    val sbomArtifactFileName: Property<String>

    /**
     * Gaps in the SBOM's dependency graph that the plugin cannot detect, such as content that a separate build
     * produces, the jar bundles and no BOM describes; any reason makes every `GenerateSbomTask` that keeps its default
     * `declaredIncompleteReasons` declare the graph `incomplete` and tell the reasons in place of a warning, a blank
     * one fails it; one that sets `componentName`, a frontend shipped as a folder, does not take them. Empty by
     * default.
     */
    val sbomIncompleteReasons: ListProperty<String>

    /**
     * CycloneDX BOMs of content the jar bundles that Gradle does not resolve, such as a frontend that
     * `pnpm sbom --sbom-format cyclonedx --sbom-spec-version 1.6 --prod` describes: `checkApprovedLicenses` checks
     * their packages and every SBOM task lists them as dependencies of the jar, except one that sets `componentName`, a
     * frontend shipped as a folder, which gets none. Empty by default.
     */
    val bundledBoms: ConfigurableFileCollection
}
