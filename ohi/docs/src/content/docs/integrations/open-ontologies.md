---
title: Use ohi with Open Ontologies
description: Download standard OWL ontologies such as FOAF and W3C Organization with ohi and reason over them in Open Ontologies.
head:
  - tag: title
    content: 'Reason over OWL ontologies in Open Ontologies with ohi | ohi.dev'
sidebar:
  label: Open Ontologies
---

Use ohi to load standard ontologies into [Open Ontologies](https://github.com/fabio-rovai/open-ontologies). Open Ontologies checks and reasons over OWL ontologies. It uses whatever terms you give it, so if you make up your own, the same thing can end up with different names in different ontologies. A standard ontology gives you a fixed set of terms instead.

ohi finds these ontologies, downloads them with their dependencies and pins their versions in a lock file. Everyone on your team then loads the same files, so everyone's results are based on the same terms. This guide uses [W3C Organization](https://ohi.dev/o/w3c/org@2014) and [FOAF](https://ohi.dev/o/foaf/foaf@2014-01-14).

To use other ontologies, search on [ohi.dev](/docs/guides/search/) or use `ohi search`.

## How ohi and Open Ontologies work together

1. ohi downloads the ontologies as `.owl.ttl` files. It writes down which ones you chose in `ohi.yaml`, and the exact files in `ohi.lock.json`.
2. A batch file loads those files and your data into Open Ontologies.
3. The reasoner uses both to work out facts your data doesn't state, and writes a certificate that lists every step.

Open Ontologies can also download the ontologies from ohi.dev itself. You name each one by its ohi reference, such as `w3c/org@2014`, and Open Ontologies checks the file's sha256 against ohi.dev before loading it. There's no lock file, so use an ohi project for a team.

## Before you begin

- [ohi installed](/docs/getting-started/install/).
- [Open Ontologies installed](https://github.com/fabio-rovai/open-ontologies#install).

## Download the ontologies with ohi

1. Create a project that saves ontologies as `.owl.ttl` files in an `ontologies` folder:

   ```sh
   ohi init oo-ontologies --default_format owl-turtle --to ontologies
   cd oo-ontologies
   ```

2. Add your ontologies:

   ```sh
   ohi add w3c/org@2014
   ohi add foaf/foaf@2014-01-14
   ```

   Each one lands in its own folder, such as `ontologies/w3c/org/2014-revision-2026-12-21/`, along with any ontologies it depends on. The folder name ends with the [revision](/docs/reference/revisions/) ohi locked, so yours may have a later date.

3. Check that the files are there:

   ```sh
   find ontologies -name '*.owl.ttl'
   ```

   In PowerShell, run `Get-ChildItem ontologies -Recurse -Filter *.owl.ttl`. You should see two files, `org.owl.ttl` and `foaf.owl.ttl`.

4. Commit `ohi.yaml` and `ohi.lock.json` to git. Your teammates can then run `ohi sync` to get the exact same files, so everyone's results are based on the same terms. Learn more in [Manage ontology projects](/docs/guides/projects/).

## Load the ontologies and your data into Open Ontologies

### Load the ontologies from your ohi project

1. Save this sample data as `acme.ttl` in the project folder. It describes a company, one of its teams and one team member:

   ```turtle
   @prefix org: <http://www.w3.org/ns/org#> .
   @prefix foaf: <http://xmlns.com/foaf/0.1/> .
   @prefix acme: <https://example.com/acme/> .

   acme:company a org:FormalOrganization ; foaf:name "Acme" ; org:hasUnit acme:engineering .
   acme:engineering a org:OrganizationalUnit ; foaf:name "Engineering" .
   acme:alice foaf:name "Alice" ; org:memberOf acme:engineering .
   ```

2. Save this batch file as `reason.batch` in the project folder. It loads the ontologies and your data, reasons over them, writes a certificate and lists Alice's types. In the first two lines, use the folder names from your project if they are different:

   ```text
   load ontologies/w3c/org/2014-revision-2026-12-21/org.owl.ttl
   load ontologies/foaf/foaf/2014-01-14-revision-2026-12-21/foaf.owl.ttl
   load acme.ttl
   reason --profile owl-rl --certificate certificate
   query SELECT ?type WHERE { <https://example.com/acme/alice> a ?type }
   ```

3. Run it:

   ```sh
   open-ontologies --human batch reason.batch
   ```

   The output should include `389 triple(s) inferred`:

   ![Terminal output of open-ontologies batch reason.batch: the three loaded files, 389 triples inferred, sample inferences such as Alice being a foaf:Agent, and the query result listing Alice's types](../../../assets/integrations/open-ontologies-output.png)

   If it says `0 triple(s) inferred`, Open Ontologies didn't find the files: run it from the project folder, and check the paths in `reason.batch`.

To try it on your own data, replace `acme.ttl` with your file, or add a `load` line for it.

The batch file loads only the files it lists, so ontologies you add later aren't picked up on their own. To use one, add it with `ohi add`, then add a `load` line for its file.

### Install the ontologies without an ohi project

1. Save this batch file as `marketplace.batch` next to `acme.ttl`. Instead of `load` lines for the ontologies, it has `marketplace install` lines:

   ```text
   marketplace install --id w3c/org@2014
   marketplace install --id foaf/foaf@2014-01-14
   load acme.ttl
   reason --profile owl-rl
   ```

2. Run it:

   ```sh
   open-ontologies --human batch marketplace.batch
   ```

   The output shows which file it downloaded for each ontology, and the reasoner works out the same 389 facts as with `reason.batch`.

`w3c/org@2014` means the latest revision of 2014, so it may download a different file later. To get the same file every time, use the reference the output suggests, such as `w3c/org@2014-no-revision`.

To find other ontologies, run `open-ontologies --human marketplace search --query "organization ontology"`. The reference is in the first column.

With an AI assistant, [connect Open Ontologies as an MCP server](https://github.com/fabio-rovai/open-ontologies#connect-to-claude) and ask it to load your data before installing the ontologies, because loading a file replaces what's loaded. For example:

```text
Load acme.ttl from my project folder. Then install w3c/org@2014 and
foaf/foaf@2014-01-14 from ohi, and reason over them with the owl-rl profile.
```

## Check that Open Ontologies used your ontologies

The query at the end of `reason.batch` shows what the reasoner worked out, and the certificate shows how it got there.

1. At the end of the output, under `type`, the query lists Alice's types.

   Your data only says Alice is a `memberOf` Engineering. The reasoner worked out that Alice is a FOAF `Agent`, because W3C Organization says anything that is a member of something is an `Agent`. Without the ontologies, Alice has no type at all.

2. See why the reasoner worked it out. The run wrote a certificate to the `certificate` folder, with one line in `derivations.tsv` for each fact. Find the line about Alice being an `Agent`:

   ```sh
   grep '^rdfs2.*acme/alice.*foaf/0.1/Agent' certificate/derivations.tsv
   ```

   In PowerShell, run `Select-String '^rdfs2.*acme/alice.*foaf/0.1/Agent' certificate/derivations.tsv`.

   The line starts with the rule, `rdfs2`, and the fact it worked out. Then come the facts it started from: Alice's `memberOf` from your data, and the domain of `memberOf` from the W3C Organization file ohi downloaded. The diagram shows this line, and one more that says Engineering is an `Organization`:

   ![Diagram where Alice is a foaf:Agent by rule rdfs2 and Engineering is an org:Organization by rule rdfs9](../../../assets/integrations/open-ontologies-reasoning.png)

## Update the ontologies

1. Find the latest version with `ohi inspect <ontology_id>`, for example `ohi inspect w3c/org`.
2. Change the version in `ohi.yaml` and run `ohi sync`.
3. The new version goes into a new folder, named after its version. In `reason.batch`, change the `load` line to the file in the new folder. Then delete the old version's folder.
4. Run `open-ontologies --human batch reason.batch` again to reason with the new terms.

## Clean up

- To remove the example, delete `acme.ttl`, `reason.batch`, `marketplace.batch` and the `certificate` folder.
- To remove the ontologies, delete the `ontologies` folder. `ohi sync` brings them back.
- To remove what Open Ontologies stored, delete `~/.open-ontologies`. Skip this if you use Open Ontologies for anything else.

## Get help

NeverBlink, the team behind ohi, maintains this guide, not the Open Ontologies team. If something does not work, open an [ohi issue](https://github.com/NeverBlink-OSS/ohi/issues) or ask on [Discord](https://discord.gg/DNZXS35cd2). For problems with Open Ontologies itself, use the [Open Ontologies issue tracker](https://github.com/fabio-rovai/open-ontologies/issues).

:::tip[Found this guide useful?]
[Star ohi on GitHub](https://github.com/NeverBlink-OSS/ohi) so other teams can find it too.
:::

## Resources

- [ohi.dev ontology catalog](https://ohi.dev/)
- [ohi on GitHub](https://github.com/NeverBlink-OSS/ohi)
- [Open Ontologies on GitHub](https://github.com/fabio-rovai/open-ontologies)
- [Open Ontologies tool reference](https://github.com/fabio-rovai/open-ontologies/blob/main/docs/tool-reference.md)
