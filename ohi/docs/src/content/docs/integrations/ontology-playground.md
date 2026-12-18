---
title: Use ohi with Ontology Playground
description: Download standard OWL ontologies with ohi and explore them as graphs in Ontology Playground.
head:
  - tag: title
    content: 'Explore OWL ontologies in Ontology Playground with ohi | ohi.dev'
sidebar:
  label: Ontology Playground
---

Use ohi to open standard ontologies in [Ontology Playground](https://github.com/microsoft/Ontology-Playground). Ontology Playground is a free web app from Microsoft for learning about ontologies and [Microsoft Fabric IQ](https://learn.microsoft.com/en-us/fabric/iq/ontology/overview). Its catalogue has only a few standard ontologies, so to open another one, or a specific version, you need to upload the ontology yourself.

ohi finds these ontologies, downloads them with their dependencies and pins their versions in a lock file. Everyone on your team then opens the same version of each ontology. This guide uses [PROV-O](https://ohi.dev/o/w3c/prov-o@2013) and [OWL-Time](https://ohi.dev/o/w3c/time@2016).

To use other ontologies, search on [ohi.dev](/docs/guides/search/) or use `ohi search`.

## How ohi and Ontology Playground work together

1. ohi downloads the ontologies as `.owl` files in RDF/XML, the only format Ontology Playground reads. It writes down which ones you chose in `ohi.yaml`, and the exact files in `ohi.lock.json`.
2. You import one of the files into Ontology Playground. It runs in your browser, so the file stays on your computer.
3. Ontology Playground draws the ontology as a graph you can search and click through.

## Before you begin

- [ohi installed](/docs/getting-started/install/).
- [Ontology Playground](https://microsoft.github.io/Ontology-Playground/) in your browser, or [running on your computer](https://github.com/microsoft/Ontology-Playground#getting-started).

## Download the ontologies with ohi

1. Create a project that saves ontologies as RDF/XML `.owl` files in an `ontologies` folder:

   ```sh
   ohi init playground-ontologies --default_format owl-rdfxml --to ontologies
   cd playground-ontologies
   ```

2. Add your ontologies:

   ```sh
   ohi add w3c/prov-o@2013
   ohi add w3c/time@2016
   ```

   Each one lands in its own folder, such as `ontologies/w3c/prov-o/2013-revision-2026-12-10/`, along with any ontologies it depends on. The folder name ends with the [revision](/docs/reference/revisions/) ohi locked, so yours may have a later date.

3. Check that the files are there:

   ```sh
   find ontologies -name '*.owl'
   ```

   In PowerShell, run `Get-ChildItem ontologies -Recurse -Filter *.owl`. You should see two files, `prov-o.owl` and `time.owl`.

4. Commit `ohi.yaml` and `ohi.lock.json` to git. Your teammates can then run `ohi sync` to get the exact same files, so everyone opens the same version of each ontology. Learn more in [Manage ontology projects](/docs/guides/projects/).

## Open the ontologies in Ontology Playground

1. Open [Ontology Playground](https://microsoft.github.io/Ontology-Playground/) and click **Import / Export** in the toolbar.

2. Drag `prov-o.owl` from its folder onto **Import Ontology**.

   ![Ontology Playground Import/Export dialog](../../../assets/integrations/ontology-playground-import.png)

3. Import `time.owl` the same way. It replaces PROV-O, and you should see `20` entities, `42` relationships and `25` properties under **Ontology Insights**.

## Check that Ontology Playground used your ontologies

1. Import `prov-o.owl` again. Under **Search & Filter**, search for `Agent` and click it. The **Entity Type** panel shows its 8 relationships, including `Organization`, `Person` and `SoftwareAgent` as subclasses of `Agent`.

   ![Ontology Playground with PROV-O loaded and Agent selected](../../../assets/integrations/ontology-playground-agent.png)

2. Click **Designer** in the toolbar. At the top, you should see a `Source SHA-256`. It matches the `sha256` of `prov-o.owl` in `ohi.lock.json`.

   ![Ontology Playground Designer](../../../assets/integrations/ontology-playground-designer.png)

   If a file links to classes from another ontology, such as [W3C Organization](https://ohi.dev/o/w3c/org@2014), the **Designer** opens as a blank page.

## Update the ontologies

1. Find the latest version with `ohi inspect <ontology_id>`, for example `ohi inspect w3c/prov-o`.
2. Change the version in `ohi.yaml` and run `ohi sync`.
3. The new version goes into a new folder, named after its version. Import the file from the new folder into Ontology Playground.
4. Delete the old version's folder.

## Clean up

- To go back to the default example, reload the page or click **Import / Export** > **Reset to Default**.
- To remove the ontologies, delete the `ontologies` folder. `ohi sync` brings them back.

## Get help

NeverBlink, the team behind ohi, maintains this guide, not the Ontology Playground team. If something does not work, open an [ohi issue](https://github.com/NeverBlink-OSS/ohi/issues) or ask on [Discord](https://discord.gg/DNZXS35cd2). For problems with Ontology Playground itself, use the [Ontology Playground issue tracker](https://github.com/microsoft/Ontology-Playground/issues).

:::tip[Found this guide useful?]
[Star ohi on GitHub](https://github.com/NeverBlink-OSS/ohi) so other teams can find it too.
:::

## Resources

- [ohi.dev ontology catalog](https://ohi.dev/)
- [ohi on GitHub](https://github.com/NeverBlink-OSS/ohi)
- [Ontology Playground](https://microsoft.github.io/Ontology-Playground/)
- [Ontology Playground on GitHub](https://github.com/microsoft/Ontology-Playground)
