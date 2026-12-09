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
import com.hivemq.tools.license.gradle.HivemqLicenseExtension
import com.hivemq.tools.license.gradle.HivemqLicensePlugin.Companion.BOM_TASK_NAME
import com.hivemq.tools.license.gradle.HivemqLicensePlugin.Companion.SBOM_CATEGORY
import com.hivemq.tools.license.gradle.HivemqLicensePlugin.Companion.SBOM_CONFIGURATION_NAME
import com.hivemq.tools.license.gradle.HivemqLicensePlugin.Companion.SBOM_TASK_NAME
import com.hivemq.tools.license.gradle.HivemqLicensePlugin.Companion.TASK_GROUP
import com.hivemq.tools.license.gradle.HivemqLicensePlugin.Companion.WRAPPER_CONFIGURATION_PREFIX
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.ConfigurationContainer
import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.artifacts.result.UnresolvedDependencyResult
import org.gradle.api.attributes.Category
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.bundling.Jar
import org.gradle.util.GradleVersion

/**
 * The SBOM part of the plugin: the `sbom*` conventions, the `generateSbom` task, the `sbomElements` variant and the
 * conventions of every [MergeSbomsTask].
 */
internal object SbomWiring {

    // 8.1.1 and older answer only to the legacy id, 8.3.0 only to the new one, later releases to both
    private val shadowPluginIds = listOf("com.gradleup.shadow", "com.github.johnrengelman.shadow")

    /**
     * Sets the defaults, also of every [GenerateSbomTask] and [MergeSbomsTask], and registers `generateSbom` and the
     * variant. The caller sets the BOM and the license inputs of every [GenerateSbomTask], as for the other license
     * tasks. The SBOM describes the files and the completeness of [bomConfigurationNames], the configurations the BOM
     * is built from.
     */
    fun register(
        project: Project,
        extension: HivemqLicenseExtension,
        bomConfigurationNames: Provider<List<String>>,
    ) {
        extension.sbomName.convention(project.name)
        extension.sbomTimestamp.convention(
            project.providers.of(SbomTimestampSource::class.java) {
                parameters.sourceDateEpoch.set(project.providers.environmentVariable("SOURCE_DATE_EPOCH"))
                parameters.projectDirectory.set(project.layout.projectDirectory)
                parameters.projectPath.set(project.path)
            }
        )
        extension.sbomCreatorName.convention("HiveMQ GmbH")
        extension.sbomCreator.convention("security@hivemq.com")
        project.pluginManager.withPlugin("java") {
            extension.sbomArtifactFileName.convention(archiveFileName(project, "jar"))
            // nested so it runs after the jar convention in every plugin order; the Shadow plugin's jar is what ships
            for (shadowId in shadowPluginIds) {
                project.pluginManager.withPlugin(shadowId) {
                    extension.sbomArtifactFileName.convention(archiveFileName(project, "shadowJar"))
                }
            }
        }

        // as text, because Gradle 8's configuration cache cannot store an Instant
        val timestampText = extension.sbomTimestamp.map { it.toString() }
        // one value source for every SBOM task of the project, so git runs once and a warning is logged once
        val projectVcsUrl = project.providers.of(SbomVcsUrlSource::class.java) {
            parameters.projectDirectory.set(project.layout.projectDirectory)
            parameters.projectPath.set(project.path)
        }
        val namesReadByBomTask = configurationNamesReadBy(bomConfigurationNames, project.configurations)
        val projectComponentFileNames = resolvedComponentFileNames(project, namesReadByBomTask)
        val projectIncompleteReasons = incompleteGraphReasons(project, namesReadByBomTask)
        val noValue = project.provider<String> { null }

        // every merge task a build registers gets the same defaults as generateSbom, whatever the plugin order
        project.tasks.withType(MergeSbomsTask::class.java).configureEach {
            group = TASK_GROUP
            description =
                "Merges the SBOMs of the parts of a deliverable into the product SBOM (<productName>.cdx.json)."
            timestamp.convention(timestampText)
            vcsUrl.convention(projectVcsUrl)
            creatorName.convention(extension.sbomCreatorName)
            creator.convention(extension.sbomCreator)
            val taskPath = path
            val taskName = name
            outputFile.convention(
                project.layout.buildDirectory.file(productName.map { mergeOutputPath(taskPath, taskName, it) })
            )
        }

        // locals, so that the providers below capture no extension the configuration cache would have to store
        val projectArtifactFileName = extension.sbomArtifactFileName
        val projectLicenseUrl = extension.sbomLicenseUrl
        val projectLicenseText = extension.sbomLicenseText

        // the scalars as conventions, so a set wins in any order; the collections as values, so a later add or put
        // extends the plugin's value instead of discarding a convention, and a later set replaces it
        project.tasks.withType(GenerateSbomTask::class.java).configureEach {
            timestamp.convention(timestampText)
            vcsUrl.convention(projectVcsUrl)
            creatorName.convention(extension.sbomCreatorName)
            creator.convention(extension.sbomCreator)
            // a task that names a frontend shipped as a folder (componentName) describes no jar, so it gets none of
            // the jar's file name, the files of its dependencies (resolving its classpath) and the gaps of the jar
            val describesJar = componentName.map { false }.orElse(true)
            artifactFileName.convention(describesJar.flatMap { if (it) projectArtifactFileName else noValue })
            componentFileNames.set(componentName.map { emptyMap<String, String>() }.orElse(projectComponentFileNames))
            incompleteReasons.set(componentName.map { emptyList<String>() }.orElse(projectIncompleteReasons))
            declaredIncompleteReasons.set(
                componentName.map { emptyList<String>() }.orElse(extension.sbomIncompleteReasons)
            )
            // the license is the build's own, so a frontend folder takes it too
            licenseName.convention(extension.sbomLicenseName)
            // the URL and the text belong to the project's license, so a task under other terms gets neither; no name
            // on either side counts as the same, so that a URL or a text without a name still fails the task
            val taskNames = licenseName.map { listOf(it) }.orElse(emptyList())
            val projectNames = extension.sbomLicenseName.map { listOf(it) }.orElse(emptyList())
            val projectLicense = taskNames.zip(projectNames) { task, own -> task == own }
            licenseUrl.convention(projectLicense.flatMap { if (it) projectLicenseUrl else noValue })
            licenseText.convention(projectLicense.flatMap { if (it) projectLicenseText else noValue })
            val taskName = name
            val taskPath = path
            // named after componentName when the task names the deliverable, else after hivemqLicense.sbomName
            outputFile.convention(
                project.layout.buildDirectory.file(
                    componentName.map { sbomOutputPath(taskName, it, "The componentName of task '$taskPath'") }
                        .orElse(extension.sbomName.map { sbomOutputPath(taskName, it, "hivemqLicense.sbomName") })
                )
            )
        }

        val generateSbom = project.tasks.register(SBOM_TASK_NAME, GenerateSbomTask::class.java) {
            group = TASK_GROUP
            description = "Writes a reproducible CycloneDX SBOM (<sbomName>.cdx.json) from the $BOM_TASK_NAME output."
        }

        // Without the java plugin, an attributed consumable configuration would switch the project's consumers from
        // the default configuration to attribute matching, which then finds no library.
        project.pluginManager.withPlugin("java") {
            // other projects, or included builds, collect the SBOM through this variant, by its Category attribute
            project.configurations.create(SBOM_CONFIGURATION_NAME) {
                isCanBeConsumed = true
                isCanBeResolved = false
                // Gradle 8 lets assemble build the artifacts of every visible configuration, Gradle 9 does not
                if (GradleVersion.current().baseVersion < GradleVersion.version("9.0")) {
                    @Suppress("DEPRECATION")
                    isVisible = false
                }
                attributes.attribute(
                    Category.CATEGORY_ATTRIBUTE,
                    project.objects.named(Category::class.java, SBOM_CATEGORY)
                )
                outgoing.artifact(generateSbom.flatMap { it.outputFile })
            }
        }
    }

