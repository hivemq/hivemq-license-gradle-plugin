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

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.node.ObjectNode
import com.hivemq.tools.license.gradle.LicenseResolvingTask
import com.hivemq.tools.license.gradle.OwnModules
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.io.File

// the license inputs, as the messages name them: with the hivemqLicense property each takes its default from
private val licenseInputs = OwnLicense.Inputs(
    "licenseName (hivemqLicense.sbomLicenseName)",
    "licenseUrl (hivemqLicense.sbomLicenseUrl)",
    "licenseText (hivemqLicense.sbomLicenseText)",
    "; licenseUrl and licenseText take hivemqLicense.sbomLicenseUrl and sbomLicenseText only while licenseName is " +
        "hivemqLicense.sbomLicenseName",
)

/**
 * Writes a reproducible CycloneDX SBOM, with the fields [SbomEnricher] adds, from the JSON BOM in [dependencyLicense];
 * see [SbomNormalizer]. Fails like `checkApprovedLicenses` on a license problem, writing no SBOM; leaves out the
 * internal modules ([OwnModules]) and the provided ones but for the first on each path, which stays identified. The
 * packages of the [bundledBoms] join the BOM's as dependencies of the top-level component. Every instance gets the
 * `generateSbom` defaults, so a second one sets only what differs, usually [artifactFileName]; one that sets
 * [componentName] gets none of those that describe the jar, nor the extension's license decisions and overrides.
 */
@DisableCachingByDefault(because = "Rewriting one file is cheaper than a cache round trip")
abstract class GenerateSbomTask : LicenseResolvingTask() {

    /**
     * An ISO 8601 instant in UTC such as `2026-01-02T03:04:05Z`, anything else fails the task; written as
     * `metadata.timestamp`.
     */
    @get:Input
    abstract val timestamp: Property<String>

    /**
     * Written as the `vcs` and the `source-distribution` reference, canonicalized first by [SbomNormalizer]; without a
     * value the SBOM has neither. A task input, which Gradle keeps in its history, so it must not contain credentials.
     */
    @get:Input
    @get:Optional
    abstract val vcsUrl: Property<String>

    /** Name of the organisation that creates the SBOM and ships the component, written as its manufacturer. */
    @get:Input
    abstract val creatorName: Property<String>

    /**
     * Email address or http(s) URL of that organisation, anything else fails the task; BSI TR-03183-2 wants a contact
     * for the SBOM's creator.
     */
    @get:Input
    abstract val creator: Property<String>

    /**
     * File name of the shipped top-level artifact, left out of the SBOM when unknown;
     * `hivemqLicense.sbomArtifactFileName` by default, except for a task that sets [componentName], which describes no
     * jar.
     */
    @get:Input
    @get:Optional
    abstract val artifactFileName: Property<String>

    /**
     * Name of what ships when the BOM's top-level component is an npm package, the frontend's own one, rather than the
     * deliverable, as for a frontend shipped as a folder: the top-level component takes this name and
     * [componentVersion], and the file is named after it. Set both or neither; a BOM of any other kind fails with them,
     * and so do [bundledBoms] that the task adds, as a frontend shipped as a folder bundles nothing. A task that sets
     * it gets none of the plugin's defaults for [artifactFileName], [componentFileNames], [incompleteReasons],
     * [declaredIncompleteReasons], [bundledBoms] and [providedModules], which describe the jar and its host, nor the
     * extension's [licenseDecisions] and [overriddenLicenses], which cover the jar and what it bundles; it sets its
     * own.
     */
    @get:Input
    @get:Optional
    abstract val componentName: Property<String>

    /** Version of what ships, see [componentName]. */
    @get:Input
    @get:Optional
    abstract val componentVersion: Property<String>

