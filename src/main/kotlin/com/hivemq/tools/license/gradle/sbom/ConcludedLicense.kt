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

import com.fasterxml.jackson.databind.node.ObjectNode
import com.hivemq.tools.license.gradle.DecidedLicense
import com.hivemq.tools.license.gradle.LicenseDecision
import com.hivemq.tools.license.gradle.ResolvedDependency

/**
 * Our reviewed license of a component, or the one the build decided on, written as `concluded` next to the declared
 * entries or in their place.
 */
internal sealed interface ConcludedLicense {

    /**
     * The elected licenses, every one of which applies, each written as a license object next to the declared
     * entries; one with a space, such as `Public Domain`, by name.
     */
    data class Elected(val ids: List<String>) : ConcludedLicense {
        init {
            require(ids.isNotEmpty()) { "needs at least one elected license" }
        }
    }

    /**
     * The [ResolvedDependency.declaredExpression], written as the one SPDX expression that replaces the declared
     * entries, since a CycloneDX 1.6 license list holds either license objects or one expression.
     */
    data class Expression(val text: String) : ConcludedLicense

    /**
     * The [license] a [LicenseDecision] names, written as one license object next to the declared entries, with the
     * decision's [url] when it has one: by `id` for an SPDX id, by `name` for a `LicenseRef-`, which CycloneDX 1.6 does
     * not take as an id.
     */
    data class Decided(val license: String, val url: String?) : ConcludedLicense {
        /** Whether [license] is a `LicenseRef-`, written by `name`. */
        val reference: Boolean get() = DecidedLicense.isReference(license)
    }

    companion object {
        /**
         * The [Decided] license when a decision names it, as a decision wins over everything else, else the
         * [ResolvedDependency.declaredExpression] when there is one, else the [Elected] licenses.
         */
        fun of(dependency: ResolvedDependency): ConcludedLicense {
            val decided = dependency.licenses.filterIsInstance<DecidedLicense>().singleOrNull()
            return when {
                decided != null -> Decided(decided.id, decided.decisionUrl)
                dependency.declaredExpression != null -> Expression(dependency.declaredExpression)
                else -> Elected(dependency.licenses.map { it.id })
            }
        }

        /**
         * The concluded license of each component of [root], by the `group:name:version` (`name:version` for an npm
         * package) that [SbomDetails] keys it by: what [of] gives for the version of each module in [resolved], the
         * one the license tasks resolve, and the [Decided] license for every other version of a module that a license
         * decision covers, as the license tasks check a decision against every version they read. A component whose
         * bom-ref is in [identifiedRefs] gets a conclusion only when its exact version is in [resolved]: the license
         * tasks read a provided module only when it is public, and [resolved] holds the versions the license tasks
         * read, so nothing here shows that any other version was checked. Any other license is concluded for the
         * resolved version alone, since another version may declare something else.
         */
        fun forComponents(
            resolved: Collection<ResolvedDependency>,
            root: ObjectNode,
            identifiedRefs: Set<String>,
        ): Map<String, ConcludedLicense> {
            val concluded = resolved.associateTo(mutableMapOf()) { it.coordinates.toString() to of(it) }
            val decided = resolved.mapNotNull { dependency ->
                (of(dependency) as? Decided)?.let { dependency.coordinates.moduleId to it }
            }.toMap()
            for (component in BomFilter.components(root)) {
                if (BomFilter.refOf(component)?.let { it in identifiedRefs } == true) continue
                val coordinates = BomFilter.coordinatesOf(component) ?: continue
                decided[coordinates.moduleId]?.let { concluded.putIfAbsent(coordinates.toString(), it) }
            }
            return concluded
        }
    }
}
