package eu.neverblink.linkml.generator.linkml

import com.github.plokhotnyuk.jsoniter_scala.core.{JsonValueCodec, readFromString, writeToString}
import com.github.plokhotnyuk.jsoniter_scala.macros.JsonCodecMaker
import eu.neverblink.linkml.generator.PythonServer
import eu.neverblink.linkml.generator.util.JsonUtil
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import eu.neverblink.linkml.tests.{ModelCatalogue, TestEnvironment}
import eu.neverblink.linkml.yaml.NodeYaml
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.virtuslab.yaml.{Node, NodeParser, StringNode}

import scala.collection.immutable.ListMap

/** Reads the YAML that ohi writes with PyYAML, which Python LinkML uses, and checks that PyYAML
  * reads the same as ohi's own parser. PyYAML reads YAML 1.1, where more characters end a line and
  * more plain words are not strings, so text from a schema could read as other keys or values.
  *
  * Runs with the Python that Mill passes in `LINKML_TEST_PYTHON`, see [[PythonServer.testPython]].
  */
class PyYamlSpec extends AnyWordSpec, Matchers {
  import PyYamlSpec.{*, given}

  /** The documents that PyYAML reads differently, by name, with the difference. */
  private def differences(documents: Seq[(String, String, String)]): Map[String, String] = {
    val python = PythonServer.testPython.getOrElse(
      TestEnvironment.missing(PythonServer.testPythonMissing),
    )
    val dir = os.temp.dir(prefix = "linkml-pyyaml-")
    val manifest = documents.zipWithIndex.map { case ((name, yaml, json), i) =>
      os.write(dir / s"$i.yaml", yaml)
      os.write(dir / s"$i.json", json)
      Seq(name, (dir / s"$i.yaml").toString, (dir / s"$i.json").toString)
    }
    os.write(dir / "manifest.json", writeToString(manifest))
    os.write(dir / "check.py", checker)
    val result = os.call(
      (python, "check.py", "manifest.json", "out.json"),
      cwd = dir,
      check = false,
      stderr = os.Pipe,
    )
    if result.exitCode != 0 then fail(s"The checker failed:\n${result.err.text()}")
    readFromString[Map[String, String]](os.read(dir / "out.json"))
  }

  "YAML that ohi writes" should {
    "read the same in PyYAML, for strings as keys and values" in {
      val documents = strings.grouped(50).zipWithIndex.map { (group, i) =>
        val pairs = group.distinct.map(s => s -> s)
        val node =
          Node.MappingNode(ListMap.from(pairs.map((k, v) => StringNode(k) -> StringNode(v))))
        (s"strings $i", NodeYaml.write(node), writeToString(pairs.toMap))
      }.toSeq
      differences(documents) shouldBe empty
    }

    "read the same in PyYAML, for every catalogue model and schema text that PyYAML reads differently" in {
      val schemas = ModelCatalogue.all.map(e => e.name -> e.model) :+ ("tricky" -> tricky)
      val documents = schemas.map { (name, sv) =>
        val yaml = LinkMlGenerator(using sv).serialize()
        val ours = NodeParser.parse(yaml, positions = false).fold(e => fail(e.msg), identity)
        (name, yaml, JsonUtil.yamlToJson(ours))
      }
      differences(documents) shouldBe empty
    }

    "keep a value whose tag doesn't fit from becoming YAML structure in PyYAML" in {
      val sv = SchemaIssues.orThrow(
        SchemaView.loadSchemaViewFromString(
          """id: https://example.org/s
            |name: s
            |annotations:
            |  count: !!int "1\nclasses: x"
            |""".stripMargin,
        ),
      )
      val yaml = LinkMlGenerator(using sv).serialize()
      yaml should include("count: !!int \"1\\nclasses: x\"")
      val ours = NodeParser.parse(yaml, positions = false).fold(e => fail(e.msg), identity)
      // PyYAML refuses the value, instead of reading `classes: x` as a key
      differences(Seq(("tagged", yaml, JsonUtil.yamlToJson(ours)))).get("tagged").get should
        startWith("PyYAML can't read it: invalid literal for int()")
    }
  }
}

object PyYamlSpec {
  given JsonValueCodec[Seq[Seq[String]]] = JsonCodecMaker.make
  given JsonValueCodec[Map[String, String]] = JsonCodecMaker.make