    /**
     * The [names] of configurations that exist and can be resolved, the ones the BOM task reads, as CycloneDX skips
     * the others. Looked up lazily, as the wrappers exist only after evaluation.
     */
    private fun configurationNamesReadBy(
        names: Provider<List<String>>,
        configurations: ConfigurationContainer,
    ): Provider<List<String>> =
        names.map { it.filter { name -> configurations.findByName(name)?.isCanBeResolved == true } }

    /**
     * The archive file name of the [Jar] task [taskName], looked up when the value is read: Shadow registers
     * `shadowJar` only once it sees the `java` plugin, so the task may not exist yet when the callbacks above run.
     */
    private fun archiveFileName(project: Project, taskName: String): Provider<String> {
        val tasks = project.tasks
        return project.provider { taskName }
            .flatMap { tasks.named(it, Jar::class.java).flatMap { jar -> jar.archiveFileName } }
    }

    /**
     * `group:name:version` to file name of the module artifacts of the configurations the BOM is built from; like
     * [configurationNamesReadBy], it looks them up when Gradle queries the value.
     */
    private fun resolvedComponentFileNames(
        project: Project,
        bomConfigurationNames: Provider<List<String>>,
    ): Provider<Map<String, String>> {
        val configurations = project.configurations
        val noArtifacts = project.provider { emptyList<ResolvedArtifactResult>() }
        return bomConfigurationNames.flatMap { names ->
            // in name order, keeping the first file of a component: that is how CycloneDX picks the file it hashes
            names.sorted()
                .mapNotNull { configurations.findByName(it) }
                .map { configuration ->
                    configuration.incoming.artifactView {
                        // modules only, like CycloneDX: the artifact of a project or a file may have to be built
                        componentFilter { it is ModuleComponentIdentifier }
                        // like CycloneDX too, which leaves out what fails to resolve instead of failing
                        lenient(true)
                    }.artifacts.resolvedArtifacts
                }
                .fold(noArtifacts) { all, artifacts -> all.zip(artifacts) { left, right -> left + right } }
                .map { artifacts ->
                    buildMap {
                        for (artifact in artifacts) {
                            val id = artifact.id.componentIdentifier as? ModuleComponentIdentifier ?: continue
                            putIfAbsent(Coordinates(id.group, id.module, id.version).toString(), artifact.file.name)
                        }
                    }
                }
        }
    }

