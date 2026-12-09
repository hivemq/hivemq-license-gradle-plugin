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

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class NpmPackagesTest {

    @Test
    fun `decodes percent escapes in the name`() {
        assertThat(NpmPackages.nameOf("pkg:npm/%40scope/na%2Dme@1.0.0")).isEqualTo("@scope/na-me")
    }

    @Test
    fun `gives no name for a purl of another type`() {
        assertThat(NpmPackages.nameOf("pkg:maven/org.example/lib@1.0?type=jar")).isNull()
    }

    @Test
    fun `gives no name for a purl without one`() {
        assertThat(NpmPackages.nameOf("pkg:npm/")).isNull()
        assertThat(NpmPackages.nameOf("pkg:npm/@1.0.0")).isNull()
    }

    @Test
    fun `gives no name without a purl`() {
        assertThat(NpmPackages.nameOf(null)).isNull()
    }

    @Test
    fun `keeps a malformed escape as written`() {
        assertThat(NpmPackages.nameOf("pkg:npm/foo%zz@1.0.0")).isEqualTo("foo%zz")
    }

    @Test
    fun `leaves out the qualifiers and the subpath`() {
        assertThat(NpmPackages.nameOf("pkg:npm/foo@1.0.0?vcs_url=git%2Bhttps#lib/index.js")).isEqualTo("foo")
    }

    @Test
    fun `matches the type regardless of case`() {
        assertThat(NpmPackages.nameOf("pkg:NPM/foo@1.0.0")).isEqualTo("foo")
    }

    @Test
    fun `reads a name without a version`() {
        assertThat(NpmPackages.nameOf("pkg:npm/%40hivemq/ui-library")).isEqualTo("@hivemq/ui-library")
    }

    @Test
    fun `reads a scope whose slash is escaped`() {
        assertThat(NpmPackages.nameOf("pkg:npm/%40scope%2Ffoo@1.0.0")).isEqualTo("@scope/foo")
    }

    @Test
    fun `reads a scope written without escaping`() {
        assertThat(NpmPackages.nameOf("pkg:npm/@sentry/cli@2.58.6")).isEqualTo("@sentry/cli")
        assertThat(NpmPackages.nameOf("pkg:npm/@sentry/cli")).isEqualTo("@sentry/cli")
    }

    @Test
    fun `reads a scoped name`() {
        assertThat(NpmPackages.nameOf("pkg:npm/%40dnd-kit/core@6.3.1")).isEqualTo("@dnd-kit/core")
    }

    @Test
    fun `reads an unscoped name`() {
        assertThat(NpmPackages.nameOf("pkg:npm/tslib@2.8.1")).isEqualTo("tslib")
    }
}
