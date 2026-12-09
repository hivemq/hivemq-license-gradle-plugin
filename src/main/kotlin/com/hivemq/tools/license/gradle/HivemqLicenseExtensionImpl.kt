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

import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import java.time.Instant
import javax.inject.Inject

abstract class HivemqLicenseExtensionImpl @Inject constructor(
    objectFactory: ObjectFactory,
) : HivemqLicenseExtension {
    override val projectName: Property<String> = objectFactory.property(String::class.java)
    override val thirdPartyLicenseDirectory: DirectoryProperty = objectFactory.directoryProperty()
    // values, not conventions: a build script's add extends them, while add on a convention discards it
    override val ignoredGroupPrefixes: SetProperty<String> = objectFactory.setProperty(String::class.java)
        .value(setOf("com.hivemq"))
    override val allowedArtifacts: SetProperty<String> = objectFactory.setProperty(String::class.java)
        .value(OwnModules.PUBLIC_HIVEMQ_MODULES)
    override val additionalConfigurations: SetProperty<String> = objectFactory.setProperty(String::class.java)
        .convention(emptySet())
    override val overriddenLicenses: MapProperty<String, String> =
        objectFactory.mapProperty(String::class.java, String::class.java).convention(emptyMap())
    override val licenseDecisions: MapProperty<String, LicenseDecision> =
        objectFactory.mapProperty(String::class.java, LicenseDecision::class.java).convention(emptyMap())
    override val sbomName: Property<String> = objectFactory.property(String::class.java)
    override val sbomTimestamp: Property<Instant> = objectFactory.property(Instant::class.java)
    override val sbomCreatorName: Property<String> = objectFactory.property(String::class.java)
    override val sbomCreator: Property<String> = objectFactory.property(String::class.java)
    override val sbomLicenseName: Property<String> = objectFactory.property(String::class.java)
    override val sbomLicenseUrl: Property<String> = objectFactory.property(String::class.java)
    override val sbomLicenseText: Property<String> = objectFactory.property(String::class.java)
    override val sbomArtifactFileName: Property<String> = objectFactory.property(String::class.java)
    override val sbomIncompleteReasons: ListProperty<String> = objectFactory.listProperty(String::class.java)
        .convention(emptyList())
    override val bundledBoms: ConfigurableFileCollection = objectFactory.fileCollection()

    override fun decide(module: String, license: String, reason: String) = decide(module, license, reason, null)

    override fun decide(module: String, license: String, reason: String, url: String?) {
        licenseDecisions.put(module, LicenseDecision(license, reason, url))
    }
}
