---
title: Use ohi with Protégé
description: Download standard OWL ontologies such as FOAF and W3C Organization with ohi and import them into your own ontology in Protégé.
head:
  - tag: title
    content: 'Reuse OWL ontologies in Protégé with ohi | ohi.dev'
sidebar:
  label: Protégé
---

Use ohi to import standard ontologies into your own ontology in [Protégé](https://protege.stanford.edu/). Protégé is an editor for building OWL ontologies by hand. It's easy to make up your own classes for people, companies and teams, so the same thing often ends up with different names in different ontologies. A standard ontology gives you a fixed set of terms to build on instead.

ohi finds these ontologies, downloads them with their dependencies and pins their versions in a lock file. Everyone on your team then imports the same files, so everyone's ontology builds on the same terms. This guide uses [W3C Organization](https://ohi.dev/o/w3c/org@2014) and [FOAF](https://ohi.dev/o/foaf/foaf@2014-01-14).

To use other ontologies, search on [ohi.dev](/docs/guides/search/) or use `ohi search`.

## How ohi and Protégé work together

1. ohi downloads the ontologies as `.owl.ttl` files. It writes down which ones you chose in `ohi.yaml`, and the exact files in `ohi.lock.json`.
2. Your ontology imports them in Protégé. Protégé writes down where each file is in a catalog file, so it loads them from your `ontologies` folder, not from the web.
3. In Protégé, your classes build on the standard ones, and the reasoner uses both to work out facts your ontology doesn't state.

## Before you begin

- [ohi installed](/docs/getting-started/install/).
- [Protégé Desktop](https://protege.stanford.edu/).

## Download the ontologies with ohi

1. Create a project that saves ontologies as `.owl.ttl` files in an `ontologies` folder:

   ```sh
   ohi init protege-ontologies --default_format owl-turtle --to ontologies
   cd protege-ontologies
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

4. Commit `ohi.yaml` and `ohi.lock.json` to git. Your teammates can then run `ohi sync` to get the exact same files, so everyone's ontology imports the same terms. Learn more in [Manage ontology projects](/docs/guides/projects/).

## Import the ontologies into your ontology in Protégé

1. In Protégé, choose **File > New**. In the **Active ontology** tab, change **Ontology IRI** to `https://example.com/acme`.

2. Choose **File > Save as**, pick **Turtle Syntax**, and save it as `acme.ttl` in the project folder.

3. Import the ontologies ohi downloaded. In the **Active ontology** tab, under **Ontology imports**, click **+** next to **Direct Imports**. Choose **Import an ontology contained in a specific file**, go to `ontologies/w3c/org` and its version folder, and pick `org.owl.ttl`. Do the same for `foaf.owl.ttl` in `ontologies/foaf/foaf`.

   You should see both ontologies listed under **Direct Imports**.

4. Add your own class, built on a standard one. Open the **Entities** tab, then **Classes**. Select `OrganizationalUnit` in the class tree, click **Add subclass** and name it `Team`.

5. Add your data. This sample describes one team and one team member. Open **Individuals** and:

   - Add an individual named `engineering`. Under **Types**, click **+** and enter `Team`.
   - Add an individual named `Alice`. Under **Property assertions**, click **+** next to **Object property assertions**, then enter `member of` and `engineering`.

6. Choose **File > Save**. Protégé saves `acme.ttl`, and next to it a `catalog-v001.xml` file that lists where each imported file is. When you open `acme.ttl` again, Protégé loads the imports from those files.

7. Commit `acme.ttl` and `catalog-v001.xml` to git too. Without the catalog, Protégé downloads the imported ontologies from the web instead, and may get a different version from the one ohi pinned.

To try it on your own ontology, open it in Protégé, import the files the same way as in step 3, and save it.

Protégé only loads the ontologies you imported, so ontologies you add later aren't picked up on their own. To use one, add it with `ohi add`, then import its file the same way as in step 3.

## Check that Protégé used your ontologies

Protégé comes with two tools for this: OntoGraf shows what your files state, and the HermiT reasoner shows what follows from them.

### See your ontology as a graph

OntoGraf is a tab that draws your ontology as a graph. If the imports worked, the graph links your `Team` class and your data to the classes from the files ohi downloaded.

1. Choose **Window > Tabs > OntoGraf**.

2. In the class tree on the left, select `Team`. It shows up in the graph. Double-click `Team`, then `engineering`, to show what they're linked to.

   You should see `Team` as a subclass of `OrganizationalUnit`, a class from the W3C Organization file ohi downloaded. Under `Team` is your `engineering` individual, and `Alice` links to it as a member. Hover over a link to see what kind it is.

   ![OntoGraf graph with Team as a subclass of OrganizationalUnit, engineering as an individual of Team, and Alice linked to engineering](../../../assets/integrations/protege-ontograf.png)

   The **+** on `OrganizationalUnit` means it has more links. Double-click it, then `Organization`, to follow them up to FOAF's `Agent`.

### See what the reasoner works out

The graph shows only what the files state. The reasoner works out facts that follow from them, and Protégé shows these facts with a yellow background.

1. In the **Reasoner** menu, choose **HermiT**, then choose **Reasoner > Start reasoner**.

2. Open the **Entities** tab, then **Individuals**, and select `Alice`. Your data doesn't give Alice a type. It only says Alice is a `member of` `engineering`. Under **Types**, the reasoner shows `Agent` in yellow. Click **?** next to it to see why.

   Protégé shows two explanations. Both start from your data and use rules from W3C Organization:

   - **Explanation 1** uses the domain of `member of`: anyone who is a member of something is an `Agent`.
   - **Explanation 2** uses `has member`, the inverse of `member of`: `engineering` has Alice as a member, and the range of `has member` says every member is an `Agent`.

   Without the imports, Alice has no type at all.

   ![Protégé explanation for Alice being an Agent, based on the domain of member of and the range of has member from W3C Organization](../../../assets/integrations/protege-alice-explanation.png)

## Update the ontologies

1. Find the latest version with `ohi inspect <ontology_id>`, for example `ohi inspect w3c/org`.
2. Change the version in `ohi.yaml` and run `ohi sync`.
3. The new version goes into a new folder, named after its version. In Protégé, in the **Active ontology** tab, remove the old import, import the file from the new folder, and save. Then delete the old version's folder.
4. Choose **Reasoner > Start reasoner** to check your ontology against the new terms.

## Clean up

- To remove the example, delete `acme.ttl` and `catalog-v001.xml`.
- To remove the ontologies, delete the `ontologies` folder. `ohi sync` brings them back.

## Get help

NeverBlink, the team behind ohi, maintains this guide, not the Protégé team. If something does not work, open an [ohi issue](https://github.com/NeverBlink-OSS/ohi/issues) or ask on [Discord](https://discord.gg/DNZXS35cd2). For problems with Protégé itself, use the [Protégé issue tracker](https://github.com/protegeproject/protege/issues).

:::tip[Found this guide useful?]
[Star ohi on GitHub](https://github.com/NeverBlink-OSS/ohi) so other teams can find it too.
:::

## Resources

- [ohi.dev ontology catalog](https://ohi.dev/)
- [ohi on GitHub](https://github.com/NeverBlink-OSS/ohi)
- [Protégé website](https://protege.stanford.edu/)
- [Protégé documentation](https://protegeproject.github.io/protege/)