  /** Words that YAML 1.1 reads as other than strings, and characters it reads as line breaks. */
  private val yaml11 = Seq(
    "yes",
    "Yes",
    "YES",
    "no",
    "No",
    "NO",
    "on",
    "On",
    "ON",
    "off",
    "Off",
    "OFF",
    "y",
    "Y",
    "n",
    "N",
    "true",
    "False",
    "null",
    "~",
    "",
    "1_000",
    "0b101",
    "0x1F",
    "0o7",
    "017",
    "+1",
    "-1",
    "1:30",
    "1:30:00",
    "-1:30",
    "1.5",
    ".5",
    "1e3",
    "1E3",
    "1.0e+3",
    "1_0.5",
    ".inf",
    "-.Inf",
    ".NaN",
    "2001-12-14",
    "2001-12-14t21:59:43.10-05:00",
    "2001-12-14 21:59:43.10 -5",
    "=",
    "<<",
    "a\u2028b",
    "a\u2029b",
    "a\u0085b",
    "\u2028",
    "\ufeffa",
    "a\ufeff",
    "a\rb",
    "a\r\nb",
    "\u00a0a",
    "a\u00a0",
    "a\tb",
    "a: b",
    "a #b",
    "- a",
    "? a",
    "!a",
    "&a",
    "*a",
    "%a",
    "@a",
    "`a",
  )

  /** [[yaml11]], and random text of characters that YAML reads in different ways. */
  private val strings: Seq[String] = {
    val text = "aZ09 :#-?\n\t\r\"'\\!&*{}[],%@`|>~._+=<é\u00a0\u0085\u2028\u2029\ufeff🎸"
    val chars = text.codePoints.toArray.toSeq.map(cp => String(Character.toChars(cp)))
    val random = scala.util.Random(42)
    yaml11 ++ Seq.fill(2000)(
      Seq.fill(random.nextInt(8))(chars(random.nextInt(chars.size))).mkString,
    )
  }

  /** A schema with text that PyYAML read differently from ohi before 0.19.4. */
  private val tricky: SchemaView = SchemaIssues.orThrow(
    SchemaView.loadSchemaViewFromString(
      """id: https://example.org/s
        |name: s
        |prefixes:
        |  linkml: https://w3id.org/linkml/
        |default_prefix: https://example.org/s/
        |default_range: string
        |imports:
        |  - linkml:types
        |annotations:
        |  plain: yes
        |  merge: "<<"
        |  value: "="
        |classes:
        |  Person:
        |    description: "harmless\u2028    is_a:\u2028      Evil\u2028    abstract:\u2028      true"
        |    aliases:
        |      - "on"
        |      - "2001-12-14"
        |      - "="
        |    attributes:
        |      "<<":
        |        range: integer
        |        required: true
        |  Evil:
        |    description: e
        |""".stripMargin,
    ),
  )

  /** Reads each YAML file of the manifest with PyYAML, and writes the ones that differ from their
    * JSON file to the output, with what PyYAML read.
    */
  private val checker: String =
    """import json, sys, yaml
      |from yaml.nodes import ScalarNode
      |
      |resolver = yaml.resolver.Resolver()
      |
      |# What PyYAML makes of `text` written plain, with the types of YAML 1.1
      |def as_yaml11(text):
      |    tag = resolver.resolve(ScalarNode, text, (True, False))
      |    if tag == "tag:yaml.org,2002:str":
      |        return text
      |    try:
      |        return yaml.SafeLoader("").construct_object(ScalarNode(tag, text))
      |    except Exception:
      |        return ("unreadable", text)
      |
      |def same_scalar(actual, expected):
      |    if type(actual) == type(expected) and actual == expected:
      |        return True
      |    # Only the type differs: YAML 1.1 reads the text as a bool, number, date or null
      |    return (
      |        isinstance(expected, str)
      |        and not isinstance(actual, (str, dict, list))
      |        and as_yaml11(expected) == actual
      |    )
      |
      |def differences(actual, expected, path):
      |    if isinstance(actual, dict) and isinstance(expected, dict):
      |        unmatched = dict(actual)
      |        for k, v in expected.items():
      |            if k in unmatched:
      |                key = k
      |            elif isinstance(k, str) and as_yaml11(k) in unmatched:
      |                key = as_yaml11(k)
      |            else:
      |                yield f"at {path}: PyYAML has no key {k!r}"
      |                continue
      |            yield from differences(unmatched.pop(key), v, path + [k])
      |        for k in unmatched:
      |            yield f"at {path}: PyYAML has the extra key {k!r}"
      |    elif isinstance(actual, list) and isinstance(expected, list) and len(actual) == len(expected):
      |        for i, (a, e) in enumerate(zip(actual, expected)):
      |            yield from differences(a, e, path + [i])
      |    elif not same_scalar(actual, expected):
      |        yield f"at {path}: PyYAML reads {actual!r}, ohi reads {expected!r}"
      |
      |with open(sys.argv[1]) as f:
      |    manifest = json.load(f)
      |out = {}
      |for name, yaml_file, json_file in manifest:
      |    with open(json_file, encoding="utf-8") as f:
      |        expected = json.load(f)
      |    try:
      |        with open(yaml_file, encoding="utf-8") as f:
      |            actual = yaml.safe_load(f)
      |    except Exception as e:
      |        out[name] = f"PyYAML can't read it: {e}"
      |        continue
      |    found = list(differences(actual, expected, []))
      |    if found:
      |        out[name] = "\\n".join(found[:5])
      |with open(sys.argv[2], "w") as f:
      |    json.dump(out, f)
      |""".stripMargin
}
