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

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.hivemq.tools.license.gradle.NpmPackages
import java.io.File
import java.io.IOException

/**
 * The BOMs `pnpm sbom` writes for a frontend, every component an npm package and the top-level component the
 * frontend's own package: checks their shape, joins their packages to the BOM of a jar that bundles the frontend, and
 * names the deliverable when such a BOM describes a frontend that ships on its own.
 */
internal object NpmBoms {

    /** The command whose output the plugin expects, named in the messages about a file of the wrong shape. */
    val COMMAND = command("1.6")

    /** pnpm's license list as the messages name it, the output that the BOM of [COMMAND] supersedes. */
    const val LICENSE_LIST = "pnpm's license list (pnpm licenses list --json)"

    /**
     * The command that writes the BOM of a frontend in CycloneDX [specVersion], listing only the packages that ship:
     * `--prod` leaves out those that only development dependencies bring in.
     */
    private fun command(specVersion: String) =
        "pnpm sbom --sbom-format cyclonedx --sbom-spec-version $specVersion --prod"

    // all that pnpm writes; anything else would describe more than the packages and their graph, the only parts that
    // join the SBOM, so a file carrying more is not taken silently
    private val FIELDS = setOf(
        $$"$schema", "bomFormat", "specVersion", "serialNumber", "version", "metadata", "components", "dependencies",
    )

    // how many items a message names when more are affected, so that one about a thousand stays readable
    private const val EXAMPLES = 3

    // the first pnpm major whose BOM holds the packages' dependency graph; pnpm 11 writes each package under one parent
    private const val FIRST_PNPM_MAJOR = 12

    // the major of a version, 11 of 11.28.12; anything else is a version the check cannot read
    private val MAJOR_VERSION = Regex("""(\d+)(?:\..*)?""")

    /**
     * Whether [node] is pnpm's license list, as `pnpm licenses list --json` writes it: a JSON object, empty without
     * packages, whose every value is an array of packages, each a JSON object with a textual `name` and a non-empty
     * array of text values in `versions`, the versions it installed, without which its license would go unchecked. The
     * license tasks read it in place of a BOM, so anything that is neither it nor a CycloneDX BOM ([isCycloneDx]) fails
     * them.
     */
    fun isLicenseList(node: JsonNode?): Boolean = node is ObjectNode && node.properties().all { (_, packages) ->
        packages is ArrayNode && packages.all { pkg ->
            val versions = pkg.get("versions")
            pkg is ObjectNode && pkg.get("name")?.isTextual == true &&
                versions is ArrayNode && !versions.isEmpty && versions.all { it.isTextual }
        }
    }

    /**
     * Whether the license tasks read [node] as a CycloneDX BOM: a JSON object with `bomFormat` CycloneDX, or with
     * `components`, which a BOM may leave out when empty and pnpm's license list never has.
     */
    fun isCycloneDx(node: JsonNode?): Boolean =
        node is ObjectNode && (node.get("bomFormat")?.textValue() == "CycloneDX" || node.has("components"))

    /** What [node], no CycloneDX BOM, is as the messages say it: [LICENSE_LIST] ([isLicenseList]), or no BOM. */
    fun describeKind(node: JsonNode?): String = if (isLicenseList(node)) LICENSE_LIST else "no CycloneDX BOM"

    /**
     * Reads [file] as a bundled BOM, which must have the shape [requireShape] checks and declare [specVersion], that of
     * the BOM it joins, so that the SBOM stays valid for the version it declares; throws [SbomException] otherwise.
     */
    fun read(file: File, specVersion: String?): ObjectNode {
        val source = "The bundled BOM '${file.absolutePath}'"
        if (!file.isFile) throw SbomException("$source does not exist or is not a file: write it with $COMMAND")
        val root = try {
            BomJson.read(file.readBytes(), subject = "it", possessive = "its")
        } catch (e: SbomException) {
            throw SbomException("$source cannot be read: ${e.message}; write it with $COMMAND")
        } catch (e: IOException) {
            throw SbomException("$source cannot be read: ${e.message ?: e.javaClass.name}; write it with $COMMAND")
        }
        requireShape(root, source)
        val declared = root.get("specVersion")?.asText()
        if (specVersion == null) {
            throw SbomException("$source cannot join a BOM that declares no specVersion, which it has to match")
        }
        if (declared != specVersion) {
            throw SbomException(
                "$source declares CycloneDX specVersion $declared, the BOM it joins $specVersion: write it with " +
                    command(specVersion)
            )
        }
        return root
    }