    /**
     * The license of the top-level component, the build's own: an SPDX license id such as `Apache-2.0`, or a
     * `LicenseRef-` for terms of the build's own, such as `LicenseRef-HiveMQ-Subscription-Agreement`, written with
     * [licenseUrl] and [licenseText] as its declared and its concluded license in place of the licenses the BOM gives
     * it, see [OwnLicense]; `hivemqLicense.sbomLicenseName` by default. Both name and URL or neither; one of the two
     * alone, a blank name, an SPDX license exception or a name of another form fails the task, and so does a BOM
     * without a top-level component to carry the license. Without them the top-level component keeps the licenses the
     * BOM gives it, if any; a task that sets [componentName] replaces the top-level component and keeps none.
     */
    @get:Input
    @get:Optional
    abstract val licenseName: Property<String>

    /**
     * Absolute http(s) URL of the terms [licenseName] names, anything else fails the task. By default
     * `hivemqLicense.sbomLicenseUrl`, but only while [licenseName] is `hivemqLicense.sbomLicenseName`: a task under
     * other terms sets name and URL, and the text if any, itself.
     */
    @get:Input
    @get:Optional
    abstract val licenseUrl: Property<String>

    /**
     * The text of the terms [licenseName] names, or a statement of them, written into both license objects as plain
     * text; a text without a name, or a blank one, fails the task. By default `hivemqLicense.sbomLicenseText`, but only
     * while [licenseName] is `hivemqLicense.sbomLicenseName`, like [licenseUrl].
     */
    @get:Input
    @get:Optional
    abstract val licenseText: Property<String>

    /**
     * `group:name:version` to file name of the resolved components, for the per-component file description; empty by
     * default for a task that sets [componentName].
     */
    @get:Input
    abstract val componentFileNames: MapProperty<String, String>

    /**
     * Why the dependency graph is not complete, such as a file dependency or a module that could not be resolved,
     * both of which CycloneDX leaves out of the BOM; empty means complete. The plugin finds them in the configurations
     * the BOM is built from, except for a task that sets [componentName]. Setting it leaves [declaredIncompleteReasons]
     * alone.
     */
    @get:Input
    abstract val incompleteReasons: ListProperty<String>

    /**
     * Gaps the build declares because the plugin cannot detect them, such as content the jar bundles from a separate
     * build that no BOM describes; `hivemqLicense.sbomIncompleteReasons` by default, empty for a task that sets
     * [componentName]. Any of them makes the graph incomplete like [incompleteReasons] does, told with its text in
     * place of the warning, and a blank one fails the task.
     */
    @get:Input
    abstract val declaredIncompleteReasons: ListProperty<String>

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    /**
     * True for a task that sets [componentName], a frontend shipped as a folder: it takes none of the extension's
     * decisions, so every decision it holds is one the build set on it, and one that matches nothing is stale or
     * mistyped. False otherwise, see [LicenseResolvingTask.reportsEveryUnusedDecision].
     */
    override fun reportsEveryUnusedDecision(): Boolean = componentName.isPresent

