---
title: Use ohi with AWS Context
description: Download standard OWL ontologies such as GoodRelations and FOAF with ohi and import them into AWS Context.
head:
  - tag: title
    content: 'Use OWL ontologies in AWS Context with ohi | ohi.dev'
sidebar:
  label: AWS Context
---

Use ohi to give [AWS Context](https://aws.amazon.com/data/context/) standard ontologies in OWL format. AWS Context turns your tables and documents into a graph that AI agents query over MCP. On its own, it sees a `customers` table as just a table with columns, not as a list of people. An ontology gives it business terms to describe your tables with.

ohi finds these ontologies, downloads them with their dependencies and pins their versions in a lock file. Everyone on your team then imports the same files, so every Agent Context uses the same terms. This guide uses [GoodRelations](https://ohi.dev/o/goodrelations/gr@2011-10-01) and [FOAF](https://ohi.dev/o/foaf/foaf@2014-01-14).

To use other ontologies, search on [ohi.dev](/docs/guides/search/) or use `ohi search`.

## How ohi and AWS Context work together

1. ohi downloads the ontologies as `.owl.ttl` files. It writes down which ones you chose in `ohi.yaml`, and the exact files in `ohi.lock.json`.
2. You import those files into AWS Context and add them to your Agent Context.
3. AWS Context links your tables and columns to classes in the ontologies, which it calls *grounding*. A `customers` table can then point to FOAF's `Person` class.

## Before you begin

- [ohi installed](/docs/getting-started/install/).
- An AWS account in a [Region where AWS Context is available](https://docs.aws.amazon.com/context/latest/userguide/what-is-regions.html).
- An Agent Context that maps an AWS Glue Data Catalog connection, such as the [sample Agent Context](https://docs.aws.amazon.com/context/latest/userguide/gs-sample-create.html).

## Download the ontologies with ohi

1. Create a project that saves ontologies as `.owl.ttl` files in an `ontologies` folder:

   ```sh
   ohi init aws-context-ontologies --default_format owl-turtle --to ontologies
   cd aws-context-ontologies
   ```

2. Add your ontologies:

   ```sh
   ohi add goodrelations/gr@2011-10-01
   ohi add foaf/foaf@2014-01-14
   ```

   Each one lands in its own folder, such as `ontologies/foaf/foaf/2014-01-14-revision-2026-12-21/`, along with any ontologies it depends on. The folder name ends with the [revision](/docs/reference/revisions/) ohi locked, so yours may have a later date.

3. Check that the files are there:

   ```sh
   find ontologies -name '*.owl.ttl'
   ```

   In PowerShell, run `Get-ChildItem ontologies -Recurse -Filter *.owl.ttl`. You should see two files, `gr.owl.ttl` and `foaf.owl.ttl`.

4. Commit `ohi.yaml` and `ohi.lock.json` to git. Your teammates can then run `ohi sync` to get the exact same files, so everyone's Agent Context uses the same ontology terms. Learn more in [Manage ontology projects](/docs/guides/projects/).

## Import the ontologies into AWS Context

1. Open the [AWS Context console](https://console.aws.amazon.com/context/) in the Region of your Agent Context.

2. Choose **Ontologies**, then **Import ontology**. Name it `goodrelations-2011-10-01`, then under **Definition file**, go to `ontologies/goodrelations/gr` and its version folder, and pick `gr.owl.ttl`. Choose **Import**.

3. Do the same for `foaf.owl.ttl` in `ontologies/foaf/foaf`, and name it `foaf-2014-01-14`.

   You should see both ontologies on the **Ontologies** page.

   ![AWS Context Ontologies page listing foaf-2014-01-14 and goodrelations-2011-10-01, both published](../../../assets/integrations/aws-context-ontologies.png)

4. Choose **Agent context**, open your Agent Context and choose **Actions > Customize context**. On the **Associate ontologies** card, choose **Associate ontologies**, select both ontologies and confirm.

   When the **Ontology association** task on the **Curation** tab finishes, AWS Context starts grounding.

To try it on your own data, use an Agent Context that maps your own Glue Data Catalog connection. Other ontologies must fit the [ontology limits](https://docs.aws.amazon.com/context/latest/userguide/ontology-byo-limits.html): one Turtle file of up to 2 MB, without `owl:imports`.

## Check that AWS Context used your ontologies

AWS Context shows the grounding links as changes for you to review, and rejects them after 14 days.

1. On the **Curation** tab, under **Changes to review**, choose **View all changes**, then the **Pending** tab.

2. Open the change that maps the `customers` table. It links the table to FOAF's `Person` class, and its `email`, `first_name` and `last_name` columns to `mbox`, `firstName` and `lastName`. These terms come from the files ohi downloaded.

   ![AWS Context change mapping the customers table to FOAF Person and its email, first_name and last_name columns to FOAF mbox, firstName and lastName](../../../assets/integrations/aws-context-grounding.png)

3. Choose **Approve** to add the links, or **Reject** to drop them. To keep only some, choose **Edit change** first.

4. Open the **Entities** tab, search for `customers` and open the table. Under **Relationships**, you should see a `MAPPED_TO` link to `Person`. Without the ontologies, the table only links to its columns.

   ![Relationships of the customers table in AWS Context, with a MAPPED_TO link to Person next to its columns](../../../assets/integrations/aws-context-customers.png)

5. Choose **Chat with context** and ask a question, such as the one from the AWS sample:

   > Which customer has placed the most orders?

   Agents that connect over the [AWS Context MCP server](https://docs.aws.amazon.com/context/latest/userguide/gs-tutorial-mcp.html) get the same context.

If no change shows up, check that the **Ontology association** task finished, and that **Entity resolution** is on in your Agent Context. If grounding still finds nothing, try ontologies closer to your data.

## Update the ontologies

1. Find the latest version with `ohi inspect <ontology_id>`, for example `ohi inspect foaf/foaf`.
2. Change the version in `ohi.yaml` and run `ohi sync`.
3. The new version goes into a new folder, named after its version. Delete the old version's folder.
4. AWS Context can't change an imported ontology, so import the new file as a new ontology and associate it with your Agent Context.
5. Review the new grounding changes on the **Curation** tab.

## Clean up

- To remove the sample, delete `agent-context-sample` on the **Agent context** page. Check that the Glue database, S3 bucket and Bedrock knowledge base it created are gone too.
- To remove the ontologies from AWS Context, delete them on the **Ontologies** page.
- To remove the downloaded files, delete the `ontologies` folder. `ohi sync` brings them back.

## Get help

NeverBlink, the team behind ohi, maintains this guide, not AWS. If something does not work, open an [ohi issue](https://github.com/NeverBlink-OSS/ohi/issues) or ask on [Discord](https://discord.gg/DNZXS35cd2). For problems with AWS Context itself, ask on [AWS re:Post](https://repost.aws/).

:::tip[Found this guide useful?]
[Star ohi on GitHub](https://github.com/NeverBlink-OSS/ohi) so other teams can find it too.
:::

## Resources

- [ohi.dev ontology catalog](https://ohi.dev/)
- [ohi on GitHub](https://github.com/NeverBlink-OSS/ohi)
- [AWS Context](https://aws.amazon.com/data/context/)
- [AWS Context user guide](https://docs.aws.amazon.com/context/latest/userguide/what-is-service.html)
