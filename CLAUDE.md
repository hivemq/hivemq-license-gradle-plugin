# CLAUDE.md

## Project Overview

Gradle plugin that generates and validates third-party license reports from CycloneDX BOMs and pnpm license output.

## Tech Stack

- Kotlin, Gradle plugin development
- Jackson for JSON parsing
- JUnit 5 + AssertJ for testing

## Key Files

- `src/main/kotlin/com/hivemq/tools/license/gradle/License.kt`, `KnownLicense` enum (alphabetically ordered),
  `UnknownLicense` data class, and `ResolvedLicense`, what a resolved dependency is used under: a `KnownLicense` or the
  `DecidedLicense` of a license decision
- `src/main/kotlin/com/hivemq/tools/license/gradle/LicenseDecision.kt`, the value of `hivemqLicense.licenseDecisions`
  (filled by `decide`): the license a module is used under, an SPDX id it declares, which has to be on the SPDX license
  list (the `spdx.schema.json` of cyclonedx-core-java), or a `LicenseRef-`, and why; `LicenseResolver` checks and
  applies it before anything else, `LicenseResolvingTask` logs the decided modules with their reasons
- `src/main/kotlin/com/hivemq/tools/license/gradle/WebUrl.kt`, `isWebUrl`, the absolute http(s) URL rule that the SBOM
  creator and the URL of a license decision share
- `src/main/kotlin/com/hivemq/tools/license/gradle/LicenseResolver.kt`, `LICENSE_ORDER` (priority-ordered), `BUILT_IN_LICENSES`, `BUILT_IN_EXPRESSIONS` (the reviewed multi-license modules), `SPDX_ID_MAP`, license resolution logic; `Settings` carries the inputs of a resolution from the license tasks
- `src/main/resources/com/hivemq/tools/license/gradle/spdx-exceptions.txt`, the SPDX license exception ids of the SPDX
  license list version its header names (`SPDX_EXCEPTIONS` in `LicenseResolver`), which a license decision may not name
  although the CycloneDX enum of license ids (`SPDX_LICENSE_LIST`) lists them next to the licenses; update it with a new
  SPDX list, and `LicenseResolverMetadataTest` checks that every id is in that enum and that the header names the SPDX
  list version of that enum
- `src/main/kotlin/com/hivemq/tools/license/gradle/SpdxExpression.kt`, the SPDX expression parser: the ways an expression can be satisfied (for approval) and its syntax tree, with the canonical form the SBOM writes and the replacements of deprecated SPDX ids
- `src/main/kotlin/com/hivemq/tools/license/gradle/OwnModules.kt`, classifies the modules of the build's own groups (public: listed, internal: left out, neither: the build fails) and holds the HiveMQ defaults of both lists
- `src/main/kotlin/com/hivemq/tools/license/gradle/NpmPackages.kt`, the npm package name from a `pkg:npm` purl, the module id of an npm package wherever a BOM names one
- `src/main/kotlin/com/hivemq/tools/license/gradle/Coordinates.kt`, a module version, the key of the license tasks'
  result, and `ComponentIdentity`, the one rule by which the resolver, `BomFilter`, the enricher and the merge key a BOM
  component, from one reading of its purl (an npm package by its package name, without a group): its `key` (a missing
  group counting as empty, the key of its file name in the SBOM), its `moduleId` and the `coordinates` the license
  tasks read it under, null for a component without a group that is no npm package
- `src/main/kotlin/com/hivemq/tools/license/gradle/HivemqLicenseExtension.kt` — Plugin extension configuration
- `src/main/kotlin/com/hivemq/tools/license/gradle/HivemqLicensePlugin.kt`, the plugin entry point; gives every license
  task it configures `buildDeclaresBundledBoms` from the sources `hivemqLicense.bundledBoms` declares, without
  resolving them, and every `GenerateSbomTask` but one that sets `componentName` the modules `hivemqProvided`
  resolves (`providedModules`) and the extension's `licenseDecisions`, `overriddenLicenses` and `bundledBoms`, the
  last through their `elements`, which keep the dependency on the tasks that write the files
