package eu.neverblink.linkml.cli

import eu.neverblink.linkml.generator.importwarnings.Codec

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.nio.file.Files

class FromSpec extends AnyWordSpec, Matchers {

  private val ontology =
    """version: 0.3.0.dev0
      |name: flights
      |description: A tiny ontology.
      |ontology:
      |  - concept: Airport
      |    type: EntityType
      |    identify_by: [code]
      |    relationships:
      |      - name: code
      |        roles: [{concept: String}]
      |        multiplicity: OneToOne
      |        verbalizes: ['{Airport} is identified by {String}']
      |""".stripMargin

  /** Write [[ontology]] to a temporary file and pass its path to the test. */
  private def withOntology[A](document: String = ontology)(test: String => A): A = {
    val file = Files.createTempFile("linkml-from", ".yaml")
    Files.writeString(file, document)
    try test(file.toString)
    finally Files.deleteIfExists(file)
  }

  "from ossie" should {
    "write the schema to stdout" in {
      withOntology() { path =>
        val (out, err, code) = FromOssie.runTestCommandWithExitCode(List("from", "ossie", path))
        withClue(s"stderr was: $err\nstdout was: $out\n") {
          code shouldBe 0
          out should include("name: flights")
          out should include("Airport:")
          out should include("identifier: true")
          out should include("title: is identified by")
        }
      }
    }

    "write JSON when asked to" in {
      withOntology() { path =>
        val (out, _, code) =
          FromOssie.runTestCommandWithExitCode(List("from", "ossie", "--format", "json", path))
        code shouldBe 0
        out should startWith("{")
        out should include("\"name\": \"flights\"")
      }
    }

    "use the schema id it was given" in {
      withOntology() { path =>
        val (out, _, code) = FromOssie.runTestCommandWithExitCode(
          List("from", "ossie", "--schema-id", "https://example.com/mine", path),
        )
        code shouldBe 0
        out should include("id: https://example.com/mine")
      }
    }

    "replace an existing file at --to" in {
      withOntology() { path =>
        val dest = os.temp(contents = "x" * 10_000, suffix = ".yaml")
        val (_, err, code) = FromOssie.runTestCommandWithExitCode(
          List("from", "ossie", "--to", dest.toString, path),
        )
        withClue(s"stderr was: $err\n")(code shouldBe 0)
        val written = os.read(dest)
        written should include("name: flights")
        written should not include "xxxx"
      }
    }

    "refuse more than one input" in {
      withOntology() { path =>
        val (_, err, code) =
          FromOssie.runTestCommandWithExitCode(List("from", "ossie", path, path))
        code shouldBe 1
        err should include("single input file")
      }
    }

    "say so when there is no input" in {
      val (_, err, code) = FromOssie.runTestCommandWithExitCode(List("from", "ossie"))
      code shouldBe 1
      err should include("Input file is required.")
    }

    "say so when the file is not there" in {
      val (_, err, code) =
        FromOssie.runTestCommandWithExitCode(List("from", "ossie", "/no/such/file.yaml"))
      code shouldBe 1
      err should include("No such file")
    }

    "say so when the format is not one it writes" in {
      withOntology() { path =>
        val (_, err, code) =
          FromOssie.runTestCommandWithExitCode(List("from", "ossie", "--format", "xml", path))
        code shouldBe 1
        err should include("xml")
      }
    }

    "say so when the document is not an ontology" in {
      withOntology("name: [unclosed") { path =>
        val (out, err, code) = FromOssie.runTestCommandWithExitCode(List("from", "ossie", path))
        code shouldBe 1
        out shouldBe empty
        err should startWith(s"Cannot import $path: Not a readable Ossie ontology")
      }
    }

    "say so when the document is YAML, but not an ontology" in {
      withOntology("- not\n- an ontology\n") { path =>
        val (out, err, code) = FromOssie.runTestCommandWithExitCode(List("from", "ossie", path))
        code shouldBe 1
        out shouldBe empty
        err should startWith(s"Cannot import $path: Not a readable Ossie ontology")
      }
    }

    "say why an iri can't be imported, and write no file" in {
      val bad =
        ontology.replace("    type: EntityType\n", "    type: EntityType\n    iri: John Doe\n")
      withOntology(bad) { path =>
        val to = Files.createTempFile("linkml-from", ".yaml")
        Files.delete(to)
        try {
          val (_, err, code) =
            FromOssie.runTestCommandWithExitCode(List("from", "ossie", "--to", to.toString, path))
          code shouldBe 1
          err.trim shouldBe
            s"Cannot import $path: The iri 'John Doe' is neither a full IRI nor a QName with a " +
            "declared prefix"
          Files.exists(to) shouldBe false
        } finally Files.deleteIfExists(to)
      }
    }
  }

  private val neo4jModel =
    """schema: https://neo4j.com/docs/ontology-graph-spec/1.1.0/schema.json
      |version: "1"
      |id: flights
      |nodes:
      |  airport:
      |    label: Airport
      |    properties:
      |      code:
      |        type: STRING
      |        key: true
      |""".stripMargin

  "from neo4j-ontology" should {
    "write the schema to stdout" in {
      withOntology(neo4jModel) { path =>
        val (out, err, code) = FromNeo4jOntology.runTestCommandWithExitCode(
          List("from", "neo4j-ontology", "--schema-id", "https://example.com/flights", path),
        )
        withClue(s"stderr was: $err\nstdout was: $out\n") {
          code shouldBe 0
          out should include("id: https://example.com/flights")
          out should include("Airport:")
          out should include("code:")
        }
      }
    }

    "say why a model can't be read" in {
      withOntology("- not\n- a model\n") { path =>
        val (out, err, code) = FromNeo4jOntology.runTestCommandWithExitCode(
          List("from", "neo4j-ontology", path),
        )
        code shouldBe 1
        out shouldBe empty
        err should startWith(s"Cannot import $path: Not a readable Neo4j ontology")
      }
    }
  }