    @TaskAction
    protected fun run() {
        val bomFile = dependencyLicense.get().asFile
        val sbomFile = outputFile.get().asFile
        val reasons = incompleteReasons.get()
        val declaredReasons = declaredIncompleteReasons.get()
        // a blank reason would turn the graph incomplete without saying why
        if (declaredReasons.any { it.isBlank() }) {
            throw GradleException(
                "Task '$path' got a blank declared incomplete reason (hivemqLicense.sbomIncompleteReasons): " +
                    "$declaredReasons"
            )
        }
        val instant = SbomTimestamp.parse(path, timestamp.get())
        val license = OwnLicense.of(
            licenseName.orNull, licenseUrl.orNull, licenseText.orNull, licenseInputs,
        ) { problem -> throw GradleException("Task '$path' $problem") }
        val provided = providedModules.get()
        val own = OwnModules(ignoredGroupPrefixes.get(), allowedArtifacts.get())
        val normalized = try {
            // before the license resolver, so a file that is not a JSON object gets the reader's message, not the raw
            // one of the resolver; filter, enricher and normalizer then work on this one tree
            val root = BomJson.read(bomFile.readBytes())
            val deliverable = deliverableOf(root)
            // without the graph nobody can tell which provided components the shipped code depends on directly
            val hasProvided = BomFilter.components(root).any { BomFilter.moduleIdOf(it) in provided }
            val hasGraph = root.get("dependencies")?.let { it.isArray && !it.isEmpty } == true
            if (hasProvided && !hasGraph) {
                throw SbomException("The BOM has no dependency graph, needed to identify the modules the host provides")
            }
            // before the join, which wants this spec version of the bundled BOMs, even one the enricher rejects
            SbomEnricher.requireSpecVersion(root)
            // the content the jar bundles joins first, so the filter, the enricher and the normalizer treat it alike
            NpmBoms.joinFiles(root, bundledBoms.files)
            // before the rename, which relies on its shape check of a frontend's BOM, and as it counts the frontend's
            // own package among the kinds of module; a license problem fails as in checkApprovedLicenses, unwrapped
            val resolved = try {
                resolveJoinedLicenses(root).values
            } catch (e: SbomException) {
                // the shape check names the file already, so not wrapped in the message that names it again
                throw GradleException(e.message.orEmpty(), e)
            }
            // before the rename, so that a reference to the frontend's own package cannot stay unnoticed either
            val refsBefore = BomFilter.refsIn(root)
            deliverable?.let { (name, version) ->
                // after the shape check, so that its messages point into the file as pnpm wrote it
                NpmBoms.sortComponents(root)
                NpmBoms.replaceTopLevel(root, name, version)
            }
            // the shipped artifact contains nothing the host provides at runtime, so neither does its SBOM, except the
            // first provided component on each path: identified, so the host's SBOM continues from it (TR-03183-2 5.1)
            val identified = BomFilter.keepShipped(root, own, provided) { tree, isProvided ->
                val refs = BomFilter.directlyDependedOn(tree, isProvided)
                val isIdentified = { component: ObjectNode -> BomFilter.refOf(component)?.let { it in refs } == true }
                isIdentified
            }
            val identifiedRefs = identified.mapNotNullTo(sortedSetOf(), BomFilter::refOf)
            // identified only: the host's SBOM describes it, here it depends on nothing and ships no file
            BomFilter.detachComponents(root, identifiedRefs)
            BomFilter.removeProperties(root, identifiedRefs, "bsi:component:")
            // a reference from a place the filter does not rewrite would name what the SBOM left out
            requireNoDanglingReferences(
                root, refsBefore, "something the SBOM leaves out, from a place the plugin does not rewrite"
            )
            val concluded = ConcludedLicense.forComponents(resolved, root, identifiedRefs)
            val details = SbomDetails(
                creatorName = creatorName.get(),
                creator = creator.get(),
                artifactFileName = artifactFileName.orNull,
                componentFileNames = componentFileNames.get(),
                concludedLicenses = concluded,
                incompleteReasons = reasons + declaredReasons,
                identifiedComponents = identifiedRefs,
                license = license,
            )
            val refsBeforeEnrichment = BomFilter.refsIn(root)
            val enriched = SbomEnricher.enrich(root, details)
            // the enricher replaces or removes some objects whole, such as declared licenses, bom-refs included
            requireNoDanglingReferences(
                enriched, refsBeforeEnrichment,
                "an object the SBOM replaces or removes, such as a declared license entry of a component concluded " +
                    "as one expression, a concluded license the BOM already carries, or a license of the top-level " +
                    "component, which licenseName replaces",
            )
            SbomNormalizer.normalize(enriched, instant, vcsUrl.orNull)
        } catch (e: SbomException) {
            throw cannotWrite(bomFile, e)
        } catch (e: JsonProcessingException) {
            // valid JSON the license resolver cannot map, such as a component without a name
            throw cannotWrite(bomFile, e)
        }
        sbomFile.writeBytes(normalized)
        // the detected gaps warn; the declared ones are the build's own, so they are told, with the reasons the SBOM
        // cannot carry
        if (reasons.isNotEmpty()) {
            // the SBOM says so too, but nobody reads it during the build
            logger.warn(
                "The SBOM of project '${projectPath()}' declares its dependency graph incomplete: " +
                    reasons.joinToString("; ")
            )
        }
        if (declaredReasons.isNotEmpty()) {
            logger.lifecycle(
                "The SBOM of project '${projectPath()}' is incomplete for the reasons the build declares: " +
                    declaredReasons.joinToString("; ")
            )
        }
    }

