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

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.hivemq.tools.license.gradle.sbom.BomFilter
import com.hivemq.tools.license.gradle.sbom.NpmBoms
import org.cyclonedx.Version
import java.io.File
import java.util.*

/**
 * A dependency and the licenses it is used under, every one of which applies: approved ones, or the one license a
 * [LicenseDecision] names. [declaredExpression] is one SPDX expression in canonical form naming every way the
 * dependency's declared licenses allow it to be used, when they name more than one license; null for a pnpm package,
 * for a single license, for a license not taken from the declared entries (an override, a decision, a built-in license,
 * a project module) and for a declared expression that names a license without an SPDX form; a built-in expression
 * counts as declared.
 */
data class ResolvedDependency(
    val coordinates: Coordinates,
    val licenses: List<ResolvedLicense>,
    val declaredExpression: String? = null,
) {
    init {
        require(licenses.isNotEmpty()) { "'$coordinates' needs at least one license" }
    }
}

object LicenseResolver {

    // written by cyclonedx-gradle-plugin (3.5.0+) on a component whose Maven metadata could not be fully read
    const val METADATA_UNRESOLVED_PROPERTY = "cdx:maven:package:metadata-unresolved"

    // the first CycloneDX 1.x minor with component properties, which carry METADATA_UNRESOLVED_PROPERTY
    private const val FIRST_MINOR_WITH_PROPERTIES = 3

    // a 1.x spec version with its minor, as "1.6" or "1.6.1"; other majors pass here, generateSbom rejects them
    private val SPEC_VERSION_1 = Regex("""1\.(\d+)(?:\.\d+)?""")

    // ranks the approved licenses, most permissive first: it decides which of several alternatives to choose, which of
    // several alternatives has the fewest obligations, and the order in which licenses that apply together are listed
    val LICENSE_ORDER = listOf(
        KnownLicense.APACHE_2_0,
        KnownLicense.MIT,
        KnownLicense.MIT_0,
        KnownLicense.ZERO_BSD,
        KnownLicense.UNLICENSE,
        KnownLicense.BOUNCY_CASTLE,
        KnownLicense.BLUE_OAK_1_0_0,
        KnownLicense.ISC,
        KnownLicense.BSD_3_CLAUSE,
        KnownLicense.BSD_2_CLAUSE,
        KnownLicense.GO,
        KnownLicense.CC0_1_0,
        KnownLicense.CC_BY_4_0,
        KnownLicense.OFL_1_1,
        KnownLicense.PUBLIC_DOMAIN,
        KnownLicense.W3C,
        KnownLicense.W3C_19980720,
        KnownLicense.EDL_1_0,
        KnownLicense.EPL_2_0,
        KnownLicense.EPL_1_0,
        KnownLicense.CDDL_1_1,
        KnownLicense.CDDL_1_0,
        KnownLicense.UNICODE_3_0,
        KnownLicense.UNICODE_DFS_2016,
        KnownLicense.UPL_1_0,
        KnownLicense.MPL_2_0,
        KnownLicense.LGPL_2_1_OR_LATER,
    )

    // well-known artifacts whose POM declares no license, or one the BOM maps to another id or expression; like the
    // overrides, these win over the BOM
    val BUILT_IN_LICENSES = mapOf(
        "javax.activation:javax.activation-api" to KnownLicense.CDDL_1_1,
        "javax.annotation:javax.annotation-api" to KnownLicense.CDDL_1_1,
        "javax.servlet:javax.servlet-api" to KnownLicense.CDDL_1_1,
        "javax.websocket:javax.websocket-api" to KnownLicense.CDDL_1_1,
        "javax.websocket:javax.websocket-client-api" to KnownLicense.CDDL_1_1,
        "javax.ws.rs:jsr311-api" to KnownLicense.CDDL_1_1,
        "org.antlr:ST4" to KnownLicense.BSD_3_CLAUSE,
        "org.antlr:antlr-runtime" to KnownLicense.BSD_3_CLAUSE,
        "org.ow2.asm:asm" to KnownLicense.BSD_3_CLAUSE,
        "org.picocontainer:picocontainer" to KnownLicense.BSD_3_CLAUSE,
        "org.w3c.css:sac" to KnownLicense.W3C_19980720,
    )

    // the reviewed meaning of each multi-license POM list, one per list a module's versions declare; a module whose
    // BOM lists several licenses fails without an entry here (README, Built-in expressions)
    internal val BUILT_IN_EXPRESSIONS: Map<String, List<BuiltInExpression>> =
        buildMap<String, MutableList<BuiltInExpression>> {
            fun add(module: String, builtIn: BuiltInExpression) = getOrPut(module) { mutableListOf() }.let { list ->
                check(builtIn !in list) { "'$module' lists $builtIn twice" }
                val recorded = builtIn.declared.normalized()
                check(recorded.isEmpty() || list.none { it.declared.normalized() == recorded }) {
                    "'$module' records the list ${builtIn.declared} twice"
                }
                list += builtIn
            }

            fun choice(expression: String, vararg modules: String) =
                modules.forEach { add(it, BuiltInExpression(expression)) }

            fun replacement(module: String, expression: String, vararg declared: String) =
                add(module, BuiltInExpression(expression, declared.toList()))

            choice("CDDL-1.1 OR GPL-2.0-only WITH Classpath-exception-2.0", "javax.xml.bind:jaxb-api")
            choice(
                "EPL-1.0 OR BSD-3-Clause",
                "org.eclipse.collections:eclipse-collections",
                "org.eclipse.collections:eclipse-collections-api",
                "org.eclipse.collections:eclipse-collections-forkjoin",
            )
            choice(
                "EPL-2.0 OR Apache-2.0",
                "org.eclipse.jetty.ee11:jetty-ee11-servlet",
                "org.eclipse.jetty:jetty-bom",
                "org.eclipse.jetty:jetty-http",
                "org.eclipse.jetty:jetty-io",
                "org.eclipse.jetty:jetty-security",
                "org.eclipse.jetty:jetty-server",
                "org.eclipse.jetty:jetty-session",
                "org.eclipse.jetty:jetty-util",
            )
            choice("EPL-2.0 OR BSD-3-Clause", "org.locationtech.jts:jts-core")
            choice(
                "EPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0",
                "jakarta.annotation:jakarta.annotation-api",
                "jakarta.servlet:jakarta.servlet-api",
                "jakarta.ws.rs:jakarta.ws.rs-api",
                "javax.ws.rs:javax.ws.rs-api",
                "org.glassfish.hk2.external:aopalliance-repackaged",
                "org.glassfish.hk2:hk2-api",
                "org.glassfish.hk2:hk2-locator",
                "org.glassfish.hk2:hk2-utils",
                "org.glassfish.hk2:osgi-resource-locator",
            )
            choice("EPL-2.0 OR LGPL-2.1-only", "ch.qos.logback:logback-classic", "ch.qos.logback:logback-core")
            choice("LGPL-2.1-only OR Apache-2.0", "net.java.dev.jna:jna", "net.java.dev.jna:jna-platform")
            choice(
                "LGPL-2.1-or-later OR Apache-2.0",
                "net.java.dev.jna:jna",
                "net.java.dev.jna:jna-jpms",
                "net.java.dev.jna:jna-platform",
                "net.java.dev.jna:jna-platform-jpms",
            )
            choice(
                "LGPL-3.0-or-later OR Apache-2.0",
                "com.github.java-json-tools:btf",
                "com.github.java-json-tools:jackson-coreutils",
                "com.github.java-json-tools:json-patch",
                "com.github.java-json-tools:msg-simple",
            )
            choice("MPL-1.1 OR LGPL-2.1-only OR Apache-2.0", "org.javassist:javassist")
            choice("WTFPL OR Apache-2.0", "org.reflections:reflections")
            // a choice of four, three given by name; the one with no SPDX id has ScanCode's LicenseDB key
            replacement(
                "com.unboundid:unboundid-ldapsdk",
                "Apache-2.0 OR GPL-2.0-only OR LGPL-2.1-only OR LicenseRef-scancode-ldap-sdk-free-use",
                "Apache-2.0",
                "GNU General Public License version 2 (GPLv2)",
                "GNU Lesser General Public License version 2.1 (LGPLv2.1)",
                "UnboundID LDAP SDK Free Use License",
            )
            replacement("net.logstash.logback:logstash-logback-encoder", "Apache-2.0 AND MIT", "Apache-2.0", "MIT")
            // five Jersey modules inherit the project's list, which also names what other Jersey jars bundle and the
            // examples; the other three declare their own, whose comments give each extra license to bundled code
            val jersey = "EPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0"
            val jerseyProject = arrayOf(
                "EPL-2.0", "GPL-2.0-with-classpath-exception", "BSD-3-Clause", "BSD-2-Clause", "Apache License, 2.0",
                "Public Domain", "Modified BSD", "jQuery license", "MIT", "W3C license",
            )
            val jerseyGpl = "The GNU General Public License (GPL), Version 2, With Classpath Exception"
            for (module in listOf(
                "org.glassfish.jersey.containers:jersey-container-jdk-http",
                "org.glassfish.jersey.core:jersey-client",
                "org.glassfish.jersey.ext:jersey-entity-filtering",
                "org.glassfish.jersey.inject:jersey-hk2",
                "org.glassfish.jersey.media:jersey-media-multipart",
            )) {
                replacement(module, jersey, *jerseyProject)
            }
            // a repackaged Guava, and the public domain (CC0) JSR-166 classes that 2.x and 3.x jars bundle as well
            replacement(
                "org.glassfish.jersey.core:jersey-common",
                "($jersey) AND Apache-2.0 AND CC0-1.0",
                "EPL-2.0", jerseyGpl, "Apache License, 2.0", "Public Domain",
            )
            // ASM, and classes derived from Dropwizard
            replacement(
                "org.glassfish.jersey.core:jersey-server",
                "($jersey) AND Apache-2.0 AND BSD-3-Clause",
                "EPL-2.0", jerseyGpl, "Apache License, 2.0", "Modified BSD",
            )
            // the Jackson JAX-RS providers
            replacement(
                "org.glassfish.jersey.media:jersey-media-json-jackson",
                "($jersey) AND Apache-2.0",
                "EPL-2.0", jerseyGpl, "Apache License, 2.0",
            )
            replacement(
                "org.jboss.resteasy:resteasy-tracing-api",
                "EPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0",
                "EPL-2.0",
                "GNU General Public License, Version 2 with the Classpath Exception",
            )
            replacement(
                "org.rocksdb:rocksdbjni",
                "Apache-2.0 OR GPL-2.0-only",
                "Apache-2.0",
                "GNU General Public License, version 2",
            )
        }

