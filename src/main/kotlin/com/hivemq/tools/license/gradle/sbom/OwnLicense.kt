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
import com.hivemq.tools.license.gradle.LicenseResolver
import com.hivemq.tools.license.gradle.isWebUrl

/**
 * The license of a component the build creates and licenses itself, the top-level component of an SBOM, written as two
 * license objects with the same content: one tagged `declared`, the license the creator assigned, and one tagged
 * `concluded`, the license the component is used under. BSI TR-03183-2 maps its "original licence" to `declared` and
 * its required "distribution licence" to `concluded`; a component that its supplier both creates and licenses has one
 * license for the two.
 */
internal data class OwnLicense(
    /**
     * An SPDX license id, written as `id` as [LicenseResolver.licenseIdOf] gives it (a deprecated id replaced by its
     * current one, in the letter case of the SPDX license list), or a `LicenseRef-` for terms of the build's own,
     * written as `name`, as CycloneDX takes nothing but SPDX ids as `id`.
     */
    val name: String,
    /** Absolute http(s) URL of the terms. */
    val url: String,
    /** The text of the terms, or a statement of them, written as a plain-text attachment; null to write none. */
    val text: String? = null,
) {

    /**
     * Writes the two license objects as the whole `licenses` list of [component], replacing a list it already has, so
     * that writing twice gives the same document.
     */
    fun writeTo(component: ObjectNode) {
        val licenses = component.putArray("licenses")
        val spdxId = LicenseResolver.licenseIdOf(name)
        for (acknowledgement in listOf("declared", "concluded")) {
            val license = licenses.addObject().putObject("license")
            if (spdxId != null) license.put("id", spdxId) else license.put("name", name)
            text?.let { license.putObject("text").put("contentType", "text/plain").put("content", it) }
            license.put("url", url).put("acknowledgement", acknowledgement)
        }
    }

    /**
     * How the messages of [of] name the inputs a task takes the [OwnLicense.name], the [OwnLicense.url] and the
     * [OwnLicense.text] from, such as `productLicenseName`.
     */
    class Inputs(
        /** The input of the name. */
        val name: String,
        /** The input of the URL. */
        val url: String,
        /** The input of the text. */
        val text: String,
        /**
         * Appended to the messages about a missing name or URL, such as how the task's defaults follow the name;
         * empty for none.
         */
        val remedy: String = "",
    )

    companion object {
        /**
         * The license [name], [url] and [text] give, null when none of them is set. Calls [fail] with the problem,
         * naming the [inputs], for a text without a name, a name without a URL or the other way round, a blank name or
         * text, a name that is an SPDX license exception ([LicenseResolver.isSpdxException]) or neither an SPDX license
         * id ([LicenseResolver.licenseIdOf]) nor a `LicenseRef-` ([LicenseResolver.DECIDED_REFERENCE]), and a URL that
         * is not an absolute http(s) URL. A problem is worded to follow the task that reports it, as in
         * "Task ':generateSbom' got ...".
         */
        fun of(name: String?, url: String?, text: String?, inputs: Inputs, fail: (String) -> Nothing): OwnLicense? {
            if (name == null && url == null) {
                if (text == null) return null
                fail(
                    "got ${inputs.text} without ${inputs.name}: the text belongs to the license the name gives" +
                        inputs.remedy
                )
            }
            if (name == null || url == null) {
                fail(
                    "got only one of ${inputs.name} and ${inputs.url}: the license is written as its name with the " +
                        "URL of its terms, so set both, or neither" + inputs.remedy
                )
            }
            if (name.isBlank()) {
                fail(
                    "got a blank ${inputs.name}: name an SPDX license id or a LicenseRef-, or set neither the name " +
                        "nor the URL"
                )
            }
            // the SPDX list CycloneDX checks an id against holds the exceptions too
            if (LicenseResolver.isSpdxException(name)) {
                fail("got '$name' as ${inputs.name}, which is an SPDX license exception, not a license")
            }
            if (LicenseResolver.licenseIdOf(name) == null && !LicenseResolver.DECIDED_REFERENCE.matches(name)) {
                fail(
                    "got '$name' as ${inputs.name}, which is neither an SPDX license id nor LicenseRef- followed by " +
                        "letters, digits, '.' and '-'"
                )
            }
            if (!isWebUrl(url)) fail("got '$url' as ${inputs.url}, which is not an absolute http or https URL")
            if (text != null && text.isBlank()) {
                fail("got a blank ${inputs.text}: give the text of the terms, or set no text")
            }
            return OwnLicense(name, url, text)
        }
    }
}
