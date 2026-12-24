package eu.neverblink.linkml.generator.protobuf

import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.generator.protobuf.ProtoModel.*
import eu.neverblink.linkml.generator.scala.ScalaGenerator
import eu.neverblink.linkml.generator.util.GeneratedHeader
import eu.neverblink.linkml.schemaview.SchemaView

/** Writes a protobuf schema (proto3) for a LinkML schema: a message per class, and an enum per enum
  * whose values can be protobuf names. See [[ProtoModel]] for how LinkML maps to protobuf.
  *
  * The JSON form of the messages, as protobuf defines it, is LinkML's JSON wherever protobuf can
  * hold it, so that tools can read LinkML JSON data with the generated protobuf classes. The binary
  * form is what the codecs of the Scala generator's classes read and write.
  *
  * Experimental, and not used yet. Together with
  * [[eu.neverblink.linkml.generator.scaladerive.ProtoCodecDerivation]], it generates both the
  * schema and the codecs from LinkML, so that ohi doesn't depend on protoc or its generated
  * classes. See [[eu.neverblink.linkml.generator.scaladerive.ScalaDeriveGenerator]] for why.
  */
final class ProtobufGenerator(using sv: SchemaView) {

  /** The protobuf package for the schema, from its name. */
  def defaultPackage: String = ProtobufGenerator.packageOf(sv.root.name)

  def model(pkg: String = defaultPackage): ProtoModel =
    ProtoModel.build(ScalaGenerator().model(ScalaGeneratorOptions()), pkg)

  /** Returns the `.proto` file as text. */
  def serialize(pkg: String = defaultPackage): String =
    ProtobufGenerator.write(model(pkg), GeneratedHeader("//"))

  /** The name of the `.proto` file: the schema name as a file name. */
  def fileName: String = ProtobufGenerator.packageOf(sv.root.name).replace('.', '_') + ".proto"
}

object ProtobufGenerator {

  /** A protobuf package from a schema name: lower case identifier segments. */
  def packageOf(schemaName: String): String = {
    val segments = schemaName.split("[.]").toSeq.map(s => identifier(s.toLowerCase))
      .filter(_ != "_")
    val pkg = if (segments.isEmpty) "linkml" else segments.mkString(".")
    if (pkg.head == '_') "linkml".concat(pkg) else pkg
  }

  private def lit(s: String): String = {
    val sb = new StringBuilder("\"")
    s.foreach {
      case '"' => sb.append("\\\"")
      case '\\' => sb.append("\\\\")
      case '\n' => sb.append("\\n")
      case '\r' => sb.append("\\r")
      case c if c < ' ' => sb.append(f"\\x${c.toInt}%02x")
      case c => sb.append(c)
    }
    sb.append('"').toString
  }

  /** Returns `s` with its line breaks replaced by spaces, for a one-line comment. */
  private def comment(s: String): String = s.replaceAll("[\r\n\u2028\u2029\u0085]+", " ")

  /** Returns true if at least one slot gets its field number by key instead of by rank. */
  private def numberedByKey(model: ProtoModel): Boolean =
    model.ranksIgnored.isDefined || model.messages.exists { m =>
      m.kind match {
        case Kind.Doc(_) => false
        case _ => m.fields.exists(_.scala.forall(_.rank.isEmpty))
      }
    }

  def write(model: ProtoModel, header: String): String = {
    val sb = new StringBuilder(header)
    sb.append("\nsyntax = \"proto3\";\n\n")
    sb.append(s"package ${model.pkg};\n\n")
    if (model.usesValue) sb.append("import \"google/protobuf/struct.proto\";\n\n")
    sb.append("option java_multiple_files = true;\n")
    if (model.notExpressible.nonEmpty) {
      sb.append("\n// Left out, as protobuf can't hold them:\n")
      model.notExpressible.foreach((what, why) => sb.append(s"// - $what: ${comment(why)}\n"))
    }
    model.ranksIgnored.foreach { why =>
      sb.append(
        s"\n// Field numbers are not the ranks of the slots, as not every rank can be one. " +
          s"${comment(why)}\n",
      )
    }
    if (numberedByKey(model))
      sb.append(
        "\n// Slots with no usable rank are numbered by key. Their numbers can change when\n" +
          "// classes, slots or ranks are added or changed, so data written with another\n" +
          "// version of the schema may be read wrongly.\n",
      )
    model.root.foreach(r => sb.append(s"\n// A whole document is a $r.\n"))
    model.enums.foreach {
      case ProtoEnum(_, Some(name), values) =>
        sb.append(s"\nenum $name {\n")
        values.zipWithIndex.foreach { case ((_, text), i) => sb.append(s"  $text = $i;\n") }
        sb.append("}\n")
      case _ =>
    }
    model.messages.foreach { m =>
      sb.append('\n')
      m.kind match {
        case Kind.Cls(c, _) => sb.append(s"// The class ${comment(c.linkmlName)}.\n")
        case Kind.Union(c, d, members) =>
          sb.append(
            s"// The class ${comment(c.linkmlName)} or one of its subclasses: " +
              s"${members.map(_._1).mkString(", ")}.\n" +
              s"// The type designator '${comment(d.key)}' states which one.\n",
          )
        case Kind.Doc(_) => sb.append("// A whole document.\n")
      }
      sb.append(s"message ${m.name} {\n")
      m.fields.foreach { f =>
        val labelText = f.label match {
          case Label.Single =>
            f.enc match {
              case Enc.Msg(_, _) | Enc.Json(_) | Enc.Mixed => ""
              case _ => "optional "
            }
          case Label.Repeated => "repeated "
          case Label.MapOf(_) => ""
        }
        val note = f.enc match {
          case Enc.EnumText(e) =>
            val values = model.enumByScala(e).values.map(v => lit(v._2)).mkString(", ")
            s" // one of: ${comment(values)}"
          case Enc.Prim(_, Conv.Decimal) => " // a decimal number"
          case Enc.Mixed => " // its classes hold it with different types"
          case _ => ""
        }
        sb.append(
          s"  $labelText${f.protoType} ${f.name} = ${f.number} [json_name = ${lit(f.key)}];$note\n",
        )
      }
      sb.append("}\n")
    }
    sb.toString
  }
}