    /**
     * The SPDX [expression] a module's license list means, and the [declared] entries, each as CycloneDX writes it, of
     * a list that does not declare the expression itself; empty for a list that does.
     */
    internal data class BuiltInExpression(val expression: String, val declared: List<String> = emptyList())

    // what to do about a list of several licenses the plugin has not reviewed in this form
    private const val LIST_REMEDY = "check the POM's <comments>, then add the list to the plugin's built-in " +
        "expressions, or name the license in overriddenLicenses until a release has it"

    // maps SPDX license IDs from CycloneDX to known licenses (first match in LICENSE_ORDER wins)
    val SPDX_ID_MAP = buildMap {
        for (license in LICENSE_ORDER) {
            putIfAbsent(license.id, license)
        }
    }

    // the order of the result: by module id, then by version as text (10.0.0 before 9.0.0), so that a module listed
    // once keeps the place it had when the result was keyed by module id alone; the group only tells apart the rest
    private val RESULT_ORDER = compareBy<Coordinates>({ it.moduleId }, { it.version }, { it.group })

    private val SPDX_IDS_IGNORING_CASE = buildMap {
        for ((id, license) in SPDX_ID_MAP) {
            putIfAbsent(id.lowercase(), license)
        }
    }

    /** The approved license with this SPDX ID, matched regardless of case, or null. */
    internal fun knownLicense(spdxId: String): KnownLicense? =
        SPDX_ID_MAP[spdxId] ?: SPDX_IDS_IGNORING_CASE[spdxId.lowercase()]

    /**
     * The licenses of the components in [dependencyLicenseFile], or a failure that lists every license problem found; a
     * CycloneDX BOM older than 1.3 fails at once, as it cannot carry [METADATA_UNRESOLVED_PROPERTY], and so does one
     * whose specVersion is not text. Before the licenses are read, the BOM is filtered ([BomFilter]): the internal own
     * modules go, the modules in [providedModules] go unless public, and an unlisted own module that may be public is a
     * problem. A module with one of the [licenseDecisions] is resolved to the license it names, before anything else is
     * tried. The result holds one entry per module version (see [add]). The packages of the [bundledBomFiles], BOMs
     * that `pnpm sbom` writes, join the BOM ([NpmBoms.joinFiles]) before own modules are classified, so they are
     * checked like its components; next to pnpm's license list they fail the resolution, and so does a file that is
     * neither a CycloneDX BOM nor that list ([NpmBoms.isLicenseList]). A BOM whose top-level component is an npm
     * package, as `pnpm sbom` writes it for a frontend, has to have the shape [NpmBoms.requireShape] checks. A decision
     * that matches no dependency is a problem; without [reportEveryUnusedDecision], only when the input, the BOM with
     * the bundled BOMs joined or pnpm's license list, which holds npm packages alone, holds a module of the decision's
     * form: an npm package for a package name (no colon), a component that is no npm package, the top-level one
     * included, for `group:name`, see [Decisions.describeUnused]; one on a package name also when the build declares
     * no bundled BOMs (not [buildDeclaresBundledBoms]), as a mistyped `group:name` reads as one. [notice] gets a
     * message about a way of reading the file that a later major release drops, such as pnpm's license list.
     */
    fun resolveLicenses(
        dependencyLicenseFile: File,
        ignoredGroupPrefixes: Set<String>,
        allowedArtifacts: Set<String>,
        overriddenLicenses: Map<String, String> = emptyMap(),
        providedModules: Set<String> = emptySet(),
        dependencyLicenseOrigin: () -> String? = { null },
        licenseDecisions: Map<String, LicenseDecision> = emptyMap(),
        bundledBomFiles: List<File> = emptyList(),
        notice: (String) -> Unit = {},
        reportEveryUnusedDecision: Boolean = true,
        buildDeclaresBundledBoms: Boolean = false,
    ): TreeMap<Coordinates, ResolvedDependency> = resolveLicenses(
        Settings(
            dependencyLicenseFile, ignoredGroupPrefixes, allowedArtifacts, overriddenLicenses, providedModules,
            dependencyLicenseOrigin, licenseDecisions, bundledBomFiles, notice, reportEveryUnusedDecision,
            buildDeclaresBundledBoms,
        )
    )

    /**
     * The inputs of a resolution, named and described as the parameters of [resolveLicenses]; the license tasks build
     * one for it and for [resolveJoinedLicenses].
     */
    internal data class Settings(
        val dependencyLicenseFile: File,
        val ignoredGroupPrefixes: Set<String>,
        val allowedArtifacts: Set<String>,
        val overriddenLicenses: Map<String, String> = emptyMap(),
        val providedModules: Set<String> = emptySet(),
        val dependencyLicenseOrigin: () -> String? = { null },
        val licenseDecisions: Map<String, LicenseDecision> = emptyMap(),
        val bundledBomFiles: List<File> = emptyList(),
        val notice: (String) -> Unit = {},
        val reportEveryUnusedDecision: Boolean = true,
        val buildDeclaresBundledBoms: Boolean = false,
    )

