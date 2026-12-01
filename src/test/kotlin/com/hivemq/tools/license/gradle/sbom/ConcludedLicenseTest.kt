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
import com.hivemq.tools.license.gradle.DecidedLicense
import com.hivemq.tools.license.gradle.KnownLicense
import com.hivemq.tools.license.gradle.ResolvedDependency
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ConcludedLicenseTest {

    private val coordinates = Coordinates("org.example", "lib", "1.0")

    /**
     * A BOM with `org.example:lib` in 1.0 and 2.0, as configurations that resolve independently can give, and a
     * component without a bom-ref, as a BOM may leave them out.
     */
    private val twoVersions = BomJson.read(
        """
        {
          "bomFormat": "CycloneDX", "specVersion": "1.6",
          "components": [
            { "bom-ref": "pkg:maven/org.example/lib@1.0", "group": "org.example", "name": "lib", "version": "1.0" },
            { "bom-ref": "pkg:maven/org.example/lib@2.0", "group": "org.example", "name": "lib", "version": "2.0" },
            { "group": "org.example", "name": "other", "version": "1.0" }
          ]
        }
        """.trimIndent().toByteArray()
    )

    @Test
    fun `concludes a decided license for an identified component only in the version the license tasks resolved`() {
        val decided = DecidedLicense("MIT", null)
        val resolved = ResolvedDependency(coordinates.copy(version = "2.0"), listOf(decided))

        // the license tasks leave out what the host provides, so nothing checked 1.0's declared licenses; a sorted set,
        // as the task passes, which throws on a null lookup, for the component without a bom-ref
        val identified = sortedSetOf("pkg:maven/org.example/lib@1.0")
        assertThat(ConcludedLicense.forComponents(listOf(resolved), twoVersions, identified))
            .isEqualTo(mapOf("org.example:lib:2.0" to ConcludedLicense.Decided("MIT", null)))
        // one they resolved, a public provided module, keeps its conclusion, and the other version is not identified
        val resolvedIdentified = sortedSetOf("pkg:maven/org.example/lib@2.0")
        assertThat(ConcludedLicense.forComponents(listOf(resolved), twoVersions, resolvedIdentified)).isEqualTo(
            mapOf(
                "org.example:lib:1.0" to ConcludedLicense.Decided("MIT", null),
                "org.example:lib:2.0" to ConcludedLicense.Decided("MIT", null),
            )
        )
    }

    @Test
    fun `concludes a decided license for every version of the module in the BOM, as a decision covers them all`() {
        val decided = DecidedLicense("LicenseRef-x", null)
        val resolved = ResolvedDependency(coordinates.copy(version = "2.0"), listOf(decided))

        assertThat(ConcludedLicense.forComponents(listOf(resolved), twoVersions, emptySet())).isEqualTo(
            mapOf(
                "org.example:lib:1.0" to ConcludedLicense.Decided("LicenseRef-x", null),
                "org.example:lib:2.0" to ConcludedLicense.Decided("LicenseRef-x", null),
            )
        )
    }

    @Test
    fun `concludes any other license for the version the license tasks resolved only`() {
        val resolved = ResolvedDependency(coordinates.copy(version = "2.0"), listOf(KnownLicense.MIT))

        // another version of the module may declare something else, which the license tasks did not check
        assertThat(ConcludedLicense.forComponents(listOf(resolved), twoVersions, emptySet()))
            .isEqualTo(mapOf("org.example:lib:2.0" to ConcludedLicense.Elected(listOf("MIT"))))
    }

    @Test
    fun `is the decided license before a declared expression, as a decision wins`() {
        val decided = DecidedLicense("GPL-3.0-only", null)
        val dependency = ResolvedDependency(coordinates, listOf(decided), "MIT OR GPL-3.0-only")

        assertThat(ConcludedLicense.of(dependency))
            .isEqualTo(ConcludedLicense.Decided("GPL-3.0-only", null))
    }

    @Test
    fun `is the decided license with its URL when a license decision names one`() {
        val decided = DecidedLicense("LicenseRef-example", "https://example.com/terms")
        val dependency = ResolvedDependency(coordinates, listOf(decided))

        assertThat(ConcludedLicense.of(dependency))
            .isEqualTo(ConcludedLicense.Decided("LicenseRef-example", "https://example.com/terms"))
    }

    @Test
    fun `is the decided license with the URL of the decision, not the page the reports fall back to`() {
        val decided = DecidedLicense("GPL-3.0-only", null)
        val dependency = ResolvedDependency(coordinates, listOf(decided))

        assertThat(ConcludedLicense.of(dependency))
            .isEqualTo(ConcludedLicense.Decided("GPL-3.0-only", null))
    }

    @Test
    fun `is the declared expression when the declared licenses name more than one`() {
        val expression = "EPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0"
        val dependency = ResolvedDependency(coordinates, listOf(KnownLicense.EPL_2_0), expression)

        assertThat(ConcludedLicense.of(dependency)).isEqualTo(ConcludedLicense.Expression(expression))
    }

    @Test
    fun `is the elected licenses by id without a declared expression`() {
        val dependency = ResolvedDependency(coordinates, listOf(KnownLicense.MIT, KnownLicense.ISC))

        assertThat(ConcludedLicense.of(dependency)).isEqualTo(ConcludedLicense.Elected(listOf("MIT", "ISC")))
    }

    @Test
    fun `keeps an id that is not SPDX for the enricher to write by name`() {
        val dependency = ResolvedDependency(coordinates, listOf(KnownLicense.PUBLIC_DOMAIN))

        assertThat(ConcludedLicense.of(dependency)).isEqualTo(ConcludedLicense.Elected(listOf("Public Domain")))
    }
}
