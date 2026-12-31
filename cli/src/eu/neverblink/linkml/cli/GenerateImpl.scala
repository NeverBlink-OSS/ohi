package eu.neverblink.linkml.cli

import caseapp.*
import com.github.plokhotnyuk.jsoniter_scala.core.{WriterConfig, writeToStream}
import eu.neverblink.linkml.cli.options.*
import eu.neverblink.linkml.cli.options.EnumParsers.given
import eu.neverblink.linkml.generator.docs.{DocsGenerator, DocsSite}
import eu.neverblink.linkml.generator.erdiagram.ErDiagramGenerator
import eu.neverblink.linkml.generator.graphql.GraphQlGenerator
import eu.neverblink.linkml.generator.javagen.JavaGenerator
import eu.neverblink.linkml.generator.rust.RustGenerator
import eu.neverblink.linkml.generator.jsonldcontext.{JsonLdContextDocument, JsonLdContextGenerator}
import eu.neverblink.linkml.generator.jsonschema.JsonSchemaGenerator
import eu.neverblink.linkml.generator.linkml.LinkMlGenerator
import eu.neverblink.linkml.generator.okf.OkfGenerator
import eu.neverblink.linkml.generator.neo4j.Neo4jOntologyGenerator
import eu.neverblink.linkml.generator.ossie.OssieGenerator
import eu.neverblink.linkml.generator.owl.OwlGenerator
import eu.neverblink.linkml.generator.options.{DocsFormat, JsonOutputFormat}
import eu.neverblink.linkml.generator.util.GeneratedHeader
import eu.neverblink.linkml.generator.WarningGenerator
import eu.neverblink.linkml.generator.rdfs.RdfsGenerator
import eu.neverblink.linkml.generator.scala.ScalaGenerator
import eu.neverblink.linkml.generator.kotlin.KotlinGenerator
import eu.neverblink.linkml.generator.pydantic.PydanticGenerator
import eu.neverblink.linkml.generator.shacl.ShaclGenerator
import eu.neverblink.linkml.generator.stats.StatsGenerator
import eu.neverblink.linkml.generator.frictionless.FrictionlessGenerator
import eu.neverblink.linkml.generator.translation.TranslationGenerator
import eu.neverblink.linkml.generator.typescript.TypeScriptGenerator
import eu.neverblink.linkml.runtime.SchemaConversionException
import eu.neverblink.linkml.schemaview.SchemaView

import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.Locale

// Scala

@HelpMessage("Generate Scala classes")
@ArgsName("<input-file>")
final case class ScalaOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: ScalaCliOptions = ScalaCliOptions(),
    @HelpMessage(
      "Before writing, delete the .scala files in the --to directory that start with the " +
        "generated code header, so that classes no longer in the model do not linger. " +
        "Other files are kept. Default: false",
    )
    clean: Boolean = false,
) extends HasGenerateOptions

object Scala extends ManyFilesGenerate[ScalaOptions] {
  override protected def generatorName: String = "scala"

  override protected[cli] def staleFile(options: ScalaOptions): Option[Path => Boolean] =
    Option.when(options.clean) { file =>
      file.toString.endsWith(".scala") &&
      CliPath.firstLines(file, 1).headOption.exists(GeneratedHeader.startsHeader(_, "//"))
    }

  override protected[cli] def generate(
      options: ScalaOptions,
  )(using SchemaView): Iterable[(String, String)] =
    ScalaGenerator().generate(
      options.generator.toOptions,
    )
}

// JSON Schema

@HelpMessage("Generate a JSON Schema")
@ArgsName("<input-file>")
final case class JsonSchemaOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: JsonSchemaCliOptions = JsonSchemaCliOptions(),
) extends HasGenerateOptions

object JsonSchema extends StreamGenerate[JsonSchemaOptions] {
  override protected def generatorName: String = "json-schema"

  override protected[cli] def generate(options: JsonSchemaOptions, out: OutputStream)(using
      SchemaView,
  ): Unit =
    JsonSchemaGenerator().writeTo(
      out,
      options.generator.toOptions,
    )
}

// SHACL

@HelpMessage("Generate SHACL shapes")
@ArgsName("<input-file>")
final case class ShaclOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: ShaclCliOptions = ShaclCliOptions(),
) extends HasGenerateOptions

object Shacl extends StreamGenerate[ShaclOptions] {
  override protected def generatorName: String = "shacl"

