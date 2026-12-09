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

import com.fasterxml.jackson.databind.node.ObjectNode
import com.hivemq.tools.license.gradle.sbom.GenerateSbomTask
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.work.DisableCachingByDefault
import java.util.TreeMap

/**
 * What the tasks that read a CycloneDX BOM (or a pnpm license report) and resolve its licenses have in common.
 */
@DisableCachingByDefault(because = "Base class, the concrete tasks decide")
abstract class LicenseResolvingTask : DefaultTask() {

    @get:Input
    abstract val projectName: Property<String>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val dependencyLicense: RegularFileProperty

    /** Path in the build tree of the task that produces the BOM, used to tell where [dependencyLicense] came from. */
    @get:Internal
    abstract val dependencyLicenseTaskPath: Property<String>

    /** Absolute path of that task's output, so the origin is only reported when [dependencyLicense] is that file. */
    @get:Internal
    abstract val dependencyLicenseTaskOutput: Property<String>

    /** Records how the BOM task finished, so a failure can say where [dependencyLicense] came from. */
    @get:Internal
    abstract val taskOutcomes: Property<BomTaskOutcomeService>

    /** Group prefixes of the build's own modules: listed when in [allowedArtifacts], left out otherwise. */
    @get:Input
    abstract val ignoredGroupPrefixes: SetProperty<String>

    /** Own modules listed like third-party libraries, `group:name` or a package name, `*` matching anything. */
    @get:Input
    abstract val allowedArtifacts: SetProperty<String>

    @get:Input
    abstract val overriddenLicenses: MapProperty<String, String>

    /**
     * The license each module is used under by the build's decision, by module id, `group:name` or a package name;
     * `hivemqLicense.licenseDecisions` for the plugin's tasks but an SBOM task that sets `componentName`, a frontend
     * shipped as a folder, which starts empty. The task names the decided modules and the reasons in the build output,
     * as neither the reports nor the SBOM carry a reason.
     */
    @get:Input
    abstract val licenseDecisions: MapProperty<String, LicenseDecision>

    /** Decides that [module] is used under [license] for [reason], see [decide] with a URL. */
    fun decide(module: String, license: String, reason: String) = decide(module, license, reason, null)

    /**
     * Decides that [module], `group:name` or a package name, is used under [license] for [reason], with [url] as where
     * its terms are; adds the decision to [licenseDecisions], replacing an earlier one for the same module.
     */
    fun decide(module: String, license: String, reason: String, url: String?) {
        licenseDecisions.put(module, LicenseDecision(license, reason, url))
    }

    /**
     * `group:name` of the modules the host provides at runtime: left out of the report and the check unless public;
     * the SBOM keeps the first one on each path, identified only. The plugin sets it to the modules `hivemqProvided`
     * resolves for `checkApprovedLicenses`, `updateThirdPartyLicenses` and the SBOM tasks but one that sets
     * `componentName`, a frontend shipped as a folder; it is empty otherwise.
     */
    @get:Input
    abstract val providedModules: SetProperty<String>

    /**
     * CycloneDX BOMs whose packages join those of [dependencyLicense], as `pnpm sbom` writes them for a frontend the
     * jar bundles; `hivemqLicense.bundledBoms` for `checkApprovedLicenses` and the SBOM tasks but one that sets
     * `componentName`, a frontend shipped as a folder, empty otherwise.
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val bundledBoms: ConfigurableFileCollection

    /**
     * How many files [bundledBoms] lists, an input of its own: the fingerprint of [bundledBoms] skips a path that does
     * not exist, so without it a misspelled path would leave the task up to date instead of failing it.
     */
    @get:Input
    val bundledBomCount: Int
        get() = bundledBoms.files.size

    /**
     * Whether the build declares bundled BOMs, that is whether `hivemqLicense.bundledBoms` names any file or
     * configuration, for the license tasks the plugin configures; false for any other. It counts the declared sources,
     * not their files, so one without files counts too: counting files would resolve the configurations and make every
     * license task run the tasks that write them. Unless [reportsEveryUnusedDecision], a license decision on a package
     * name that matches nothing in an input without npm packages is then left for the tasks that read those BOMs, and
     * fails otherwise, as a mistyped Java module id reads as a package name.
     */
    @get:Input
    internal abstract val buildDeclaresBundledBoms: Property<Boolean>

    init {
        buildDeclaresBundledBoms.convention(false)
    }

