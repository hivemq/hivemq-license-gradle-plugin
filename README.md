# HiveMQ License Gradle Plugin

[![Gradle Plugin Portal](https://img.shields.io/gradle-plugin-portal/v/com.hivemq.tools.license?color=brightgreen&style=for-the-badge)](https://plugins.gradle.org/plugin/com.hivemq.tools.license)
[![GitHub](https://img.shields.io/github/license/hivemq/hivemq-license-gradle-plugin?color=brightgreen&style=for-the-badge)](LICENSE)

This Gradle plugin generates and validates third-party license reports from CycloneDX BOMs, also the ones `pnpm sbom`
writes for npm packages, and from pnpm license output, which those BOMs supersede.

## Example

Contents of the `build.gradle(.kts)` file:
```kotlin
plugins {
    id("com.hivemq.tools.license") version "2.0.0"
}

hivemqLicense {
    projectName = "My Application"
    thirdPartyLicenseDirectory = layout.buildDirectory.dir("third-party-licenses")
}
```

## Migrating to 2.0.0

The plugin no longer applies the CycloneDX Gradle plugin. It registers its own BOM task, `generateDependencyBom`,
which writes `build/license/bom.json` and no XML file. The `cyclonedxDirectBom` and `cyclonedxBom` tasks and the
`cyclonedxDirectBom` configuration no longer exist:

- A build that copied `bom.json` or `bom.xml` from `cyclonedxDirectBom` into a distribution or an image ships the
  output of `generateSbom` instead, which fails on a license problem like `checkApprovedLicenses` and carries the
  BSI TR-03183-2 fields: `into("sbom") { from(tasks.generateSbom) }`. The task writes `<sbomName>.cdx.json`, the
  project name by default, not `bom.json`, so a copy filter such as `include("bom.json", "bom.xml")` must go, since it
  would copy nothing without failing.
- A build that set `includeConfigs` of `cyclonedxDirectBom` lists those configurations in
  `hivemqLicense.additionalConfigurations` instead. It takes exact configuration names, not patterns, and
  `runtimeClasspath` is always read.
- Other settings of `cyclonedxDirectBom`, such as `projectType`, go to `generateDependencyBom`. Its `includeConfigs`,
  `skipConfigs` and `includeMetadataResolution` belong to the plugin, and a build script cannot change them.
- `ignoredGroupPrefixes` no longer hides a whole group by itself: a module under a prefix is listed when
  `allowedArtifacts` matches it and left out otherwise, and one that declares a license (or whose Maven metadata is
  incomplete) without being listed fails the build, since internal modules declare none. HiveMQ builds get the public
  list as a default, so their reports now list HiveMQ's public libraries (the extension SDK, every MQTT client module,
  the customization SDKs) and their SBOMs leave the internal modules out like the reports always did. A build that
  called `allowedArtifacts.set(...)` lost the defaults and now fails, naming every public HiveMQ module it meets; it
  calls `add` instead. A prefix names a group and its subgroups: `com.hivemq` or `com.hivemq.` covers
  `com.hivemq.tools`, not `com.hivemqx`. The rule relies on internal modules declaring no license, as HiveMQ's do: a
  build whose internal POMs carry one, inherited from a parent POM for example, has nothing left to hide them with and
  drops the license there, or lists them. A build that named a third-party group there to hide its modules removes the
  prefix: they are listed and checked like any other library, with `overriddenLicenses` where their metadata needs it.
- A build whose jar bundles an npm frontend passes the frontend's `pnpm sbom` output in `hivemqLicense.bundledBoms`,
  so that its packages are checked and listed in the SBOM (see A bundled frontend under generateSbom). Other content
  the jar bundles that Gradle does not resolve still takes a reason in `hivemqLicense.sbomIncompleteReasons`;
  otherwise the SBOM declares the dependency graph complete.
- The reports list every version of a module the BOM holds, one line per module and version, where earlier releases
  listed one version per module (and, from pnpm's license list, the first version of a package), so a report that the
  build commits, such as one under `src/distribution`, may gain lines for the modules present in several versions.
- pnpm's license list (`pnpm licenses list --json`) is superseded by the BOM that `pnpm sbom` writes: a task that
  reads it still works and tells in a lifecycle line which BOM to pass instead (see pnpm License JSON).

## Configuration

The `hivemqLicense` extension provides the following properties:

| Property                     | Type                                   | Default                             | Required | Description                                                            |
|------------------------------|----------------------------------------|-------------------------------------|----------|------------------------------------------------------------------------|
| `projectName`                | `Property<String>`                     | `project.name`                      | No       | Display name used in license report headers                            |
| `thirdPartyLicenseDirectory` | `DirectoryProperty`                    | -                                   | Yes      | Directory where license report files are generated                     |
| `ignoredGroupPrefixes`       | `SetProperty<String>`                  | `["com.hivemq"]`                    | No       | Group prefixes of the build's own modules, see Own modules below       |
| `allowedArtifacts`           | `SetProperty<String>`                  | HiveMQ's Maven Central libraries    | No       | Own modules listed like third-party ones; `group:name`, `*` wildcard   |
| `additionalConfigurations`   | `SetProperty<String>`                  | `[]`                                | No       | Extra Gradle configurations to include in the CycloneDX BOM            |
| `overriddenLicenses`         | `MapProperty<String, String>`          | `{}`                                | No       | Override license SPDX IDs for specific artifacts                       |
| `licenseDecisions`           | `MapProperty<String, LicenseDecision>` | `{}`                                | No       | Licenses decided on per module, see License decisions below            |
| `sbomName`                   | `Property<String>`                     | `project.name`                      | No       | SBOM file name without `.cdx.json`; blank, `/` or `\` fails the build  |
| `sbomTimestamp`              | `Property<Instant>`                    | see `generateSbom`                  | No       | `metadata.timestamp` of that SBOM                                      |
| `sbomCreatorName`            | `Property<String>`                     | `HiveMQ GmbH`                       | No       | Name of the organisation that creates the SBOM and ships the component |
| `sbomCreator`                | `Property<String>`                     | `security@hivemq.com`               | No       | Email address or http(s) URL of that organisation, or the build fails  |
| `sbomLicenseName`            | `Property<String>`                     | -                                   | No       | License of the top-level component: an SPDX id or a `LicenseRef-`      |
| `sbomLicenseUrl`             | `Property<String>`                     | -                                   | No       | Absolute http(s) URL of that license's terms, or the build fails       |
| `sbomLicenseText`            | `Property<String>`                     | -                                   | No       | Text of those terms, written with the license; needs the name          |
| `sbomArtifactFileName`       | `Property<String>`                     | `jar` or `shadowJar` file name      | No       | Top-level component's file name; the default needs the `java` plugin   |
| `sbomIncompleteReasons`      | `ListProperty<String>`                 | `[]`                                | No       | Gaps the plugin cannot detect, e.g. bundled content without a BOM      |
| `bundledBoms`                | `ConfigurableFileCollection`           | empty                               | No       | CycloneDX BOMs of bundled npm content (`pnpm sbom`) to check and list  |

`sbomTimestamp`, `sbomCreatorName` and `sbomCreator` also apply to every `MergeSbomsTask`, see
[Product-level SBOMs](#product-level-sboms); the `sbomLicense*` properties do not, as a product sets its license itself.

`decide(module, license, reason)`, or `decide(module, license, reason, url)`, adds an entry to `licenseDecisions`, on
the extension as on every license task, so that a build script never constructs a `LicenseDecision` itself, see [License
decisions](#license-decisions).

### Own modules

Every module in a group that `ignoredGroupPrefixes` names, or in one of its subgroups (`com.hivemq` covers
`com.hivemq.tools`, not `com.hivemqx`), is one of the build's own (an npm package, from a pnpm report or a BOM with
`pkg:npm` purls, is matched by its package name, `@hivemq/` for example); a third-party group does not belong there,
since naming it no longer hides its modules, see below. A module matching `allowedArtifacts` is public: listed in
the reports, checked and kept in the SBOM like any third-party library. Every other own module is internal: left out of
the reports, the check and the SBOM, which attaches what it brings in to the component that depended on it, so a
library that only an internal module brings in stays listed; a project of this build or of an included build is
internal unless listed. The plugin names no internal module, so nothing private leaks through it. It relies on internal
modules declaring no license instead: an own module that declares one without being listed fails
`checkApprovedLicenses`, `updateThirdPartyLicenses` and `generateSbom`, also when `hivemqProvided` resolves it, because
it is a public module nobody listed yet, or an internal one that gained a license, which has to lose it again (listing
it would make it public); nothing else hides a licensed own module. An own module whose Maven metadata CycloneDX could
not complete fails the same way, since nobody knows what it declares. CycloneDX records that in a component property,
which exists from CycloneDX 1.3 on, so a BOM declaring an older `specVersion`, or one that is not text (CycloneDX writes
a string), fails the three tasks too, and the lookup that writes the licenses and that property,
`includeMetadataResolution` of `generateDependencyBom`, cannot be turned off.
An npm package never fails this way: internal frontend packages do declare licenses, so an own package is hidden unless
listed.
`allowedArtifacts` takes `group:name`, or a package name, where `*` matches any run of characters. Add to it, as `set`
replaces the defaults: HiveMQ's libraries on Maven Central (the extension SDK, the MQTT client modules, the
customization SDKs, the Testcontainers modules and others). A build whose own group is not HiveMQ's names it in
`ignoredGroupPrefixes` and its public modules in `allowedArtifacts`.

In a project with a `hivemqProvided` configuration (the HiveMQ extension Gradle plugin creates it for the dependencies
the broker supplies at runtime), everything that configuration resolves is left out of the reports and the check, the
same rule the extension jar applies when it leaves those libraries out; the public modules among them stay listed, and
the broker's own report covers the rest. The SBOM keeps, on each path, the first provided module that a shipped
component depends on as an identified component (BSI TR-03183-2 section 3.2.4: name, version, purl and creator, with
no dependencies of its own and no file description, since the artifact does not contain its file; the version is the one
`runtimeClasspath` resolved, the broker's SBOM describes the one it ships), the point from which the broker's SBOM
continues, and leaves out everything below it. Internal own modules are hidden first, so where an
internal module is provided, the modules directly below it are identified in its place. A public provided module that
only another provided module leads to is therefore in the reports but not in the SBOM. There is no extension property
for it. The CycloneDX BOM, `build/license/bom.json`, still lists these modules; `checkApprovedLicenses` and
`updateThirdPartyLicenses` skip them when they read it, and `generateSbom` keeps the identified ones only: CycloneDX
cannot drop part of `runtimeClasspath`, which contains them because `implementation` extends `hivemqProvided`.

### License decisions

A module under a license that is not on the approved list, such as a library under a commercial license we hold, passes
the three tasks once the build has decided on it: `decide` records the license the module is used under and why.

```kotlin
hivemqLicense {
    decide(
        "org.example:gpl-lib",
        "LicenseRef-example-commercial",
        "commercial license we hold, contract 2026-17",
        "https://example.com/terms",
    )
}
```

A decision covers every version of the module, given as `group:name`, and names one license in one of two forms, never
an expression. A key that starts with `@` and holds a colon, such as `@scope:name`, the group and name CycloneDX gives a
scoped npm package, fails every license task, since no Maven group starts with `@`: an npm package goes by its package
name, `@scope/name`.

- An SPDX id the module itself declares as one way to use it: a license entry, or an alternative of a declared
  expression. We accept that license for this module. It is compared in canonical form (see the expression rules under
  CycloneDX BOM), so `GPL-3.0-only` matches a declared `GPL-3.0`, and written in that form, in the letter case of the
  SPDX license list. An id that is not on that list, such as `UNLICENSED` or `Proprietary`, which a pnpm report may give
  as a package's license, fails, as the reports could not link its text and the SBOM schema takes no such id; such terms
  take a `LicenseRef-`. An id the module does not declare fails, so a decision cannot invent a license, and neither can
  it drop one: a license that a declared expression joins to another with `AND` applies together with it, so
  `MIT AND GPL-3.0-only` can only be decided as a `LicenseRef-`, while `(MIT AND BSD-3-Clause) OR GPL-3.0-only` accepts
  `GPL-3.0-only`, and `MIT AND (Apache-2.0 OR MIT)` accepts `MIT`, which satisfies it on its own. That holds for a list
  of several licenses too, which the plugin reads as a choice only once it has reviewed it (see Built-in expressions):
  the decision is checked against the built-in expression that stands for the list, which counts as declared, so
  `logstash-logback-encoder`, whose `Apache-2.0` and `MIT` apply together, can only be decided as a `LicenseRef-`, and a
  list without a built-in expression, which may mean that all its licenses apply, takes a `LicenseRef-` until a plugin
  release reviews it. An id with a `+` fails too, and so does an SPDX license exception id, such as
  `Classpath-exception-2.0`, also where a BOM or a pnpm report gives it as a license, and one that stands for a license
  with an exception, such as `GPL-2.0-with-classpath-exception`: a license with an exception is not one license id, so a
  module whose only declared license is `GPL-2.0-only WITH Classpath-exception-2.0` can only be decided as a
  `LicenseRef-`.
- `LicenseRef-` followed by letters, digits, `.` and `-`, for terms of our own such as a commercial license, whatever
  the module declares.

The URL is optional; one that is given has to be an absolute http(s) URL, since the reports link it and the SBOM writes
it.

A decision is a reviewed statement about its module, so it wins over everything the plugin would do for the module
otherwise: its declared licenses, a built-in license and a built-in expression, and, for a decision on a `LicenseRef-`,
the review a list of several licenses needs (see Built-in expressions). A decided module passes `checkApprovedLicenses`.
The reports list the decided license by its id in place of the declared licenses, as for an override, with the
decision's URL, or, without one, for an SPDX id the license's page, from the approved list or the SPDX license list.
`generateSbom` keeps the declared licenses, tagged `declared`, and adds the decided license as the concluded one, for
every version of the module the BOM lists, except an identified component in a version the reports do not list (see
generateSbom). The reason is in neither: each of the three tasks names the decided modules, with the id as the reports
write it and the reason, in one lifecycle line of the build output instead, each time it runs (a task that is up to date
or comes from the build cache prints nothing).

The three tasks fail, listing these with the other license problems, on a decision with a blank license or reason, one
that names neither of the two forms or gives a URL that is not an http(s) one, one for a module that
`overriddenLicenses` names as well (settle it with one of the two), and one for a module whose license is not checked,
so that no decision outlives its module. The message says why when the plugin left the module out, because the host
provides it (`hivemqProvided`) or it is an internal own module (see Own modules), and otherwise how a module id is
written, `group:name`, or the package name of an npm package, without a version; for an own module that is neither
listed nor internal, which fails on its own as well, it says to list the module in `allowedArtifacts` if it is public
and to remove the decision otherwise. An override for such a module is only checked for naming an approved license.

`checkApprovedLicenses`, like every `CheckApprovedLicensesTask` a build registers and the SBOM task of a frontend
shipped as a folder, which holds only the decisions the build sets on it, fails on every decision whose module it does
not check. `updateThirdPartyLicenses`, every other `GenerateSbomTask` and a report task a build registers fail on one
only when their input, the BOM with the bundled BOMs joined or pnpm's license list, which holds npm packages alone,
holds a module of the decision's form: an npm package for a package name, a component that is not an npm package, the
top-level component included, for `group:name`. A decision on a package name that matches nothing fails them in a BOM
without npm packages too, unless the build declares bundled BOMs, that is `hivemqLicense.bundledBoms` names a file or a
configuration, and the plugin configured the task, as it does `updateThirdPartyLicenses` and every `GenerateSbomTask`:
the decision may then be for a bundled package, while a Java module id with a dot in place of the colon, which reads as
a package name, fails every license task of a build without bundled BOMs. Every license task the plugin configures gets
the extension's decisions, except the SBOM task of a frontend shipped as a folder, which takes none (see below), while
`bundledBoms` reaches only `checkApprovedLicenses` and the SBOM tasks, and a second SBOM task may set it aside. So a
decision on a bundled package fails neither `updateThirdPartyLicenses` nor an SBOM task without the frontend, and
`checkApprovedLicenses`, which reads the BOM and every bundled BOM and so covers every decision the extension holds (one
on a package of a frontend shipped as a folder goes on that frontend's own tasks), still fails on a decision that is
stale or whose module id is mistyped.

A module whose POM declares no license at all, or one only by a name CycloneDX maps to no SPDX id, cannot get a decision
on an SPDX id, since it declares none to accept: it needs an `overriddenLicenses` entry on an approved id, or a decision
on a `LicenseRef-` for terms of our own. Such a module under a license that is not approved needs a license review
before it needs a build setting.

Every `GenerateSbomTask` of the project but one that sets `componentName` gets the extension's decisions, like
`generateSbom` (see A second SBOM of the same project), also one the build registers to read another BOM through its own
`dependencyLicense`: such a task fails on a decision for a module that its BOM does not list, when the BOM holds modules
of the decision's form (see above), so it calls `licenseDecisions.set(...)` with the decisions its BOM needs, an empty
map for none. A report or check task the build registers for the npm packages of a frontend (see Custom License Tasks),
like the SBOM task of a frontend shipped as a folder, which sets `componentName`, gets neither the extension's decisions
nor its overrides; it calls `decide` itself, with the package name in place of `group:name`, under the same rules, where
what a package declares is its license entries in the BOM that `pnpm sbom` writes, or its `license` field in pnpm's
license list:

```kotlin
tasks.named<com.hivemq.tools.license.gradle.UpdateThirdPartyLicensesTask>("updateThirdPartyLicensesFrontend") {
    decide("some-package", "LicenseRef-example", "why it may be used")
}
```

The packages that `bundledBoms` adds take the extension's decisions and overrides like the jar's dependencies, by
package name as well (see A bundled frontend under generateSbom); a decision on one of them goes into the extension.
Decisions and overrides for the packages of a frontend shipped as a folder go on its SBOM, report and check tasks
instead (see A frontend shipped as a folder).

#### Where license decisions live

A license decision lives in the `hivemqLicense` block of the build file of each project that has the module among its
dependencies, next to the other license settings, or in a convention plugin that such a project applies; there are no
separate decision files. The reports, the SBOM and the build output are generated from it on every build, so a decision
changes with the build file, in review like any other change, and one whose module goes away fails the build until it is
removed. For the same reason, a convention plugin that declares a decision fails every project it is applied to that
does not have the module among its dependencies. That review has one more step for two kinds of change: a license
decision lets a license through that the approved list does not have, and a changed override or decision changes the
concluded license of a component that already ships, so both go to the security lead before they merge; the other
license settings need nothing more.

### Advanced Example

```kotlin
hivemqLicense {
    projectName = "My Application"
    thirdPartyLicenseDirectory = layout.buildDirectory.dir("third-party-licenses")
    ignoredGroupPrefixes.add("com.mycompany")
    allowedArtifacts.add("com.mycompany:public-lib")
    overriddenLicenses.set(mapOf(
        "org.example:some-lib" to "Apache-2.0",
        "org.jline:jline" to "BSD-3-Clause",
        "org.jline:jline-picocli" to "BSD-3-Clause",
    ))
    decide("org.example:gpl-lib", "LicenseRef-example-commercial", "commercial license, contract 2026-17")
}
```

## Tasks

| Task                       | Description                                                  |
|----------------------------|--------------------------------------------------------------|
| `checkApprovedLicenses`    | Validates that all dependencies have approved licenses       |
| `updateThirdPartyLicenses` | Generates third-party license reports from the CycloneDX BOM |
| `generateSbom`             | Writes a reproducible CycloneDX SBOM from the CycloneDX BOM  |
| `generateDependencyBom`    | Writes the CycloneDX BOM the other tasks read (no group)     |

### checkApprovedLicenses

Reads the CycloneDX BOM, with the packages of the BOMs in `bundledBoms` (see A bundled frontend under generateSbom),
and validates that every dependency has a license from the approved list.
The task fails if any dependency has an unapproved or unknown license, or lists several licenses the plugin has not
reviewed (see Built-in expressions), unless a license decision covers it (see License decisions). One failure names the
BOM file that was read, with the bundled BOMs joined to it, says when known whether this build produced it, restored it
from the build cache or found it unchanged from an earlier build, and lists every offending dependency, so a BOM with
several problems is fixed in one round. When the BOM records that a dependency's Maven metadata is incomplete
(`cdx:maven:package:metadata-unresolved`; for a BOM supplied by hand through `dependencyLicense`, one written by
CycloneDX Gradle plugin 3.5.0 or later), the entry says so and names the reason, to tell a POM that could not be read
or completed apart from a POM that declares no license.

### updateThirdPartyLicenses

Reads the CycloneDX BOM and generates two report files in the configured `thirdPartyLicenseDirectory`.
It validates licenses the same way as `checkApprovedLicenses` and fails on the same problems with the same message, with
two differences: it does not read `bundledBoms`, whose packages go into a report of their own (see A bundled frontend
under generateSbom), and it fails on a license decision that matches nothing only as License decisions describes.
- `licenses`: plaintext report (or `<prefix>licenses` if `outputFileNamePrefix` is set)
- `licenses.html`: HTML report (or `<prefix>licenses.html` if `outputFileNamePrefix` is set)

Both reports contain a table with the following columns: Module, Version, License ID, and License URL, with one line per
module and version, so a module the BOM holds in two versions has two lines.

The `outputFileNamePrefix` property can be set to prefix the output file names, which is useful when generating multiple reports (e.g. backend and frontend) into the same directory.

### generateSbom

Writes `build/sbom/<sbomName>.cdx.json`, a CycloneDX JSON SBOM derived from the `generateDependencyBom` output.
Nothing ships it by itself: add it to a distribution or image where the product is assembled, for example
`from(tasks.named("generateSbom")) { into("sbom") }` in a `Zip` task. It validates licenses the same way as
`checkApprovedLicenses` and fails on the same problems with the same message, a license decision that matches nothing
only as License decisions describes, so a build that ships the SBOM needs no separate license check.

The CycloneDX Gradle plugin writes a file that differs on every run (current time, random serial number, the CI run
URL, a `vcs` reference taken from the `GIT_URL` variable or from the directory Gradle was started in), which changes
every archive that contains it and defeats the build cache. `generateSbom` writes the same bytes for the same
dependencies and timestamp:

- `metadata.timestamp` is `sbomTimestamp`, truncated to whole seconds. Without a value the plugin uses
  `SOURCE_DATE_EPOCH`, then the time of the repository's HEAD commit (`git log -1` in the project directory), then the
  current time with a warning. A missing `git` binary also falls back to the current time; a blank `SOURCE_DATE_EPOCH`
  counts as unset, and one that is not a number of seconds fails the build; so does a timestamp from either source
  that does not fit a four-digit year, such as a `SOURCE_DATE_EPOCH` given in milliseconds.
- `serialNumber` is a UUID computed from the content.
- The `dependsOn` lists of the `dependencies` are sorted; CycloneDX already writes the entries sorted by `ref`.
- The npm packages of a frontend are sorted by `bom-ref` (see A bundled frontend and A frontend shipped as a folder),
  since `pnpm sbom` writes them in another order on every run.
- The `build-system` external reference is dropped, and the `vcs` reference is the project's own `origin` remote, as
  `https://github.com/<org>/<repo>` for GitHub, with credentials removed; without a remote, or with one that is not an
  http(s) or ssh URL, it is left out. An scp-style remote `git@host:path` becomes `ssh://git@host/path`, the form
  hosting services such as GitLab use themselves, and an explicit `~` home is kept; a path that a plain ssh server takes
  relative to the login's home is written absolute too, so write it as `git@host:~/path` or set the task property
  `generateSbom.vcsUrl` for such a remote. The remote is read as configured in the repository, so a machine's
  `url.<base>.insteadOf` rewrites do not reach the SBOM; a remote entered as a shorthand that such a rule expands is
  read as written too, so `gh:org/repo.git` gives `ssh://gh/org/repo.git`, and only a clone with the full URL gives a
  reference that matches other machines. A URL set on the task property `generateSbom.vcsUrl` replaces the remote's,
  whether there is a remote or not; it is a task input, so it must not contain credentials. Only a GitHub remote gives
  the same URL whatever protocol the repository was cloned with; for other hosts an ssh and an https clone write
  different SBOMs. `vcs` and `build-system` references configured through
  `generateDependencyBom.externalReferences` are dropped as well, and a configured `source-distribution` reference is
  replaced too: the top-level component's `source-distribution` reference carries the same URL as `vcs`, or is left
  out with it.

In a Kotlin DSL build script, setting `sbomTimestamp` needs the import, because `java.time.Instant` written out in
full does not resolve once the `java` plugin is applied:

```kotlin
import java.time.Instant

hivemqLicense {
    sbomTimestamp.set(Instant.parse("2026-01-02T03:04:05Z"))
}
```

Every `signature` the BOM carries, on the document or on any part of it, is removed: the new serial number and
timestamp break the document's, and a signature its producer made does not vouch for what the plugin writes. A signed
signatory of the BOM's declarations without both an organization and an external reference, which the schema requires
of one without a signature, is removed with its signature; compositions or annotations that differed only in their
signatures are written once.

The file also carries what [BSI TR-03183-2](https://www.bsi.bund.de/SharedDocs/Downloads/EN/BSI/Publications/TechGuidelines/TR03183/BSI-TR-03183-2_v2_1_0.pdf?__blob=publicationFile)
requires beyond CycloneDX's defaults:

- The creator of the SBOM and of the component, as `metadata.manufacturer` and `metadata.component.manufacturer`,
  from `sbomCreatorName` and `sbomCreator` (an email address becomes a contact, a URL stays a URL); a manufacturer
  configured through `generateDependencyBom.organizationalEntity` is replaced.
- The license of the top-level component, the build's own, from `sbomLicenseName`, `sbomLicenseUrl` and
  `sbomLicenseText`: two license objects with the same content, one tagged `declared` and one tagged `concluded`, in
  place of any licenses the BOM gives that component. BSI TR-03183-2 maps its required "distribution licence", the one a
  licensee may use the component under, to `concluded`, and the creator's "original licence" to `declared`; a component
  that its supplier both creates and licenses has one license for the two. BSI TR-03183-2 section 6.1 names a license by
  its SPDX id or, for other terms, by a `LicenseRef-`: an SPDX license id such as `Apache-2.0` is written as the `id` in
  its current form, a deprecated id such as `GPL-2.0` replaced by `GPL-2.0-only` as for a license decision, and in the
  letter case of the SPDX license list; terms without an SPDX id are named `LicenseRef-` followed by letters, digits,
  `.` and `-`, such as `LicenseRef-HiveMQ-Subscription-Agreement`, written as the `name`, since CycloneDX takes nothing
  but SPDX ids as `id`. The text, when set, goes into both objects as
  `"text": { "contentType": "text/plain", "content": "..." }` and gives the terms, or a statement of them. Name and URL
  go together: one of the two alone, a text without a name, a blank name or text, an SPDX license exception, a name of
  another form (an id that stands for a license with an exception, such as `GPL-2.0-with-classpath-exception`, included)
  and a URL that is not an absolute http(s) URL fail the task. A BOM without a top-level component to carry the license
  fails it too, as a problem of the BOM file, like a spec version before the minimum. A `GenerateSbomTask` sets its own
  through `licenseName`, `licenseUrl` and `licenseText`; it takes the project's URL and text only while its
  `licenseName` is `sbomLicenseName`, so a task under other terms sets name and URL, and the text if any, itself; a task
  that sets `componentName` takes the project's license like any other task, as the frontend folder it describes is the
  build's own deliverable too. Without a name the plugin writes no license on the top-level component, which keeps the
  licenses the BOM gives it, if any; a task that sets `componentName` replaces the top-level component and keeps none.
- Per component: the file name and whether it is executable, an archive and structured
  (`bsi:component:filename`, `bsi:component:executable`, `bsi:component:archive`, `bsi:component:structured`),
  from the resolved artifact; a JAR counts as an executable, structured archive, a ZIP as a non-executable one, and a
  file of any other type gets only its name. Components without a file, such as Maven BOMs, get none. Projects of
  this build and of included builds get none either: only modules from a repository are resolved to files, so that no
  jar has to be built for the SBOM. The top-level component's file name comes from `sbomArtifactFileName`. By default
  it is the archive file name of the `jar` task, or of `shadowJar` when the Shadow plugin (`com.gradleup.shadow`, or
  its legacy id `com.github.johnrengelman.shadow`) is applied, because the plain jar does not ship then; a build that
  ships the plain jar next to a shadow jar sets `sbomArtifactFileName.set(tasks.jar.flatMap { it.archiveFileName })`.
  The default needs the `java` plugin; without a value the top-level component gets no file description.
- The component creator as a URL, and the repository as a `source-distribution` reference. The creator is the URL of
  the component's `website` reference, or else of its `vcs` reference; CycloneDX writes those from the `<organization>`
  and `<scm>` elements of the component's own POM, so a library whose POM inherits them from a parent POM gets no
  creator. A project of this build or of an included build has no POM and gets the creator of the SBOM.
- A `compositions` entry declaring the dependency graph `complete`, or `incomplete` when the configurations the BOM is
  built from resolve a file dependency, such as a jar checked into the repository, or fail to resolve a module:
  CycloneDX leaves both out of the BOM, and `generateSbom` warns with the reasons. A build declares what the plugin
  cannot see, such as content that a separate build produces and the jar bundles without a BOM, by adding a reason to
  `sbomIncompleteReasons`: the graph is then `incomplete` as well, and the task tells the declared reasons instead of
  warning about them. A file dependency counts no matter which project declares it: this one, or one it depends on, in
  this build or in an included build. `complete` refers to the dependency graph of the shipped artifact, without the
  modules a `hivemqProvided` configuration resolves. The identified components among them (see below) are listed in a
  second composition, `incomplete`, because their dependencies are left to the SBOM of the host, not because they have
  none; when the build reports a gap, the one `incomplete` composition covers every component in the graph, the
  top-level component included. A BOM from another tool may target a component that has no entry of its own in the
  graph, or have none for the top-level component; the plugin's own compositions never declare such a component
  complete, since the BOM states nothing about its dependencies. In a BOM without a dependency graph, such as one from
  another tool supplied through `dependencyLicense`, a gap is stated for the top-level component. Next to the plugin's
  compositions, which are about the dependency graph only, a composition the BOM already has loses the `dependencies`
  entries the plugin's compositions list and keeps the rest, its assemblies and vulnerabilities included; one that then
  names nothing is dropped, or kept with the aggregate `not_specified` when it has a `bom-ref`, which something may
  refer to. `generateSbom` fails when there is a gap to state and the BOM's `compositions` is not an array, or when the
  build reports a gap and the top-level component has no `bom-ref` to state it for.
- Licenses: the entries CycloneDX wrote from the POM are the declared licenses. A component in a version the reports do
  not list keeps only those, tagged `declared`, unless a license decision covers its module: the license tasks check a
  decision against every version they read, so every version gets it as its concluded license, except an identified
  component (see below), which gets a conclusion only in a version the reports list, since the license tasks read a
  provided module only when it is public. A component the plugin concludes nothing for also loses the entries tagged
  `concluded` that the BOM carries, a concluded expression included, as another tool or an earlier run may have written
  them, and has no license list when nothing else is left; this does not apply to the top-level component, which keeps
  its entries unless `licenseName` replaces them (see the license of the top-level component above). Here and in the two
  shapes below, a `bom-ref` on or inside an entry the SBOM drops goes with it, and `generateSbom` fails when any value,
  an annotation's subject included, still equals it, naming where it sits. Any other component gets what this plugin
  concludes, tagged `concluded`, in one of two shapes:
  - One SPDX expression naming every declared license, approved or not, when no override, license decision or built-in
    license covers the component and its declared licenses name more than one license: a declared expression that does,
    each license with an SPDX id, or a list of several licenses, which the plugin accepts only for a module with a
    built-in expression and reads as if its POM declared that expression alone (see Built-in expressions). A list of
    license entries is read as a choice, as the Maven model defines it; only an `AND`, in a declared expression or a
    built-in one, means that several apply together. The concluded expression is written in canonical form (see the
    expression rules under CycloneDX BOM), for example `EPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0` for
    `jakarta.annotation-api`, and is the component's only license entry: the declared entries are dropped, with the
    license URL or text CycloneDX wrote for them, because a CycloneDX 1.6 license list holds either license objects or
    one expression, and the expression names every declared license anyway. The reports keep the alternative this
    plugin elected; the SBOM names every declared license, so that a reader can make their own choice.
  - Otherwise the declared entries stay, tagged `declared`, and one license object tagged `concluded` is added per
    license the reports list; a declared expression is then kept whole as the `name` of its entry, its `bom-ref`
    included, because the list cannot mix it with license objects. That is the case for a component with one license,
    also one that names it several times, for example once by id and once by a name the plugin maps to the same license,
    for one that an override, a license decision or a built-in license covers, and for a declared expression that names
    a license without an SPDX id, such as `Public Domain OR MIT`. A decided license is written by `id` for an SPDX id
    and by `name` for a `LicenseRef-`, which CycloneDX 1.6 does not take as an id, with the decision's URL in both when
    it has one; the reason of the decision stays out of the SBOM. These objects, elected or decided, replace the entries
    tagged `concluded` that the BOM already carries, a concluded expression included, as another tool or an earlier run
    may have written them.

The file names and the completeness follow the configurations the BOM is built from: `runtimeClasspath` and the
`additionalConfigurations`, which are the only ones `generateDependencyBom` reads; a gap declared in
`sbomIncompleteReasons` makes the graph incomplete as well. The packages of `bundledBoms` join the graph without file
names.

Known gaps: the top-level component carries a license when the build sets `sbomLicenseName` or the task's `licenseName`,
and otherwise keeps the licenses the BOM gave it, if any; a task that sets `componentName` replaces the top-level
component and keeps none; a BOM from another tool without a top-level component gets no component manufacturer and no
file description, as there is nothing to write them on, and fails only when a license is set; the other first-party
components, the projects of this build and of included builds, carry none, so a project dependency of a group that is
not the build's own fails `generateSbom` like it fails `checkApprovedLicenses` unless an override names it (a project of
an own group is internal and left out, a public HiveMQ one is listed as Apache-2.0, any other public one needs the
override); an override, a license decision or a built-in license gives a single license, so a component it covers gets
that license alone as concluded, even when the library offers a choice; a declared expression that names a license
without an SPDX id, such as `Public Domain OR MIT`, gets one concluded object per elected license instead of the single
SPDX expression BSI TR-03183-2 shows; a module whose BOM lists several licenses needs a built-in expression, which takes
a plugin release, or an override or a license decision on a `LicenseRef-` until then, because CycloneDX drops the POM's
`<comments>` that may give the list a meaning other than a choice, while a POM list that CycloneDX writes as one
expression passes as a declared expression, unreviewed (see Built-in expressions); files other than `.jar` and `.zip`
get a file name but no executable, archive or structured property; npm packages get no file name and none of those
properties, since the frontend's bundler merges them into a few files of its own, and the SHA-512 of the package's npm
tarball stands for the hash of its file; a frontend shipped as a folder gets the folder's path as its file name, without
those properties (see A frontend shipped as a folder); a jar that bundles two separate frontend projects listing the
same package version is not supported and fails, since one `pnpm sbom` run describes one frontend project and the
packages two runs list clash (see A bundled frontend); and a component whose POM inherits `<organization>` and `<scm>`
from a parent POM gets no creator, as described above.

Deliberate deviations: the serial number is derived from the content, while CycloneDX recommends a new serial number
for every generated BOM even when the content is unchanged; and the timestamp is `sbomTimestamp`, by default
`SOURCE_DATE_EPOCH` or the commit time, instead of the time the SBOM data was compiled, which is what BSI TR-03183-2
names. Both keep the file reproducible, so that archives containing it stay cacheable. BSI TR-03183-2 section 5.1
requires identifying, on each path, the first component outside the scope of delivery, so that the SBOM can be chained
with the SBOM of the environment the software runs in; the SBOM of a HiveMQ extension keeps the first module the broker
provides on each path as that component, except that an internal module is never named, and the modules directly below
it take its place. No SBOM names the internal modules it leaves out (see Own modules), only what they bring in. A
component whose concluded license is one SPDX expression carries no `declared` entries, although BSI TR-03183-2
section 5.2.4 requires its original licenses, mapped to `declared`, when they exist: a CycloneDX 1.6 license list holds
either license objects or a single expression, and the concluded expression already names every license the component
declares.

The internal own modules are left out first, with their dependency entries, nested in another component or not; each
leaves the components nested in it in its place, and its dependants depend on them from then on; what was nested in a
provided one stays provided, wherever it ends up. Then every version of the modules a `hivemqProvided` configuration
resolves is left out, together with everything nested in them, except the first provided component on each path, the one
a component that stays depends on directly: it stays identified, with an empty `dependsOn` list (an entry of its own if
it had none), its targets outside the provided modules handed to its dependants, and without a file description,
whatever the BOM carried, since the host provides it whole, and with the property `hivemq:sbom:provided-by-host` set to
`true`, which marks it as a component the host provides and the host's SBOM describes. A product merge (see
Product-level SBOMs) recognises identified components by this property alone. Its name is in a namespace of the plugin's
own: CycloneDX registers property names under `cdx:` only, so it is not part of the CycloneDX property taxonomy. An
identified component nested in another one stays in its place, one nested in a left-out component takes that component's
place. A reference to a left-out module is replaced by references to the components that stay and that it leads to,
directly or through other left-out modules, so the graph still reaches every component that stays, such as a module that
only another version of a provided module brings in; a reference to it, or to a license or another object inside it with
a `bom-ref` of its own, from a `provides` list, a vulnerability, an annotation or a composition is removed, and a
vulnerability or an annotation left with nothing to refer to goes with it; so does a composition, unless it has a
`bom-ref`, which keeps it with the aggregate `not_specified`. A reference from anywhere else, such as a declaration's
claim or a formulation workflow in a BOM another tool supplied, is not rewritten: `generateSbom` fails when any value
still equals the `bom-ref` of something it left out, naming where it sits.

The manufacturer fields, the license acknowledgements and the `source-distribution` reference exist from CycloneDX
specification 1.6 on, which is what `generateDependencyBom` writes by default; `generateSbom` fails on a BOM that
declares an older `specVersion`, or a major version other than 1, before it reads the bundled BOMs, which have to
declare the BOM's version (see A bundled frontend).

The guideline also asks for a SHA-512 hash of each component's file. CycloneDX writes the hashes of every resolved
artifact, SHA-512 among them, to `components[].hashes`, and they stay there; projects of this build and of included
builds, the top-level component among them, have no resolved artifact and so no hashes. The guideline's example
places the hashes on a `distribution` reference with a download URL, which Gradle does not know. `pnpm sbom` writes
such a reference for each npm package, with the SHA-512 of its tarball, and `generateSbom` copies those hashes into the
package's `hashes`, where a Maven component carries the hash of its file; the reference keeps them.

The file is also available to other projects, or included builds, as the `sbomElements` variant (attribute
`Category=sbom`):

```kotlin
val sboms by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes {
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named("sbom"))
    }
}
dependencies {
    sboms(project(":some-component"))
}
```

The variant exists only in projects with the `java` plugin. In other projects it would be their only variant with
attributes, so Gradle would match their consumers against it instead of handing out the `default` configuration.

#### A bundled frontend

A jar that bundles a frontend built with pnpm lists the frontend's npm packages in its SBOM, and has their licenses
checked, from the CycloneDX BOM that pnpm writes for the frontend. The frontend project runs
`pnpm sbom --sbom-format cyclonedx --sbom-spec-version 1.6 --prod --out <file>` with pnpm 12 or later and offers the
file as an artifact, under a consumable configuration with a `Category` attribute of its own, as shown for a second
SBOM below. pnpm 11 writes each package under one parent, so the graph it writes is a tree instead of the packages'
dependency graph: a file whose metadata names pnpm 11 or older as the tool that wrote it fails, while one that names no
pnpm version, or a version the plugin cannot read, is taken. `--sbom-spec-version` must be passed, since pnpm defaults
to CycloneDX 1.7, while the file has to declare the version of the jar's BOM, 1.6 by default. `--prod` keeps the
production tree, which is what the frontend ships; without it, pnpm 12 also lists every package that only development
dependencies bring in, with the scope `excluded`, and the plugin rejects a file with any component of that scope. The
project that builds the jar resolves the file and passes it in `bundledBoms`, with the scope of the frontend's own
packages in `ignoredGroupPrefixes` (see Own modules):

```kotlin
val frontendSbom by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes {
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named("frontend-sbom"))
    }
}
dependencies {
    frontendSbom(project(":frontend"))
}
hivemqLicense {
    ignoredGroupPrefixes.add("@hivemq/")
    bundledBoms.from(frontendSbom)
}
```

`checkApprovedLicenses` and every `GenerateSbomTask` of the project but one that sets `componentName` (see A frontend
shipped as a folder) read the files in `bundledBoms` next to the BOM, so a package under a license that is not approved
fails them like any library. `updateThirdPartyLicenses` does not read them: the frontend's packages go into a report of
their own, from the same file, through a task the build registers (see Custom License Tasks). The packages go by their
package name, `@scope/name` or `name`, in every setting (see the npm packages under CycloneDX BOM):
`overriddenLicenses`, `licenseDecisions`, `allowedArtifacts`, the start of the name in `ignoredGroupPrefixes`, and
`licenseConflicts` in a product merge. A license decision on a bundled package goes into the extension, for
`checkApprovedLicenses` and the SBOM tasks but the one of a frontend shipped as a folder, which takes none of the
extension's decisions; `updateThirdPartyLicenses`, which does not read the package, leaves it alone while its BOM holds
no npm package (see License decisions).

Each file must have the shape `pnpm sbom` writes, or the task fails, naming the file and, for most problems, the command
to write it with: an existing file, not a directory, holding one JSON object with `"bomFormat": "CycloneDX"` (pnpm's
license list, which `pnpm licenses list --json` writes, is named as such, see pnpm License JSON), written by pnpm 12 or
later as far as its metadata tells, a textual `specVersion` equal to the one the BOM declares, so a BOM without one, or
with one that is not text, takes no bundled BOMs, and no top-level fields but those pnpm writes, `$schema`, `bomFormat`,
`specVersion`, `serialNumber`, `version`, `metadata`, `components` and `dependencies`, as only the packages and their
graph join the SBOM and a file that carries more, such as `compositions` or `vulnerabilities`, waits for a plugin
release that reviews the field; until then, it is written with a pnpm release whose output does not carry the field. Its
top-level component must be an npm package, with a `pkg:npm` purl and a `bom-ref`, without components nested in it, and
must have a dependency entry, the only link from the packages to what ships them, without which they would join as
orphans; `components`, when present, must be a JSON array of objects, and so must every `components` nested in one of
them; every component, a nested one too, must have a `bom-ref` that no other component of the file carries, the
top-level one included, as CycloneDX wants every `bom-ref` unique (the message names the first three that several
carry), a `pkg:npm` purl and a textual `name` and `version`, and must not have the scope `excluded`; `dependencies` must
be an array of objects, each with a textual `ref` and, when it has `dependsOn`, an array of text values there, and no
other field, such as `provides`, as pnpm writes none; every `ref` and `dependsOn` target must name the top-level
component or a component of the file, since a node without one would keep its package out of the license check. A
`bom-ref` that the BOM, or a file joined before, holds already fails as well, naming the first three: one run of the
command describes one frontend project, so the packages that two runs list clash, and a jar that bundles two frontend
projects listing the same package version is not supported; the same file at two paths clashes the same way. A path in
`bundledBoms` that does not exist fails the task, also when nothing else changed since a run that found the task up to
date. Bundled BOMs join a CycloneDX BOM only, so a task whose own input is pnpm's license list fails when `bundledBoms`
holds a file, and so does a task whose BOM has no `bom-ref` on its top-level component, which the packages would depend
on, or no dependency entry for that component, as a BOM without a dependency graph from another tool has none: such a
BOM states nothing about what the component depends on, so the SBOM could not declare its graph complete. The SBOM tasks
check the BOM's own spec version (see generateSbom) before they read the bundled BOMs. A task that reads such a file as
its own BOM, the report or check task of a frontend (see Custom License Tasks) or the SBOM task of a frontend shipped as
a folder, checks its shape the same way, apart from comparing spec versions, as it does for every BOM whose top-level
component is an npm package.

The packages join the BOM flat: every entry of the file's `components`, with the components nested in it, goes into
`components` after the jar's, and the file's dependency entries go into `dependencies`, which stay sorted by `ref`;
nothing else of the file is taken, its metadata included. Several files join in an order that depends on their content
alone, by the `bom-ref` of their top-level component, so the SBOM does not change when the build lists them in another
order. The frontend's own package, the file's top-level component, is left out, as an internal own module is, and its
direct dependencies become direct dependencies of the jar's top-level component, the artifact the frontend ships in; a
`dependsOn` reference to it, also from its own entry, is dropped, and any other reference from a package, to it or to
something in it, fails, naming where it sits. From then on the packages are dependencies of the jar like any other.
The internal ones, under `ignoredGroupPrefixes` and not in `allowedArtifacts`, are left out whatever license they
declare, and what they bring in is attached to the package or the jar that depended on them, so with the setting above
the SBOM names none of the frontend's internal `@hivemq/` packages, but lists the third-party packages they bring in.
The others get their concluded licenses, a creator from their `website` or `vcs` reference and a `source-distribution`
reference from the `vcs` one, as a library does, except that a creator taken from a `vcs` reference written as a git
locator, `git+https://github.com/owner/repo.git`, is the web address after `git+`, while the references keep it; and
they get the SHA-512 of their tarball copied into `hashes`, as described above. The `complete` composition covers them
like the jar's dependencies, so bundled content that comes with a BOM needs no `sbomIncompleteReasons` entry. An SBOM of
an artifact without the frontend calls `bundledBoms.setFrom()`, see A second SBOM of the same project.

#### A second SBOM of the same project

A project that ships its jar under a second file name, for example because an image renames it, needs a second SBOM,
because BSI TR-03183-2 records one file name per component. The plugin configures every `GenerateSbomTask` of the
project like `generateSbom`: the license options (`ignoredGroupPrefixes`, `allowedArtifacts`, `overriddenLicenses`,
`licenseDecisions`), `providedModules`, `componentFileNames`, `incompleteReasons`, `declaredIncompleteReasons` and
`bundledBoms` as values that a task's `add`, `put` or `from` extends and its `set(...)` or `setFrom(...)` replaces,
everything else as a convention that `set(...)` replaces; a task that sets `componentName` describes no jar and gets
none of the file name, the files of the jar's dependencies (`componentFileNames`), the modules the host provides
(`providedModules`), the two lists of reasons and the bundled BOMs, nor the extension's `overriddenLicenses` and
`licenseDecisions` (see A frontend shipped as a folder). A
second task therefore sets only what differs: for the renamed jar, the file name alone; a task for an artifact without
the bundled content that `sbomIncompleteReasons` declares also calls `declaredIncompleteReasons.set(emptyList())`, and
one for an artifact without the frontend that `bundledBoms` describes calls `bundledBoms.setFrom()`; the extension's
decisions on that frontend's packages do not fail it while its BOM holds no npm package (see License decisions). A
task's `add`, `put` or `set(...)` on a value must run after the plugin's own `set`, as it does in a task registered once
the plugin is applied, like the one below; one that runs earlier is discarded. Likewise, a `bundledBoms.setFrom()` that
runs before the plugin's `from` is undone by it.

```kotlin
import com.hivemq.tools.license.gradle.sbom.GenerateSbomTask

val generateInitImageSbom by tasks.registering(GenerateSbomTask::class) {
    artifactFileName.set("hivemq-platform-operator-init-app.jar")
}
```

It writes `build/sbom/<task name>/<sbomName>.cdx.json`, or `<componentName>.cdx.json` in that directory for a task
that sets `componentName` (see A frontend shipped as a folder): the file keeps the component's name, and the directory
keeps two tasks from overwriting each other. `sbomElements` carries only the file of `generateSbom`, so a build that
hands the second SBOM to other projects adds a consumable configuration with a `Category` attribute of its own:

```kotlin
val initImageSbomElements by configurations.creating {
    isCanBeConsumed = true
    isCanBeResolved = false
    attributes {
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named("init-image-sbom"))
    }
    outgoing.artifact(generateInitImageSbom.flatMap { it.outputFile })
}
```

On Gradle 8, which builds the artifacts of every visible configuration as part of `assemble`, the configuration also
needs `isVisible = false`, or `assemble` writes that SBOM too.

#### A frontend shipped as a folder

A deliverable that ships a frontend as a folder of files, such as an extension zip with a `frontend/` folder next to
the jar, describes the folder in an SBOM of its own, from the same `pnpm sbom` file (see A bundled frontend): a second
`GenerateSbomTask` reads the file as its `dependencyLicense`, and `componentName` and `componentVersion` name what
ships, since the file's top-level component is the frontend's own package. The file comes from a resolvable
configuration such as `frontendSbom` of A bundled frontend, through its `elements`, which keep the dependency on the
task that writes the file and resolve the configuration only when the task runs; `singleFile` would resolve it while
the build is configured:

```kotlin
import com.hivemq.tools.license.gradle.sbom.GenerateSbomTask

val generateFrontendSbom by tasks.registering(GenerateSbomTask::class) {
    dependencyLicense.fileProvider(frontendSbom.elements.map { it.single().asFile })
    ignoredGroupPrefixes.add("@hivemq/")
    componentName.set("hivemq-kafka-extension-frontend")
    componentVersion.set(project.version.toString())
    artifactFileName.set("frontend/")
}
```

It writes `build/sbom/<task name>/<componentName>.cdx.json`, here
`build/sbom/generateFrontendSbom/hivemq-kafka-extension-frontend.cdx.json`; a `componentName` that is blank or contains
`/` or `\` fails the build. The top-level component becomes the deliverable: an `application` with the given name and
version and the `bom-ref` `<componentName>@<componentVersion>`, as the product of a merge has, and without a purl, since
the frontend's own package is not what ships; it carries the build's own license when one is set (see the license of
the top-level component); nothing else of that package stays, and its dependency entry and the `dependsOn` targets
naming it take the new `bom-ref`, which no component of the file may have already, while an edge
from that entry to itself is dropped; a reference to that package that the plugin does not rewrite, such as a property
value, fails the task. `artifactFileName`, which has
no default in a task that sets `componentName`, gives the folder's path, with a trailing slash, as the top-level
component's file name, which gets no executable, archive or structured property; without it the top-level component gets
no file name. The packages are treated as in a bundled frontend: the frontend's internal packages, which
`ignoredGroupPrefixes.add("@hivemq/")` makes own ones (a value, so it extends the extension's prefixes, and is not
needed when the extension names the prefix already), are left out, the others get their concluded licenses, creator and
tarball hash, and the graph is `complete`. The file must have the shape of a bundled BOM, apart from the spec version,
which has to be CycloneDX 1.6 or a later 1.x like that of every BOM `generateSbom` reads. A task that sets
`componentName` leaves out by itself what describes the jar: the default of `artifactFileName` (`sbomArtifactFileName`),
the files of the jar's dependencies (`componentFileNames`), the modules the host provides (`providedModules`), the gaps
the plugin detects in the jar's configurations (`incompleteReasons`), those that `sbomIncompleteReasons` declares
(`declaredIncompleteReasons`) and the extension's `bundledBoms`, so it resolves neither the jar's classpath nor
`hivemqProvided`, does not run again when a Java dependency changes and needs no `bundledBoms.setFrom()` in a project
whose extension lists bundled BOMs; a value the task
sets or adds still counts, but a frontend shipped as a folder bundles nothing, so the task fails when it adds a file to
its `bundledBoms`. The task takes neither the extension's `licenseDecisions` nor its `overriddenLicenses`, which cover
the jar and what it bundles, so a decision on a Java module or on a bundled package does not fail it, while a decision
the build sets on the task fails it when it matches nothing, whatever its form. Decisions and overrides for the
frontend's packages go on its SBOM, report and check tasks, through `decide` and `overriddenLicenses.put(...)` on each,
rather than into the extension, where `checkApprovedLicenses`, which does not read this file, would fail on a decision.

The task fails when only one of `componentName` and `componentVersion` is set or one of them is blank, when neither is
set while the BOM's top-level component is an npm package, since the SBOM would name the frontend's own package
instead of what ships, and when they are set for a BOM whose top-level component is not an npm package, such as the
jar's, which names the deliverable itself. It also fails on a license problem like `checkApprovedLicenses`, which
does not read this file; a second `CheckApprovedLicensesTask` on the same file checks the frontend's packages without
writing an SBOM (see Custom License Tasks). In a product merge the part goes by its `componentName`, the name that
`expectedParts` lists; `sbomElements` does not carry the file, which reaches a merge in the deliverable's `sbom/`
folder or through a consumable configuration of its own, as shown for a second SBOM above.

### Product-level SBOMs

A ZIP or a Docker image ships several components, each with its own `<component>.cdx.json`. The product as placed on
the market needs one SBOM of its own, which the plugin builds from those files: register a
`com.hivemq.tools.license.gradle.sbom.MergeSbomsTask` per deliverable and feed it the SBOMs of the parts, from the
`sbomElements` variant of every part built in the same composite and from the `sbom/` folder of a zip that comes from
a repository. In the example, `buildPlatformZip` is the `Zip` task that builds the deliverable and `dnsZip` is a
resolvable configuration that holds the published zip of an extension:

```kotlin
import com.hivemq.tools.license.gradle.sbom.MergeSbomsTask

val platformSboms by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes {
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named("sbom"))
    }
}
dependencies {
    platformSboms("com.hivemq:hivemq-enterprise")
    platformSboms("com.hivemq.extensions:hivemq-kafka-extension")
}
val mergePlatformZipSbom by tasks.registering(MergeSbomsTask::class) {
    productName.set("hivemq-platform")
    productVersion.set(project.version.toString())
    artifactFileName.set(buildPlatformZip.flatMap { it.archiveFileName })
    productLicenseName.set("LicenseRef-HiveMQ-Subscription-Agreement")
    productLicenseUrl.set("https://www.hivemq.com/legal/subscription-agreement")
    productLicenseText.set("HiveMQ Subscription Agreement, unless you have a signed agreement with HiveMQ")
    sboms.from(
        platformSboms,
        zipTree(dnsZip.elements.map { it.single().asFile }).matching { include("**/sbom/*.cdx.json") },
    )
    expectedParts.set(listOf("hivemq-enterprise", "hivemq-kafka-extension", "hivemq-dns-cluster-discovery"))
    hostParts.set(listOf("hivemq-enterprise"))
}
```

The zip goes in as a provider, `dnsZip.elements.map { it.single().asFile }`, so that the configuration resolves when
the task runs; `dnsZip.singleFile` would resolve it while the build is configured. A zip that a task of the same build
produces needs `dependsOn(thatTask)` on the merge task, or `sboms.builtBy(thatTask)`, because
`zipTree(...).matching { ... }` does not carry the task dependency the plain `zipTree(...)` would; a zip resolved from a
repository needs nothing.

The plugin applies the `sbomTimestamp`, `sbomCreatorName` and `sbomCreator` conventions, the project's `origin` remote
and the output `build/sbom/<task name>/<productName>.cdx.json` to every instance, so the registration sets the files,
the product name and its version; `artifactFileName`, `productLicenseName` with `productLicenseUrl` and
`productLicenseText`, `expectedParts`, `hostParts`, `licenseConflicts` and `declaredIdentifiedGapReasons` are optional,
although a deliverable that ships a host with what it hosts needs `hostParts` (see below). The conventions come from the
plugin, so the project that registers the task must apply it (`id("com.hivemq.tools.license")`); that also registers the
plugin's other tasks in that project, which stay unused there.

`productLicenseName`, `productLicenseUrl` and `productLicenseText` give the license of the product, written on its
top-level component under the rules and in the shape of the license `generateSbom` writes for the top-level component
of a project (see the license entry under generateSbom), such as `LicenseRef-HiveMQ-Subscription-Agreement` with its
text in the example. Unlike the license inputs of a `GenerateSbomTask`, the three have no default: the `sbomLicense*`
properties of `hivemqLicense` are the license of the project's own component, and a product may be under other terms
than the project that assembles it, so each merge task sets its product's license itself.

The merge copies the product's license onto no part, because a deliverable can bundle parts under other terms, such as
open-source extensions under Apache-2.0 in a platform ZIP: each part states its own license on its top-level
component, which `generateSbom` writes from the `sbomLicense*` settings of the part's build, and the product keeps it as
the part wrote it. A part whose SBOM gives its top-level component no license has none in the product either, unless
another part lists the same component with licenses.

The directory named after the task, the rule a second `GenerateSbomTask` follows as well, keeps two merges of the same
product from writing one file, such as those of a ZIP and of an image that both ship `hivemq-platform.cdx.json`, and
keeps every merge away from the file of `generateSbom`. A `productName` that is blank or contains `/` or `\` fails the
task unless `outputFile` is set.

Scanners read the `components` list as the inventory and do not reliably read components nested under another one, so
the merge is flat: every component keeps its `bom-ref`, the top-level component of each part becomes an `application`
component (without its `build-system` reference, which points at the CI run that built it), the product's top-level
component (`bom-ref` `<productName>@<productVersion>`) depends on every part, and a library two parts share appears
once, with the `dependsOn` lists of both. Components are sorted by `bom-ref` and parts by name, so the order of the
files does not change the output; the timestamp, serial number, `vcs` and `source-distribution` references follow the
same rules as `generateSbom`, so a rebuild from the same commit writes identical bytes. The output `specVersion` is the
highest one among the parts.

The task fails when `sboms` holds no file, on a file that is not a JSON object with `"bomFormat": "CycloneDX"`, a
`specVersion` of 1.6 or a later 1.x and a top-level component that has a `bom-ref` and a name, on any other component
without a `bom-ref` (an empty one counts as none, since it refers to nothing and the schema rejects it), on a component
with nested components, which the merge does not flatten, on a file with a non-empty `services` or `formulation` list or
a dependency entry with a non-empty `provides` list, which the merge does not carry, on a `dependencies` entry, a
`dependsOn` target or an `evidence` tool (of a component or of a pedigree component below it) that names anything but
the top-level component or an entry of `components`, such as a tool in `metadata.tools`, because the merge keeps no
other element of a file, on two parts whose top-level components have the same `bom-ref`, on a `bom-ref` defined below a
component that another node of the product defines too, such as a license `bom-ref` two parts use below different
components, on a file that gives a component, its top-level component or a node below one the `bom-ref` of the product,
on two entries for one `bom-ref` that name different components, on one hash algorithm with different digests, within
one entry or between two entries for the same `bom-ref`, and on two entries for one `bom-ref` that conclude different
licenses, unless `licenseConflicts` settles it (see below). Every message names the part and says how to fix it.
Different digests and different conclusions between entries are settled once the merge has left out the identified
components another version takes the place of (see below), so a disagreement about a component the product does not list
fails nothing.

Entries for the same `bom-ref` must name the same component, because a `bom-ref` is only unique within its own document
and two parts can reuse one: a `purl`, `group`, `name` or `version` that both carry must be equal. They are united field
by field: a field only one of them carries is kept, and any other field several carry, a description for example, keeps
the value of a part's top-level component, and otherwise of the part that sorts first by name, the entry that wins. The
`scope` is the exception: it is the strongest one any of the entries states, `required` over `optional` over `excluded`,
and the united entry carries it only when it is `optional` or `excluded`, because no `scope` means `required`. Two lists
are united by their entries instead: the `properties` by name, where the properties of the winning entry stay and those
of the others are appended when their name is new, and the `hashes` by algorithm, where every digest of an algorithm,
within one entry and between entries, must agree, compared without regard to case. Every other list comes from the
winning entry alone, except `licenses`: the product takes the whole list of the first entry that concludes a license,
one whose license object or expression carries `acknowledgement` `concluded`, so that it states the conclusion even
where the winning entry only declares licenses; without such an entry the list of the winning entry stays. Declared
entries that differ are no conflict, since the parts merely repeat what each library's metadata says.

Entries for the same `bom-ref` whose concluded entries differ, compared as sets so that their order does not matter,
fail the task like different digests do, naming the component, both parts and both conclusions: such parts were built
with different plugin releases or license settings, and the product would otherwise state one part's conclusion for
both. The remedy is to build the parts with the same settings. A prebuilt part that cannot be rebuilt without a release
gets an entry in `licenseConflicts` instead, the module id `group:name` (the package name for an npm package) to the
conclusion the product states, for every version of the module that has such a conflict, in one of two forms: the text
of the expression a part concludes, or the ids of the license objects a part concludes (the name for one without an
id), separated by commas in any order, so a license name that holds a comma cannot be given. The failure message tells
the two apart, as in "the expression Apache-2.0 AND MIT" and "the licenses Apache-2.0, MIT"; an expression value
matches only a part that concludes that expression, and a list of ids only a part that concludes exactly those license
objects:

```kotlin
licenseConflicts.put("org.example:lib", "Apache-2.0, MIT")
licenseConflicts.put("org.example:other", "EPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0")
```

The product then keeps the whole `licenses` list of the part whose conclusion matches. The task fails when no part's
conclusion matches the entry, and on an entry for a module whose parts conclude no different licenses in this merge, so
that an entry does not outlive the conflict it settles. Entries that conclude what stands but give a license object
another URL, a URL in one and none in the other included, except where the last sentence of this paragraph applies, as
builds that decide one `LicenseRef-` with different URLs do, do not fail the task: the product keeps the URL of the
owning part when the component is a part's own top-level component that states its license, otherwise of the first part,
by name, whose conclusion stands, and the task warns, naming the license and both URLs. Where the owning part's
statement stands, the remedy is to give the other part the URL the owning part states; otherwise it is to give the
license the same URL in the builds of the parts: the url of the license decision behind it, or none (a prebuilt part at
its next release). `licenseConflicts` has no say, since the license is the same. Where a part's own license on its
top-level component and what another part concludes for that component agree but the other part gives no URL, as an
elected or built-in license does, the task does not warn, since only the owning part can know that URL.

The `compositions` entry of the product is `complete` over its whole graph when every part counts as complete and every
name in `expectedParts` contributed a file. A part counts as complete when every `compositions` entry of its SBOM that
has an `aggregate` says `complete`, or says `incomplete` over components the part identifies, each of which a host part
describes (see below), and those entries list, together in their `dependencies`, the top-level component, every entry of
the part's `dependencies` and every target of their `dependsOn` lists; a `complete` entry counts only for components
that have an entry in the part's `dependencies`, since the part states nothing about the others. A part whose entries
list only some of those is only partly complete, and one with no entry that lists `dependencies`, such as one that lists
`assemblies` alone, says nothing about its dependency graph; neither makes the product complete, so the product never
claims more than its parts do.

An `incomplete` entry is a gap of identified components when it lists no `assemblies` and no `vulnerabilities`, its
`dependencies` list at least one ref and every ref it lists is a component of the part that carries
`hivemq:sbom:provided-by-host` with the value `true`, the property `generateSbom` writes on the provided modules an
extension only identifies (see Own modules), is in the part's dependency graph, is not the part's own top-level
component and is listed by no `complete` entry of the same SBOM; and every other entry of that SBOM that is not
`complete` has to be such a gap too. Any other `incomplete` entry, like one over `assemblies` alone or next to its
`dependencies`, says the part is incomplete in a way no host can fill, and the merge then changes nothing in the part. A
part from another tool, which writes no such property, is therefore never filled by a host part or given another
version: its `incomplete` entries leave its whole graph open. When such an entry is a gap of identified components but
for the property, the warning names the components without it, and says that a part built before the plugin wrote the
property needs a rebuild, and that a merged product loses the property where one of its parts ships the component. A
part describes a component when a `complete` entry of its SBOM lists the component's `bom-ref` in its `dependencies`,
the SBOM's `dependencies` have an entry for it, no entry of that SBOM with another `aggregate` lists it there, and the
component's `scope` is not `excluded`, which says the part leaves it out of its deliverable, so that it provides it to
nothing.

Only a host part fills the gap of another: a part that `hostParts` names, by the name of its top-level component as in
`expectedParts`, such as the broker `hivemq-enterprise`, which supplies the SDK and the other modules an extension
identifies. What an extension bundles runs in the extension's own classloader, so another extension's copy of a module
fills nothing, not even in the same version, and for the same reason no part fills the gap of a host part, another host
included: what a host identifies comes from outside the deliverable, and stays a gap. A platform ZIP or an image that
ships the broker with extensions therefore sets `hostParts` to the broker, and is complete while an extension alone is
not. A deliverable without its host, such as the init image of the operator, which ships extensions that run on the
broker of the platform image, sets no `hostParts`: its identified components stay a gap, which it declares with
`declaredIdentifiedGapReasons` (see below). In the product, `hivemq:sbom:provided-by-host` stays on a component while
every part that lists it labels it: a part that ships the component, and a host part that describes it, list it without
the property, and the product then drops it, so that it does not claim a host provides what a part ships; a part that
lists the component as `excluded` neither ships nor describes it, so its listing leaves the property alone. Every name
in `hostParts` must be the name of a part of the merge or one that `expectedParts` lists: a host part without an SBOM
that `expectedParts` lists keeps the product incomplete with a warning, like any missing part, while any other name,
misspelt or stale, fails the task, so that the setting cannot outlive the part it names.

An extension can only be built against a released extension SDK, so it usually identifies an older SDK, and older
versions of the other modules its host supplies, than the broker it ships with describes. When no host part describes
the exact `bom-ref` a part identifies, but exactly one `bom-ref` a host part describes has the same package, that is the
same purl type, namespace and name whatever the version, qualifiers and subpath, the identified component gives way to
it: the part's dependencies on the identified component point at the described one, the part's own dependency entry for
the identified component goes, and the gap counts as filled. That needs the part to state no dependencies of the
identified component, as `generateSbom` writes it; a labelled component with dependencies of its own in the part, as a
part from another tool may state them, keeps its gap, since the other version would take over neither its dependencies
nor its file. A library that a part of an already merged product ships never gets that far: the merged product lists it
without the property, so its `incomplete` entry keeps that part open as a whole. The identified component itself is left
out of the product unless a remaining dependency entry names it (as its `ref` or as a target), a part lists it without
the property (as a part that ships it does), or another component refers to it (by an evidence tool, for example). A
component kept only because a part lists it without the property stays outside the graph and in no composition, like any
component a part lists without a dependency entry; one kept only because another component refers to it is outside the
graph too, and the product lists it in its `incomplete` composition and warns about it, unless
`declaredIdentifiedGapReasons` declares the gap, which such a component then counts towards. A replaced component that
stays takes its `scope` and its `hivemq:sbom:provided-by-host` property from the parts that still list it: the strongest
scope as for any component, and the property while one of them carries it; the part whose dependencies now point at the
other version neither ships nor needs it, so its entry has no say, unless no other part lists the component. The package
comes from the component's `purl`, or from its `bom-ref` without one, with the type compared in lower case and the
namespace and name percent-decoded, so the SDK as an extension identifies it,
`pkg:maven/com.hivemq/hivemq-extension-sdk@4.1.0?type=jar`, gives way to the SDK as a broker built in one composite with
the SDK describes it, `pkg:maven/com.hivemq/hivemq-extension-sdk@<broker version>?project_path=%3A`. Several matches,
such as two host parts that describe the SDK in different versions, leave the gap open, because the merge cannot tell
which one the part runs on.

Where identified components stay undescribed and the parts have no other gap, such as in an image that ships extensions
without the broker they run on, the product states what `generateSbom` states for a single extension: `complete` over
everything else in its graph, and `incomplete` over those identified components only. Every other gap makes the
product's one `compositions` entry `incomplete` over the whole graph: an `incomplete` entry that names the part's own
top-level component, which `generateSbom` writes for a reported or declared gap (a file dependency, an unresolved
module, an `sbomIncompleteReasons` entry), because no other part can fill a gap of the part itself; an `incomplete`
entry over a component a `complete` entry of the same SBOM lists, which contradicts itself and may well be about a
component the part ships; an `incomplete` entry without `dependencies` or with `assemblies` or `vulnerabilities`, and an
entry whose `aggregate` is neither `complete` nor `incomplete`; a part that is only partly complete or says nothing
about its graph; and a name in `expectedParts` without a file. The task warns with the reasons, naming the identified
components no host part describes and why: without `hostParts`, it suggests naming the host there, which fills the gap;
for a host part, it says that no part fills that gap; with host parts named, it names a host part whose SBOM the merge
lacks, an identified component a host part lists as excluded, one without a package URL to match another version by, one
the part states dependencies of, one whose other version a host part lists as excluded, or else that the host parts
describe its package in no version or in several. Declaring the gap in `declaredIdentifiedGapReasons` accepts it in
every case.

A registration that knows why identified components stay undescribed adds the reason to `declaredIdentifiedGapReasons`:

```kotlin
declaredIdentifiedGapReasons.add("the extensions run on the broker of the platform image, whose SBOM describes it")
```

That gap is still written as `incomplete`, but no longer warned about; any other gap still is. The declaration covers
every identified component that no host part describes, whichever extension identifies it, and the task logs the reasons
with those components where the warning would be, so that the build output says why they stay undescribed; the SBOM does
not carry the text, as its compositions have no place for it. A blank reason fails the task, and so does a reason when
the product has no such gap and no other gap that could hide one, such as a part's gap over its whole graph or a missing
part, because a declaration without its gap would silence the warning about the next one.

A name in `expectedParts` is the name of a part's top-level component, which for a project built with this plugin is by
default the project name; `sbomName` only names the file. A complete product has an entry for every component in its
graph, and its composition lists them all, so it passes the same rule when it is merged again as a part of a larger
deliverable; so does a product that is complete but for undescribed identified components, whose gap the larger merge
fills when a part it names in `hostParts` describes those components.

The file name of a `.zip` deliverable gets the archive flags BSI TR-03183-2 asks for; an image has no file name, so
leave `artifactFileName` unset there.

Known gaps: the top-level component of the product carries no hash, and a license only when `productLicenseName` is set;
a part carries a license only when its own SBOM, or another part that lists its component, gives it one, see above; the
same library listed under different `bom-ref`s by different tools appears twice, because components are matched by
`bom-ref` alone, except an identified component that gives way to another version as described above; a part from
another tool never has its identified components filled, since only `generateSbom` writes the property the merge
recognises them by; a merged product named in `hostParts` of a larger merge counts as describing everything it lists,
the libraries its extensions bundle included, because the product SBOM does not record which part described what; a
directory or an unreadable file in `sboms` fails the task, so pass the files, for example those of a `fileTree`; and a
patent assertion (CycloneDX 1.7) on a component is copied as it is, although the patents it references live in
`definitions` and an asserter it names by `bom-ref` can live in the metadata, neither of which the merge carries.

### Custom License Tasks

You can register additional `UpdateThirdPartyLicensesTask` instances for dependency sources other than Gradle, such as
the npm packages of a frontend, read from the BOM that `pnpm sbom` writes, here through the `frontendSbom`
configuration of A bundled frontend (see A frontend shipped as a folder for why `elements`):

```kotlin
tasks.register("updateThirdPartyLicensesFrontend", com.hivemq.tools.license.gradle.UpdateThirdPartyLicensesTask::class.java) {
    group = "hivemq license"
    description = "Generates frontend third-party license reports."
    projectName.set("My Frontend")
    outputFileNamePrefix.set("frontend-")
    dependencyLicense.fileProvider(frontendSbom.elements.map { it.single().asFile })
    ignoredGroupPrefixes.set(setOf("@mycompany/"))
    outputDirectory.set(layout.projectDirectory.dir("src/distribution/third-party-licenses"))
}
```

The report lists one line per package version, as a frontend can ship a package in several versions. A
`CheckApprovedLicensesTask` registered the same way checks the same file, for a frontend that `checkApprovedLicenses`
does not read, such as one shipped as a folder (see A frontend shipped as a folder):

```kotlin
tasks.register("checkApprovedLicensesFrontend", com.hivemq.tools.license.gradle.CheckApprovedLicensesTask::class.java) {
    group = "hivemq license"
    description = "Validates that all frontend dependencies have approved licenses."
    projectName.set("My Frontend")
    dependencyLicense.fileProvider(frontendSbom.elements.map { it.single().asFile })
    ignoredGroupPrefixes.set(setOf("@mycompany/"))
}
```

Such a task starts with the extension's `allowedArtifacts`, so `add` extends it and `set` replaces it; the packages of
the own scope are left out unless listed, and never fail the build, whatever license they declare. Like the SBOM task of
a frontend shipped as a folder, it does not get the extension's `overriddenLicenses` and `licenseDecisions`, but sets
its own where it needs them, keyed by package name, a decision through the task's `decide` (see License decisions). A
file whose top-level component is an npm package has to have the shape of a bundled BOM, apart from comparing spec
versions, so a file of the wrong shape, or one written without `--prod`, fails both tasks (see A bundled frontend).

## Input Formats

The plugin supports two input formats:

### CycloneDX BOM (default)

The standard CycloneDX `bom.json` format generated by the CycloneDX Gradle Plugin. This is used automatically for Gradle/Maven dependencies.

A component with a `pkg:npm` purl, as every component of the BOM that
`pnpm sbom --sbom-format cyclonedx --sbom-spec-version 1.6 --prod` writes has, is an npm package; such a BOM is the
input of a task the build registers (see Custom License Tasks and A frontend shipped as a folder) or joins the jar's BOM
through `bundledBoms` (see A bundled frontend). An npm package goes by its package name, `@scope/name` or `name`, which
the plugin takes from the purl, percent-decoded and without the version, qualifiers and subpath, because CycloneDX
splits a scoped name into `group` and `name` and leaves an unscoped one without a group; a path segment that holds a
malformed percent escape stays as written, and a scope whose slash is escaped, `%40scope%2Fname`, reads like
`@scope/name`. The license settings (`overriddenLicenses`, `licenseDecisions`, `allowedArtifacts` and the
`licenseConflicts` of a product merge) key it by that name, the reports list it by it, and the SBOM matches its
concluded license by it while keeping its `group` and `name` as the BOM gives them; `ignoredGroupPrefixes` matches the
start of the name, so `@mycompany/` names a scope. An own package is internal unless `allowedArtifacts` lists it,
whatever license it declares, because internal frontend packages declare licenses too, so unlike a Maven module it never
fails as an unlisted own module (see Own modules). The reports and the SBOM key a component by its module id and
version, `name:version` for an npm package, so a component that is not an npm package under the same coordinates, a
module without a group in a BOM from another tool, fails the license tasks, naming both, whatever the filters leave out:
the two would share a license and a file name. A component without a group that is not an npm package, which no license
task reads, gets no concluded license in the SBOM, only its file name when the build resolved one, as for a Gradle
module with an empty group, which CycloneDX writes without a group. Components of one kind that share coordinates, such
as an npm package with and without purl qualifiers, count as one module version, as Maven variants of a module that
differ in their classifier alone do.

A component may declare its licenses as single entries (`{ "license": { "id": "Apache-2.0" } }`) or as an SPDX
expression (`{ "expression": "(CDDL-1.0 OR GPL-2.0-with-classpath-exception)" }`), which is what the CycloneDX Gradle
Plugin writes for a POM license that maps to one. An entry tagged `concluded`, as an SBOM that is already enriched
carries it, is no license the component declares: the license tasks leave it out, for the approval as for a decision.

Expressions follow these rules:

- An `OR` is satisfied by any approved alternative, and the one with the fewest obligations is reported: the
  alternative whose lowest-priority license ranks highest in the approved list, and of those the one with fewer
  licenses.
- An `AND` needs every operand approved, and the report lists all of them in priority order, as `MIT AND ISC` with
  one URL per license that has one.
- License ids match regardless of case, in expressions as in single license entries and overrides. An id that is
  not on the approved list, a license reference (`LicenseRef-`), an id with a `+` suffix and a license `WITH` an
  exception are not approved, so a dependency under `Apache-2.0 WITH LLVM-exception` needs an entry in
  `overriddenLicenses`.
- A malformed expression, or one with more alternatives or deeper nesting than the plugin evaluates, satisfies
  nothing, and the message says so when no entry of the component is approved; next to an approved entry it counts as
  a license of its own, so the list needs a built-in expression (see Built-in expressions).
- Declared entries the SBOM keeps stay as written, but its concluded expression is in canonical form:
  - A deprecated id, from a declared license entry or expression, takes the replacement the SPDX license list names
    for it: `GPL-2.0` becomes `GPL-2.0-only` and `GPL-2.0+` becomes `GPL-2.0-or-later`, likewise for the other GPL,
    LGPL, AGPL and GFDL versions. `GPL-2.0-with-classpath-exception` becomes
    `GPL-2.0-only WITH Classpath-exception-2.0` (SPDX names `GPL-2.0 WITH Classpath-exception-2.0`, whose `GPL-2.0` is
    rewritten too), likewise for the other GPL-2.0 and GPL-3.0 exception ids, with `-or-later` for their `+` forms.
    The few other deprecated ids SPDX names a replacement for are rewritten as well, such as `BSD-2-Clause-NetBSD` to
    `BSD-2-Clause`, and so is the deprecated exception `Nokia-Qt-exception-1.1`, to `Qt-LGPL-exception-1.1`. An id
    SPDX names no replacement for stays as written, since a deprecated id is still valid.
  - Ids on the approved list take its letter case.
  - Nested groups of the same operator are merged, the declared entries being the alternatives of one `OR`, and an
    operand repeated within one `OR` or one `AND`, even in different letter case or under a deprecated id, is written
    once: `MIT OR (Apache-2.0 OR mit)` becomes `MIT OR Apache-2.0`.
  - None of this changes approval: the id `LGPL-2.1+` is not approved although `LGPL-2.1-or-later` is.

### pnpm License JSON

The JSON output from `pnpm licenses list --json --prod`, superseded by the BOM that `pnpm sbom` writes for the same
packages (see CycloneDX BOM). The plugin still reads it in 2.0.0, listing every version of a package, and a task that
reads it says so in a lifecycle line that names the command whose BOM to pass instead; a later major release of the
plugin will no longer read it. It takes no `bundledBoms`: a task whose input it is fails when that collection holds a
file. The plugin auto-detects this format when the input file has neither `"bomFormat": "CycloneDX"` nor a `components`
field: a JSON object whose every value is an array of packages, each an object with a textual `name` and, in `versions`,
a non-empty array of text values, the versions pnpm installed, `{}` for no packages. A file that is neither such a list
nor a CycloneDX BOM, such as an empty file, `null`, an array, the SPDX document `pnpm sbom --sbom-format spdx` writes or
a list with a package whose `versions` is missing, empty or not an array of text, whose license would go unchecked,
fails the license tasks, naming the file.

For npm scoped packages (e.g. `@scope/package`), the scope is part of the package name with an empty group. The `ignoredGroupPrefixes` setting also matches against the package name when the group is empty, so `@mycompany/` will correctly ignore all packages under that scope.

Compound SPDX expressions like `MIT AND ISC` or `MIT OR Apache-2.0` are supported, with the same rules as for the
CycloneDX BOM.

## Approved Licenses

The following licenses are recognized and approved. When a dependency may be used under one of several licenses, the plugin chooses the one with the highest priority (top of the list). When several licenses apply at once (an SPDX `AND`), every one of them must be approved and all are reported.

| Priority | SPDX ID           | Full Name                                                  |
|----------|-------------------|------------------------------------------------------------|
| 1        | Apache-2.0        | Apache License 2.0                                         |
| 2        | MIT               | MIT License                                                |
| 3        | MIT-0             | MIT No Attribution                                         |
| 4        | 0BSD              | BSD Zero Clause License                                    |
| 5        | Unlicense         | The Unlicense                                              |
| 6        | MIT               | Bouncy Castle Licence                                      |
| 7        | BlueOak-1.0.0     | Blue Oak Model License 1.0.0                               |
| 8        | ISC               | ISC License                                                |
| 9        | BSD-3-Clause      | BSD 3-Clause "New" or "Revised" License                    |
| 10       | BSD-2-Clause      | BSD 2-Clause "Simplified" License                          |
| 11       | BSD-3-Clause      | Go License                                                 |
| 12       | CC0-1.0           | Creative Commons Zero v1.0 Universal                       |
| 13       | CC-BY-4.0         | Creative Commons Attribution 4.0 International             |
| 14       | OFL-1.1           | SIL Open Font License 1.1                                  |
| 15       | Public Domain     | Public Domain                                              |
| 16       | W3C               | W3C Software Notice and License (2002-12-31)               |
| 17       | W3C-19980720      | W3C Software Notice and License (1998-07-20)               |
| 18       | BSD-3-Clause      | Eclipse Distribution License - v 1.0                       |
| 19       | EPL-2.0           | Eclipse Public License 2.0                                 |
| 20       | EPL-1.0           | Eclipse Public License 1.0                                 |
| 21       | CDDL-1.1          | Common Development and Distribution License 1.1            |
| 22       | CDDL-1.0          | Common Development and Distribution License 1.0            |
| 23       | Unicode-3.0       | Unicode License v3                                         |
| 24       | Unicode-DFS-2016  | Unicode License Agreement - Data Files and Software (2016) |
| 25       | UPL-1.0           | Universal Permissive License v1.0                          |
| 26       | MPL-2.0           | Mozilla Public License 2.0                                 |
| 27       | LGPL-2.1-or-later | GNU Lesser General Public License v2.1 or later            |

MPL-2.0 is approved for unmodified use only, meaning no changes to MPL-2.0 source files: a patched one needs a new
license review, while a build step that only processes the compiled code does not count as a change. The plugin cannot
tell whether a file was patched, so it approves every MPL-2.0 component.

## Built-in License Mappings

Some well-known artifacts declare no license in their POM, or one that the CycloneDX Gradle Plugin maps to another
SPDX id or expression. The plugin includes built-in mappings for these, which take precedence over the BOM like
`overriddenLicenses` do:

| Artifact                                     | License      |
|----------------------------------------------|--------------|
| `javax.activation:javax.activation-api`      | CDDL-1.1     |
| `javax.annotation:javax.annotation-api`      | CDDL-1.1     |
| `javax.servlet:javax.servlet-api`            | CDDL-1.1     |
| `javax.websocket:javax.websocket-api`        | CDDL-1.1     |
| `javax.websocket:javax.websocket-client-api` | CDDL-1.1     |
| `javax.ws.rs:jsr311-api`                     | CDDL-1.1     |
| `org.antlr:ST4`                              | BSD-3-Clause |
| `org.antlr:antlr-runtime`                    | BSD-3-Clause |
| `org.ow2.asm:asm`                            | BSD-3-Clause |
| `org.picocontainer:picocontainer`            | BSD-3-Clause |
| `org.w3c.css:sac`                            | W3C-19980720 |

HiveMQ's public libraries, the default `allowedArtifacts`, are not mapped: a published version declares its license in
its POM, which is checked like any other. Only one that a composite build includes as a project, which has no POM to
read a license from, is listed as Apache-2.0, the license of all of them.

These can be overridden using the `overriddenLicenses` configuration. An override must name an SPDX ID from the approved
table, matched regardless of case, and every override is checked, whether or not its module turns up in the BOM. A
license decision wins over them too (see License decisions).

### Built-in expressions

A list of several `<license>` elements in a POM is a choice: the Maven model says that "the user can select any of them,
not that they must accept all". A POM can say otherwise only in a `<comments>` element, which CycloneDX drops: the POM
of `logstash-logback-encoder` says there that its MIT entry covers code copied from SLF4J, so both licenses apply. The
plugin therefore accepts a module whose BOM lists several licenses only with a built-in expression, the SPDX expression
the list means as reviewed against the module's POM, and resolves the module as if its POM declared that expression, for
the reports and the SBOM alike. Any other module that lists several licenses fails the three tasks, naming its list,
until a plugin release adds it; an override, or a license decision on a `LicenseRef-`, can stand in until then, while a
license decision on one of the list's SPDX ids needs the built-in expression as well and is checked against it (see
License decisions). A list that names one license several times, for example once by id and once by a name the plugin
maps to the same license, names one license, and a single declared expression of a module outside the table needs no
built-in expression, as it states its meaning itself. The table speaks for lists of several licenses only: a module in
it whose version declares a single license resolves as that license, like any other module.

For most modules the list declares the expression itself, a choice of its licenses; they are listed in
`BUILT_IN_EXPRESSIONS` in `LicenseResolver.kt` (the Jakarta, JAX-RS, JAXB and HK2 APIs, Eclipse Collections, Jetty, JNA,
JTS, Logback, java-json-tools, Javassist and Reflections). A module whose versions declare different lists, as JNA's
LGPL entry became "or later", has one expression per list. Twelve modules need an expression their list does not
declare, so their entries record the list as CycloneDX writes it. Of the Jersey modules (groups
`org.glassfish.jersey.*`), five inherit the project's list, which also names what other Jersey jars bundle and the
examples; the other three declare their own, whose comments give each extra license to bundled code:

| Artifact                                                                                                        | Expression                                                                               | Why the list does not declare it                                                                            |
|-----------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------|
| `net.logstash.logback:logstash-logback-encoder`                                                                 | `Apache-2.0 AND MIT`                                                                     | the POM's comments say both licenses apply                                                                  |
| `org.jboss.resteasy:resteasy-tracing-api`                                                                       | `EPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0`                                   | the GPL license is given by a name CycloneDX maps to no SPDX id                                             |
| `org.rocksdb:rocksdbjni`                                                                                        | `Apache-2.0 OR GPL-2.0-only`                                                             | the GPL license is given by a name CycloneDX maps to no SPDX id                                             |
| `com.unboundid:unboundid-ldapsdk`                                                                               | `Apache-2.0 OR GPL-2.0-only OR LGPL-2.1-only OR LicenseRef-scancode-ldap-sdk-free-use`   | three licenses are given by name; the Free Use License has no SPDX id, so ScanCode's LicenseDB key names it |
| `jersey-client`, `jersey-container-jdk-http`, `jersey-entity-filtering`, `jersey-hk2`, `jersey-media-multipart` | `EPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0`                                   | the project's list, though their jars bundle no other code                                                  |
| `jersey-common`                                                                                                 | `(EPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0) AND Apache-2.0 AND CC0-1.0`      | Jersey's choice, a repackaged Guava, and JSR-166 classes in the public domain                               |
| `jersey-media-json-jackson`                                                                                     | `(EPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0) AND Apache-2.0`                  | Jersey's choice and the Jackson JAX-RS providers                                                            |
| `jersey-server`                                                                                                 | `(EPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0) AND Apache-2.0 AND BSD-3-Clause` | Jersey's choice, ASM and classes derived from Dropwizard                                                    |

A module passes while its list is the recorded one, in any order, or declares one of its expressions itself, for example
with the GPL license of `rocksdbjni` or `resteasy-tracing-api` given by an SPDX id; any other list or expression naming
several licenses fails the build, naming both, so the expression gets a review instead of going stale. An override or a
license decision wins over a built-in expression, as over a built-in license. An entry is matched by the declared list,
not by the jar, so a version that bundles other code under the same list keeps the entry's expression; jersey-common's
names the JSR-166 classes that its 2.x and 3.x jars bundle and 4.x ones no longer do.

## How It Works

1. The plugin registers `generateDependencyBom`, the BOM task of the
   [CycloneDX Gradle Plugin](https://github.com/CycloneDX/cyclonedx-gradle-plugin), without applying that plugin; the
   task writes `build/license/bom.json` from `runtimeClasspath` and the `additionalConfigurations`.
2. The three tasks, `checkApprovedLicenses`, `updateThirdPartyLicenses` and `generateSbom`, parse the generated BOM and resolve licenses using SPDX IDs, license name patterns, and URL-based matching; the first two also read pnpm JSON, which the BOM of `pnpm sbom` supersedes.
   `checkApprovedLicenses` and every `GenerateSbomTask` first join the npm packages of the BOMs in `bundledBoms` to the
   BOM.
   `generateSbom` writes the resolved licenses as the concluded ones; when no override, license decision or built-in
   license covers the component and its declared licenses name more than one license, each with an SPDX form, it writes
   a single SPDX expression naming every one instead. A module whose BOM lists several licenses fails all three unless
   the plugin has a built-in expression for it or an override or a license decision on a `LicenseRef-` names its
   license; with a built-in expression it is resolved as if its POM declared that expression alone.
3. Own modules, the ones under `ignoredGroupPrefixes`, are listed when `allowedArtifacts` names them and left out
   otherwise; a Maven module that declares a license, or whose metadata is incomplete, fails the build unless listed,
   since internal modules declare none; projects of the build and npm packages never fail.

## Requirements

- Gradle 8.4 or higher is required
- JDK 11 or higher is required

## Build

Execute the `updateThirdPartyLicenses` task to generate license reports:
```shell
./gradlew updateThirdPartyLicenses
```

Execute the `checkApprovedLicenses` task to validate licenses:
```shell
./gradlew checkApprovedLicenses
```