    /** The file the licenses are read from and the bundled BOMs joined to it, as the messages name them. */
    private fun sourceOf(settings: Settings) =
        LicenseSource(settings.dependencyLicenseFile, settings.dependencyLicenseOrigin, settings.bundledBomFiles)

    /** [resolveLicenses] with its parameters in [settings]. */
    internal fun resolveLicenses(settings: Settings): TreeMap<Coordinates, ResolvedDependency> {
        val tree: JsonNode? = ObjectMapper().readTree(settings.dependencyLicenseFile)
        if (tree is ObjectNode && NpmBoms.isCycloneDx(tree)) {
            checkBom(tree, settings)
            // the jar's bundled content joins before own modules are classified, so its internal packages are left out
            // like any internal module
            NpmBoms.joinFiles(tree, settings.bundledBomFiles)
        }
        return resolveTree(tree, settings)
    }

    /**
     * [resolveLicenses] for [joined], the BOM read from the [Settings.dependencyLicenseFile] of [settings] with its
     * [Settings.bundledBomFiles] joined to it already, as `generateSbom` joins them once for the SBOM and for this
     * check; the files are named in the messages only. Checks the joined BOM as [resolveLicenses] checks the file, and
     * resolves a copy, so [joined] stays as it is.
     */
    internal fun resolveJoinedLicenses(
        joined: ObjectNode,
        settings: Settings,
    ): TreeMap<Coordinates, ResolvedDependency> {
        val tree = joined.deepCopy()
        if (NpmBoms.isCycloneDx(tree)) checkBom(tree, settings)
        return resolveTree(tree, settings)
    }

