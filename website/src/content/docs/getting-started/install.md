---
title: Install ohi LinkML
description: Install the ohi command-line tool to use ohi LinkML from your terminal.
---

Install the ohi command-line tool to validate LinkML schemas and generate code from your terminal.
The LinkML commands live under `ohi linkml`.
For Python, Rust or other library bindings, see [Python bindings](/docs/python-bindings/), [Rust bindings](/docs/rust-bindings/) and the [README](https://github.com/NeverBlink-OSS/ohi/blob/main/README.md#libraries).

## Install

Supports Intel and Apple silicon Macs running macOS 13 or later, Linux on x86_64 or arm64,
and Windows on x86_64.

### Bash / Zsh

Run this in Zsh on macOS, Bash on Linux, or Git Bash, MSYS2, Cygwin or WSL on Windows:

```sh
. <(curl --proto '=https' --tlsv1.2 -sSfL https://ohi.dev/install.sh)
```

The [installer](https://github.com/NeverBlink-OSS/ohi/blob/main/cli/install.sh)
downloads the latest release, verifies its checksum and puts `ohi` in `~/.local/bin`.
Accept its offer to add that directory to your shell profile so `ohi` works in new terminals too.

Run the same command again to update.

### PowerShell

Run this in Windows PowerShell 5.1 or PowerShell 7:

```powershell
irm https://ohi.dev/install.ps1 | iex
```

The [installer](https://github.com/NeverBlink-OSS/ohi/blob/main/cli/install.ps1)
downloads the latest release, verifies its checksum and puts `ohi.exe` in `$HOME\.local\bin`.
Accept its offer to add that directory to your PowerShell profile so `ohi` works in new terminals too.

Run the same command again to update.

### Homebrew

If you use [Homebrew](https://brew.sh/), on macOS or Linux:

```sh
brew install neverblink-oss/tap/ohi
```

Run `brew upgrade ohi` to update.

### mise

If you use the [mise](https://mise.jdx.dev/getting-started.html) tool manager, on any platform:

```sh
mise use 'ubi:NeverBlink-OSS/ohi[matching=ohi,exe=ohi]'
```

## Check the installation

```sh
ohi version
```

You should see the installed version. Try it on a LinkML schema:

```sh
ohi linkml validate your-schema.yaml
```

## Installer settings

Both installers take the same environment variables:

| Variable | Effect |
| --- | --- |
| `LINKML_SCALA_VERSION` | Install this release tag instead of the latest one. |
| `LINKML_SCALA_INSTALL_DIR` | Install into this directory instead of `~/.local/bin`. |
| `LINKML_SCALA_REQUIRE_CHECKSUM=1` | Refuse releases that publish no checksum file. Releases up to and including v0.12.0 have none. |

## Other ways to install

### Manual download

Download the `ohi` binary for your system and architecture from
[the latest release](https://github.com/NeverBlink-OSS/ohi/releases/latest).

On macOS and Linux, rename it, make it executable and run it:

```sh
mv ohi-<os>-<arch> ohi
chmod +x ohi
./ohi version
```

On Windows, rename it and run it:

```powershell
ren ohi-windows-x86_64.exe ohi.exe
.\ohi.exe version
```

### Java

On other systems, download `ohi.jar` from the same release and run it with Java 17 or later:

```sh
java -jar ohi.jar version
```

## Verify a download

Each release publishes a `SHA256SUMS` file and a signed build provenance attestation, so you can
check that a download came from our release workflow. The installers check the checksum for you.
To check a manual download, see [Verifying downloads](/docs/getting-started/verifying-downloads/).