  override protected[cli] def generate(options: ShaclOptions, out: OutputStream)(using
      SchemaView,
  ): Unit = {
    val warnings = ShaclGenerator().writeWithWarnings(out, options.generator.toOptions)
    WarningGenerator.lines(warnings)
      .foreach(w => printLine(s"Not expressible in SHACL: $w", toStderr = true))
  }
}

// RDFS

@HelpMessage("Generate an RDF Schema (RDFS) vocabulary")
@ArgsName("<input-file>")
final case class RdfsOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: RdfsCliOptions = RdfsCliOptions(),
) extends HasGenerateOptions

object Rdfs extends StreamGenerate[RdfsOptions] {
  override protected def generatorName: String = "rdfs"

  override protected[cli] def generate(options: RdfsOptions, out: OutputStream)(using
      SchemaView,
  ): Unit =
    RdfsGenerator().writeTo(
      out,
      options.generator.toOptions,
    )
}

// JSON-LD context

@HelpMessage("Generate a JSON-LD context\nWarnings about what it can't express go to stderr.")
@ArgsName("<input-file>")
final case class JsonLdContextOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: JsonLdContextCliOptions = JsonLdContextCliOptions(),
) extends HasGenerateOptions

object JsonLdContext extends StreamGenerate[JsonLdContextOptions] {
  override protected def generatorName: String = "jsonld-context"

  override protected[cli] def generate(options: JsonLdContextOptions, out: OutputStream)(using
      SchemaView,
  ): Unit = {
    val generatorOptions = options.generator.toOptions
    val document = JsonLdContextGenerator().generate(generatorOptions)
    writeToStream(
      document,
      out,
      WriterConfig.withIndentionStep(generatorOptions.indentationStep),
    )(using JsonLdContextDocument.codec)
    WarningGenerator.lines(document.warnings)
      .foreach(w => printLine(s"Not expressible in JSON-LD: $w", toStderr = true))
  }
}

// OWL

@HelpMessage(
  "Generate an OWL 2 ontology\n" +
    "Classes, slots, enums and types become OWL classes, properties, classes of individuals " +
    "and datatypes, with the same IRIs as the SHACL and RDFS generators.",
)
@ArgsName("<input-file>")
final case class OwlOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: OwlCliOptions = OwlCliOptions(),
) extends HasGenerateOptions

object Owl extends StreamGenerate[OwlOptions] {
  override protected def generatorName: String = "owl"

  override protected[cli] def generate(options: OwlOptions, out: OutputStream)(using
      SchemaView,
  ): Unit =
    OwlGenerator().writeTo(
      out,
      options.generator.toOptions,
    )
}

// LinkML -> LinkML

@HelpMessage("Generate the materialized, derived LinkML schema")
@ArgsName("<input-file>")
final case class LinkMlOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: LinkMlCliOptions = LinkMlCliOptions(),
) extends HasGenerateOptions

object LinkMl extends StreamGenerate[LinkMlOptions] {
  override protected def generatorName: String = "linkml"

  override protected[cli] def generate(options: LinkMlOptions, out: OutputStream)(using
      SchemaView,
  ): Unit =
    LinkMlGenerator().writeTo(
      out,
      options.generator.toOptions,
    )
}

// Table Schema

@HelpMessage(
  "Generate a Frictionless Data Package\n" +
    "If --to is a directory, the package is written as a datapackage.json file plus one " +
    "schemas/<table>.json per table. If --to is a .json file, or with no --to at all, it is " +
    "written as a single file with table schemas inlined.",
)
@ArgsName("<input-file>")
final case class FrictionlessOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: FrictionlessCliOptions = FrictionlessCliOptions(),
) extends HasGenerateOptions

object Frictionless extends SplitGenerate[FrictionlessOptions] {
  override protected def generatorName: String = "frictionless"

  override protected def singleFileExtension: String = ".json"

  override protected[cli] def generateSingle(options: FrictionlessOptions, out: OutputStream)(using
      SchemaView,
  ): Unit =
    FrictionlessGenerator().writeTo(out, options.generator.toOptions)

  override protected[cli] def generateFiles(options: FrictionlessOptions)(using
      SchemaView,
  ): Iterable[(String, String)] =
    FrictionlessGenerator().generateFiles(options.generator.toOptions)
}

// GraphQL

@HelpMessage(
  "Generate a GraphQL schema\n" +
    "Only types, interfaces, scalars and enums are generated. Add queries by hand.",
)
@ArgsName("<input-file>")
final case class GraphQlOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: GraphQlCliOptions = GraphQlCliOptions(),
) extends HasGenerateOptions

