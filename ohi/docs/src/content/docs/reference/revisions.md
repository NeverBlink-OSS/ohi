---
title: Revisions
description: What a revision of an ontology version is, why ohi.dev publishes them and how ohi picks one.
---

A revision is a corrected publication of a version that is already on ohi.dev. Files on ohi.dev
never change after they are published, so a fix is published next to the original instead of
replacing it.

A revision keeps the version it corrects and adds `-revision-` and an id, usually the date of the
revision. For example, `w3c/prov-o@2013-revision-2026-12-01` is a revision of
`w3c/prov-o@2013`. A version can have several revisions, each one correcting the one before it.

## Why revisions happen

We publish a revision when the files or details of a version need a fix but the version itself
stays the same. For example:

- The publisher changed a file without publishing a new version.
- We fixed a problem in the files ohi.dev serves, such as broken import links.
- ohi.dev was upgraded and made the files it generates again, such as the LinkML or SHACL
  conversions.

A revision usually records why it was made. On [ohi.dev](https://ohi.dev), a revision has a
revision mark next to its version. Its page names the version it revises and gives the reason, if
there is one.

## Which revision ohi picks

| Reference                             | What you get                                          |
| ------------------------------------- | ----------------------------------------------------- |
| `w3c/prov-o@2013`                     | The latest revision of 2013, or 2013 if it has none   |
| `w3c/prov-o@2013-revision-2026-12-01` | Exactly that revision                                 |
| `w3c/prov-o@2013-no-revision`         | 2013 as it was first published, without any revisions |

The original publication and every revision stay available, so an exact reference always gets the
same files.

## Revisions in a project

`ohi.lock.json` keeps the revision it locked for each version, so a new revision doesn't change
your project until you ask for it. To move to the latest revisions, run:

```sh
ohi lock --upgrade
ohi sync
```

See [Projects](/docs/guides/projects/#revisions) for more.
