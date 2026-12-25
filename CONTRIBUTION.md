# Contributing to Spotube

First off, thanks for taking the time to contribute! ❤️

All types of contributions are encouraged and valued. See the [Table of Contents](#table-of-contents) for different ways to help and details about how this project handles them. Please make sure to read the relevant section before making your contribution. It will make it a lot easier for us maintainers and smooth out the experience for all involved. The community looks forward to your contributions. 🎉

> And if you like the project, but just don't have time to contribute, that's fine. There are other easy ways to support the project and show your appreciation, which we would also be very happy about:
>
> - Star the project
> - Tweet about it
> - Refer this project in your project's readme
> - Mention the project at local meetups and tell your friends/colleagues

## Table of Contents

- [Contributing to Spotube](#contributing-to-spotube)
  - [Table of Contents](#table-of-contents)
  - [Code of Conduct](#code-of-conduct)
  - [I Have a Question](#i-have-a-question)
  - [I Want To Contribute](#i-want-to-contribute)
    - [Reporting Bugs](#reporting-bugs)
      - [Before Submitting a Bug Report](#before-submitting-a-bug-report)
      - [How Do I Submit a Good Bug Report?](#how-do-i-submit-a-good-bug-report)
    - [Suggesting Enhancements](#suggesting-enhancements)
      - [Before Submitting an Enhancement](#before-submitting-an-enhancement)
      - [How Do I Submit a Good Enhancement Suggestion?](#how-do-i-submit-a-good-enhancement-suggestion)
    - [Your First Code Contribution](#your-first-code-contribution)
      - [Pull Request Guidelines](#pull-request-guidelines)
    - [Submit Translations](#submit-translations)

## Code of Conduct

This project and everyone participating in it is governed by the
[Spotube Code of Conduct](https://github.com/team-spotube/spotube/blob/master/CODE_OF_CONDUCT.md).
By participating, you are expected to uphold this code. Please report unacceptable behavior
to team.spotube@proton.me.

## I Have a Question

> If you want to ask a question, we assume that you have read the available [Documentation](https://github.com/team-spotube/spotube#readme).

Before you ask a question, it is best to search for existing [Issues](https://github.com/team-spotube/spotube/issues) that might help you. In case you have found a suitable issue and still need clarification, you can write your question in this issue. It is also advisable to search the internet for answers first.

If you then still feel the need to ask a question and need clarification, we recommend the following:

- Open an [Discussion](https://github.com/team-spotube/spotube/discussions/new) with the question label.
- Provide as much context as you can about what you're running into.
- Provide project and platform versions (Kotlin, Gradle, JDK, OS, etc.), depending on what seems relevant.

We will then take care of the issue as soon as possible.

## I Want To Contribute

> ### Legal Notice
>
> When contributing to this project, you must agree that you have authored 100% of the content, that you have the necessary rights to the content and that the content you contribute may be provided under the project license.

### Reporting Bugs

#### Before Submitting a Bug Report

A good bug report shouldn't leave others needing to chase you up for more information. Therefore, we ask you to investigate carefully, collect information and describe the issue in detail in your report. Please complete the following steps in advance to help us fix any potential bug as fast as possible.

- Make sure that you are using the latest version.
- Determine if your bug is really a bug and not an error on your side e.g. using incompatible environment components/versions (Make sure that you have read the [documentation](https://github.com/team-spotube/spotube#readme). If you are looking for support, you might want to check [this section](#i-have-a-question)).
- To see if other users have experienced (and potentially already solved) the same issue you are having, check if there is not already a bug report existing for your bug or error in the [bug tracker](https://github.com/team-spotube/spotube/issues?q=label%3Abug).
- Also make sure to search the internet (including Stack Overflow) to see if users outside of the GitHub community have discussed the issue.
- Collect information about the bug:
- Stack trace (Traceback)
- OS, Platform and Version (Windows, Linux, macOS, x86, ARM)
- Version of the interpreter, compiler, SDK, runtime environment, package manager, depending on what seems relevant.
- Possibly your input and the output
- Can you reliably reproduce the issue? And can you also reproduce it with older versions?

#### How Do I Submit a Good Bug Report?

> You must never report security related issues, vulnerabilities or bugs including sensitive information to the issue tracker, or elsewhere in public. Instead sensitive bugs must be sent by email to

We use GitHub issues to track bugs and errors. If you run into an issue with the project:

- Open an [Issue](https://github.com/team-spotube/spotube/issues/new). (Since we can't be sure at this point whether it is a bug or not, we ask you not to talk about a bug yet and not to label the issue.)
- Explain the behavior you would expect and the actual behavior.
- Please provide as much context as possible and describe the _reproduction steps_ that someone else can follow to recreate the issue on their own. This usually includes your code. For good bug reports you should isolate the problem and create a reduced test case.
- Provide the information you collected in the previous section.

Once it's filed:

- The project team will label the issue accordingly.
- A team member will try to reproduce the issue with your provided steps. If there are no reproduction steps or no obvious way to reproduce the issue, the team will ask you for those steps and mark the issue as `needs-repro`. Bugs with the `needs-repro` tag will not be addressed until they are reproduced.
- If the team is able to reproduce the issue, it will be marked `needs-fix`, as well as possibly other tags (such as `critical`), and the issue will be left to be [implemented by someone](#your-first-code-contribution).

### Suggesting Enhancements

This section guides you through submitting an enhancement suggestion for Spotube, **including completely new features and minor improvements to existing functionality**. Following these guidelines will help maintainers and the community to understand your suggestion and find related suggestions.

<!-- omit in toc -->

#### Before Submitting an Enhancement

- Make sure that you are using the latest version.
- Read the [documentation](https://github.com/team-spotube/spotube#readme) carefully and find out if the functionality is already covered, maybe by an individual configuration.
- Perform a [search](https://github.com/team-spotube/spotube/issues) to see if the enhancement has already been suggested. If it has, add a comment to the existing issue instead of opening a new one.
- Find out whether your idea fits with the scope and aims of the project. It's up to you to make a strong case to convince the project's developers of the merits of this feature. Keep in mind that we want features that will be useful to the majority of our users and not just a small subset

<!-- omit in toc -->

#### How Do I Submit a Good Enhancement Suggestion?

Enhancement suggestions are tracked as [GitHub issues](https://github.com/team-spotube/spotube/issues).

- Use a **clear and descriptive title** for the issue to identify the suggestion.
- Provide a **step-by-step description of the suggested enhancement** in as many details as possible.
- **Describe the current behavior** and **explain which behavior you expected to see instead** and why. At this point you can also tell which alternatives do not work for you.
- You may want to **include screenshots and animated GIFs** which help you demonstrate the steps or point out the part which the suggestion is related to. You can use [this tool](https://www.cockos.com/licecap/) to record GIFs on macOS and Windows, and [this tool](https://github.com/colinkeenan/silentcast) or [this tool](https://github.com/GNOME/byzanz) on Linux. <!-- this should only be included if the project has a GUI -->
- **Explain why this enhancement would be useful** to most Spotube users. You may also want to point out the other projects that solved it better and which could serve as inspiration.

### Your First Code Contribution

Spotube is a Kotlin Multiplatform app built with Compose Multiplatform and Gradle.

Do the following:

- Install **JDK 21** to run Gradle (the Gradle daemon JDK and GraalVM are provisioned automatically by the build).
- Install the **Rust** toolchain (`rustup` + `cargo`). The desktop audio engine in `composeApp/src/commonMain/rust/` is built through [Gobley](https://gobley.dev).
- Install the **Android SDK** only if you want to build or run the Android app.
- Build and publish [ComposeNativeWebview](https://github.com/kdroidFilter/ComposeNativeWebview) to `mavenLocal` if it is not available from Maven Central: clone it at the commit pinned as `COMPOSE_WEBVIEW_COMMIT` in `.github/workflows/spotube-release-binary.yml` and run `./gradlew publishToMavenLocal` inside that repository.
- Install the Linux development and runtime libraries (see the "Building from source" section of [README.md](README.md#building-from-source) for the exact package lists):
  - Debian/Ubuntu: `sudo apt-get install libasound2-dev pkg-config` for building, plus `sudo apt-get install libwebkit2gtk-4.1-0 libgtk-3-0 libasound2 libgl1 libxtst6 libxi6 libxrender1` for running.
  - Fedora: `sudo dnf install alsa-lib-devel pkgconf-pkg-config` for building, plus `sudo dnf install webkit2gtk4.1 gtk3 alsa-lib mesa-libGL libXtst libXi libXrender` for running.
  - Arch/Manjaro: `sudo pacman -S alsa-lib pkgconf` for building, plus `sudo pacman -S webkit2gtk-4.1 gtk3 alsa-lib libglvnd libxtst libxi libxrender` for running.
- Clone the repository (use the Gradle wrapper `./gradlew`, never a system Gradle installation).
- To run the desktop app from the project root:
  ```bash
  ./gradlew :composeApp:run
  ```
- To build an Android debug APK:
  ```bash
  ./gradlew :composeApp:assembleStableDebug
  ```
  > Use `./gradlew :composeApp:assembleNightlyDebug` for the nightly channel.
- To verify your changes before submitting:
  ```bash
  ./gradlew detekt spotlessCheck
  ./gradlew :composeApp:check
  ```
  Run `./gradlew spotlessApply` to auto-format Kotlin files (and `cargo fmt` in `composeApp/` if you edited Rust files). Focused tests are also available, e.g. `./gradlew :composeApp:jvmTest` or `cargo test --lib` in `composeApp/` for the Rust audio engine.

#### Pull Request Guidelines

We welcome all contributions and want reviews to be fast, friendly, and smooth for everyone. Automated checks in `.github/workflows/pr-check.yml` and `.github/workflows/ci.yml` verify the following on every PR:

- **Target `dev`:** All pull requests must target the `dev` branch (not `master`). If you accidentally opened a PR against `master`, click **Edit** next to the PR title and change the base branch to `dev`.
- **Keep PRs focused and reviewable (~2,000 LOC limit):**
  - Aim to keep code changes under **2,000 LOC** (with a +200 LOC grace window up to 2,200 LOC).
  - Huge PRs are difficult to review thoroughly and prone to merge conflicts. If you are building a large feature, split it into smaller, focused PRs — you can stack them from your fork by opening PR #1 against `dev`, branching PR #2 off PR #1 (noting `Depends on #1` in the description), and rebasing PR #2 onto `dev` once #1 merges.
  - **Translations** (`composeApp/src/commonMain/composeResources/values-*/strings.xml`) are excluded from the code LOC count and have a separate **15,000 LOC** limit.
  - **Lockfiles, generated schemas/baselines, and binary assets** are excluded from the LOC count.
- **Verify your work before submitting:**
  - Please build and run Spotube (and/or run the relevant test suite) and fill out the **How was this tested?** section and checklist in the PR template. Screenshots or short recordings are appreciated for UI changes.
  - If you use AI/LLM tools to help write code, you are still responsible for personally reviewing, understanding, and testing every line you submit. Blind or unverified PRs will not be merged.
- **Formatting and linting:**
  - Kotlin code is strictly formatted with Spotless/ktlint (`.editorconfig`) and linted with Detekt (`config/detekt/detekt.yml`) and Android Lint (`:composeApp:lintStableDebug`). Run `./gradlew spotlessApply` to auto-format and `./gradlew detekt spotlessCheck` to verify.
  - Rust code under `composeApp/src/commonMain/rust/` is checked with `rustfmt --edition 2024 --check`, `cargo clippy --all-targets`, and `cargo test --lib`.
- **Do not modify protected/release files in feature or fix PRs:**
  - **Licenses & headers:** Do not edit `LICENSE`, `.github/agpl_header.txt`, `PRIVACY_POLICY.md`, `CODE_OF_CONDUCT.md`, `.github/FUNDING.yml`, or remove existing AGPL/copyright headers from source files.
  - **Versions & changelogs:** Do not bump app/module versions (`version`, `betaNumber`, `buildNumber`, `MARKETING_VERSION`, `CURRENT_PROJECT_VERSION`) or edit `CHANGELOG.md` / `cliff.toml` — these are handled automatically during releases.
  - **Trust lists & project identity:** Do not modify official/verified plugin owner lists (`GitHubPluginRepo.kt`), donation/support URLs (`Support.kt`), bundle/repository metadata, or `DEFAULT_JAM_SERVER_URL`.
  - **CI & packaging:** Changes to `.github/workflows/**` or `packaging/**` require prior coordination with maintainers.
- **Binary file limits:**
  - Do not commit compiled binaries, native libraries, archives, packages, or keystores (`.exe`, `.dll`, `.so`, `.jar`, `.apk`, `.zip`, `.smplug`, `.jks`, `.pem`, etc.).
  - Allowed media/font assets (images, icons, fonts, small test audio) are capped at **500 KB per file**, **2 MB total per PR**, and **10 files per PR**. Please compress images (e.g. WebP/optimized PNG) before committing.
- **Exceptions:** If a legitimate change genuinely needs an exception (e.g. a refactor that cannot be split or a CI fix), explain why in the PR description — maintainers can apply `large-pr-approved`, `protected-files-approved`, `binary-files-approved`, or `target-branch-approved`.


### Submit Translations

Translations are stored as Compose Multiplatform string resources under `composeApp/src/commonMain/composeResources/`, one directory per locale (`values/strings.xml` is the English reference, and locales use `values-<language>/strings.xml`, e.g. `values-de/strings.xml`, `values-pt/strings.xml`, `values-zh-rTW/strings.xml`). Then, you can start translating the app by following these steps:

- Do all the steps in [Your First Code Contribution](#your-first-code-contribution)
- Make sure the application starts in debug mode
- In `composeApp/src/commonMain/composeResources/values-<language>/strings.xml` (create the directory and file if they don't exist) add the missing translations
  > Use `composeApp/src/commonMain/composeResources/values/strings.xml` as the reference for all keys
- Keep the `<string name="...">` keys identical to the English file; only translate the values (and keep placeholders such as `%1$s`/`%d` intact)
- When adding UI code, never hardcode user-facing strings: add the English key to `values/strings.xml` and use it via `stringResource(Res.string.xxx)` inside composables or `getString(Res.string.xxx)` from `org.spotube.spotube.core.i18n` outside composables
- Restart the app and check the translated strings appear correctly for that locale under "Settings" > "Language"
- Now git commit the changes & push
- Finally, submit a PR against the development branch (dev) & we'll review your code