object GraphQl extends StreamGenerate[GraphQlOptions] {
  override protected def generatorName: String = "graphql"

  override protected[cli] def generate(options: GraphQlOptions, out: OutputStream)(using
      SchemaView,
  ): Unit =
    GraphQlGenerator().writeTo(
      out,
      options.generator.toOptions,
    )
}

// TypeScript

@HelpMessage(
  "Generate TypeScript types\n" +
    "The types describe the same JSON as the generated JSON Schema, with no runtime code: " +
    "load data with JSON.parse and a type cast, dump it with JSON.stringify.",
)
@ArgsName("<input-file>")
final case class TypeScriptOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: TypeScriptCliOptions = TypeScriptCliOptions(),
) extends HasGenerateOptions

object TypeScript extends StreamGenerate[TypeScriptOptions] {
  override protected def generatorName: String = "typescript"

  override protected[cli] def generate(options: TypeScriptOptions, out: OutputStream)(using
      SchemaView,
  ): Unit =
    TypeScriptGenerator().writeTo(
      out,
      options.generator.toOptions,
    )
}

// Pydantic

@HelpMessage(
  "Generate Python classes based on pydantic\n" +
    "The classes load and dump the same JSON as the generated JSON Schema describes: " +
    "load data with X.model_validate_json, dump it with x.model_dump_json.",
)
@ArgsName("<input-file>")
final case class PydanticOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: PydanticCliOptions = PydanticCliOptions(),
) extends HasGenerateOptions

object Pydantic extends StreamGenerate[PydanticOptions] {
  override protected def generatorName: String = "pydantic"

  override protected[cli] def generate(options: PydanticOptions, out: OutputStream)(using
      SchemaView,
  ): Unit =
    PydanticGenerator().writeTo(
      out,
      options.generator.toOptions,
    )
}

// Java

@HelpMessage(
  "Generate Java classes, one file per class and enum\n" +
    "The classes load and dump the same JSON as the generated JSON Schema describes. With the " +
    "default style, load data with mapper.readValue(text, X.class) and dump it with " +
    "mapper.writeValueAsString(x), with Jackson 2 or 3.",
)
@ArgsName("<input-file>")
final case class JavaOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: JavaCliOptions = JavaCliOptions(),
    @HelpMessage(
      "Before writing, delete the generated .java files in the --to directory (those that " +
        "start with the generated code header), so that no file is left for a class that is " +
        "no longer in the schema. Other files are kept. Default: false",
    )
    clean: Boolean = false,
) extends HasGenerateOptions

object Java extends ManyFilesGenerate[JavaOptions] {
  override protected def generatorName: String = "java"

  override protected[cli] def staleFile(options: JavaOptions): Option[Path => Boolean] =
    Option.when(options.clean) { file =>
      file.toString.endsWith(".java") &&
      CliPath.firstLines(file, 1).headOption.exists(GeneratedHeader.startsHeader(_, "//"))
    }

  override protected[cli] def generate(
      options: JavaOptions,
  )(using SchemaView): Iterable[(String, String)] =
    JavaGenerator().generate(options.generator.toOptions)
}

// Kotlin

@HelpMessage(
  "Generate Kotlin data classes, in one file\n" +
    "The classes load and dump the same JSON as the generated JSON Schema describes, on every " +
    "Kotlin platform: load data with Json.decodeFromString<X>(text), dump it with " +
    "Json.encodeToString(x).",
)
@ArgsName("<input-file>")
final case class KotlinOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: KotlinCliOptions = KotlinCliOptions(),
) extends HasGenerateOptions

object Kotlin extends StreamGenerate[KotlinOptions] {
  override protected def generatorName: String = "kotlin"

  override protected[cli] def generate(options: KotlinOptions, out: OutputStream)(using
      SchemaView,
  ): Unit =
    KotlinGenerator().writeTo(
      out,
      options.generator.toOptions,
    )
}

// Rust

@HelpMessage(
  "Generate a Rust crate\n" +
    "Each class becomes a struct, and each enum an enum, with serde and PyO3 support behind Cargo " +
    "features. If --to is a .rs file, or there is no --to, the crate is written as one .rs " +
    "file, without the traits of the classes. Otherwise --to is the directory of the crate.",
)
@ArgsName("<input-file>")
final case class RustOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: RustCliOptions = RustCliOptions(),
) extends HasGenerateOptions

object Rust extends SplitGenerate[RustOptions] {
  override protected def generatorName: String = "rust"