    /**
     * The licenses of the dependencies, with the packages of [bundledBoms] joined to those of [dependencyLicense], or a
     * failure that lists every license problem; tells the decided modules it resolved, with the reasons, and passes
     * the resolver's notice that pnpm's license list is superseded to the build log. A decision that matches nothing,
     * which the resolver accepts in the cases [reportsEveryUnusedDecision] names, is not told.
     */
    protected fun resolveLicenses(): TreeMap<Coordinates, ResolvedDependency> =
        tellDecisions(LicenseResolver.resolveLicenses(settings()))

    /**
     * [resolveLicenses] for [joined], the BOM of [dependencyLicense] with the [bundledBoms] joined to it already, as
     * `generateSbom` joins them once for the SBOM and for the check; see [LicenseResolver.resolveJoinedLicenses].
     */
    internal fun resolveJoinedLicenses(joined: ObjectNode): TreeMap<Coordinates, ResolvedDependency> =
        tellDecisions(LicenseResolver.resolveJoinedLicenses(joined, settings()))

    /** The inputs of the resolution, read when the task runs. */
    private fun settings() = LicenseResolver.Settings(
        dependencyLicenseFile = dependencyLicense.get().asFile.absoluteFile,
        ignoredGroupPrefixes = ignoredGroupPrefixes.get(),
        allowedArtifacts = allowedArtifacts.get(),
        overriddenLicenses = overriddenLicenses.get(),
        providedModules = providedModules.get(),
        dependencyLicenseOrigin = ::dependencyLicenseOrigin,
        licenseDecisions = licenseDecisions.get(),
        bundledBomFiles = bundledBoms.files.toList(),
        notice = { logger.lifecycle("Task '$path' $it") },
        reportEveryUnusedDecision = reportsEveryUnusedDecision(),
        buildDeclaresBundledBoms = buildDeclaresBundledBoms.get(),
    )

    /** Tells the decided modules among [entries], with the reasons, in the build log, and returns [entries]. */
    private fun tellDecisions(
        entries: TreeMap<Coordinates, ResolvedDependency>,
    ): TreeMap<Coordinates, ResolvedDependency> {
        val decisions = licenseDecisions.get()
        // one version of each decided module, the first in the order of the result
        val firstByModule = mutableMapOf<String, ResolvedDependency>()
        for (dependency in entries.values) {
            val module = dependency.coordinates.moduleId
            if (module in decisions) firstByModule.putIfAbsent(module, dependency)
        }
        val used = decisions.toSortedMap().mapNotNull { (module, decision) ->
            val resolved = firstByModule[module] ?: return@mapNotNull null
            "$module under ${resolved.licenses.single().id} (${decision.reason})"
        }
        if (used.isNotEmpty()) {
            logger.lifecycle("Task '$path' uses the license decisions the build declares: " + used.joinToString("; "))
        }
        return entries
    }

    /**
     * Whether every license decision that matches no dependency fails the task; false here, so one fails only when the
     * input, with the bundled BOMs joined, holds a module of its form: an npm package for a package name, a component
     * that is no npm package for `group:name`; one on a package name fails as well when the build declares no bundled
     * BOMs ([buildDeclaresBundledBoms]), so that a Java module id with a dot in place of the colon, which reads as a
     * package name, fails every task of a build without npm packages. Every license task the plugin configures but the
     * SBOM task of a frontend shipped as a folder gets the build's decisions, while `hivemqLicense.bundledBoms` reaches
     * `checkApprovedLicenses` and the SBOM tasks only, and a second SBOM task may set it aside, so a decision may
     * match nothing in one of them. [CheckApprovedLicensesTask.reportsEveryUnusedDecision] returns true: the plugin's
     * `checkApprovedLicenses` reads the jar's BOM and every bundled BOM, which covers every decision the extension
     * holds, as one on a package of a frontend shipped as a folder goes on that frontend's own tasks, so a stale or
     * mistyped key still fails there. [GenerateSbomTask.reportsEveryUnusedDecision] returns true for a task that sets
     * `componentName`, which holds only the decisions the build sets on it.
     */
    protected open fun reportsEveryUnusedDecision(): Boolean = false

    private fun dependencyLicenseOrigin(): String? {
        val taskPath = dependencyLicenseTaskPath.orNull ?: return null
        val taskOutput = dependencyLicenseTaskOutput.orNull ?: return null
        if (dependencyLicense.get().asFile.absolutePath != taskOutput) return null
        return taskOutcomes.orNull?.originOf(taskPath)
    }
}
