---
title: Use ohi with OntoBricks
description: Download standard OWL ontologies such as FOAF and W3C Organization with ohi and load them into OntoBricks.
head:
  - tag: title
    content: 'Use OWL ontologies in OntoBricks with ohi | ohi.dev'
sidebar:
  label: OntoBricks
---

Use ohi to load standard ontologies into [OntoBricks](https://github.com/databrickslabs/ontobricks). OntoBricks is a Databricks app that turns your Unity Catalog tables into a knowledge graph. It can generate an ontology from your table metadata, but it makes up its own names, so the same thing can end up with different names in different domains. A standard ontology gives you a fixed set of terms instead.

ohi finds these ontologies, downloads them with their dependencies and pins their versions in a lock file. Everyone on your team then imports the same files, so every domain's graph uses the same terms. This guide uses [W3C Organization](https://ohi.dev/o/w3c/org@2014) and [FOAF](https://ohi.dev/o/foaf/foaf@2014-01-14).

To use other ontologies, search on [ohi.dev](/docs/guides/search/) or use `ohi search`.

## How ohi and OntoBricks work together

1. ohi downloads the ontologies as `.owl.ttl` files. It writes down which ones you chose in `ohi.yaml`, and the exact files in `ohi.lock.json`.
2. You copy those files to a Unity Catalog volume with the Databricks CLI.
3. OntoBricks imports them from the volume into your domain's ontology. When you map your tables to the ontology, your graph uses the standard terms.

OntoBricks can also import FIBO, CDISC, IOF and HL7 FHIR by itself, from **Ontology > Import**. It downloads the latest files from the internet each time, so two domains imported a month apart may differ. To pin the version, or to use any other ontology, use ohi.

## Before you begin

- [ohi installed](/docs/getting-started/install/).
- [OntoBricks deployed](https://github.com/databrickslabs/ontobricks/blob/master/docs/deployment.md) in your Databricks workspace, and a domain you can edit.
- [The Databricks CLI installed](https://docs.databricks.com/aws/en/dev-tools/cli/install) and signed in to the same workspace.
- A Unity Catalog volume you can write to, and that OntoBricks can read. This guide uses `main.default.ontologies`.

## Download the ontologies with ohi

1. Create a project that saves ontologies as `.owl.ttl` files in an `ontologies` folder:

   ```sh
   ohi init ontobricks-ontologies --default_format owl-turtle --to ontologies
   cd ontobricks-ontologies
   ```

2. Add your ontologies:

   ```sh
   ohi add w3c/org@2014
   ohi add foaf/foaf@2014-01-14
   ```

   Each one lands in its own folder, such as `ontologies/w3c/org/2014-revision-2026-12-10/`, along with any ontologies it depends on. The folder name ends with the [revision](/docs/reference/revisions/) ohi locked, so yours may have a later date.

3. Check that the files are there:

   ```sh
   find ontologies -name '*.owl.ttl'
   ```

   In PowerShell, run `Get-ChildItem ontologies -Recurse -Filter *.owl.ttl`. You should see two files, `org.owl.ttl` and `foaf.owl.ttl`.

4. Commit `ohi.yaml` and `ohi.lock.json` to git. Your teammates can then run `ohi sync` to get the exact same files, so every domain's graph uses the same ontology terms. Learn more in [Manage ontology projects](/docs/guides/projects/).

## Copy the ontologies to a Unity Catalog volume

1. Copy the `ontologies` folder to your volume. Replace `main/default/ontologies` with your catalog, schema and volume:

   ```sh
   databricks fs cp -r ontologies dbfs:/Volumes/main/default/ontologies/ontologies
   ```

2. Check that the files are there:

   ```sh
   databricks fs ls dbfs:/Volumes/main/default/ontologies/ontologies/w3c/org
   ```

   You should see the same version folder as in your project, such as `2014-revision-2026-12-10`.

## Import the ontologies into OntoBricks

OntoBricks imports one file at a time. Import the first file with **Replace** and every other file with **Append**.

1. Open your domain in OntoBricks and go to **Ontology > Import > OWL**.

2. Import W3C Organization. Choose **Replace** and click **From Unity Catalog**. Select a **SQL Warehouse**, then your **Catalog**, **Schema** and **Volume**. Go to `ontologies/w3c/org` and its version folder, and click **Select**.

   ![OntoBricks Import OWL from Unity Catalog dialog](../../../assets/integrations/ontobricks-uc-dialog.png)

3. Import FOAF. Choose **Append**, click **From Unity Catalog**, go to `ontologies/foaf/foaf` and its version folder, and click **Select**.

   OntoBricks finds 2 conflicts, `organization` and `member`, because both ontologies define them. Leave both on **Skip (keep existing)** to keep the W3C Organization versions, and click **Confirm & Append**.

   ![OntoBricks import status](../../../assets/integrations/ontobricks-append.png)

   You should see `Appended from foaf.owl.ttl: 110 added, 0 skipped, 2 resolved`.

4. Click **Save** at the top right. You should see `Domain saved`.

To add more ontologies later, run `ohi add`, copy the `ontologies` folder to the volume again, and append the new file as in step 3.

## Check that OntoBricks used your ontologies

1. Open **Ontology > Entities**. You should see FOAF's `Agent` with `Group`, `Organization` and `Person` under it, and W3C Organization's `FormalOrganization`, `OrganizationalCollaboration` and `OrganizationalUnit` under `Organization`. The two files form one tree because W3C Organization makes `Organization` a kind of FOAF `Agent`.

   ![OntoBricks entity tree](../../../assets/integrations/ontobricks-entities.png)

2. Click `Organization` and open the **Model** tab. **Inherits from** shows `Agent`, and **Inherited relationships** shows `member of → Organization from Agent`.

   ![OntoBricks details panel for Organization](../../../assets/integrations/ontobricks-org-model.png)

## Update the ontologies

1. Find the latest version with `ohi inspect <ontology_id>`, for example `ohi inspect w3c/org`.
2. Change the version in `ohi.yaml` and run `ohi sync`.
3. The new version goes into a new folder, named after its version. Copy the `ontologies` folder to the volume again.
4. In OntoBricks, import the file from the new folder with **Append**. OntoBricks lists the terms that changed as conflicts.

## Clean up

- To remove the ontologies from the volume, run `databricks fs rm -r dbfs:/Volumes/main/default/ontologies/ontologies`.
- To remove the ontologies from your computer, delete the `ontologies` folder. `ohi sync` brings them back.

## Get help

NeverBlink, the team behind ohi, maintains this guide, not the OntoBricks team. If something does not work, open an [ohi issue](https://github.com/NeverBlink-OSS/ohi/issues) or ask on [Discord](https://discord.gg/DNZXS35cd2). For problems with OntoBricks itself, use the [OntoBricks issue tracker](https://github.com/databrickslabs/ontobricks/issues).

:::tip[Found this guide useful?]
[Star ohi on GitHub](https://github.com/NeverBlink-OSS/ohi) so other teams can find it too.
:::

## Resources

- [ohi.dev ontology catalog](https://ohi.dev/)
- [ohi on GitHub](https://github.com/NeverBlink-OSS/ohi)
- [OntoBricks on GitHub](https://github.com/databrickslabs/ontobricks)
- [OntoBricks user guide](https://github.com/databrickslabs/ontobricks/blob/master/docs/user-guide.md)
