package eu.neverblink.ohi.cli

import eu.neverblink.linkml.runtime.stringify
import eu.neverblink.linkml.yaml.{LinkmlYamlCodec, YamlInput}
import eu.neverblink.ohi.model.ModelJson
import eu.neverblink.ohi.model.generated.{Declaration, ProjectErrorCode}
import eu.neverblink.yaml.Yaml
import scala.util.control.NonFatal

private[cli] object DeclarationYaml {
  private val codec: LinkmlYamlCodec[Declaration] = LinkmlYamlCodec.derived

  /** Parses a revision-1 declaration and validates complete references and unique requirements.
    *
    * @return
    *   the declaration, with dependencies in the order they appear in `text`
    * @throws ProjectException
    *   with `InvalidDeclaration` when the declaration is malformed or unsupported
    */
  def decode(text: String): Declaration = {
    val declaration = try
      val node =
        YamlInput.parse(text)
          .fold(error => throw new IllegalArgumentException(error.getMessage), identity)
      // The generic sequence decoder accepts null as empty, but the declaration requires a list.
      node.get("dependencies").filter(_.isNull)
        .foreach(LinkmlYamlCodec.decodeError("a dependencies list", _))
      unknownFormat(node).foreach { label =>
        val known = CliFormatting.formats.map((format, _) => stringify(format)).mkString(", ")
        throw new ProjectException(
          ProjectErrorCode.InvalidDeclaration,
          s"ohi.yaml asks for the format '$label', which this version of ohi does not know. Upgrade ohi, or use one of $known.",
        )
      }
      codec.decode(node)
    catch {
      case failure: ProjectException => throw failure
      case NonFatal(cause) =>
        throw new ProjectException(
          ProjectErrorCode.InvalidDeclaration,
          s"Cannot parse ohi.yaml: ${cause.getMessage}. Use format_version: 1, default_format, download_dir and dependencies with ontology and format. See https://ohi.dev/docs/guides/projects/.",
          Some(cause),
        )
    }
    check(declaration)
    declaration
  }

  private def unknownFormat(node: Yaml): Option[String] = {
    val dependencies = node.get("dependencies") match {
      case Some(list: Yaml.Sequence) => list.items
      case _ => Nil
    }
    (node.get("default_format") ++ dependencies.flatMap(_.get("format"))).collectFirst {
      case label: Yaml.Scalar if ModelJson.isNew(OntologyReference.formatCodec, label) =>
        label.text
    }
  }

  /** Serializes `declaration` as YAML with its purpose and documentation comments.
    *
    * @return
    *   the YAML text
    * @throws ProjectException
    *   with `InvalidDeclaration` when the revision, download directory, references or requirement
    *   uniqueness are invalid
    */
  def encode(declaration: Declaration): String = {
    check(declaration)
    "# Ontologies used by this project.\n# Docs: https://ohi.dev/docs/guides/projects/\n" +
      codec.encode(declaration).write
  }

  private def check(declaration: Declaration): Unit = {
    DownloadDestination.validate(declaration.downloadDir)
    if declaration.formatVersion != 1 then
      throw new ProjectException(
        ProjectErrorCode.InvalidDeclaration,
        s"Declaration revision ${declaration.formatVersion} is unsupported. Use format_version: 1, default_format, download_dir and dependencies with ontology and format in ohi.yaml. See https://ohi.dev/docs/guides/projects/.",
      )
    declaration.dependencies.foreach { dependency =>
      if !OntologyReference.parse(dependency.ontology).exists(_._3.nonEmpty) then
        throw new ProjectException(
          ProjectErrorCode.InvalidDeclaration,
          s"Invalid dependency '${dependency.ontology}' in ohi.yaml. Use a complete namespace/name@version reference.",
        )
    }
    val pairs = declaration.dependencies.map(value => (value.ontology, value.format))
    if pairs.distinct.size != pairs.size then
      throw new ProjectException(
        ProjectErrorCode.InvalidDeclaration,
        "Each ontology and format pair must occur once. Remove the duplicate dependency from ohi.yaml.",
      )
  }
}
