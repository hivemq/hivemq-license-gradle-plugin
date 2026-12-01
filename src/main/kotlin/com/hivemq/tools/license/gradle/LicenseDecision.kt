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

import java.io.Serializable

/**
 * The license the build decided to use one module under, whether the approved list has it or not, see
 * [HivemqLicenseExtension.licenseDecisions]. [license] is an SPDX id the module declares, which we accept for it, or a
 * `LicenseRef-` for terms of our own, such as a commercial license; [reason] says why, and stays in the build file and
 * the build output, never in a report or the SBOM; [url], when given, is where the terms are, an absolute http(s) URL
 * that the reports link and the SBOM writes.
 * Serializable, so that Gradle can snapshot it as a task input and store it in the configuration cache; the
 * constructor has a form without [url] for Groovy build scripts too.
 */
data class LicenseDecision @JvmOverloads constructor(
    val license: String,
    val reason: String,
    val url: String? = null,
) : Serializable