    /**
     * Throws [SbomException], its message starting with [source], unless [root] is a CycloneDX BOM that pnpm 12 or
     * later wrote, as far as its metadata names the pnpm version, with no fields but those pnpm writes, a textual
     * specVersion, a top-level component that is an npm package with a bom-ref and no components of its own, a
     * dependency graph of entries with a textual ref and no fields but ref and dependsOn, one of them for the top-level
     * component, every ref and target naming the top-level component or a listed one, and a bom-ref that no other
     * component carries, the top-level one included, a `pkg:npm` purl and a textual name and version on every
     * component, the components being an array of JSON objects, at any depth, when present. A component of scope
     * `excluded` fails too: pnpm gives it to a package that only development dependencies bring in when it runs
     * without `--prod`, so the BOM lists packages that do not ship.
     */
    fun requireShape(root: ObjectNode, source: String) {
        if (root.get("bomFormat")?.textValue() != "CycloneDX") {
            throw SbomException("$source is ${describeKind(root)}: write the BOM with $COMMAND")
        }
        val pnpm = pnpmVersion(root)
        val major = pnpm?.let { MAJOR_VERSION.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
        if (major != null && major < FIRST_PNPM_MAJOR) {
            throw SbomException(
                "$source was written by pnpm $pnpm, which writes each package under one parent, so that its graph is " +
                    "a tree instead of the packages' dependency graph: write it with pnpm $FIRST_PNPM_MAJOR or " +
                    "later, running $COMMAND"
            )
        }
        val extra = root.fieldNames().asSequence().filterNot { it in FIELDS }.sorted().toList()
        if (extra.isNotEmpty()) {
            throw SbomException(
                "$source carries ${extra.joinToString()}, which the plugin does not take from it, as only the " +
                    "packages and their dependency graph join the SBOM; ${awaitReview(extra)}"
            )
        }
        if (root.get("specVersion")?.isTextual != true) {
            throw SbomException("$source has no textual specVersion: write it with $COMMAND")
        }
        val top = root.path("metadata").path("component")
        if (BomFilter.nonEmptyRefOf(top) == null || !BomFilter.isNpm(top)) {
            throw SbomException(
                "$source has no top-level component that is an npm package with a bom-ref, the frontend's own " +
                    "package that $COMMAND writes"
            )
        }
        if (top.has("components")) {
            throw SbomException(
                "$source has components nested in its top-level component, which would not join the SBOM: " +
                    "write it with $COMMAND"
            )
        }
        if (root.has("components") && root.get("components") !is ArrayNode) {
            throw SbomException("$source has components that are no JSON array: write it with $COMMAND")
        }
        val badComponents = malformedComponents(root, "")
        if (badComponents.isNotEmpty()) {
            throw SbomException(
                "$source has malformed components: ${badComponents.joinToString()}; write it with $COMMAND"
            )
        }
        val dependencies = root.get("dependencies") as? ArrayNode
            ?: throw SbomException("$source has no dependency graph (dependencies): write it with $COMMAND")
        if (dependencies.any { it !is ObjectNode || it.get("ref")?.isTextual != true }) {
            throw SbomException(
                "$source has dependency entries that are no object with a textual ref: write it with $COMMAND"
            )
        }
        val malformed = dependencies.any { entry ->
            val dependsOn = entry.get("dependsOn") ?: return@any false
            dependsOn !is ArrayNode || dependsOn.any { !it.isTextual }
        }
        if (malformed) {
            throw SbomException(
                "$source has dependency entries whose dependsOn is no array of text values: write it with $COMMAND"
            )
        }
        // pnpm writes these two alone; another field, such as provides, could name components no check here sees
        val entryFields = dependencies.flatMap { it.fieldNames().asSequence().toList() }
            .filterNot { it == "ref" || it == "dependsOn" }.distinct().sorted()
        if (entryFields.isNotEmpty()) {
            throw SbomException(
                "$source has dependency entries that carry ${entryFields.joinToString()}, which could name " +
                    "components the plugin does not check; ${awaitReview(entryFields)}"
            )
        }
        // the only link from the packages to what ships them: without it, they would join as orphans
        val topRef = BomFilter.nonEmptyRefOf(top)
        if (dependencies.none { it.get("ref").asText() == topRef }) {
            throw SbomException(
                "$source has no dependency entry for its top-level component '$topRef', which links its packages to " +
                    "what ships them: write it with $COMMAND"
            )
        }
        val components = BomFilter.components(root)
        val unnamed = components.filter { BomFilter.nonEmptyRefOf(it) == null || !BomFilter.isNpm(it) }
        if (unnamed.isNotEmpty()) {
            throw SbomException(
                "$source has components without a bom-ref or without a pkg:npm purl: " +
                    "${examples(unnamed.map(::describe))}; write it with $COMMAND"
            )
        }
        // CycloneDX wants every bom-ref unique, as the dependency graph could not tell such components apart
        val duplicates = (listOf(top) + components).mapNotNull(BomFilter::nonEmptyRefOf)
            .groupingBy { it }.eachCount().filterValues { it > 1 }.keys.sorted()
        if (duplicates.isNotEmpty()) {
            throw SbomException(
                "$source has bom-refs that several components carry: ${examples(duplicates)}; write it with $COMMAND"
            )
        }
        // a node without a component would keep its package out of the license check and name nothing in the SBOM
        val listed = (listOf(top) + components).mapNotNullTo(hashSetOf(), BomFilter::nonEmptyRefOf)
        val unlisted = dependencies.flatMap { entry ->
            listOf(entry.get("ref").asText()) + (entry.get("dependsOn") as? ArrayNode)?.map { it.asText() }.orEmpty()
        }.filterNot { it in listed }.distinct().sorted()
        if (unlisted.isNotEmpty()) {
            throw SbomException(
                "$source has a dependency graph that names components it does not list: " +
                    "${examples(unlisted.map { "'$it'" })}; write it with $COMMAND"
            )
        }
        // the license tasks bind both as text, and fail on anything else without naming the file
        val unversioned = components.filter { component ->
            listOf("name", "version").any { component.get(it)?.isTextual != true }
        }
        if (unversioned.isNotEmpty()) {
            throw SbomException(
                "$source has components without a textual name or version: " +
                    "${examples(unversioned.mapNotNull(BomFilter::nonEmptyRefOf))}; write it with $COMMAND"
            )
        }
        val developmentOnly = components.filter(BomFilter::isExcluded)
        if (developmentOnly.isNotEmpty()) {
            val packages = if (developmentOnly.size == 1) "a package" else "${developmentOnly.size} packages"
            throw SbomException(
                "$source lists $packages that only development dependencies bring in (scope excluded): " +
                    "${examples(developmentOnly.map(::describe))}; it was written without --prod: write it with " +
                    COMMAND
            )
        }
    }

    /**
     * The advice for a file that carries [fields] the plugin does not take: the same command writes them again, so a
     * plugin release has to review them, and until then a pnpm release that does not write them has to write the file.
     */
    private fun awaitReview(fields: List<String>): String {
        val one = fields.size == 1
        return "the plugin needs a release that reviews " + (if (one) "the field" else "the fields") +
            "; until then, write the file with a pnpm release whose output does not carry " +
            (if (one) "it" else "them")
    }

    /**
     * The version of pnpm that the metadata of [root] names as the tool that wrote it, in `metadata.tools.components`
     * as CycloneDX 1.5 and later write it, or in the array `metadata.tools` of the earlier versions; null when no entry
     * named pnpm has a textual version.
     */
    private fun pnpmVersion(root: ObjectNode): String? {
        val tools = root.path("metadata").path("tools")
        val entries = if (tools.isArray) tools else tools.path("components")
        return entries.firstOrNull { it.path("name").textValue() == "pnpm" && it.path("version").isTextual }
            ?.path("version")?.textValue()
    }

    /**
     * What is malformed in the `components` of [node], below [pointer], and in those of its components, at any depth,
     * in document order: each entry that is no JSON object and each nested `components` that is no JSON array, by its
     * JSON pointer. [BomFilter.components] skips them, so they would vanish silently.
     */
    private fun malformedComponents(node: JsonNode, pointer: String): List<String> = buildList {
        val components = node.get("components") ?: return@buildList
        if (components !is ArrayNode) {
            add("$pointer/components is no JSON array")
            return@buildList
        }
        components.forEachIndexed { index, entry ->
            val at = "$pointer/components/$index"
            if (entry is ObjectNode) addAll(malformedComponents(entry, at)) else add("$at is no JSON object")
        }
    }

    /** Whether the top-level component of [root] is an npm package, so that the BOM describes a frontend. */
    fun hasNpmRoot(root: ObjectNode): Boolean = BomFilter.isNpm(root.path("metadata").path("component"))

    /**
     * Joins each of [bundled], a file and the BOM [read] gave for it, to [root]: its components go after those of
     * [root], those of all files together sorted by bom-ref (see [sortComponents]), its dependency entries along, and
     * the direct dependencies of its top-level component, the frontend's own package, become direct dependencies of the
     * top-level component of [root], the artifact the frontend ships in; the frontend's own package is left out, as any
     * own module the SBOM leaves out, and so is every edge to it, one from its own entry included. The entries end up
     * sorted by ref, as CycloneDX writes them and the normalizer expects. Nothing else of a bundled BOM is taken.
     * Throws [SbomException] when the top-level component of [root] has no bom-ref or no dependency entry, as in a BOM
     * without a dependency graph, which states nothing about what that component depends on, and on a bom-ref that
     * [root], or a BOM joined before, holds already, as two frontend projects that list the same package version give:
     * a jar that bundles them is not supported. Throws as well on a package that refers to the frontend's own package,
     * or to something in it, which the joined BOM would not hold.
     */
    fun join(root: ObjectNode, bundled: List<Pair<File, ObjectNode>>) {
        if (bundled.isEmpty()) return
        val top = BomFilter.nonEmptyRefOf(root.path("metadata").path("component")) ?: throw SbomException(
            "The BOM has no bom-ref on metadata.component, the artifact the bundled BOMs would join"
        )
        val dependencies = arrayIn(root, "dependencies")
        val topEntry = dependencies?.firstOrNull { it.get("ref")?.asText() == top } as? ObjectNode
        if (dependencies == null || topEntry == null) {
            throw SbomException(
                "The BOM has no dependency entry for its top-level component '$top', which the bundled packages " +
                    "would depend on; a BOM without one, such as one without a dependency graph that another tool " +
                    "writes, states nothing about what that component depends on, so it cannot take bundled BOMs"
            )
        }
        val components = arrayIn(root, "components") ?: root.putArray("components")
        val present = BomFilter.refsIn(root).toMutableSet()
        val packages = mutableListOf<JsonNode>()
        for ((file, bom) in bundled) {
            val frontend = checkNotNull(topRefOf(bom)) {
                "The bundled BOM '${file.absolutePath}' was not read with NpmBoms.read"
            }
            val refs = BomFilter.refsIn(bom.path("components"))
            val clashes = refs.filter { it in present }.sorted()
            if (clashes.isNotEmpty()) {
                throw SbomException(
                    "The bundled BOM '${file.absolutePath}' has bom-refs the BOM holds already: " +
                        "${examples(clashes)}; a jar that bundles two frontend projects listing the same package " +
                        "version is not supported, as one run of $COMMAND describes one frontend project and the " +
                        "packages that two runs list clash; the same file at two paths clashes the same way"
                )
            }
            // the frontend's own package does not join, so a reference to it or to something in it would name nothing;
            // read lets the dependency entries name it only as a ref or a target, both of which the join rewrites
            val frontendRefs = BomFilter.refsIn(bom.path("metadata").path("component"))
            // a package's own bom-ref is no reference, even when something in the frontend's package carries it too
            val leftOut = BomFilter.referencesTo(bom.path("components"), frontendRefs - refs)
            if (leftOut.isNotEmpty()) {
                throw SbomException(
                    "The bundled BOM '${file.absolutePath}' has packages that refer to its top-level component, the " +
                        "frontend's own package, or to something in it, which do not join the BOM: " +
                        examples(leftOut.map { (pointer, ref) -> "/components$pointer ($ref)" }) +
                        "; write it with $COMMAND"
                )
            }
            (bom.get("components") as? ArrayNode)?.let(packages::addAll)
            for (entry in bom.get("dependencies") as ArrayNode) {
                // nothing in the frontend depends on its own package, the package itself included; a reference to it
                // would point at the jar
                val targets = (entry.get("dependsOn") as? ArrayNode)?.map { it.asText() }.orEmpty()
                    .filterNot { it == frontend }
                if (entry.get("ref")?.asText() == frontend) {
                    addTargets(topEntry, targets)
                    continue
                }
                val copy = (entry as ObjectNode).deepCopy()
                copy.putArray("dependsOn").apply { targets.forEach(::add) }
                dependencies.add(copy)
            }
            present += refs
        }
        // the files' order, which pnpm's random serial number can decide, must not show either
        packages.sortedBy { BomFilter.refOf(it).orEmpty() }.forEach { components.add(it.deepCopy()) }
        sortByRef(dependencies)
    }

    /** The bom-ref of the top-level component of [bom], a BOM [read] accepted. */
    private fun topRefOf(bom: ObjectNode): String? = BomFilter.nonEmptyRefOf(bom.path("metadata").path("component"))

    /**
     * Reads each of [files] with [read], against the spec version of [root], and joins them with [join] in an order
     * that depends on their content alone, by the bom-ref of their top-level component, then by their content, so that
     * the SBOM does not change with the order the build lists them in; does nothing for no files. Throws
     * [SbomException] when [root] is no CycloneDX BOM ([isCycloneDx]), such as pnpm's license list, which nothing can
     * join, and when its specVersion is not text.
     */
    fun joinFiles(root: ObjectNode, files: Collection<File>) {
        if (files.isEmpty()) return
        if (!isCycloneDx(root)) {
            throw SbomException(
                "Bundled BOMs join a CycloneDX BOM, but the BOM is ${describeKind(root)}, so it cannot take the " +
                    "packages of " + files.joinToString { "'${it.absolutePath}'" }
            )
        }
        val declared = root.get("specVersion")
        if (declared != null && !declared.isTextual) {
            throw SbomException(
                "Bundled BOMs match the specVersion of the BOM they join, but the BOM's specVersion, $declared, is " +
                    "not text, as CycloneDX writes it, so it cannot take the packages of " +
                    files.joinToString { "'${it.absolutePath}'" }
            )
        }
        val bundled = files.map { it to read(it, declared?.asText()) }
        join(root, bundled.sortedWith(compareBy({ topRefOf(it.second) }, { it.second.toString() })))
    }

    /**
     * Makes the top-level component of [root], an npm package, the deliverable [name] in [version]: an `application`
     * with the bom-ref `<name>@<version>`, as the product of a merge has, and no purl, since the frontend's own package
     * is not what ships; its dependency entry and every reference to it follow, but for one from that entry to itself,
     * which is dropped. Throws [SbomException] when a component has that bom-ref already. Expects a BOM that
     * [requireShape] accepted.
     */
    fun replaceTopLevel(root: ObjectNode, name: String, version: String) {
        val metadata = root.get("metadata") as ObjectNode
        val old = checkNotNull(BomFilter.nonEmptyRefOf(metadata.path("component"))) { "requireShape ran before" }
        val ref = "$name@$version"
        if (ref in BomFilter.refsIn(root.path("components"))) {
            throw SbomException("A component of the BOM has the bom-ref $ref, which the deliverable would take")
        }
        metadata.putObject("component")
            .put("type", "application")
            .put("name", name)
            .put("version", version)
            .put("bom-ref", ref)
        val dependencies = root.get("dependencies") as ArrayNode
        for (entry in dependencies) {
            val own = entry.get("ref")?.asText() == old
            if (own) (entry as ObjectNode).put("ref", ref)
            val dependsOn = entry.get("dependsOn") as? ArrayNode ?: continue
            // the deliverable does not depend on itself, as a join gives the jar no edge to itself either
            val targets = dependsOn.map { it.asText() }.filterNot { own && it == old }
                .map { if (it == old) ref else it }
            dependsOn.removeAll()
            targets.forEach(dependsOn::add)
        }
        sortByRef(dependencies)
    }

    /**
     * A component as the messages name it: its name, the package name of an npm package ([NpmPackages]), and
     * `@version`; without a version, its bom-ref, else its name, else a note.
     */
    private fun describe(component: JsonNode): String {
        val name = NpmPackages.nameOf(component.get("purl")?.asText()) ?: component.get("name")?.asText()
        val version = component.get("version")?.asText()
        return when {
            name != null && version != null -> "$name@$version"
            else -> BomFilter.nonEmptyRefOf(component) ?: name ?: "a component without a name"
        }
    }

    /** The first [EXAMPLES] of [items], separated by commas, and how many more there are. */
    private fun examples(items: List<String>): String {
        val more = items.size - EXAMPLES
        return items.take(EXAMPLES).joinToString() + if (more > 0) " and $more more" else ""
    }

    /** The array [field] of [root], null when missing; anything else cannot take the bundled packages. */
    private fun arrayIn(root: ObjectNode, field: String): ArrayNode? = when (val existing = root.get(field)) {
        null -> null
        is ArrayNode -> existing
        else -> throw SbomException("The BOM's $field is not a JSON array, so the bundled BOMs cannot join it")
    }

    /** Adds to the `dependsOn` of [entry] those of [targets] it lacks, after the ones it has. */
    private fun addTargets(entry: ObjectNode, targets: List<String>) {
        val dependsOn = entry.get("dependsOn") as? ArrayNode ?: entry.putArray("dependsOn")
        val present = dependsOn.mapTo(hashSetOf()) { it.asText() }
        targets.filter(present::add).forEach(dependsOn::add)
    }

    /**
     * Sorts the components of [root], a BOM `pnpm sbom` wrote, by bom-ref, as pnpm writes them in another order on
     * every run, so that the SBOM gives the same bytes for the same packages.
     */
    fun sortComponents(root: ObjectNode) {
        val components = root.get("components") as? ArrayNode ?: return
        val sorted = components.sortedBy { BomFilter.refOf(it).orEmpty() }
        components.removeAll()
        sorted.forEach(components::add)
    }

    /** Sorts [dependencies] by ref, stably, so that entries without a ref keep their order. */
    private fun sortByRef(dependencies: ArrayNode) {
        val sorted = dependencies.sortedBy { it.get("ref")?.asText().orEmpty() }
        dependencies.removeAll()
        sorted.forEach(dependencies::add)
    }
}