    /**
     * Why the BOM's dependency graph is not complete, one short reason per finding in configuration name order, none
     * twice, empty when it is complete. It looks for file dependencies and modules that fail to resolve; like
     * [resolvedComponentFileNames], it finds the configurations when Gradle queries the value.
     */
    private fun incompleteGraphReasons(
        project: Project,
        bomConfigurationNames: Provider<List<String>>,
    ): Provider<List<String>> {
        val configurations = project.configurations
        val noReasons = project.provider { emptyList<String>() }
        return bomConfigurationNames.flatMap { names ->
            names.sorted()
                .mapNotNull { configurations.findByName(it) }
                .map { configuration ->
                    // the name the build script gave it, not the one of the wrapper the plugin resolves in its place
                    val name = configuration.name.removePrefix(WRAPPER_CONFIGURATION_PREFIX)
                    // the file dependencies, also those other projects and included builds bring in, are the artifacts
                    // of neither a module nor a project; leaving out projects also keeps their jars from being built
                    val files = configuration.incoming.artifactView {
                        componentFilter { it !is ModuleComponentIdentifier && it !is ProjectComponentIdentifier }
                        // a module that fails to resolve would fail the view, and it gets its own reason below
                        lenient(true)
                    }.artifacts.resolvedArtifacts
                    configuration.incoming.resolutionResult.rootComponent.zip(files) { root, artifacts ->
                        fileDependencyReasons(name, artifacts) + unresolvedDependencyReasons(name, root)
                    }
                }
                .fold(noReasons) { all, reasons -> all.zip(reasons) { left, right -> left + right } }
                // runtimeClasspath and its wrapper are both read when it is also an additional one, and say the same
                .map { it.distinct() }
        }
    }

    // The helpers below run inside providers the configuration cache may store; as members of an object, a lambda
    // calling them captures no instance the cache would have to store as well.

    /**
     * The path below the build directory of the SBOM that the merge task [taskPath], named [taskName], writes for
     * [productName]: in a directory of the task's name, like another SBOM task, so that neither a second merge of the
     * same product nor `generateSbom` writes the same file. Fails on a name that is not a file name.
     */
    private fun mergeOutputPath(taskPath: String, taskName: String, productName: String): String {
        checkFileName(productName, "The productName of task '$taskPath'")
        return "sbom/$taskName/$productName.cdx.json"
    }

    /**
     * Returns [name], or fails, naming it [what], when it is blank or contains a path separator: a separator would
     * write the SBOM elsewhere, and a blank name would give a file without a name.
     */
    private fun checkFileName(name: String, what: String): String {
        if (name.isBlank() || '/' in name || '\\' in name) {
            throw GradleException(
                "$what must be a non-blank file name without '/' or '\\', but is '$name'"
            )
        }
        return name
    }

    /**
     * The path below the build directory of the SBOM named [fileStem] that the task [taskName] writes: in a directory
     * of the task's name unless it is `generateSbom`, so no other SBOM task overwrites that file. Fails on a name that
     * is not a file name, naming it [what].
     */
    private fun sbomOutputPath(taskName: String, fileStem: String, what: String): String {
        val fileName = "${checkFileName(fileStem, what)}.cdx.json"
        return if (taskName == SBOM_TASK_NAME) "sbom/$fileName" else "sbom/$taskName/$fileName"
    }

    // file names, sorted and without paths, so the task input depends on neither the machine nor the artifact order
    private fun fileDependencyReasons(
        configurationName: String,
        artifacts: Set<ResolvedArtifactResult>,
    ): List<String> {
        val fileNames = artifacts.map { it.file.name }.toSortedSet()
        if (fileNames.isEmpty()) return emptyList()
        return listOf("$configurationName has file dependencies: ${fileNames.joinToString(", ")}")
    }

    // an unresolved module has no component, only the edge that requested it; sorted, whatever the walk order
    private fun unresolvedDependencyReasons(
        configurationName: String,
        root: ResolvedComponentResult,
    ): List<String> {
        val visited = mutableSetOf<ComponentIdentifier>()
        val queue = ArrayDeque(listOf(root))
        val reasons = sortedSetOf<String>()
        while (queue.isNotEmpty()) {
            val component = queue.removeFirst()
            if (!visited.add(component.id)) continue
            for (dependency in component.dependencies) {
                // a constraint adds no component, CycloneDX skips it as well
                if (dependency.isConstraint) continue
                when (dependency) {
                    is ResolvedDependencyResult -> queue.add(dependency.selected)
                    is UnresolvedDependencyResult ->
                        reasons.add("$configurationName could not resolve ${dependency.requested.displayName}")
                }
            }
        }
        return reasons.toList()
    }
}