    /**
     * Fails unless [tree], a CycloneDX BOM read from the file of [settings], can be resolved: a frontend's BOM, whose
     * top-level component is an npm package, needs the shape [NpmBoms.requireShape] checks, as a bundled BOM does, and
     * a spec version needs to be text and, as a BOM older than 1.3 cannot carry [METADATA_UNRESOLVED_PROPERTY], 1.3 or
     * later.
     */
    private fun checkBom(tree: ObjectNode, settings: Settings) {
        val source = sourceOf(settings)
        // the checks a bundled BOM gets, for a frontend's BOM that a report or check task reads on its own
        if (NpmBoms.hasNpmRoot(tree)) NpmBoms.requireShape(tree, "The BOM ${source.path}")
        val declared = tree.get("specVersion")
        check(declared == null || declared.isTextual) {
            "The BOM ${source.describe(withBundled = false)} has a specVersion that is not text, $declared: " +
                "CycloneDX writes it as a string, such as \"1.6\""
        }
        val specVersion = declared?.asText()
        val minor = specVersion?.let { SPEC_VERSION_1.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
        check(minor == null || minor >= FIRST_MINOR_WITH_PROPERTIES) {
            "The BOM ${source.describe(withBundled = false)} declares CycloneDX specVersion $specVersion, which has " +
                "no component properties, so an own module whose Maven metadata is incomplete cannot be told from an " +
                "internal one; set the schemaVersion of generateDependencyBom, or of the task that writes it, to " +
                "1.$FIRST_MINOR_WITH_PROPERTIES or later"
        }
    }

    /**
     * What [resolveLicenses] does with the [settings] of the resolution once the bundled BOMs, if any, are joined to
     * [tree], read from [Settings.dependencyLicenseFile]: pnpm's license list goes to [resolvePnpmLicenses], a
     * CycloneDX BOM is filtered and resolved here.
     */
    private fun resolveTree(tree: JsonNode?, settings: Settings): TreeMap<Coordinates, ResolvedDependency> {
        val source = sourceOf(settings)
        val objectMapper = ObjectMapper()
        val own = OwnModules(settings.ignoredGroupPrefixes, settings.allowedArtifacts)
        // an override naming an unknown license is a problem of its own, and its module is not resolved any further
        val invalidOverrides = settings.overriddenLicenses.filterValues { knownLicense(it) == null }
        val problems = invalidOverrides.map { (moduleId, spdxId) ->
            "Overridden license '$spdxId' for '$moduleId' is not a known SPDX license ID"
        }.toMutableList()
        // so is a decision that cannot be applied
        val setAside =
            invalidOverrides.keys + checkDecisions(settings.licenseDecisions, settings.overriddenLicenses, problems)
        val decisions = Decisions(settings.licenseDecisions, setAside, problems)
        if (tree !is ObjectNode || !NpmBoms.isCycloneDx(tree)) {
            // anything else would pass as a license list without packages
            check(NpmBoms.isLicenseList(tree)) {
                "The file ${source.describe(withBundled = false)} is neither a CycloneDX BOM nor " +
                    "${NpmBoms.LICENSE_LIST}: pass a CycloneDX BOM, such as the one generateDependencyBom writes or, " +
                    "for a frontend, the one that ${NpmBoms.COMMAND} writes"
            }
            check(source.bundled.isEmpty()) {
                "Bundled BOMs join a CycloneDX BOM, but ${source.describe(withBundled = false)} is pnpm's license " +
                    "list; the bundled ${if (source.bundled.size == 1) "BOM is" else "BOMs are"} " +
                    source.bundled.joinToString { "'${it.absolutePath}'" }
            }
            settings.notice(
                "reads pnpm's license list ${source.path}, which a later major release of the plugin will not read: " +
                    "pass the BOM that ${NpmBoms.COMMAND} writes instead"
            )
            return resolvePnpmLicenses(source, tree as ObjectNode, own, settings, decisions, problems)
        }
        val root: ObjectNode = tree
        // whether the input, the top-level component included, holds npm packages (true) and other components
        // (false), read before the filter, and only for a lenient task with decisions, the only one that asks
        val asked = !settings.reportEveryUnusedDecision && settings.licenseDecisions.isNotEmpty()
        val inputKinds = if (!asked) emptySet() else {
            (listOfNotNull(root.path("metadata").get("component") as? ObjectNode) + BomFilter.components(root))
                .mapTo(hashSetOf(), BomFilter::isNpm)
        }
        // before the filter: file names are keyed by every resolved module, and the SBOM keeps identified ones
        problems += describeKindClashes(root)
        // own modules are classified on the whole tree first, so a new one cannot hide behind hivemqProvided; the
        // filter runs on the tree, so a left-out component never reaches the model
        val unlisted = linkedMapOf<String, Pair<Coordinates, String?>>()
        for (component in BomFilter.components(root)) {
            val identity = BomFilter.identityOf(component)
            val coordinates = identity.coordinates ?: continue
            val mayBePublic = BomFilter.mayBePublic(component, identity.isNpm)
            val kind = own.classify(coordinates, BomFilter.isProject(component), mayBePublic)
            if (kind != OwnModules.Kind.UNLISTED) continue
            // once per module, whatever the number of versions; a declared license, in any version, is the stronger
            // sign of a public module, so its message wins over incomplete metadata
            val unresolved = BomFilter.unresolvedMetadata(component).takeIf { !BomFilter.declaresLicense(component) }
            if (coordinates.moduleId !in unlisted || unresolved == null) {
                unlisted[coordinates.moduleId] = coordinates to unresolved
            }
        }
        for ((coordinates, unresolved) in unlisted.values) {
            problems += own.describeUnlisted(coordinates, unresolved)
        }
        // what the filter below leaves out, so that a decision for such a module can say why it matches nothing; an
        // unlisted module first, as the failure reports it next to the decision, also when the host provides it
        if (settings.licenseDecisions.isNotEmpty()) {
            decisions.leftOut(unlisted.keys, UNLISTED_REASON)
            decisions.leftOut(BomFilter.modulesOfKind(root, own, OwnModules.Kind.INTERNAL), INTERNAL_REASON)
            val isProvided = { component: ObjectNode -> BomFilter.moduleIdOf(component) in settings.providedModules }
            // the provided modules that are not public, and everything nested in any provided one
            val hidden = BomFilter.components(root).filter(isProvided).map(BomFilter::moduleIdOf)
                .filterNot(own::isPublic) + BomFilter.nestedIn(root, isProvided).map(BomFilter::moduleIdOf)
            decisions.leftOut(hidden, PROVIDED_REASON)
        }
        // the same filter as the SBOM's, but the provided components that stay are the public ones, listed with nothing
        // nested in them, as none of that ships
        val publicProvided = BomFilter.keepShipped(root, own, settings.providedModules) { _, _ ->
            { component: ObjectNode -> own.isPublic(BomFilter.moduleIdOf(component)) }
        }
        BomFilter.dropNested(root) { it in publicProvided }
        // reported above; gone before binding, which a version-less one would otherwise fail with another message;
        // after the filter, so that what a provided unlisted module carried has gone with it
        BomFilter.dropModules(root, unlisted.keys) { true }
        val bom = objectMapper.treeToValue(root, DependencyReport.Bom::class.java)
        val entries = TreeMap<Coordinates, ResolvedDependency>(RESULT_ORDER)
        fun resolveOne(component: DependencyReport.Component) {
            // an npm package goes by its package name, which a group cannot express for an unscoped one
            val identity = ComponentIdentity.of(component.purl, component.group, component.name, component.version)
            val coordinates = identity.coordinates ?: return
            val listed = component.licenses.orEmpty().filterNot { offersNothing(it) || isConcluded(it) }
            val written = listed.map(::describeChoice)
            // the build's reviewed statement about the module, so it wins over everything below; checked against the
            // built-in expression that stands for the list, as that counts as declared
            val declaredLicenses = {
                val options = listed.mapNotNull { licenseOption(it, coordinates) }
                when (val builtIn = builtInFor(coordinates.moduleId, written, options)) {
                    null -> DeclaredLicenses(listed.map(::declaredNode), unreviewed = isList(options))
                    else -> DeclaredLicenses(listOf(SpdxExpression(builtIn.expression).tree), builtIn.expression)
                }
            }
            val note = { describeUnresolvedMetadata(component) }
            if (decisions.settle(coordinates, declaredLicenses, written, entries, note)) return
            val resolvedLicense = resolveOverriddenOrBuiltIn(coordinates.moduleId, settings.overriddenLicenses)
            if (resolvedLicense != null) {
                entries.add(ResolvedDependency(coordinates, listOf(resolvedLicense)))
                return
            }
            // every entry is one way the component may be used; one that offers nothing is no part of the list
            val declaredOptions = listed.mapNotNull { licenseOption(it, coordinates) }
            val builtIns = builtInsOf(coordinates.moduleId, declaredOptions)
            val builtIn = builtInFor(coordinates.moduleId, written, declaredOptions)
            if (builtIns.isNotEmpty() && builtIn == null) {
                problems += "Declared licenses of '$coordinates'${describeUnresolvedMetadata(component)} are " +
                    "${quote(written)}, but ${describeBuiltIns(builtIns)}: $LIST_REMEDY"
                return
            }
            // a built-in expression replaces the list as the only way
            val options = builtIn?.let { listOf(expressionOption(it.expression)) } ?: declaredOptions
            if (options.isEmpty()) {
                // Apache-2.0 for a public HiveMQ module built as a project, which has no POM and so no license in the
                // BOM; a published version of the same module declares its license
                val project = OwnModules.isProjectComponent(component.purl, component.bomRef)
                if (project && coordinates.moduleId in OwnModules.PUBLIC_HIVEMQ_MODULES) {
                    entries.add(ResolvedDependency(coordinates, listOf(KnownLicense.APACHE_2_0)))
                    return
                }
                problems += "No license found for '$coordinates'" + describeUnresolvedMetadata(component) +
                    describeOnlyConcluded(component)
                return
            }
            val chosenLicenses = chooseOption(options.map { it.licenses })
            if (chosenLicenses == null) {
                problems += "License not on the approved list for '$coordinates'" +
                    "${describeUnresolvedMetadata(component)}: ${options.joinToString { it.name }}"
                return
            }
            // a list of several licenses passes only as reviewed, as its POM may say in a comment that they all apply
            if (builtIn == null && isList(options)) {
                problems += "Declared licenses of '$coordinates'${describeUnresolvedMetadata(component)} are " +
                    "${quote(written)}, a list the plugin reads as a choice but has no built-in expression for: " +
                    LIST_REMEDY
                return
            }
            val declared = SpdxExpression.expressionOf(options.map { it.declared })
            entries.add(ResolvedDependency(coordinates, chosenLicenses, declared))
        }
        // nested components are resolved on their own, in document order; the filter above already decided which stay
        fun resolve(components: List<DependencyReport.Component>) {
            for (component in components) {
                resolveOne(component)
                resolve(component.components.orEmpty())
            }
        }
        resolve(bom.components)
        resolve(bom.metadata?.component?.components.orEmpty())
        problems += decisions.describeUnused(
            "a module id is group:name, or the package name of an npm package, without a version",
        ) { moduleId -> reportsUnused(settings, inputKinds, moduleId) }
        failOnProblems(source, problems)
        return entries
    }

    /**
     * Whether a decision on [moduleId] that matches no dependency is a problem, given the [inputKinds] of the input,
     * with the bundled BOMs joined: whether it holds npm packages (true) and other components (false). Always with
     * [Settings.reportEveryUnusedDecision]; otherwise `group:name` only when the input holds another component, and a
     * package name when it holds an npm package or the build declares no bundled BOMs, which may hold the package, so
     * that a mistyped Java key, which reads as a package name, still fails a build without npm packages.
     */
    private fun reportsUnused(settings: Settings, inputKinds: Set<Boolean>, moduleId: String): Boolean =
        settings.reportEveryUnusedDecision || if (':' in moduleId) false in inputKinds
        else true in inputKinds || !settings.buildDeclaresBundledBoms

    /**
     * One way a component may be used: the [licenses] that then apply together, or null when one of them is not
     * approved, and what was [declared] as a syntax tree, null for a license entry without an id (given only by a name
     * or URL) and for an expression that is malformed or too complex to evaluate.
     */
    private class LicenseOption(val licenses: List<KnownLicense>?, val name: String, val declared: SpdxExpression.Node?)

    /**
     * An id as written; a name or URL gets none, as the patterns of [convertLicense] approve a license without
     * describing it exactly (every LGPL name with 2.1 passes as LGPL-2.1-or-later) and the expression replaces the
     * declared entries.
     */
    private fun declaredLicense(entry: DependencyReport.LicenseEntry): SpdxExpression.Node? =
        entry.id?.let { SpdxExpression.Node.Leaf(it) }

    /**
     * Whether a license entry is tagged `concluded`, as an SBOM that an earlier run or another tool enriched carries
     * it: a conclusion, not something the component declares, so it takes no part in approval or in a decision.
     */
    private fun isConcluded(choice: DependencyReport.LicenseChoice): Boolean =
        // a license object carries the tag inside, an expression next to its text, as BomFilter.isConcluded reads it
        (if (choice.license != null) choice.license.acknowledgement else choice.acknowledgement) == "concluded"

    /**
     * What a message about a [component] that declares no license adds when the BOM concludes licenses for it, as the
     * SBOM of `generateSbom` read back does for a component concluded as one expression; empty when it concludes none.
     */
    private fun describeOnlyConcluded(component: DependencyReport.Component): String {
        val concluded = component.licenses.orEmpty().filter { isConcluded(it) && !offersNothing(it) }
        if (concluded.isEmpty()) return ""
        return " (the BOM only concludes ${quote(concluded.map(::describeChoice))}, which the license tasks do not " +
            "read as declared)"
    }

    /** Whether a license entry offers nothing: no expression and no license id, name or URL that is not blank. */
    private fun offersNothing(choice: DependencyReport.LicenseChoice): Boolean = choice.expression.isNullOrBlank() &&
        choice.license?.run { id.isNullOrBlank() && name.isNullOrBlank() && url.isNullOrBlank() } != false

    /**
     * The entries of a license list in a fixed order and in lower case, as SPDX matches ids regardless of case and a
     * name differing only in case names the same license.
     */
    private fun List<String>.normalized() = map { it.lowercase() }.sorted()

    /** The way one entry of a license list allows use; null for an entry with neither a license nor an expression. */
    private fun licenseOption(choice: DependencyReport.LicenseChoice, coordinates: Coordinates): LicenseOption? {
        val license = choice.license
        val expression = choice.expression
        return when {
            license != null -> convertLicense(license, coordinates).let {
                LicenseOption((it as? KnownLicense)?.let(::listOf), it.fullName, declaredLicense(license))
            }

            expression != null -> expressionOption(expression)
            else -> null
        }
    }

    /**
     * What tells two entries of a list apart: what was declared, as its order-free canonical key or, without a
     * canonical form, as written; else the approved licenses, else the name, so that one license given by id and by a
     * name the plugin maps to it counts once.
     */
    private fun licenseKey(option: LicenseOption): String =
        option.declared?.let { it.key() ?: it.render().lowercase() }
            ?: option.licenses?.joinToString(" AND ") { it.id.lowercase() }
            ?: option.name.lowercase()

    /**
     * Whether the entries of a list allowing the [options] name several licenses: different ones, or one declared
     * expression that combines several, also one with a license without an SPDX form.
     */
    private fun namesSeveralLicenses(options: List<LicenseOption>): Boolean =
        options.distinctBy(::licenseKey).size > 1 || options.any { option ->
            val declared = option.declared
            // a tree with no canonical form still combines several, while "MIT OR mit" names one
            declared != null && declared !is SpdxExpression.Node.Leaf &&
                declared.canonical() !is SpdxExpression.Node.Leaf
        }

    /**
     * The built-in expressions of [moduleId] when the entries of its license list, which allow the [options], name
     * several licenses; the table covers such lists only, so one license, or none, resolves as for any other module.
     */
    private fun builtInsOf(moduleId: String, options: List<LicenseOption>): List<BuiltInExpression> =
        if (namesSeveralLicenses(options)) BUILT_IN_EXPRESSIONS[moduleId].orEmpty() else emptyList()

    /**
     * The built-in expression of [moduleId] that stands for its license list [written], whose entries allow the
     * [options], see [builtInsOf] and [covers]; null when none does.
     */
    private fun builtInFor(moduleId: String, written: List<String>, options: List<LicenseOption>): BuiltInExpression? =
        builtInsOf(moduleId, options).firstOrNull { it.covers(written, options) }

    /**
     * Whether the entries of a license list, which allow the [options], are a list of several licenses, which the
     * plugin reads as a choice only once it has reviewed it, as a POM's comments may say that all of them apply.
     */
    private fun isList(options: List<LicenseOption>): Boolean = options.distinctBy(::licenseKey).size > 1

    /**
     * Whether this built-in expression stands in for a list [written] as CycloneDX wrote it, whose entries allow the
     * [options]: the entries it was written for in any order, or entries that, read as a choice, declare the expression
     * themselves, as SPDX ids or as one expression.
     */
    private fun BuiltInExpression.covers(written: List<String>, options: List<LicenseOption>): Boolean {
        if (declared.isNotEmpty() && written.normalized() == declared.normalized()) return true
        val alternatives = options.map { it.declared ?: return false }
        return SpdxExpression.sameExpression(SpdxExpression.Node.Or(alternatives), SpdxExpression(expression).tree)
    }

    /** What the [builtIns] of a module were written for, the lists they record and any list that declares one. */
    private fun describeBuiltIns(builtIns: List<BuiltInExpression>): String {
        val expressions = builtIns.joinToString(" or ") { "'${it.expression}'" }
        val recorded = builtIns.filter { it.declared.isNotEmpty() }
            .joinToString("") { "the list ${quote(it.declared)} or " }
        val (subject, target) = when (builtIns.size) {
            1 -> "expression $expressions was" to "it"
            else -> "expressions $expressions were" to "one of them"
        }
        return "the plugin's built-in $subject written for ${recorded}a list that declares $target"
    }

    /** The way a declared SPDX [expression] allows use: its licenses when approved, how it reads, and its tree. */
    private fun expressionOption(expression: String): LicenseOption = SpdxExpression(expression).let { parsed ->
        val result = parsed.evaluate()
        LicenseOption(result.licenses, result.describe(expression), parsed.tree)
    }

    /**
     * What a license entry declares as a syntax tree: its id, or its expression; null for an entry given by a name or
     * URL only, and for an expression that is malformed or too complex to evaluate.
     */
    private fun declaredNode(choice: DependencyReport.LicenseChoice): SpdxExpression.Node? {
        val license = choice.license
        val expression = choice.expression
        return when {
            license != null -> declaredLicense(license)
            expression != null -> SpdxExpression(expression).tree
            else -> null
        }
    }

    /** A license entry as CycloneDX wrote it: its expression, else the first of its id, name and URL. */
    private fun describeChoice(choice: DependencyReport.LicenseChoice): String =
        choice.expression ?: choice.license?.run { id ?: name ?: url } ?: ""

    /** The [items], each in single quotes, separated by commas. */
    private fun quote(items: List<String>) = items.joinToString { "'$it'" }

    /**
     * The [file] the licenses were read from, the [bundled] BOMs joined to it and, when known, how this build obtained
     * it, its [origin]; finding out the origin may wait for a build event, so it is only asked for when a message needs
     * it.
     */
    private class LicenseSource(val file: File, val origin: () -> String?, val bundled: List<File>) {
        /**
         * The file alone, its origin not asked for: the description of a frontend's BOM and of pnpm's license list,
         * which the plugin's BOM task, the one file with an origin, never writes.
         */
        val path: String get() = "'${file.absolutePath}'"

        /** The file with its origin and, with [withBundled], the bundled BOMs joined to it. */
        fun describe(withBundled: Boolean): String {
            val origin = origin()
            val main = if (origin == null) path else "$path ($origin)"
            if (!withBundled || bundled.isEmpty()) return main
            val noun = if (bundled.size == 1) "BOM" else "BOMs"
            return "$main with the bundled $noun ${bundled.joinToString { "'${it.absolutePath}'" }}"
        }
    }

    private fun describeUnresolvedMetadata(component: DependencyReport.Component): String {
        val reason = component.properties
            ?.firstOrNull { it.name == METADATA_UNRESOLVED_PROPERTY }
            ?.value
            ?: return ""
        return " (its Maven metadata is incomplete: $reason)"
    }

    /**
     * A problem for each npm package of [root] and component of another kind that share a key, the coordinates by
     * which the SBOM finds a module version's concluded license and file name, so that the two would share them. A
     * component without a group counts too, under an empty group.
     */
    private fun describeKindClashes(root: ObjectNode): List<String> {
        val kinds = mutableMapOf<Coordinates, Pair<Boolean, String>>()
        return BomFilter.components(root).mapNotNull { component ->
            val identity = BomFilter.identityOf(component)
            val named = BomFilter.nonEmptyRefOf(component) ?: component.get("purl")?.takeIf { it.isTextual }?.asText()
                ?: "${component.path("name").asText()}@${component.path("version").asText()}"
            val first = kinds.putIfAbsent(identity.key, identity.isNpm to named)
            if (first == null || first.first == identity.isNpm) return@mapNotNull null
            val (npmPackage, other) = if (identity.isNpm) named to first.second else first.second to named
            "'${identity.key}' names both the npm package '$npmPackage' and '$other', which is no npm package: the " +
                "license tasks and the SBOM key a module version by these coordinates, so the two would share a " +
                "license and a file name; the plugin cannot tell them apart"
        }
    }

    private fun failOnProblems(source: LicenseSource, problems: List<String>) {
        check(problems.isEmpty()) {
            val noun = if (problems.size == 1) "problem" else "problems"
            "${problems.size} license $noun found in ${source.describe(withBundled = true)}:\n" +
                    problems.joinToString("\n") { "  $it" }
        }
    }

    private fun resolvePnpmLicenses(
        source: LicenseSource,
        tree: JsonNode,
        own: OwnModules,
        settings: Settings,
        decisions: Decisions,
        problems: MutableList<String>,
    ): TreeMap<Coordinates, ResolvedDependency> {
        val entries = TreeMap<Coordinates, ResolvedDependency>(RESULT_ORDER)
        for ((_, packages) in tree.properties()) {
            for (pkg in packages) {
                val name = pkg.get("name")?.asText() ?: continue
                val spdxId = pkg.get("license")?.asText()
                // pnpm lists a package once with every version it installed, each one shipping
                for (version in pkg.get("versions")?.map { it.asText() }.orEmpty()) {
                    val coordinates = Coordinates("", name, version)
                    // an own package is hidden unless listed, whatever it declares: internal frontend packages carry
                    // licenses, so a license tells nothing about being public here
                    if (own.classify(coordinates) == OwnModules.Kind.INTERNAL) {
                        decisions.leftOut(listOf(coordinates.moduleId), INTERNAL_REASON)
                        continue
                    }
                    // pnpm writes Unknown for a package that declares no license
                    val declared = listOfNotNull(spdxId?.takeIf { it != "Unknown" })
                    val trees = { DeclaredLicenses(declared.map { SpdxExpression(it).tree }) }
                    if (decisions.settle(coordinates, trees, declared, entries)) continue
                    val resolvedLicense = resolveOverriddenOrBuiltIn(coordinates.moduleId, settings.overriddenLicenses)
                    if (resolvedLicense != null) {
                        entries.add(ResolvedDependency(coordinates, listOf(resolvedLicense)))
                        continue
                    }
                    if (spdxId == null || spdxId == "Unknown") {
                        problems += "No license found for '$coordinates'"
                        continue
                    }
                    val result = SpdxExpression(spdxId).evaluate()
                    if (result.licenses == null) {
                        problems += "License not on the approved list for '$coordinates': ${result.describe(spdxId)}"
                        continue
                    }
                    entries.add(ResolvedDependency(coordinates, result.licenses))
                }
            }
        }
        // the list holds npm packages alone, so a lenient task skips a decision on group:name, as for a frontend's BOM
        val inputKinds = if (tree.any { it.size() > 0 }) setOf(true) else emptySet()
        problems += decisions.describeUnused("a package goes by its name, without a version") { moduleId ->
            reportsUnused(settings, inputKinds, moduleId)
        }
        failOnProblems(source, problems)
        return entries
    }

    // why an unused decision matches nothing when the filter left its module out, and what to do about it
    private const val INTERNAL_REASON = "as it is an internal own module: remove it"
    private const val PROVIDED_REASON = "as the host provides it (hivemqProvided): remove it"
    private const val UNLISTED_REASON = "as it is an own module that is neither listed nor internal: list it in " +
        "allowedArtifacts if it is public, otherwise remove the decision"

    /**
     * A `LicenseRef-` for terms of our own, with the prefix in the letter case SPDX writes it and an SPDX idstring: the
     * form a license decision and the license of the build's own component in an SBOM take.
     */
    internal val DECIDED_REFERENCE = Regex("""${Regex.escape(DecidedLicense.REFERENCE_PREFIX)}[A-Za-z0-9.-]+""")

    // an SPDX license id as a decision may name it: an idstring, without the "+" of later versions
    private val DECIDED_ID = Regex("""[A-Za-z0-9.-]+""")

    /** The `spdx.schema.json` that CycloneDX ships, read each time, so that no caller keeps the whole tree. */
    internal fun readSpdxSchema(): JsonNode {
        val schema = checkNotNull(Version::class.java.getResourceAsStream("/spdx.schema.json")) {
            "The SPDX license list of CycloneDX, spdx.schema.json, is not on the classpath"
        }
        return schema.use { ObjectMapper().readTree(it) }
    }

    /**
     * The ids CycloneDX takes as a `license.id`, by their lower case, each in its own letter case: the enum of the
     * schema [readSpdxSchema] reads, with the license and the exception ids of the SPDX lists alike, which
     * [SPDX_EXCEPTIONS] tells apart. Read once, when a decision on an SPDX id first needs it; a schema without ids
     * fails, so that a broken jar does not reject every decision as naming no SPDX id.
     */
    internal val SPDX_LICENSE_LIST: Map<String, String> by lazy {
        val ids = checkNotNull(readSpdxSchema().get("enum")) { "spdx.schema.json has no enum" }
        ids.associate { it.asText().lowercase() to it.asText() }.also {
            check(it.isNotEmpty()) { "spdx.schema.json lists no SPDX id" }
        }
    }

    /**
     * The ids of the SPDX license exceptions, by their lower case, from a copy of the SPDX exception list among the
     * plugin's resources: [SPDX_LICENSE_LIST] holds them too, while a decision names a license. Read once, when a
     * decision on an SPDX id first needs it.
     */
    internal val SPDX_EXCEPTIONS: Set<String> by lazy {
        val list = checkNotNull(LicenseResolver::class.java.getResourceAsStream("spdx-exceptions.txt")) {
            "The SPDX exception list of the plugin, spdx-exceptions.txt, is not on the classpath"
        }
        list.bufferedReader().use { it.readLines() }
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapTo(hashSetOf()) { it.lowercase() }
            .also { check(it.isNotEmpty()) { "spdx-exceptions.txt lists no SPDX id" } }
    }

    // what a decision has to name, for a message about one that names something else
    private const val DECISION_FORM =
        "a decision names an SPDX license id, without an exception or a '+', or LicenseRef- followed by letters, " +
            "digits, '.' and '-'"

    /**
     * Checks what shows without reading a module: a [licenseDecisions] entry with a blank license or reason, a license
     * that is not one license (see [decidedId]) or not on the SPDX license list, a URL that is not an absolute http(s)
     * one, which the reports link and the SBOM writes, or a module that [overriddenLicenses] names too. Adds the
     * problems found and returns the modules they concern, which are resolved no further.
     */
    private fun checkDecisions(
        licenseDecisions: Map<String, LicenseDecision>,
        overriddenLicenses: Map<String, String>,
        problems: MutableList<String>,
    ): Set<String> {
        val setAside = mutableSetOf<String>()
        for ((moduleId, decision) in licenseDecisions) {
            val found = buildList {
                // no Maven group starts with @: the group and name CycloneDX splits a scoped npm package into
                if (moduleId.startsWith("@") && ':' in moduleId) {
                    add(
                        "License decision for '$moduleId' names no module: a Maven group does not start with '@', " +
                            "and an npm package goes by its package name, '${moduleId.replaceFirst(':', '/')}'"
                    )
                }
                val license = decision.license
                when {
                    license.isBlank() -> add("License decision for '$moduleId' names no license")
                    DECIDED_REFERENCE.matches(license) -> Unit
                    decidedId(license) == null -> add(
                        "License decision for '$moduleId' names '$license', which is not one license: $DECISION_FORM"
                    )
                    isSpdxException(license) -> add(
                        "License decision for '$moduleId' names '$license', which is an SPDX license exception, not " +
                            "a license: a decision names a license, or terms of our own as a LicenseRef-"
                    )
                    // else the reports would link a page that does not exist, the SBOM an id its schema rejects
                    listedId(license) == null -> add(
                        "License decision for '$moduleId' names '$license', which is not an SPDX license id: name " +
                            "terms of our own as a LicenseRef-"
                    )
                }
                val url = decision.url
                if (url != null && !isWebUrl(url)) {
                    add(
                        "License decision for '$moduleId' gives '$url' as its URL, which is not an absolute http or " +
                            "https URL"
                    )
                }
                if (decision.reason.isBlank()) {
                    add(
                        "License decision for '$moduleId' gives no reason: a decision says why the module may be " +
                            "used under its license"
                    )
                }
                if (moduleId in overriddenLicenses) {
                    add(
                        "'$moduleId' has both a license decision and an overridden license: settle it with one of " +
                            "the two"
                    )
                }
            }
            problems += found
            if (found.isNotEmpty()) setAside += moduleId
        }
        return setAside
    }

    /**
     * The canonical form of [license] when it is one SPDX license id: a deprecated id takes the one SPDX replaces it
     * with, and one that stands for a license with an exception, such as `GPL-2.0-with-classpath-exception`, is not one
     * license. Null otherwise.
     */
    private fun decidedId(license: String): SpdxExpression.Node.Leaf? {
        if (!DECIDED_ID.matches(license) || SpdxExpression.REFERENCE_PREFIX.containsMatchIn(license)) return null
        val canonical = SpdxExpression.Node.Leaf(license).canonical() as? SpdxExpression.Node.Leaf ?: return null
        return canonical.takeIf { it.exception == null }
    }

    /**
     * Whether [license] is one SPDX id, see [decidedId], that names a license exception (see [SPDX_EXCEPTIONS]).
     * Neither a license decision nor the license of the build's own component in an SBOM may name one.
     */
    internal fun isSpdxException(license: String): Boolean =
        decidedId(license)?.let { it.id.lowercase() in SPDX_EXCEPTIONS } == true

    /**
     * The SPDX id [license], which a decision names, in canonical form and in the letter case of the SPDX license
     * list; null when it is not one license id, see [decidedId], or not on that list.
     */
    private fun listedId(license: String): String? = decidedId(license)?.let { SPDX_LICENSE_LIST[it.id.lowercase()] }

    /**
     * [license] as one SPDX license id, the rule for the license of the build's own component in an SBOM: in canonical
     * form, a deprecated id replaced by its current one such as `GPL-2.0` by `GPL-2.0-only`, in the letter case of the
     * SPDX license list. Null for an exception ([isSpdxException]), for an id that stands for a license with an
     * exception such as `GPL-2.0-with-classpath-exception` (see [decidedId]), and for anything not on that list.
     */
    internal fun licenseIdOf(license: String): String? = if (isSpdxException(license)) null else listedId(license)

    /**
     * Whether the SPDX license [id] alone satisfies [node], so that it is one of the ways the expression allows use, as
     * the approval reads them: a license satisfies itself, compared in canonical form and regardless of case, but not
     * as one with an exception; an OR needs one operand satisfied, an AND every one. `MIT` thus satisfies
     * `MIT AND (Apache-2.0 OR MIT)`, but not `MIT AND GPL-3.0-only`.
     */
    private fun satisfiedAlone(node: SpdxExpression.Node, id: String): Boolean = when (node) {
        is SpdxExpression.Node.Leaf -> (node.canonical() as? SpdxExpression.Node.Leaf)
            ?.let { it.exception == null && it.id.equals(id, ignoreCase = true) } == true
        is SpdxExpression.Node.Or -> node.operands.any { satisfiedAlone(it, id) }
        is SpdxExpression.Node.And -> node.operands.all { satisfiedAlone(it, id) }
    }

    /**
     * What a module's license list declares: the syntax tree of each entry, or of the [builtIn] that stands for it;
     * [unreviewed] for a list of several licenses that no built-in expression covers.
     */
    private class DeclaredLicenses(
        val trees: List<SpdxExpression.Node?>,
        val builtIn: String? = null,
        val unreviewed: Boolean = false,
    )

    /**
     * The license decisions of one resolution, by module id, and the modules [setAside] because their decision or their
     * override cannot be applied; adds what it finds to [problems], and remembers which modules with a decision the
     * input lists, and why others were left out, for [describeUnused].
     */
    private class Decisions(
        private val decisions: Map<String, LicenseDecision>,
        private val setAside: Set<String>,
        private val problems: MutableList<String>,
    ) {
        private val seen = mutableSetOf<String>()
        private val reasons = mutableMapOf<String, String>()

        /**
         * Records that the [modules] are left out, with [reason], why and what to do, unless one is recorded for a
         * module already.
         */
        fun leftOut(modules: Collection<String>, reason: String) {
            for (module in modules) {
                if (module in decisions) reasons.putIfAbsent(module, reason)
            }
        }

        /**
         * Settles the module at [coordinates] when it is set aside or has a decision, and returns whether it did; the
         * caller resolves any other module. A decided module goes into [entries] under the license its decision
         * names: a `LicenseRef-` needs nothing declared, while an SPDX id has to be one of the ways the [declared]
         * licenses, its list or the built-in expression that stands for it, allow it to be used on its own, compared in
         * canonical form and written in the letter case of the SPDX license list, and fails for a list of several
         * licenses that no built-in expression covers. One that is none of them is a problem, naming the entries as
         * [written] and [note] about the module's metadata.
         */
        fun settle(
            coordinates: Coordinates,
            declared: () -> DeclaredLicenses,
            written: List<String>,
            entries: MutableMap<Coordinates, ResolvedDependency>,
            note: () -> String = { "" },
        ): Boolean {
            val moduleId = coordinates.moduleId
            val decision = decisions[moduleId]
            if (decision != null) seen += moduleId
            if (moduleId in setAside) return true
            if (decision == null) return false
            val licenses by lazy(declared)
            val reference = DECIDED_REFERENCE.matches(decision.license)
            val start = "License decision for '$coordinates'${note()} names '${decision.license}'"
            // the list may mean that all its licenses apply, so one of them alone could drop the others
            if (!reference && licenses.unreviewed) {
                problems += "$start for its declared licenses ${quote(written)}, a list of several licenses the " +
                    "plugin has not reviewed: add the list to the plugin's built-in expressions, or name terms of " +
                    "our own as a LicenseRef-"
                return true
            }
            // a LicenseRef- names terms of our own, which nothing has to declare
            val license = if (reference) decision.license else declaredId(moduleId, decision.license, licenses.trees)
            if (license != null) {
                entries.add(ResolvedDependency(coordinates, listOf(DecidedLicense(license, decision.url))))
                return true
            }
            val readAs = licenses.builtIn?.let { ", read as the plugin's built-in expression '$it'," }.orEmpty()
            problems += if (written.isEmpty()) {
                "$start, but the module declares no license: name an approved license in overriddenLicenses " +
                    "instead, or terms of our own as a LicenseRef-"
            } else {
                "$start, which is not one of the ways its declared licenses ${quote(written)}$readAs allow it to be " +
                    "used: a decision accepts a license the module may be used under on its own, or names terms of " +
                    "our own as a LicenseRef-"
            }
            return true
        }

        /**
         * The SPDX id [license], which the decision for [moduleId] names, as [listedId] writes it, when it satisfies
         * one of the [declared] trees on its own ([satisfiedAlone]), so that it is a way to use the module; null when
         * it satisfies none.
         */
        private fun declaredId(moduleId: String, license: String, declared: List<SpdxExpression.Node?>): String? {
            val decided = checkNotNull(listedId(license)) {
                "License decision '$license' for '$moduleId' was not set aside"
            }
            return decided.takeIf { declared.filterNotNull().any { satisfiedAlone(it, decided) } }
        }

        /**
         * A problem for each decision whose module the input does not list, so that none outlives its module, with the
         * reason the module was left out, or else with [idForm], how the input names modules. A decision whose module
         * id [reported] rejects is none, as a lenient caller does for one whose form the input holds no module of:
         * every license task the plugin configures but the SBOM task of a frontend shipped as a folder gets the
         * build's decisions, while the bundled BOMs reach only some of them, so such a decision may be for a module
         * that another task checks.
         */
        fun describeUnused(idForm: String, reported: (String) -> Boolean = { true }): List<String> =
            (decisions.keys - seen).filter(reported).map { moduleId ->
                val start = "License decision for '$moduleId' matches no dependency whose license is checked"
                when (val reason = reasons[moduleId]) {
                    null -> "$start ($idForm): remove it, or correct the id"
                    else -> "$start, $reason"
                }
            }
    }

    // the caller has already set aside modules whose override names an unknown license, so one here is a bug
    private fun resolveOverriddenOrBuiltIn(moduleId: String, overriddenLicenses: Map<String, String>): KnownLicense? =
        overriddenLicenses[moduleId]?.let { spdxId ->
            checkNotNull(knownLicense(spdxId)) { "Overridden license '$spdxId' for '$moduleId' was not set aside" }
        } ?: BUILT_IN_LICENSES[moduleId]

    /**
     * Picks, among the ways a dependency may be used, the one with the fewest obligations: the option whose least
     * permissive license comes first in [LICENSE_ORDER], and of equally ranked options the one with fewer licenses.
     * The first of equal options wins.
     */
    internal fun chooseOption(options: List<List<KnownLicense>?>): List<KnownLicense>? = options
        .filterNotNull()
        .minWithOrNull(compareBy({ option -> option.maxOf { LICENSE_ORDER.indexOf(it) } }, { it.size }))

    // a name that declares MPL 2.0 and nothing else, such as "MPL 2.0" or "Mozilla Public License, Version 2.0"
    private val MPL_2_0_NAME = Regex("""(MPL|Mozilla Public License)[\s,-]*(v\.?|[Vv]ersion)?\s*2\.0""")

    // a name that says MPL without a version, which only the MPL 2.0 URL completes
    private val MPL_NAME = Regex("""MPL|Mozilla Public License""")

    // the MPL 2.0 text on mozilla.org
    private val MPL_2_0_URL = Regex("""https?://(www\.)?mozilla\.org/(en-US/)?MPL/2\.0(/.*)?""")

    // the URL of an unapproved MPL on any host: MPL 1.x, or MPL 2.0 without the copyleft exception
    private val UNAPPROVED_MPL_URL =
        Regex("""(MPL|mozilla)[/-]?v?1[.-][01]|copyleft-exception""", RegexOption.IGNORE_CASE)

    /**
     * Whether a license entry without an SPDX id is MPL-2.0: its name declares MPL 2.0 and nothing else, or says MPL
     * without a version next to the MPL 2.0 URL. A URL of an unapproved MPL rules it out.
     */
    private fun isMpl20(name: String, url: String?): Boolean {
        if (url != null && UNAPPROVED_MPL_URL.containsMatchIn(url)) return false
        return name.matches(MPL_2_0_NAME) || (name.matches(MPL_NAME) && url != null && url.matches(MPL_2_0_URL))
    }

    /**
     * Puts [dependency] into the result under its coordinates, one entry per module version. Components that share
     * coordinates count as one module version, the one resolved last standing: Maven variants of a module that differ
     * in their classifier alone, as netty's native jars share `group:name:version`, and an npm package with and without
     * purl qualifiers. An npm package and a component of another kind under the same coordinates fail the resolution
     * instead (see [resolveLicenses]), as they would share a license and a file name.
     */
    private fun MutableMap<Coordinates, ResolvedDependency>.add(dependency: ResolvedDependency) {
        this[dependency.coordinates] = dependency
    }

    fun convertLicense(license: DependencyReport.LicenseEntry, coordinates: Coordinates): License {
        // CycloneDX provides SPDX IDs directly when available
        val spdxId = license.id
        if (spdxId != null) {
            val known = knownLicense(spdxId)
            if (known != null) return known
            return UnknownLicense(spdxId, license.url)
        }

        // fall back to name/url-based matching
        val name = license.name ?: return UnknownLicense("Unknown", license.url)
        val url = license.url
        return when {
            name.matches(".*Apache.*[\\s\\-v](2\\.0.*|2(\\s.*|$))".toRegex()) -> KnownLicense.APACHE_2_0
            name == "Bouncy Castle Licence" -> KnownLicense.BOUNCY_CASTLE
            name.matches("(.*BSD.*2.*[Cc]lause.*)|(.*2.*[Cc]lause.*BSD.*)".toRegex()) -> KnownLicense.BSD_2_CLAUSE
            name.matches("(.*BSD.*3.*[Cc]lause.*)|(.*3.*[Cc]lause.*BSD.*)|(.*[Nn]ew.*BSD.*)|(.*BSD.*[Nn]ew.*)".toRegex()) || (url == "https://opensource.org/licenses/BSD-3-Clause") -> KnownLicense.BSD_3_CLAUSE
            name.matches(".*Blue.*Oak.*1\\.0.*".toRegex()) -> KnownLicense.BLUE_OAK_1_0_0
            name.matches(".*Creative.*Commons.*Attribution.*4\\.0.*".toRegex()) -> KnownLicense.CC_BY_4_0
            name == "CC0" -> KnownLicense.CC0_1_0
            name == "Public Domain, per Creative Commons CC0" -> KnownLicense.CC0_1_0
            url == "https://glassfish.dev.java.net/public/CDDLv1.0.html" -> KnownLicense.CDDL_1_0
            (url == "https://oss.oracle.com/licenses/CDDL+GPL-1.1") || (url == "https://github.com/javaee/javax.annotation/blob/master/LICENSE") || (url == "https://glassfish.java.net/public/CDDL+GPL_1_1.html") -> KnownLicense.CDDL_1_1
            name.matches(".*(EDL|Eclipse.*Distribution.*License).*1\\.0.*".toRegex()) -> KnownLicense.EDL_1_0
            name.matches(".*(EPL|Eclipse.*Public.*License).*1\\.0.*".toRegex()) -> KnownLicense.EPL_1_0
            name.matches(".*(EPL|Eclipse.*Public.*License).*2\\.0.*".toRegex()) -> KnownLicense.EPL_2_0
            name == "Go License" -> KnownLicense.GO
            name.matches(".*MIT(\\s.*|$)".toRegex()) -> KnownLicense.MIT
            name.matches(".*MIT-0.*".toRegex()) -> KnownLicense.MIT_0
            name == "Public Domain" -> KnownLicense.PUBLIC_DOMAIN
            name == "Unicode/ICU License" -> KnownLicense.UNICODE_3_0
            name == "Universal Permissive License, Version 1.0" -> KnownLicense.UPL_1_0
            url == "http://www.w3.org/Consortium/Legal/copyright-software-19980720" -> KnownLicense.W3C_19980720
            name.matches(".*(LGPL|GNU.*Lesser).*2\\.1.*".toRegex()) -> KnownLicense.LGPL_2_1_OR_LATER
            isMpl20(name, url) -> KnownLicense.MPL_2_0
            // from here license name and url are not enough to determine the exact license, so we checked the specific dependency manually
            (name == "BSD") && (((coordinates.group == "dk.brics.automaton") && (coordinates.name == "automaton")) || ((coordinates.group == "org.picocontainer") && (coordinates.name == "picocontainer")) || ((coordinates.group == "org.ow2.asm") && (coordinates.name == "asm"))) -> KnownLicense.BSD_3_CLAUSE
            else -> UnknownLicense(name, url)
        }
    }
}
