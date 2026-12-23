---
title: Errors
description: What ohi's error messages mean and how to fix them, from missing ontologies and lock files to failed downloads.
head:
  - tag: title
    content: 'ohi errors and how to fix them | ohi.dev'
---

Find the message ohi printed, then follow the steps under it. The messages are grouped by what you
were doing:

- [Finding an ontology or format](#ontologies-and-formats)
- [Working in a project](#project-files)
- [Saving files](#downloaded-files)
- [Connecting to ohi.dev](#connection)

## How ohi reports an error

An error starts with `Error:`, followed by the details and what to do next:

```text
Error: ohi.lock.json is missing or out of date.
Path: .
Details: Lock '/home/you/city-catalog/ohi.lock.json' is missing. Update it with 'ohi lock --project /home/you/city-catalog', or run without --locked.

No project files were written.

Update the lock with:
  ohi lock --project /home/you/city-catalog
```

Project commands also say which project files they changed before the error, if any.

A command that fails exits with status `1`, and a command that works exits with `0`. Errors go to
standard error, so they don't mix with a command's normal output. In scripts, add `--json` and read
the [error code](#error-codes-in-json) instead of the message.

## Ontologies and formats

### Invalid ontology reference

```text
Error: Invalid ontology reference 'dcat'. Expected namespace/name[@version].
```

The name is missing its namespace. Find the full name with `ohi search dcat`, then use it:

```sh
ohi get w3c/dcat
```

### Release not found

The ontology or version is not on ohi.dev, or its name is misspelled. Search for the ontology, then
inspect it without a version to see all its versions:

```sh
ohi search dcat
ohi inspect w3c/dcat
```

If it is not there, you can [request it](/docs/guides/requesting-ontologies/).

### Unsupported format

```text
Error: Unsupported format 'turtle'.
```

ohi does not know this format. Names combine the language and the syntax, such as `owl-turtle`. The
message lists all the formats you can use, and so does the
[CLI reference](/docs/reference/cli/#ontology-references-and-formats).

### Format is unavailable for ontology reference

ohi knows the format, but this version of the ontology does not have a file in it. Choose one of
the formats listed in the message, or run `ohi inspect` to see the ontology's files.

ohi does not look for the format in older versions. Another version may have it, so check that
version with `ohi inspect` too.

### Dependency has 0 artifacts in format

ohi downloads dependencies in the same format as the ontology you add. Here, one of the dependencies
does not have a file in that format. Add the ontology in another format:

```sh
ohi add w3c/dcat@3 --format linkml-yaml
```

If you only need the ontology itself, download it without its dependencies with
[`ohi get`](/docs/reference/cli/#get).

### Search accepts one query

```text
Error: Search accepts one query. Received 2 arguments: data, catalog.
```

Put a query of several words in quotes:

```sh
ohi search "data catalog"
```

## Project files

### ohi.lock.json is missing or out of date

You ran `ohi sync --locked` or `ohi lock --check`, and `ohi.lock.json` does not match the
dependencies in `ohi.yaml`. This usually means that someone edited `ohi.yaml` without updating the
lock. `ohi sync --frozen` gives the same error if there is no lock at all.

Update the lock on your computer, then commit it:

```sh
ohi lock
```

If this happens in CI, don't remove `--locked` to get past it. It is there to catch this mistake.

### Project has neither ohi.yaml nor ohi.lock.json

ohi looks for these files in the current directory only, not in the folders above it. Go to your
project's folder, or point to it:

```sh
ohi sync --project ./city-catalog
```

To start a new project instead, follow [First steps](/docs/getting-started/first-steps/).

### Lock has no declaration

The folder has `ohi.lock.json` but no `ohi.yaml`, so ohi can't add an ontology to the project. If
`ohi.yaml` was deleted by mistake, restore it from version control. Otherwise, create a new one from
the lock:

```sh
ohi sync --init
```

### Invalid declaration

ohi can't use your `ohi.yaml`. The end of the `Details` line says why:

| Details | How to fix it |
| --- | --- |
| `Cannot parse ohi.yaml` | The YAML has a mistake, a required field is missing, or a merge conflict is left in the file. |
| `Invalid dependency` | Write the full reference, with a version, such as `w3c/dcat@3`. |
| `asks for the format` | Use one of the formats in the message. If a teammate uses a newer format, update ohi. |
| `Invalid download_dir` | Choose a folder inside the project, such as `.ohi`. |
| `Each ontology and format pair must occur once` | Remove the duplicate entry. |
| `Declaration revision` | Set `format_version` to `1`. |

See [Project files](/docs/reference/project-files/#ohiyaml) for a complete example.

### Cannot read the lock

`ohi.lock.json` is not valid, often because of a merge conflict. Don't fix the conflict by hand.
Resolve any conflicts in `ohi.yaml` first, then restore one side's `ohi.lock.json` and update it.
During a merge, this keeps your branch's lock:

```sh
git checkout --ours ohi.lock.json
ohi lock
```

If you have no working copy of the lock, delete it and run `ohi lock` to make a new one. The new lock
uses the latest [revision](/docs/reference/revisions/) of each version, so some files may change.

### The lock format version is unsupported

The lock was made in a format that your version of ohi can't install. If the project has an
`ohi.yaml`, rebuild the lock:

```sh
ohi lock
```

If that does not help, [update ohi](/docs/getting-started/install/).

## Downloaded files

### File checksum does not match the lock

The file is not the one recorded for your project. The `Details` line tells you which case it is:

- **`Move or remove the local file`**: the file in your download folder was edited. ohi never
  overwrites it. Move it if you want to keep your changes, or delete it, then run `ohi sync`.
- **`Correct the lock or remote file`**: the file ohi just downloaded is different from the one in the
  lock. Files on ohi.dev never change, so check whether something on your network changes downloads.
  If you can't find a cause, [report it](#get-help).

Keep files you edit outside the download folder, so this does not happen again.

### Destination already exists

Something other than a normal file, such as a folder or a link, is in the place where ohi wants to
save the file. Move it, or choose another folder with `ohi get --to`.

### Could not finish writing the downloaded file

Check that you can write to the folder and that the disk is not full. If the message says
`Incomplete file retained`, delete that file, then run the command again.

### The project was updated, but the ontology download failed

`ohi.yaml` and `ohi.lock.json` are saved, but some files are still missing. You don't need to run
`ohi add` again. Fix the cause shown in the message, then download the rest:

```sh
ohi sync
```

## Connection

ohi needs to reach `https://api.ohi.dev`.

### Could not complete the connection

Check that you are online and that a firewall does not block `api.ohi.dev`. If the details mention a
certificate, see the next section.

### Unable to find valid certification path

```text
Error: Could not complete the connection.
Details: (certificate_unknown) PKIX path building failed: [...] unable to find valid certification path to requested target
```

Something between ohi and the internet replaces website certificates with its own. This is often
antivirus software that scans HTTPS traffic, such as Avast, or a company network. Your browser trusts
the replacement because it was added to your system, but the `ohi` program does not read your system's
certificates.

To fix it, add `api.ohi.dev` to the exceptions for HTTPS scanning in your antivirus software. On a
company network, ask your administrator to do it.

Until then, you can download files from [ohi.dev](https://ohi.dev) in your browser. Commands that work
on local files, such as `ohi linkml validate`, are not affected.

### Search timed out

`Download timed out` and `Release inspection timed out` have the same cause: the server took longer
than 30 seconds to answer. Try again. On a slow connection, allow more time, here two minutes:

```sh
ohi sync --timeout-ms 120000
```

`ohi add` and `ohi lock` don't have this option. If `ohi add` updated the project but timed out while
downloading, run `ohi sync` with a longer timeout to finish.

### The service is unavailable

The message can also name the search or download service. The problem is on our side. Wait a few
minutes and run the same command again. If it lasts, tell us on
[Discord](https://discord.gg/HGksVAJ6ss).

### The service received too many requests

Wait a little, then run the same command again. In CI, keep the download folder between runs, so
`ohi sync` only downloads files that are missing.

## ohi: command not found

In PowerShell, the message is `The term 'ohi' is not recognized`. ohi is not installed, or your
terminal does not know where it is. If you just installed it, open a new terminal and try again. If
that does not help, add the install folder to your `PATH`. By default, it is `~/.local/bin`, or
`$HOME\.local\bin` in PowerShell. See [Install ohi](/docs/getting-started/install/).

## Error codes in JSON

With `--json`, ohi writes the error as JSON to standard error. Use `code` to tell errors apart,
because the text in `message` can change between releases:

```json
{
  "code": "TIMEOUT",
  "message": "request timed out",
  "operation": "SEARCH",
  "url": "https://api.ohi.dev/search/collections/packages_latest/documents/search"
}
```

`search`, `inspect`, `domains` and `get` use these codes for problems with the catalog:

| Code | Meaning |
| --- | --- |
| `HTTP_ERROR` | The server refused the request or did not find the page. `status` has the HTTP status, such as `404`. |
| `CONNECTION_ERROR` | ohi could not connect. |
| `TIMEOUT` | The server took too long to answer. |
| `INVALID_RESPONSE` | ohi could not read the server's answer. |
| `INVALID_INPUT` | An option or argument is wrong. |

`init`, `add`, `sync` and `lock` use these codes:

| Code | Meaning |
| --- | --- |
| `LOCK_OUTDATED` | `ohi.lock.json` is missing or does not match `ohi.yaml`. |
| `INVALID_PROJECT` | The folder is not a complete ohi project. |
| `INVALID_DECLARATION` | `ohi.yaml` is missing or not valid. |
| `INVALID_SELECTION` | The ontology, version or format can't be used. |
| `STORAGE_ERROR` | ohi could not read or write a project file. |
| `OPERATION_FAILED` | Something else failed. `catalog_error`, `file_error` or `lock_error` has the cause, with its own `code`. |

Mistakes in the command itself, such as an unknown option, are always reported as text.

## Get help

If your error is not here, or the steps don't help, ask on [Discord](https://discord.gg/HGksVAJ6ss) or
[open an issue](https://github.com/NeverBlink-OSS/ohi/issues/new/choose). Include the command you ran,
the whole error message and the output of `ohi version`.
