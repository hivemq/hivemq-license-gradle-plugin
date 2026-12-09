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
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class OwnLicenseTest {

    private val mapper = ObjectMapper()

    private val inputs = OwnLicense.Inputs("licenseName", "licenseUrl", "licenseText")

    private val url = "https://www.hivemq.com/legal/subscription-agreement"

    // the end of the message about a name that is neither an SPDX license id nor a LicenseRef-
    private val form = "which is neither an SPDX license id nor LicenseRef- followed by letters, digits, '.' and '-'"

    // the message about a name without a URL, or a URL without a name
    private val onlyOne = "got only one of licenseName and licenseUrl: the license is written as its name with the " +
        "URL of its terms, so set both, or neither"

    /** What a task's failure carries: the problem [OwnLicense.of] reports. */
    private class Problem(message: String) : RuntimeException(message)

    /** [OwnLicense.of] for [name], [url] and [text], named as [with] gives, throwing the problem as [Problem]. */
    private fun of(name: String?, url: String?, text: String? = null, with: OwnLicense.Inputs = inputs) =
        OwnLicense.of(name, url, text, with) { throw Problem(it) }

    /** Asserts that [name], [url] and [text] fail with [problem]. */
    private fun assertProblem(name: String?, url: String?, text: String?, problem: String) {
        assertThatThrownBy { of(name, url, text) }.isInstanceOf(Problem::class.java).hasMessage(problem)
    }

    /** The `licenses` the license writes on an empty component. */
    private fun written(license: OwnLicense): JsonNode =
        mapper.createObjectNode().also { license.writeTo(it) }["licenses"]

    // --- Validation ---

    @Test
    fun `accepts a LicenseRef- of letters, digits, dots and hyphens`() {
        assertThat(of("LicenseRef-HiveMQ-Subscription-Agreement.v2", url, "terms"))
            .isEqualTo(OwnLicense("LicenseRef-HiveMQ-Subscription-Agreement.v2", url, "terms"))
    }

    @Test
    fun `accepts an SPDX license id in any letter case, as written`() {
        // writeTo gives it the letter case of the SPDX license list
        assertThat(of("apache-2.0", url)).isEqualTo(OwnLicense("apache-2.0", url))
    }

    @Test
    fun `appends the remedy of the inputs to the messages about a missing name or URL`() {
        val withRemedy = OwnLicense.Inputs("licenseName", "licenseUrl", "licenseText", "; set the name too")

        assertThatThrownBy { of("Apache-2.0", null, with = withRemedy) }
            .hasMessageEndingWith("so set both, or neither; set the name too")
        assertThatThrownBy { of(null, null, "terms", with = withRemedy) }
            .hasMessageEndingWith("the text belongs to the license the name gives; set the name too")
    }

    @Test
    fun `fails on a blank name`() {
        assertProblem(
            " ", url, null,
            "got a blank licenseName: name an SPDX license id or a LicenseRef-, or set neither the name nor the URL",
        )
    }

    @Test
    fun `fails on a blank text`() {
        assertProblem("Apache-2.0", url, " ", "got a blank licenseText: give the text of the terms, or set no text")
    }

    @Test
    fun `fails on a deprecated id that stands for a license with an exception`() {
        // GPL-2.0-only WITH Classpath-exception-2.0, which is not one license
        assertProblem(
            "GPL-2.0-with-classpath-exception", url, null,
            "got 'GPL-2.0-with-classpath-exception' as licenseName, $form",
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "HiveMQ Subscription Agreement", "licenseref-x", "LicenseRef-", "LicenseRef-a_b", "DocumentRef-x",
            "DocumentRef-x:LicenseRef-y", "Apache-2.0+", "MIT OR Apache-2.0", "Unknown-1.0",
        ]
    )
    fun `fails on a name that is neither an SPDX license id nor a LicenseRef-`(name: String) {
        // the prefix in the letter case SPDX writes it, no external reference, no + and no expression
        assertProblem(name, url, null, "got '$name' as licenseName, $form")
    }

    @Test
    fun `fails on a name without a URL`() {
        assertProblem("Apache-2.0", null, null, onlyOne)
    }

    @Test
    fun `fails on a text without a name`() {
        assertProblem(
            null, null, "terms",
            "got licenseText without licenseName: the text belongs to the license the name gives",
        )
    }

    @Test
    fun `fails on a URL and a text without a name as a URL without a name`() {
        assertProblem(null, url, "terms", onlyOne)
    }

    @ParameterizedTest
    @ValueSource(strings = ["hivemq.com/legal", "ftp://hivemq.com/legal", "https:legal", ""])
    fun `fails on a URL that is not an absolute http or https URL`(webless: String) {
        assertProblem(
            "Apache-2.0", webless, null,
            "got '$webless' as licenseUrl, which is not an absolute http or https URL",
        )
    }

    @Test
    fun `fails on a URL without a name`() {
        assertProblem(null, url, null, onlyOne)
    }

    @Test
    fun `fails on an SPDX license exception`() {
        assertProblem(
            "Classpath-exception-2.0", url, null,
            "got 'Classpath-exception-2.0' as licenseName, which is an SPDX license exception, not a license",
        )
    }

    @Test
    fun `gives no license when nothing is set`() {
        assertThat(of(null, null, null)).isNull()
    }

    // --- Writing ---

    @Test
    fun `replaces the licenses the component has`() {
        val component = mapper.readTree("""{ "licenses": [ { "license": { "id": "MIT" } } ] }""") as ObjectNode

        OwnLicense("Apache-2.0", url).writeTo(component)

        assertThat(component["licenses"].map { it["license"]["id"].asText() })
            .containsExactly("Apache-2.0", "Apache-2.0")
    }

    @Test
    fun `writes a deprecated SPDX id in its current form`() {
        assertThat(written(OwnLicense("gpl-2.0", url)).map { it["license"]["id"].asText() })
            .containsOnly("GPL-2.0-only")
    }

    @Test
    fun `writes a LicenseRef- by name, as CycloneDX takes nothing but SPDX ids as id`() {
        val licenses = written(OwnLicense("LicenseRef-HiveMQ-Subscription-Agreement", url))

        assertThat(licenses.map { it["license"]["name"].asText() })
            .containsOnly("LicenseRef-HiveMQ-Subscription-Agreement")
        assertThat(licenses).noneMatch { it["license"].has("id") }
    }

    @Test
    fun `writes an SPDX id by id in the letter case of the SPDX license list`() {
        val licenses = written(OwnLicense("apache-2.0", url))

        assertThat(licenses.map { it["license"]["id"].asText() }).containsOnly("Apache-2.0")
        assertThat(licenses).noneMatch { it["license"].has("name") }
    }

    @Test
    fun `writes no text without one`() {
        assertThat(written(OwnLicense("Apache-2.0", url))).noneMatch { it["license"].has("text") }
    }

    @Test
    fun `writes the declared and then the concluded license, each with the URL`() {
        val licenses = written(OwnLicense("Apache-2.0", url))

        assertThat(licenses.map { it["license"]["acknowledgement"].asText() }).containsExactly("declared", "concluded")
        assertThat(licenses.map { it["license"]["url"].asText() }).containsOnly(url)
    }

    @Test
    fun `writes the text as a text plain attachment into both license objects`() {
        val licenses = written(OwnLicense("LicenseRef-HiveMQ-Subscription-Agreement", url, "the terms"))

        val expected = mapper.readTree("""{ "contentType": "text/plain", "content": "the terms" }""")
        assertThat(licenses.map { it["license"]["text"] }).containsExactly(expected, expected)
    }
}
