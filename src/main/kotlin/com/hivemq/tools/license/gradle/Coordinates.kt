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

data class Coordinates(val group: String, val name: String, val version: String) {
    val moduleId get() = if (group.isEmpty()) name else "$group:$name"

    override fun toString() = if (group.isEmpty()) "$name:$version" else "$group:$name:$version"
}

/**
 * How the plugin names a BOM component, the one rule by which the license tasks, the SBOM and the merge key it, from
 * one reading of its purl: an npm package, by its `pkg:npm` purl, goes by its package name ([NpmPackages]) without a
 * group, as CycloneDX splits a scoped name into group and name and gives an unscoped one no group; any other component
 * by its group and name. A missing name or version counts as empty.
 */
internal class ComponentIdentity private constructor(
    /** The coordinates of the component, a missing group counting as empty: the key of its file name in the SBOM. */
    val key: Coordinates,
    /** Whether the component is an npm package, by its `pkg:npm` purl. */
    val isNpm: Boolean,
    private val hasGroup: Boolean,
) {
    /**
     * [key] for an npm package or a component with a group: the coordinates the license tasks read the component
     * under, and the key of its concluded license in the SBOM. Null for a component that is no npm package and has no
     * group, which no license task classifies.
     */
    val coordinates: Coordinates? get() = key.takeIf { isNpm || hasGroup }

    /**
     * The module id by which the filters match the component: the package name of an npm package, else `group:name`,
     * a missing group counting as empty, so that a module without a group is `:name`, as Gradle writes the id of a
     * provided one.
     */
    val moduleId: String get() = if (isNpm) key.name else "${key.group}:${key.name}"

    companion object {
        /** The identity of a component that gives [purl], [group], [name] and [version]. */
        fun of(purl: String?, group: String?, name: String?, version: String?): ComponentIdentity {
            val packageName = NpmPackages.nameOf(purl) ?: return ComponentIdentity(
                Coordinates(group.orEmpty(), name.orEmpty(), version.orEmpty()),
                isNpm = false,
                hasGroup = group != null,
            )
            return ComponentIdentity(Coordinates("", packageName, version.orEmpty()), isNpm = true, hasGroup = false)
        }
    }
}