  private val shaclShapes =
    """PREFIX ex: <https://example.org/>
      |PREFIX sh: <http://www.w3.org/ns/shacl#>
      |PREFIX xsd: <http://www.w3.org/2001/XMLSchema#>
      |
      |ex:Person a sh:NodeShape ;
      |  sh:closed true ;
      |  sh:property [ sh:path ex:name ; sh:datatype xsd:string ; sh:maxCount 1 ] ;
      |  sh:property [ sh:path ex:age ; sh:datatype xsd:integer ; sh:minExclusive 0 ] .
      |""".stripMargin

  "from shacl" should {
    "write the schema to stdout, and list what it could not import on stderr" in {
      withOntology(shaclShapes) { path =>
        val (out, err, code) = FromShacl.runTestCommandWithExitCode(
          List("from", "shacl", "--list-not-imported", path),
        )
        withClue(s"stderr was: $err\nstdout was: $out\n") {
          code shouldBe 0
          out should include("Person:")
          out should include("name:")
          err should include("sh:minExclusive")
        }
      }
    }

    "say why shapes can't be read" in {
      withOntology("not turtle") { path =>
        val (out, err, code) =
          FromShacl.runTestCommandWithExitCode(List("from", "shacl", path))
        code shouldBe 1
        out shouldBe empty
        err should startWith(s"Cannot import $path")
      }
    }
  }

  private val owlOntology =
    """<https://example.org/Person> <http://www.w3.org/1999/02/22-rdf-syntax-ns#type> <http://www.w3.org/2002/07/owl#Class> .
      |<https://example.org/knows> <http://www.w3.org/1999/02/22-rdf-syntax-ns#type> <http://www.w3.org/2002/07/owl#ObjectProperty> .
      |<https://example.org/knows> <http://www.w3.org/2000/01/rdf-schema#domain> <https://example.org/Person> .
      |<https://example.org/knows> <http://www.w3.org/2002/07/owl#propertyChainAxiom> _:l .
      |""".stripMargin

  "from owl" should {
    "write the schema to stdout, and nothing else" in {
      withOntology(owlOntology) { path =>
        val (out, err, code) = FromOwl.runTestCommandWithExitCode(List("from", "owl", path))
        withClue(s"stderr was: $err\nstdout was: $out\n") {
          code shouldBe 0
          out should include("Person:")
          out should include("knows:")
          err should not include "Not imported:"
        }
      }
    }

    "read Turtle" in {
      val turtle =
        """@prefix ex: <https://example.org/> .
          |ex:Book a <http://www.w3.org/2002/07/owl#Class> .
          |""".stripMargin
      withOntology(turtle) { path =>
        val (out, err, code) = FromOwl.runTestCommandWithExitCode(List("from", "owl", path))
        withClue(s"stderr was: $err\n") {
          code shouldBe 0
          out should include("Book:")
        }
      }
    }

    "read N-Triples with its own parser when asked to" in {
      withOntology(owlOntology) { path =>
        val (out, _, code) = FromOwl.runTestCommandWithExitCode(
          List("from", "owl", "--input-format", "nt", path),
        )
        code shouldBe 0
        out should include("Person:")
      }
    }

    "say so when the input format is not one it reads" in {
      withOntology(owlOntology) { path =>
        val (_, err, code) = FromOwl.runTestCommandWithExitCode(
          List("from", "owl", "--input-format", "rdfxml", path),
        )
        code shouldBe 1
        err should include("rdfxml")
      }
    }

    "list what it left out on stderr when asked to" in {
      withOntology(owlOntology) { path =>
        val (_, err, code) =
          FromOwl.runTestCommandWithExitCode(List("from", "owl", "--list-not-imported", path))
        code shouldBe 0
        err should include("Not imported:")
      }
    }

    "write what could not be imported as JSON with --import-report" in {
      withOntology(owlOntology) { path =>
        val report = Files.createTempFile("linkml-import-report", ".json")
        try {
          val (_, err, code) = FromOwl.runTestCommandWithExitCode(
            List("from", "owl", "--import-report", report.toString, path),
          )
          code shouldBe 0
          // Only the file, not the lines on stderr, which --list-not-imported adds.
          err should not include "Not imported:"
          val json = Files.readString(report)
          json should include("\"warning_type\"")
          // JSON is YAML, so the report's codec reads it back.
          val node = org.virtuslab.yaml.parseYaml(json).toOption.get
          val warnings = Codec.codec.decode(node).warnings
          warnings should not be empty
          warnings.foreach(w =>
            (w.kind, w.detail) should matchPattern { case (Some(_), Some(_)) => },
          )
        } finally Files.deleteIfExists(report)
      }
    }

    "follow a config" in {
      withOntology(owlOntology) { path =>
        val config = Files.createTempFile("linkml-owl-config", ".yaml")
        Files.writeString(config, "default_prefix: mine\nprefixes:\n  mine: https://example.org/\n")
        try {
          val (out, _, code) = FromOwl.runTestCommandWithExitCode(
            List("from", "owl", "--config", config.toString, path),
          )
          code shouldBe 0
          out should include("default_prefix: mine")
        } finally Files.deleteIfExists(config)
      }
    }

    "say so when the config is not there" in {
      withOntology(owlOntology) { path =>
        val (_, err, code) =
          FromOwl.runTestCommandWithExitCode(List("from", "owl", "--config", "nope.yaml", path))
        code shouldBe 1
        err should include("No such file: nope.yaml")
      }
    }
  }
}