    /**
     * The name and version of the deliverable, [componentName] and [componentVersion], when the top-level component of
     * [root] is an npm package, the frontend's own one, which is not what ships; null for any other BOM, whose
     * top-level component names the deliverable itself. Leaves the shape of a frontend's BOM to the license
     * resolution, which checks it with [NpmBoms.requireShape], naming the file, before the top-level component is
     * renamed. Throws [SbomException] when only one of the two is set or one is blank, naming which, when they are
     * missing for a frontend's BOM or set for any other, and when [bundledBoms] holds a file next to them: a frontend
     * shipped as a folder bundles nothing.
     */
    private fun deliverableOf(root: ObjectNode): Pair<String, String>? {
        val name = componentName.orNull
        val version = componentVersion.orNull
        if ((name == null) != (version == null)) {
            throw SbomException("Task '$path' sets only one of componentName and componentVersion: set both")
        }
        val blank = listOfNotNull(
            "componentName".takeIf { name?.isBlank() == true },
            "componentVersion".takeIf { version?.isBlank() == true },
        )
        if (blank.isNotEmpty()) {
            throw SbomException(
                "Task '$path' sets a blank ${blank.joinToString(" and ")}: set the name and version of the deliverable"
            )
        }
        val topName = root.path("metadata").path("component").path("name").asText()
        if (!NpmBoms.hasNpmRoot(root)) {
            if (name == null) return null
            throw SbomException(
                "Task '$path' sets componentName and componentVersion, which name the deliverable of a BOM whose " +
                    "top-level component is an npm package, but this BOM's is '$topName': remove them"
            )
        }
        if (name == null || version == null) {
            throw SbomException(
                "The BOM's top-level component is the npm package '$topName', not what ships: set componentName and " +
                    "componentVersion of task '$path' to the name and version of the deliverable"
            )
        }
        // the plugin gives such a task none of hivemqLicense.bundledBoms, so these are the task's own
        val bundled = bundledBoms.files
        if (bundled.isNotEmpty()) {
            throw SbomException(
                "Task '$path' sets componentName, which names a frontend shipped as a folder, but its bundledBoms " +
                    "holds ${bundled.joinToString { "'${it.absolutePath}'" }}: a frontend shipped as a folder " +
                    "bundles nothing, so remove them from the task"
            )
        }
        return name to version
    }

    /**
     * Fails when a text in [root] still equals a `bom-ref` of [before] that [root] no longer holds; the message names
     * [what] and where.
     */
    private fun requireNoDanglingReferences(root: ObjectNode, before: Set<String>, what: String) {
        val dangling = BomFilter.referencesTo(root, before - BomFilter.refsIn(root))
        if (dangling.isEmpty()) return
        throw SbomException(
            "The BOM refers to $what: " + dangling.entries.joinToString { (pointer, ref) -> "$pointer ($ref)" }
        )
    }

    private fun cannotWrite(bomFile: File, cause: Exception) =
        GradleException("Cannot write an SBOM from '$bomFile': ${cause.message}", cause)

    // the task's path starts with its project's path; the configuration cache forbids reading the project here
    private fun projectPath() = path.substringBeforeLast(':').ifEmpty { ":" }
}