- `src/main/kotlin/com/hivemq/tools/license/gradle/LicenseResolvingTask.kt`, shared inputs of `checkApprovedLicenses`, `updateThirdPartyLicenses` and `generateSbom`, `bundledBoms` among them with `bundledBomCount`, an input that reruns the task when a listed path does not exist, and the license resolution call that fails on any license problem, from the files or, for `generateSbom`, from the tree it has joined already (`resolveJoinedLicenses`); `reportsEveryUnusedDecision` is false here, so a license decision that matches nothing fails a task only when its input, with the bundled BOMs joined, or pnpm's license list, which holds npm packages alone, holds a module of the decision's form (an npm package for a package name, a component that is no npm package for `group:name`), or, for a package name, when `buildDeclaresBundledBoms` (internal, false unless the plugin configures the task and the build declares bundled BOMs) is false
- `src/main/kotlin/com/hivemq/tools/license/gradle/CheckApprovedLicensesTask.kt`, the check, which overrides `reportsEveryUnusedDecision` to true, so it reports every license decision that matches nothing, also when a build script registers it; `GenerateSbomTask` overrides it to true only for a task that sets `componentName`, which holds only the decisions the build sets on it
- `src/main/kotlin/com/hivemq/tools/license/gradle/BomTaskOutcomeService.kt`, build service recording how the BOM task finished, so a failure can say where the BOM came from
- `src/main/kotlin/com/hivemq/tools/license/gradle/sbom/SbomNormalizer.kt`, rewrites the CycloneDX JSON so identical inputs give identical bytes (timestamp, serial number, ordering, CI references)
- `src/main/kotlin/com/hivemq/tools/license/gradle/sbom/GenerateSbomTask.kt`, the task around it, a `LicenseResolvingTask`, so a license problem fails it like `checkApprovedLicenses`; the plugin registers it as `generateSbom` and exposes the file as the `sbomElements` variant; `componentName` and `componentVersion` name the deliverable when the BOM's top-level component is an npm package (a frontend shipped as a folder), and fail next to bundled BOMs the task adds itself (the plugin gives such a task none of the extension's, nor its license decisions and overrides, so it reports every license decision of its own that matches nothing); it checks the BOM's spec version before it joins the bundled BOMs, joins them once, and resolves the licenses of the joined tree before the top-level component is renamed (`resolveJoinedLicenses` checks the joined tree as the file-based resolution checks the file, the shape of a frontend's BOM included, which the rename relies on, and resolves a copy); `licenseName`, `licenseUrl` and `licenseText` give its top-level component the build's own license (`OwnLicense`)
- `src/main/kotlin/com/hivemq/tools/license/gradle/sbom/SbomWiring.kt`, what the plugin's `apply` does for the SBOM: the `sbom*` conventions, the `generateSbom` registration with its SBOM inputs (the plugin sets the BOM and the license inputs, as for the other license tasks), the `sbomElements` variant when the `java` plugin is applied, the output of every `GenerateSbomTask` (`build/sbom/<sbomName>.cdx.json` for `generateSbom`, `build/sbom/<task name>/` for any other, the file named `<componentName>.cdx.json` when the task sets `componentName`), none of the jar's defaults (`artifactFileName`, `componentFileNames`, `incompleteReasons`, `declaredIncompleteReasons`) for a task that sets `componentName`, and the conventions of every `MergeSbomsTask`; the `sbomLicense*` properties are the conventions of `licenseName`/`Url`/`Text` of every `GenerateSbomTask` (URL and text only while the task's `licenseName` is `sbomLicenseName`), never of the `productLicense*` inputs, which a build sets on each `MergeSbomsTask`
- `src/main/kotlin/com/hivemq/tools/license/gradle/sbom/BomFilter.kt`, removes the components a `hivemqProvided` configuration resolves from the BOM tree before the enricher sees it, and re-links the dependency references that went through them; `identityOf`, `moduleIdOf` and `coordinatesOf` read a component's `ComponentIdentity`, which gives an npm package its package name as module id, a JSON `null` group counting as missing, as the resolver binds it
- `src/main/kotlin/com/hivemq/tools/license/gradle/sbom/NpmBoms.kt`, checks a BOM that `pnpm sbom` wrote, bundled or read on its own (its shape, pnpm 12 or later as far as its metadata names the version, a dependency entry for the top-level component, bom-refs no two components share, no component of scope `excluded`), joins it to a jar's BOM (`bundledBoms`, in an order by content, onto a top-level component with a dependency entry) and names the deliverable of a frontend shipped as a folder (`componentName`, `componentVersion`); `isLicenseList` (every package with a textual `name` and a non-empty `versions` array of text) and `isCycloneDx` tell pnpm's license list from a CycloneDX BOM for the resolver and the join, so that any other input fails
- `src/main/kotlin/com/hivemq/tools/license/gradle/sbom/SbomTimestampSource.kt`, the value source behind the default `sbomTimestamp` (`SOURCE_DATE_EPOCH`, then the HEAD commit time, then now with a warning)
- `src/main/kotlin/com/hivemq/tools/license/gradle/sbom/SbomVcsUrlSource.kt`, the value source behind the SBOM's `vcs` reference (the project's own `origin` remote)
- `src/main/kotlin/com/hivemq/tools/license/gradle/sbom/GitCommand.kt`, runs git for both value sources with untranslated messages, and gives null when git cannot be started
- `src/main/kotlin/com/hivemq/tools/license/gradle/sbom/SbomEnricher.kt`, adds the BSI TR-03183-2 fields, the concluded licenses, the provided-by-host label of identified components, the license of the top-level component (`OwnLicense`) and, for an npm package, the SHA-512 of its tarball copied from its `distribution` reference into `hashes` to the BOM before `SbomNormalizer` rewrites it; it concludes nothing for a component that no license task reads (no group, no npm package)
- `src/main/kotlin/com/hivemq/tools/license/gradle/sbom/SbomDetails.kt`, what the build tells the enricher: the creator, the file names of the resolved components, the concluded licenses, why the dependency graph is incomplete and the license of the top-level component
- `src/main/kotlin/com/hivemq/tools/license/gradle/sbom/ConcludedLicense.kt`, our reviewed license as the SBOM writes it: the elected licenses as one object each, one SPDX expression that replaces the declared entries (`ResolvedDependency.declaredExpression` in `LicenseResolver.kt` says when), or the license a decision names, for every version of its module except an identified component in a version the license tasks did not resolve
- `src/main/kotlin/com/hivemq/tools/license/gradle/sbom/OwnLicense.kt`, the license of a component the build creates and licenses, the top-level component of a project's SBOM or of a product: the rules for its name (an SPDX license id as `LicenseResolver.licenseIdOf` gives it, or a `LicenseRef-` as `LicenseResolver.DECIDED_REFERENCE` defines it), URL and text, each problem worded for the task to report under its own input names, and the two license objects (`declared`, `concluded`) it writes
- `src/main/kotlin/com/hivemq/tools/license/gradle/sbom/BomJson.kt`, reads the BOM so that the enricher, the normalizer and the task reject a bad file the same way; the messages start with the subject the caller names, "The BOM" by default
- `src/main/kotlin/com/hivemq/tools/license/gradle/sbom/SbomMerger.kt`, the flat merge of per-component SBOMs into a product SBOM: reads the parts (sorted by name), unites components by `bom-ref`, settles hash and concluded-license conflicts (`licenseConflicts`), applies what `ProductCompleteness` finds (repoints and drops replaced identified components, keeps the provided-by-host label only while every part that lists the component labels it) and assembles the document
- `src/main/kotlin/com/hivemq/tools/license/gradle/sbom/ProductCompleteness.kt`, what the parts leave open: identified components (only those labelled `hivemq:sbom:provided-by-host`, see `SbomEnricher.PROVIDED_BY_HOST`) that a host part (`hostParts`) fills by the exact `bom-ref` or by the one other version of the package, the gaps that open the whole graph, and the warning with its remedy
- `src/main/kotlin/com/hivemq/tools/license/gradle/sbom/MergeSbomsTask.kt`, the task type around it, registered by a build once per deliverable, with the `hostParts`, `licenseConflicts`, `declaredIdentifiedGapReasons` and product license (`productLicenseName`, `productLicenseUrl`, `productLicenseText`, see `OwnLicense`) inputs; `SbomWiring` applies the `sbom*` conventions and the output `build/sbom/<task name>/<productName>.cdx.json` to every instance
- `src/main/kotlin/com/hivemq/tools/license/gradle/sbom/SbomTimestamp.kt`, parses the text timestamp input of both SBOM tasks with one message

