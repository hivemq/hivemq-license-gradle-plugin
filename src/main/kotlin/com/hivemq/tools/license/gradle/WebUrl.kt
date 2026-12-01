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

import java.net.URI
import java.net.URISyntaxException

private val webSchemes = setOf("http", "https")

/**
 * Whether [value] is an absolute http(s) URL with a host, which leads somewhere: the rule for the creator of an SBOM,
 * and for the URL of a license decision, which the reports link and the SBOM writes.
 */
internal fun isWebUrl(value: String): Boolean = try {
    // a host too, because https:foo is a valid URI without one
    URI(value).let { it.scheme?.lowercase() in webSchemes && it.host != null }
} catch (_: URISyntaxException) {
    false
}