  override protected def singleFileExtension: String = ".rs"

  override protected[cli] def writtenOnce(options: RustOptions): Set[String] =
    Set("Cargo.toml", "pyproject.toml") ++
      Option.when(options.generator.handwrittenLib)("src/lib.rs")

  override protected[cli] def generateSingle(options: RustOptions, out: OutputStream)(using
      SchemaView,
  ): Unit =
    RustGenerator().writeTo(out, options.generator.toOptions)

  override protected[cli] def generateFiles(options: RustOptions)(using
      SchemaView,
  ): Iterable[(String, String)] =
    RustGenerator().generateFiles(options.generator.toOptions)
}

// Apache Ossie ontology

@HelpMessage("Generate an Apache Ossie ontology")
@ArgsName("<input-file>")
final case class OssieOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: OssieCliOptions = OssieCliOptions(),
) extends HasGenerateOptions

object Ossie extends StreamGenerate[OssieOptions] {
  override protected def generatorName: String = "ossie"

  override protected[cli] def generate(options: OssieOptions, out: OutputStream)(using
      SchemaView,
  ): Unit =
    OssieGenerator().writeTo(
      out,
      options.generator.toOptions,
    )
}

// Neo4j ontology

@HelpMessage(
  "Generate a Neo4j ontology model\n" +
    "The model follows the Neo4j Ontology Graph Specification. Warnings about what it can't " +
    "express go to stderr.",
)
@ArgsName("<input-file>")
final case class Neo4jOntologyOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: Neo4jOntologyCliOptions = Neo4jOntologyCliOptions(),
) extends HasGenerateOptions

object Neo4jOntology extends StreamGenerate[Neo4jOntologyOptions] {
  override protected def generatorName: String = "neo4j-ontology"

  override protected[cli] def generate(options: Neo4jOntologyOptions, out: OutputStream)(using
      SchemaView,
  ): Unit = {
    val warnings = Neo4jOntologyGenerator().writeWithWarnings(out, options.generator.toOptions)
    WarningGenerator.lines(warnings)
      .foreach(w => printLine(s"Not expressible in Neo4j: $w", toStderr = true))
  }
}

// ER diagram

@HelpMessage(
  "Generate a Mermaid entity relationship diagram\n" +
    "Classes become entities, type- and enum-ranged slots become their attributes, and " +
    "class-ranged slots become relationship lines.",
)
@ArgsName("<input-file>")
final case class ErDiagramOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: ErDiagramCliOptions = ErDiagramCliOptions(),
) extends HasGenerateOptions

object ErDiagram extends StreamGenerate[ErDiagramOptions] {
  override protected def generatorName: String = "er-diagram"

  override protected[cli] def generate(options: ErDiagramOptions, out: OutputStream)(using
      SchemaView,
  ): Unit =
    ErDiagramGenerator().writeTo(
      out,
      options.generator.toOptions,
    )
}

@HelpMessage(
  "Generate translation dictionaries in JSON\n" +
    "They map the original names used in the schema to the names used in generated outputs.",
)
@ArgsName("<input-file>")
final case class TranslationOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: TranslationCliOptions = TranslationCliOptions(),
) extends HasGenerateOptions

object Translation extends StreamGenerate[TranslationOptions] {
  override protected def generatorName: String = "translation"

  override protected[cli] def generate(options: TranslationOptions, out: OutputStream)(using
      sv: SchemaView,
  ): Unit = {
    TranslationGenerator(using sv).writeTo(
      out,
      options.generator.toOptions,
    )
  }
}

// Documentation

@HelpMessage(
  "Generate documentation in Markdown or HTML\n" +
    "If --to is a directory, the documentation is written as index.md plus one page per class, " +
    "slot, enum, type and function, in the classes/, slots/, enums/, types/ and functions/ " +
    "folders. If --to is a .md file, or with no --to at all, it is written as a single document. " +
    "With --format html, the pages are .html files, and --to must be a directory. With " +
    "--only-file, --to can also be an .html file.",
)
@ArgsName("<input-file>")
final case class DocsOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: DocsCliOptions = DocsCliOptions(),
) extends HasGenerateOptions

object Docs extends SplitGenerate[DocsOptions] {
  override protected def generatorName: String = "docs"

  override protected def singleFileExtension: String = ".md"

