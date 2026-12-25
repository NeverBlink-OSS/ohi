# Contributing to ohi

Issues and pull requests are welcome. If you plan something big, open an issue or ask on Discord first.
To report a problem with ohi.dev or its docs, or to suggest a new feature, use the
[issue templates](https://github.com/NeverBlink-OSS/ohi/issues/new/choose).

Questions and ideas: **[Discord](https://discord.gg/HGksVAJ6ss)**. The project follows our [Code of Conduct](CODE_OF_CONDUCT.md).

## Contributor License Agreement

Before we can merge your pull request, you need to sign our [Contributor License Agreement](CLA.md) (CLA)

You only sign once, and it covers all your later pull requests to this repository:

1. Open a pull request. The [CLA assistant](https://cla-assistant.io/) bot comments on it with a link.
2. Follow the link, sign in with GitHub, read the CLA and accept it.
3. The bot records your GitHub username and the time of signing, and the `license/cla` check on the pull request turns green. If it doesn't, use the "recheck" link in the bot's comment.

You can also sign before opening a pull request, at [cla-assistant.io/NeverBlink-OSS/ohi](https://cla-assistant.io/NeverBlink-OSS/ohi).

Every author of a commit in the pull request must sign, so make sure your commits are linked to your GitHub account (the commit email is one of your account's emails).

**Contributing for a company.** If you made the contribution as part of your job, your employer may own the copyright. In that case, your employer should sign the [CLA](CLA.md) and email it to [contact@neverblink.eu](mailto:contact@neverblink.eu) with the GitHub usernames of the people who will contribute. We'll then add them to the list of people who don't need to sign themselves.

## Setup

The build tool is [mill](https://mill-build.org/). The repository includes the `./mill` script, which downloads mill on first use.

| You need        | For                                                        |
|-----------------|------------------------------------------------------------|
| JDK 17 or newer | Everything                                                 |
| Node 24 and npm | The docs sites, playground and npm package.                |
| Python 3        | Tests of the Python bindings                               |
| Rust and cargo  | Tests of the Rust bindings                                 |
| Go 1.24+        | Tests of the generated Go and of the Go bindings           |
| pkg-config      | Tests of the Go bindings with cgo                          |

In IntelliJ, [import the project as BSP](https://mill-build.org/mill/cli/installation-ide.html#_intellij).

## Development commands

| Task                         | Command                                      |
|------------------------------|----------------------------------------------|
| Compile everything           | `./mill __.compile`                          |
| Test one module              | `./mill generator.jvm.test`                  |
| Test everything              | `./mill __.testForked`                       |
| Lint (scalafix, scalafmt and yamllint) | `./mill lint`                      |
| Lint only the YAML files     | `./mill yamllint` |
| Run the deprecated `linkml-scala` CLI | `./mill cli.jvm.run --help`         |
| Run the `ohi` CLI            | `./mill cli.ohi.jvm.run --help`              |
| Build a runnable jar         | `./mill cli.jvm.assembly`, `./mill cli.ohi.jvm.assembly` |
| Publish to the local Ivy repository | `./mill __.publishLocal`              |

### Paths to build outputs

Don't write paths into `out/` in code, tests or scripts, like `out/generator/js/fullLinkJS.dest/main.js`. Where mill puts a task's output is up to mill, and the path says nothing about which task has to run first, so it breaks quietly when a task is renamed or hasn't run yet. Instead, have a mill task return the path, and pass it on:

- To tests, in an environment variable set in the test module's `forkEnv`. For example, `metamodel.conformanceSuite` gives the generator's `ConformanceSpec` the conformance suite in `LINKML_CONFORMANCE_SUITE`. When the variable, or anything else a test needs from outside the build, is missing, stop the test with `TestEnvironment.missing` from the `tests` module. It cancels the test on your machine and fails it in CI, where everything should be set up.
- To npm scripts, in an environment variable or an argument of the `os.call` that runs them. For example, `ui.scalaBundle` gives `ui/build.mjs` the Scala.js bundle in `LINKML_SCALA_BUNDLE`, and `generator.js.verifyPackage` gives `verify-package.mjs` the npm package as an argument.
- To a shell or CI step, from `./mill --no-server showPath <task> [arguments]`, which runs a task that returns a file or folder and prints just its path, like `crate=$(./mill --no-server showPath rust.crate 0.13.2 SHA256SUMS)`. The output of the task goes to stderr. For other values, use `./mill show <task>`, which prints JSON.

Work out the path from the result of the task that makes the file, like `ui.scalaBundle` does from the report of `fullLinkJS`, rather than from its `.dest` folder. Depending on the task also makes mill build the file first.

New code should do this. If it can't, state the reason in a comment next to the path.

### Paths to source folders

In a build file, refer to the module's own folder as `moduleDir`, not as `mill.api.BuildCtx.workspaceRoot / "ui"`, and to another module's folder through that module, like `build.website.moduleDir`. The paths then stay right when a module moves or is renamed. For a Scala module built for several platforms, `moduleDir` is the folder that holds them, like `generator/` for `generator.jvm` and `generator.js`, and for their tests it is the `test/` folder in it, like `generator/test/`.

Files and folders at the root of the repository come from the root module in `build.mill`: the license as `build.license`, and other folders that aren't part of any module through `build.moduleDir`, like `build.moduleDir / "model"`. Paths given to a command are relative to `build.moduleDir` too. Don't use `mill.api.BuildCtx.workspaceRoot`. Code in `mill-build/src` can't refer to `build`, so a trait there takes such paths from the modules that use it, like `LinkMlModelModule.modelSchema`.

### Scripts

Avoid using shell scripts unless absolutely necessary. Every `./mill` call in a script also starts mill again, and paths between steps have to be passed by hand. Instead, in this order:

- **A mill task or command** in the module the work belongs to, like `cli.contract.check` or `nativelib.native.checkArchive`. It gets its inputs from other tasks, runs on every OS, and can be cached. Put longer code in an object in `mill-build/src`, like `NativeLibArchive`, and keep the build file short.
- **A single-file Scala script**, for something that isn't part of the build, run with `./mill path/to/Script.scala <arguments>`. Mill compiles it and gives it the libraries listed in its header, like `//| mvnDeps: [com.lihaoyi::os-lib:0.11.10]`.
- **Python**, when a Python library does the work. See [Python environments](#python-environments).

The same goes for CI: a step should call a mill command, not hold the logic itself. If a `run:` step needs more than a line or two, the logic probably belongs in mill.

Shell is the right choice only where the shell is the point: the installers that users run with `curl … | sh` and their tests (`cli/install.sh`, `cli/test-install.sh`), the scripts that the screenshot tapes run in tmux panes, and launchers like `./mill-native`. If a mill task runs one, it gives the script its paths in environment variables, like `benchmark.cliBench` does for `benchmark/src/cli_bench.sh`.

### Python environments

Python scripts and the tests that run Python use virtualenvs that mill makes, not a `.venv` you make yourself or the `python` on your PATH. Mill downloads [uv](https://docs.astral.sh/uv/), and uv downloads the Python version the module asks for. For new Python code:

- Add a `PythonModule` with its packages in `pythonDeps`, or in a `requirements.txt` given in `pythonRequirementFiles`, like `benchmark.python`.
- Run a script from a command, with `runner().run(...)`, like `cli.contract.check`.
- Run Python tests with a `test` module that extends `PythonTests` and `TestModule.Unittest`, like `cli.contract.test`.
- Pass the interpreter to Scala tests from `pythonExe()` in `forkEnv`, like `generator.jvm.test.python` does in `LINKML_TEST_PYTHON`.

The Python bindings in `python/` are the exception: `nativelib.native.pythonTest` runs them with the Python specified by `PYTHON`, so that CI can test them on the oldest and the newest Python.

## Docs and sites

| Site        | Sources                 | Serve locally           | Address                       |
|-------------|-------------------------|-------------------------|-------------------------------|
| [LinkML docs](https://linkml.ohi.dev/docs) | [`website/`](website/)  | `./mill website.serve`  | <http://localhost:4321/docs/> |
| [ohi docs](https://ohi.dev/docs)    | [`ohi/docs/`](ohi/docs/) | `./mill ohi.docs.serve` | <http://localhost:4321/docs/> |
| [LinkML site](https://linkml.ohi.dev) | [`ui/`](ui/), [`pages/`](pages/) | `./mill ui.serve` | <http://localhost:8000/>      |

The docs servers will reload on every change to the source files.

`ui.serve` serves the whole linkml.ohi.dev site as it is deployed: the landing page at `/`, the playground at `/playground/` and the docs at `/docs/`. It builds the docs once, so use `website.serve` to work on them.

The docs pages are Markdown files:

- LinkML docs: `website/src/content/docs/`. Add a new page to the sidebar in `website/astro.config.mjs` and to the list in `index.md`. Some pages are copied into the agent skills, so after editing a page, run `./mill agents.generate` (see [Generated files](#generated-files)).
- ohi docs: `ohi/docs/src/content/docs/`. Add a new page to the sidebar in `ohi/docs/astro.config.mjs`.

CI runs `./mill website.build`, `./mill ohi.docs.build` and `./mill ui.check`, then the playground's browser tests. The docs builds fail on broken links between pages and to headings. To run the browser tests yourself, run `./mill ui.check` (or `./mill ui.bundle`) first, then `npx playwright install chromium` once in `ui/` and `./mill ui.npm test:browser`. `website.preview` and `ohi.docs.preview` build a site and serve the result, with search.

The terminal GIFs of the LinkML docs are rendered from the VHS tapes in `website/screenshots/`. `./mill website.screenshots` renders the `ohi` ones, and `./mill website.raceGif` the race of linkml-scala and Python LinkML. Both need [vhs](https://github.com/charmbracelet/vhs), ttyd and ffmpeg on the PATH, and the race also needs tmux.

The `ui`, `website` and `ohi.docs` modules are npm projects, built with the `NpmModule` trait from `mill-build/`. Their commands install the npm dependencies on the first run, and again whenever `package-lock.json` changes. `./mill <module>.npm <script>` runs any other npm script of one of them, with the environment variables that the module's `npmEnv` gives it, like `./mill ui.npm typecheck`. Give a new npm project the same trait. In a command, run all of a module's scripts with one call, like `runNpm("build", "preview")()`, and put any work they need first in the module's `beforeNpm`. Mill runs the tasks a command uses before the command's own code, and maybe at the same time, so two calls, or a call after a plain method, won't run in the order they're written.

## Generated files

Some source files are generated and committed. CI regenerates them and fails if the result differs from what is committed. After you change a schema, a generator or the metamodel version, regenerate and commit the result.

`./mill regenerate` updates everything except the last two rows:

| Files                                                  | Source                             |
|--------------------------------------------------------|------------------------------------|
| `metamodel`                                            | `linkml:meta`                      |
| `validation`, `generator/npm/validation-report.d.ts`   | `model/issue-types.yaml`           |
| `schemaview.buildinfo`, `generator/npm/build-info.d.ts` | `model/build-info.yaml`           |
| `generator.options`, `cli.options`                     | `model/converter/all_converters.yaml` |
| `generator/npm/generator-options.d.ts`, `generator/npm/importer-options.d.ts` | `model/converter/all_generators.yaml`, `model/converter/all_importers.yaml` |
| `tests.conformance`                                    | the conformance suite's model.yaml |
| `ohi.model.*`, `cli.ohi.*`, `ohi/python/src/ohi/generated*.py`, `ohi/typescript/src/generated*.ts`, the generated classes in `ohi/java/src/` | `model/ohi/`, `model/ohi/v2/`, `model/ohi/cli/` |
| Agent skill references in `.agents/skills/linkml/`     | the metamodel, four LinkML docs pages and `tests/resources/models/`, see [.agents/README.md](.agents/README.md#maintenance) |
| `rust/tests/snippets.rs`, `go/snippets_test.go`, `nativelib/snippets.c`, the tests of the examples on the generator pages | `model/converter/all_converters.yaml` |
| `ui/src/linkml.d.ts`                                   | `LinkMlJsApi.scala`, with `./mill ui.types` |
| `python/ohi_linkml/_generated.py`, `rust/src/generated.rs`, `rust/src/options.rs`, `go/{options,generated,symbols}.go`, `LinkMlCGenerators.scala` | `model/converter/all_converters.yaml`, with `./mill-native nativelib.bindings` |

The model classes are committed because generating them needs the CLI, which depends on them. So `regenerate` only works when the committed classes compile. If they don't, revert them with `git checkout -- <module>/src` and regenerate again.

The metamodel and the conformance suite come from a copy of [NeverBlink-OSS/linkml-model](https://github.com/NeverBlink-OSS/linkml-model) kept by the `metamodel.definitionsRepo` task. Mill does not update it on its own. To regenerate from the latest version, as CI does, run `./mill clean metamodel.definitionsRepo` first.

To regenerate one model, run these as separate commands:

```shell
./mill validation.regenerate
./mill validation.jvm.fix
./mill validation.jvm.reformat
```

If you join them with `+`, mill can format the files before they are written.

The "Generated sources" job only checks your PR against main as it was when the job ran. Each time something is merged into main, [`generated-overlap.yml`](.github/workflows/generated-overlap.yml) looks for open PRs that changed some of the same generated files. Git merges such a PR without a conflict, but its generated files can still be out of date afterwards. The workflow gives the PR a failing "Generated sources overlap" status, with the files listed in the run's summary. To clear it, rebase on main, run `./mill regenerate` and push.

### Hiding generated files in pull requests

Generated files are marked `linguist-generated` in [`.gitattributes`](.gitattributes), so GitHub collapses them in pull request diffs and leaves them out of the language stats. A file counts as generated when one of its first 15 lines is a comment saying "do not edit" (any case). The generated JSON files of the docs site are listed by name in `mill-build/src/LinguistGenerated.scala`, as JSON has no comments.

`./mill checkLinguistGenerated` fails when a generated file is not marked, or when a hand-written file is, and CI runs it in the "Generated sources" job. It also checks new files you haven't added to git yet. Some folders mix the two, like `ohi/java/src/`, so a new hand-written file there may need a `linguist-generated=false` line.

### Adding a model

1. Create a `package.mill` for the module, next to the module that uses the classes (like `generator/stats/package.mill`).
2. Make the module extend `LinkMlModelModule` (in `mill-build/src`), set `modelGeneratorCli` to `build.cli.jvm.runner`, and set `modelSchema` and `modelPackage`. To also run other generators, like `typescript`, set `otherModelOutputs`.
3. Add the `jvm` module, and `js` and `native` if the classes are needed there, with a dependency on `build.runtime` (or `build.yaml`, if hand-written codecs live next to the classes).
4. Add the new module to the `moduleDeps` of the modules that use it.
5. Run `./mill regenerate` and commit the generated classes.
6. Mark the generated classes in `.gitattributes` (see [Hiding generated files in pull requests](#hiding-generated-files-in-pull-requests)).

`./mill regenerate` and the CI check find the new module on their own.

## Other targets

### Scala Native

The library is published for the JVM, Scala.js and Scala Native. The shared library, and with it the [Python](https://linkml.ohi.dev/docs/python-bindings/), [Rust](https://linkml.ohi.dev/docs/rust-bindings/) and [Go](https://linkml.ohi.dev/docs/go-bindings/) bindings, are built with Scala Native.

The Scala Native modules are hidden from `./mill`, because the toolchain is slow to load. Run them with `./mill-native` (`mill-native.bat` on Windows), which:

- sets `LINKML_NATIVE=1`, which shows the modules
- runs without the Mill daemon, which keeps the environment it was started with and so wouldn't see the variable
- runs on one thread by default, because Scala Native modules have to compile one at a time.

```shell
./mill-native -j 0 __.native.__.testForked  # all Scala Native tests, in parallel
./mill-native schemaview.native.compile     # one module
./mill-native nativelib.native.pythonTest   # the shared library and the Python bindings
./mill-native nativelib.native.rustTest     # the Rust bindings
./mill-native nativelib.native.goTest       # the Go bindings
./mill-native nativelib.native.goCgoTest    # the Go bindings, linked with cgo
```

Use it in CI too, rather than setting `LINKML_NATIVE` yourself.

### Native CLI executables

The CLI executables are GraalVM native images. Mill downloads GraalVM.

```shell
./mill show cli.jvm.nativeImage                               # prints the path of linkml-scala (deprecated)
./mill show cli.ohi.jvm.nativeImage                           # prints the path of ohi
./mill cli.jvm.checkNativeImage + cli.ohi.jvm.checkNativeImage  # builds both and checks that they work, as CI does
```

### ohi SDKs

The Java, Scala, Python, TypeScript and Rust SDKs live in [`ohi/`](ohi/). To test them, run from the repository root:

```shell
./mill --no-server regenerate
npm --prefix ohi/typescript ci
./mill --no-server 'ohi.{model,catalog}.jvm.test.testForked'
./mill --no-server ohi.java.test
./mill --no-server ohi.python.check        # tests the built package on Python 3.10, and twine-checks it
./mill --no-server ohi.typescript.check    # Node and browser tests (needs Chrome), then the packed package
./mill --no-server ohi.rust.check          # cargo fmt, clippy and test, with each set of HTTP features
./mill --no-server ohi.rust.crate          # cargo package
```

`ohi.python.dist`, `ohi.typescript.pack` and `ohi.rust.crate` build the packages that the release and snapshot workflows publish, at the version of the commit: the release, a snapshot version, or 0.0.0 without tags. Print their paths with `./mill show`.

### ohi contract

The schemas in [`model/ohi/v2/`](model/ohi/v2/) define what the hub serves. Every client from 0.18.7 on has to keep reading it, so only add to them:

- Add a field only as optional.
- Never remove, rename or retype a field, or change whether it is required.
- Add an enum value only where clients skip values they do not know, see `SKIPPED` in [`cli/contract/check.py`](cli/contract/check.py).

A breaking change needs a version 3 next to version 2.

```shell
./mill cli.contract.check      # the schemas against 0.18.7 and the latest release, run on pull requests
./mill cli.production.check    # api.ohi.dev against the 0.18.7 clients and the schemas, run nightly
```

### npm package

```shell
./mill generator.js.npmPackage    # assemble the package
./mill generator.js.verifyPackage # run the README examples and compile the types
```

## Benchmarks

The JMH benchmarks are in [`benchmark/`](benchmark/).

```shell
./mill benchmark.runJmh                  # all benchmarks
./mill benchmark.runJmh ".*NTriples.*"   # those matching a regex
./mill benchmark.listJmhBenchmarks
```

## Releasing

Create a release in the GitHub UI with a new tag like `v0.2.3`, and press "Generate release notes". The tag starts [`release.yml`](.github/workflows/release.yml), which builds and publishes everything. A tag with a `-` in it, like `v0.3.0-rc1`, makes a pre-release and publishes the npm package under the `next` tag.

The Go bindings are published to a repository of their own, because Go downloads modules from Git and the module includes the compiled libraries. The job is off until these are set in this repository:

- the variable `GO_MODULES_REPO`: `NeverBlink-OSS/ohi-go`, which must exist and have a first commit
- the secret `GO_MODULES_DEPLOY_KEY`: the private key of a deploy key that can write to that repository

From version 2 on, Go needs the major version at the end of the module path, so change the path in `go/go.mod` to end in `/linkml/v2` first.

[Snapshot versions](https://central.sonatype.com/repository/maven-snapshots/eu/neverblink/linkml/generator_3/maven-metadata.xml) are published to Maven Central's snapshot repository.