## Conventions

- `KnownLicense` enum entries are sorted alphabetically
- `LICENSE_ORDER` defines priority (not alphabetical) — higher priority = earlier in list
- A module whose BOM lists several licenses fails without a `BUILT_IN_EXPRESSIONS` entry: check its POM's `<comments>`, then add it to the `choice(...)` group of its expression (modules sorted), or, when the list does not declare the expression itself (licenses that apply together, a license given by name only), through `replacement(...)` with the list as CycloneDX writes it; a module whose versions declare different lists gets one expression per list
- Tests are organized by section with comment headers (e.g., `// --- Section ---`) and sorted alphabetically within sections
- Test classes touched when adding a license: `LicenseTest`, `LicenseResolverMetadataTest`, `LicenseResolverConvertLicenseTest`, `LicenseResolverChooseLicenseTest`; the resolver, the expression parser, the build service and the plugin wiring have their own (`LicenseResolverResolveLicensesTest`, `SpdxExpressionTest`, `BomTaskOutcomeServiceTest`, `HivemqLicensePluginIntegrationTest`), `BuiltInExpressionsIntegrationTest` resolves every `BUILT_IN_EXPRESSIONS` module from its published POM's license list through the real CycloneDX plugin and needs a fixture for every new table entry, and `BomUpToDateIntegrationTest` covers when the BOM task runs again; the SBOM has `SbomNormalizerTest`, `ConcludedLicenseTest`, `OwnLicenseTest` (every rule of the build's own license, which the TestKit tests check once per task), `SbomEnricherTest`, `GenerateSbomTaskTest`, `GenerateSbomIntegrationTest`, `SbomTimestampSourceTest` and `SbomVcsUrlSourceTest`; the npm packages have `NpmPackagesTest`, `NpmBomsTest`, `FrontendSbomIntegrationTest` (bundled frontend, folder frontend, frontend report, license decisions) and `PnpmFrontendLicensesIntegrationTest` (pnpm's license list)
- Test classes touched when changing license decisions: the `license decisions` section of
  `LicenseResolverResolveLicensesTest`, the decided cases of `LicenseTest`, `ConcludedLicenseTest`, `SbomEnricherTest`
  and `UpdateThirdPartyLicensesTaskTest`, the wiring in `HivemqLicensePluginTest`, `CheckApprovedLicensesTaskTest`,
  `GenerateSbomTaskTest` and `PnpmFrontendLicensesIntegrationTest`, and the TestKit test of
  `GenerateSbomIntegrationTest`
- Test classes touched when changing the merge: `SbomMergerTest` (also the entry point for `ProductCompleteness`), `MergeSbomsTaskTest`, `MergeSbomsIntegrationTest`

## Adding a New License

1. Add enum entry to `KnownLicense` in `License.kt` (alphabetical position)
2. Add to `LICENSE_ORDER` in `LicenseResolver.kt` (desired priority position)
3. Add name-based matching rule in `convertLicense()` if needed
4. Update `LicenseTest` enum count
5. Update `LicenseResolverMetadataTest` — SPDX_ID_MAP assertion, LICENSE_ORDER position if last
6. Add SPDX ID and name-based matching tests in `LicenseResolverConvertLicenseTest`
7. Update README approved licenses table

## Build & Test

```shell
./gradlew test        # Run all tests
./gradlew build       # Full build
```