  /** With `--format html`, a `--to` that ends in `.html` is also a single file, for the page in
    * `--only-file`. Without `--only-file`, [[generateSingle]] fails, because HTML can't be written
    * as one document.
    */
  override protected[cli] def writesFiles(options: DocsOptions): Boolean =
    super.writesFiles(options) && !(options.generator.format == DocsFormat.Html &&
      options.common.to.exists(_.toLowerCase(Locale.ROOT).endsWith(".html")))

  /** Returns the pages of an earlier run, which are deleted before writing. These are the index and
    * the pages in the folder of each kind of element, in Markdown or HTML, that start with the
    * generated header. Other files are kept.
    *
    * This removes the pages of elements that are no longer in the schema. It also removes the pages
    * of the other format when a folder switches between Markdown and HTML. With `--only-file`,
    * nothing is deleted, because the other pages are still up to date.
    */
  override protected[cli] def staleFiles(options: DocsOptions, dir: Path): Iterable[Path] =
    if (options.generator.onlyFile.isDefined) Nil
    else {
      val pages = DocsSite.PageKind.values.toSeq.flatMap { kind =>
        val folder = dir.resolve(kind.dir)
        if (Files.isDirectory(folder)) CliPath.filesIn(folder) else Nil
      }
      (Seq(dir.resolve("index.md"), dir.resolve("index.html")) ++ pages).filter { file =>
        Files.isRegularFile(file) && Seq(".md", ".html").exists(file.toString.endsWith) && {
          // With `page_title: front_matter`, the header comes after the front matter
          val lines = CliPath.firstLines(file, 10)
          val body =
            if (lines.headOption.contains("---"))
              lines.drop(1).dropWhile(_ != "---").drop(1).dropWhile(_.isEmpty)
            else lines
          body.headOption.exists(GeneratedHeader.startsHeader(_, "<!--"))
        }
      }
    }

  override protected[cli] def generateSingle(options: DocsOptions, out: OutputStream)(using
      SchemaView,
  ): Unit = {
    val generatorOptions = options.generator.toOptions
    generatorOptions.onlyFile match {
      // One page of the folder layout, which is a document of its own
      case Some(path) if path != "docs.md" =>
        val page = DocsGenerator().generateFiles(generatorOptions.copy(singleFile = false))
          .headOption.getOrElse(throw SchemaConversionException(s"There is no page $path."))
        out.write(page.content.getBytes(StandardCharsets.UTF_8))
      case _ if generatorOptions.format == DocsFormat.Html =>
        throw SchemaConversionException(
          "HTML documentation can only be generated as a separate file for each page. " +
            "Write the entire documentation to a directory with --to, " +
            "or generate a single page with --only-file.",
        )
      case _ => DocsGenerator().writeTo(out, generatorOptions)
    }
  }

  override protected[cli] def generateFiles(options: DocsOptions)(using
      SchemaView,
  ): Iterable[(String, String)] =
    DocsGenerator().generateFiles(options.generator.toOptions).map(_.toTuple)
}

// Open Knowledge Format

@HelpMessage(
  "Generate an Open Knowledge Format (OKF) bundle\n" +
    "The bundle is index.md plus one concept per class and enum, in the classes/ and enums/ " +
    "folders. By default it is a bundle of its own. With --bundle-root=false it can be a folder " +
    "of a larger bundle.",
)
@ArgsName("<input-file>")
final case class OkfOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: OkfCliOptions = OkfCliOptions(),
) extends HasGenerateOptions

object Okf extends ManyFilesGenerate[OkfOptions] {
  override protected def generatorName: String = "okf"

  override protected[cli] def generate(options: OkfOptions)(using
      SchemaView,
  ): Iterable[(String, String)] =
    OkfGenerator().generateFiles(options.generator.toOptions).map(_.toTuple)
}

// Schema statistics

@HelpMessage(
  "Generate statistics about the schema\n" +
    "Counts the elements of each kind, how many of them are documented, deprecated or mapped, " +
    "the strings in each language, and the imports.",
)
@ArgsName("<input-file>")
final case class StatsOptions(
    @Recurse
    common: GenerateOptions,
    @Recurse
    generator: StatsCliOptions = StatsCliOptions(),
    @HelpMessage("The serialization of the output: yaml or json. Default: yaml")
    format: JsonOutputFormat = JsonOutputFormat.Yaml,
) extends HasGenerateOptions

object Stats extends StreamGenerate[StatsOptions] {
  override protected def generatorName: String = "stats"

  override protected[cli] def generate(options: StatsOptions, out: OutputStream)(using
      SchemaView,
  ): Unit =
    StatsGenerator().writeTo(
      out,
      options.generator.toOptions,
      options.format,
    )
}
