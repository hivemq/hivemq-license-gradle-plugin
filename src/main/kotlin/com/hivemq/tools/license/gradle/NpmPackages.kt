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

import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * The npm package name in a package URL, the module id an npm package goes by: `@scope/name` or `name`, as npm and
 * the pnpm license report write it. CycloneDX splits a scoped name into `group` and `name` and leaves an unscoped one
 * without a group, so the purl is the one place that names every package alike.
 */
internal object NpmPackages {

    // the type is case-insensitive in the purl specification; qualifiers and the subpath follow ? and #
    private val npmPurl = Regex("^pkg:npm/([^?#]*)", RegexOption.IGNORE_CASE)

    /**
     * The package name in [purl], percent-decoded, when it is a `pkg:npm` package URL with a name; null for any other
     * package URL, one without a name, and none. A path segment holding a malformed percent escape stays as written.
     */
    fun nameOf(purl: String?): String? {
        val path = purl?.let(npmPurl::find)?.groupValues?.get(1) ?: return null
        // the version follows the last @ after the last slash; an unescaped scope starts with an @ of its own
        val at = path.lastIndexOf('@')
        val withoutVersion = if (at > path.lastIndexOf('/') && at > 0) path.substring(0, at) else path
        val name = withoutVersion.split('/').filter { it.isNotEmpty() }.joinToString("/", transform = ::decode)
        // a scope alone, without a package name after its slash, names no package
        if (name.isEmpty() || (name.startsWith("@") && '/' !in name)) return null
        return name
    }

    /**
     * [segment] percent-decoded: a purl escapes with percent signs only, so a plus sign stays one; a malformed escape
     * stays as written.
     */
    private fun decode(segment: String) = try {
        URLDecoder.decode(segment.replace("+", "%2B"), StandardCharsets.UTF_8)
    } catch (_: IllegalArgumentException) {
        segment
    }
}
