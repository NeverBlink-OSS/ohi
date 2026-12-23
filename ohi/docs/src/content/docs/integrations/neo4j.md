---
title: Use ohi with Neo4j (RDFLib)
description: Download standard OWL ontologies such as FOAF and W3C Organization with ohi and load them into Neo4j with rdflib-neo4j.
head:
  - tag: title
    content: 'Load OWL ontologies into Neo4j with ohi and rdflib-neo4j | ohi.dev'
sidebar:
  label: Neo4j (RDFLib)
---

Use ohi to load standard ontologies into [Neo4j](https://neo4j.com/) with [rdflib-neo4j](https://neo4j.com/labs/rdflib-neo4j/). Neo4j lets you pick any labels you like, so the same thing often gets different labels in different projects. An ontology gives you a fixed set of terms instead.

ohi finds these ontologies, downloads them with their dependencies and pins their versions in a lock file. Everyone on your team then loads the same files, so everyone's graph uses the same terms. This guide uses [W3C Organization](https://ohi.dev/o/w3c/org@2014) and [FOAF](https://ohi.dev/o/foaf/foaf@2014-01-14).

To use other ontologies, search on [ohi.dev](/docs/guides/search/) or use `ohi search`.

## How ohi and Neo4j work together

1. ohi downloads the ontologies as `.owl.ttl` files. It writes down which ones you chose in `ohi.yaml`, and the exact files in `ohi.lock.json`.
2. Your script loads those files and your data into Neo4j with rdflib-neo4j.
3. In Neo4j, the ontology's classes and your data are nodes in the same graph, so your queries can use both.

## Before you begin

- Python 3.10 or later.
- [ohi installed](/docs/getting-started/install/).
- [rdflib-neo4j installed](https://github.com/neo4j-labs/rdflib-neo4j).
- A Neo4j 5 or later database, on your computer or on [AuraDB](https://neo4j.com/cloud/platform/aura-graph-database/).

## Download the ontologies with ohi

1. Create a project that saves ontologies as `.owl.ttl` files in an `ontologies` folder:

   ```sh
   ohi init neo4j-ontologies --default_format owl-turtle --to ontologies
   cd neo4j-ontologies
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

4. Commit `ohi.yaml` and `ohi.lock.json` to git. Your teammates can then run `ohi sync` to get the exact same files, so everyone's graph uses the same ontology terms. Learn more in [Manage ontology projects](/docs/guides/projects/).

## Load the ontologies and your data into Neo4j

1. Save this script as `load_graph.py` in the project folder, and fill in your connection details. For AuraDB, copy all four values (URI, database, username and password) from the credentials file you downloaded when you created the instance.

   ```python
   from pathlib import Path

   from rdflib import Graph
   from rdflib_neo4j import HANDLE_VOCAB_URI_STRATEGY, Neo4jStore, Neo4jStoreConfig

   config = Neo4jStoreConfig(
       auth_data={
           "uri": "neo4j://localhost:7687",
           "database": "neo4j",
           "user": "neo4j",
           "pwd": "<your password>",
       },
       # Use plain names in Neo4j, such as FormalOrganization and memberOf.
       handle_vocab_uri_strategy=HANDLE_VOCAB_URI_STRATEGY.IGNORE,
   )
   graph = Graph(store=Neo4jStore(config=config))

   # The ontologies ohi downloaded.
   for path in Path("ontologies").glob("**/*.owl.ttl"):
       graph.parse(path, format="turtle")

   # Your data. This sample describes a company, one of its teams and one team member.
   graph.parse(format="turtle", data="""
   @prefix org: <http://www.w3.org/ns/org#> .
   @prefix foaf: <http://xmlns.com/foaf/0.1/> .
   @prefix acme: <https://example.com/acme/> .

   acme:company a org:FormalOrganization ; foaf:name "Acme" ; org:hasUnit acme:engineering .
   acme:engineering a org:OrganizationalUnit ; foaf:name "Engineering" .
   acme:alice a foaf:Person ; foaf:name "Alice" ; org:memberOf acme:engineering .
   """)

   graph.close(True)  # Sends the last batch to Neo4j.
   ```

2. Run it:

   ```sh
   python load_graph.py
   ```

   The output should end with `IMPORTED 1387 TRIPLES`. If it says `IMPORTED 8 TRIPLES`, the script didn't find the ontology files: run it from the project folder.

To try it on your own data, replace the sample Turtle with yours, or call `graph.parse()` with the path to your file.

The script loads every ontology file under `ontologies/`, so ontologies you add later are picked up automatically.

Before running the script again, clear the graph with `MATCH (n:Resource) DETACH DELETE n`.

## Check that Neo4j used your ontologies

Every node has the `Resource` label and a `uri` property. Types become labels, such as `Person`, and links become relationships, such as `memberOf`.

Run these queries in Neo4j Browser, or in the Query tab of the Aura console.

1. See how the W3C Organization classes relate to each other and to FOAF:

   ```cypher
   MATCH p = (class:Class)-[:subClassOf]->(:Class)
   WHERE class.uri STARTS WITH "http://www.w3.org/ns/org#"
   RETURN p
   ```

   You should see `FormalOrganization`, `OrganizationalUnit` and `OrganizationalCollaboration` linked to `Organization`, and `Organization` linked to FOAF's `Agent`. They come from the files ohi downloaded. The circles show each class's label.

   ![Neo4j Browser graph of W3C Organization classes linked by subClassOf to Organization, and to FOAF's Agent and Organization](../../../assets/integrations/rdflib-neo4j-graph-classes.png)

2. Find everyone who belongs to an organization. Your data only says Engineering is an `OrganizationalUnit`. The ontology says that's a kind of `Organization`, so the query uses the ontology to find it:

   ```cypher
   MATCH (class:Class)-[:subClassOf*0..]->(:Resource {uri: "http://www.w3.org/ns/org#Organization"})
   WITH collect(split(class.uri, "#")[1]) AS organizationTypes
   MATCH (person:Person)-[:memberOf]->(team)
   WHERE any(label IN labels(team) WHERE label IN organizationTypes)
   RETURN person.name, team.name, labels(team)
   ```

   You should see Alice and Engineering, with the labels `Resource` and `OrganizationalUnit`. Without the ontology, this query returns nothing.

   ![Neo4j Browser table with Alice, Engineering and the labels Resource and OrganizationalUnit](../../../assets/integrations/rdflib-neo4j-members.png)

## Update the ontologies

1. Find the latest version with `ohi inspect <ontology_id>`, for example `ohi inspect w3c/org`.
2. Change the version in `ohi.yaml` and run `ohi sync`.
3. The new version goes into a new folder, named after its version. Delete the old version's folder, so the script doesn't load both.
4. Delete the old graph and build it again with the new terms: in Neo4j, run `MATCH (n:Resource) DETACH DELETE n`, then run `python load_graph.py` again.

## Clean up

- To delete everything the script loaded, run `MATCH (n:Resource) DETACH DELETE n` in Neo4j, then run `DROP CONSTRAINT n10s_unique_uri`.
- To remove the ontologies, delete the `ontologies` folder. `ohi sync` brings them back.

## Get help

NeverBlink, the team behind ohi, maintains this guide, not Neo4j. If something does not work, open an [ohi issue](https://github.com/NeverBlink-OSS/ohi/issues) or ask on [Discord](https://discord.gg/DNZXS35cd2). For problems with rdflib-neo4j itself, use the [rdflib-neo4j issue tracker](https://github.com/neo4j-labs/rdflib-neo4j/issues).

:::tip[Found this guide useful?]
[Star ohi on GitHub](https://github.com/NeverBlink-OSS/ohi) so other teams can find it too.
:::

## Resources

- [ohi.dev ontology catalog](https://ohi.dev/)
- [ohi on GitHub](https://github.com/NeverBlink-OSS/ohi)
- [rdflib-neo4j on GitHub](https://github.com/neo4j-labs/rdflib-neo4j)
- [rdflib-neo4j documentation](https://neo4j.com/labs/rdflib-neo4j/)
