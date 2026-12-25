package eu.neverblink.linkml.javabridge.catalog

import eu.neverblink.linkml.generator.javagen.JavaGenerator
import eu.neverblink.linkml.generator.options.{JavaGeneratorOptions, ScalaGeneratorOptions}
import eu.neverblink.linkml.generator.scala.ScalaModel.*
import eu.neverblink.linkml.generator.scala.{ScalaGenerator, ScalaModel}
import eu.neverblink.linkml.generator.scaladerive.{
  JavaBridgeDerivation,
  JavaBridgeRenamer as Names,
  ScalaDeriveGenerator,
}
import eu.neverblink.linkml.schemaview.SchemaView
import eu.neverblink.linkml.tests.ModelCatalogue

/** Generates the Scala classes and the Java bridge of every model of the test model catalogue, and
  * `Catalog.scala`, with a check for each concrete class and the differences to the classes of the
  * Java generator. See [[ClassChecks]] and [[JavaApi]].
  *
  * @param out
  *   the output directory
  */
@main def generateCatalog(out: String): Unit = {
  val dir = os.Path(out, os.pwd)
  val models = ModelCatalogue.all.zipWithIndex.map { (entry, i) =>
    given SchemaView = entry.model
    val pkg = s"catalog.m$i"
    val options = ScalaGeneratorOptions(`package` = pkg)
    val classes = ScalaGenerator().generate(options)
    val bridge = ScalaDeriveGenerator().generate(options, Seq(JavaBridgeDerivation))
    val checks = "Checks.scala" -> ClassChecks(ScalaGenerator().model(options)).file
    for (name, content) <- classes ++ bridge ++ Seq(checks) do
      os.write(dir / s"m$i" / os.SubPath(name), content, createFolders = true)
    val java = JavaGenerator().generate(JavaGeneratorOptions(`package` = Some(pkg)))
    val differences = JavaApi.differences(java, bridge).map(ScalaGenerator.scalaStringLiteral)
    val path = ScalaGenerator.scalaStringLiteral(entry.path)
    s"    Model($path, $pkg.Checks.all, Seq(${differences.mkString(", ")})),"
  }
  os.write(
    dir / "Catalog.scala",
    s"""package catalog
       |
       |/** A model with the checks of its classes, and the accessors of the Java generator that the
       |  * bridge doesn't have in the same way.
       |  */
       |final case class Model(
       |    path: String,
       |    checks: Seq[(String, () => Unit)],
       |    differences: Seq[String],
       |)
       |
       |object Catalog {
       |  def all: Seq[Model] = Seq(
       |${models.mkString("\n")}
       |  )
       |}
       |""".stripMargin,
  )
}

/** Writes a check for each concrete class of a model. It makes an object, sets every field that it
  * has a sample for and converts it to Scala. Then it wraps the result, passes what each getter
  * returns to the setter of a new object, and compares. The builder has to make the same value from
  * the same samples.
  */
final class ClassChecks(model: ScalaModel) {
  private val names = Names(model)
  private val classes = model.classes.filter(_.implName.isDefined)
  private val javaPackage = Names.packageName(model.pkg)

  def file: String = {
    val checks = classes.map { c =>
      val name = ScalaGenerator.scalaStringLiteral(c.name)
      s"    $name -> (() => check_${c.name}()),"
    }
    s"""package ${model.pkg}
       |
       |object Checks {
       |  def all: Seq[(String, () => Unit)] = Seq(
       |${checks.mkString("\n")}
       |  )
       |
       |${classes.map(classCheck).mkString("\n")}
       |}
       |""".stripMargin
  }

  private def javaClass(c: ClassDef): String =
    s"$javaPackage.${Names.wrapper(c, c.implName.get)}"

  private def classCheck(c: ClassDef): String = {
    val tpe = javaClass(c)
    val sets = c.fields.flatMap { f =>
      sample(f.valueType).map { v =>
        val value = f.wrapper.shape match {
          case Shape.One | Shape.Opt => v
          case Shape.Many => s"java.util.List.of($v)"
          case Shape.Dict => s"java.util.Map.of(\"ex:sample\", $v)"
        }
        // Only the fields that need a value are set in a nested value, so that recursion ends
        val condition = if (f.mustBePresent) "" else "if (full) "
        s"    ${condition}x.${names.setter(c, f)}($value)"
      }
    }
    val builder = s"$javaPackage.${names.builder(c)}"
    val builds = c.fields.zip(names.builderMembers(c)).flatMap { (f, m) =>
      builderSample(f.valueType).map { v =>
        val call = f.wrapper.shape match {
          case Shape.One | Shape.Opt => s"${m.method}($v)"
          case Shape.Many => s"${m.add}($v)"
          case Shape.Dict => s"${m.method}(java.util.Map.of(\"ex:sample\", $v))"
        }
        s"      .$call\n"
      }
    }
    val copies = c.fields.map(f => s"    copy.${names.setter(c, f)}(read.${names.getter(c, f)}())")
    s"""  def sample_${c.name}(full: Boolean): $tpe = {
       |    val x = new $tpe
       |${sets.mkString("\n")}
       |    x
       |  }
       |
       |  def check_${c.name}(): Unit = {
       |    val sample = sample_${c.name}(true)
       |    val value = sample.toScala()
       |    val read = $tpe.of(value)
       |    assert(read.toScala() eq value)
       |    assert(read == sample, s"$$read is not $$sample")
       |    assert(read.toScala() == value)
       |    val copy = new $tpe
       |${copies.mkString("\n")}
       |    assert(copy.toScala() == value)
       |    assert(copy == read)
       |    assert($builder.from(value.asInstanceOf[${model.pkg}.${c.implName.get}]).build() == value)
       |    val builder = $builder.create()
       |${builds.mkString}
       |    assert(builder.build() == value)
       |    val wrapped: $tpe = builder.buildWrapped()
       |    assert(wrapped == read)
       |  }
       |""".stripMargin
  }

  /** Returns [[sample]] as a type that the builder takes. */
  private def builderSample(v: ValueType): Option[String] = v match {
    case ValueType.Scalar(Builtin.Int32, _) => Some("1")
    case ValueType.Scalar(Builtin.Float32, _) => Some("1.1f")
    case ValueType.Union(_, _) => v.flatMembers.flatMap(builderSample).headOption
    case ValueType.Ref(_) => sample(v).map(id => s"String.valueOf($id)")
    case ValueType.Impl(n) => sample(v).map(x => s"$x.toScala().asInstanceOf[${model.pkg}.$n]")
    case ValueType.Interface(_) => sample(v).map(x => s"$x.toScala()")
    case _ => sample(v)
  }

  private def sample(v: ValueType): Option[String] = v match {
    case ValueType.Scalar(b, _) =>
      b match {
        case Builtin.Uri => Some("\"https://example.org/sample\"")
        case Builtin.Str | Builtin.NcName | Builtin.Any | Builtin.Text | Builtin.UriOrCurie |
            Builtin.Curie =>
          Some("\"ex:sample\"")
        case Builtin.Int32 => Some("1L")
        case Builtin.Float32 => Some("1.1")
        case Builtin.Float64 => Some("2.5")
        case Builtin.Bool => Some("true")
        case Builtin.Decimal => Some("new java.math.BigDecimal(\"3.5\")")
        case Builtin.Date => Some("java.time.LocalDate.of(2020, 1, 2)")
        case Builtin.Time => Some("java.time.OffsetTime.parse(\"03:04:05Z\")")
        case Builtin.DateTime => Some("java.time.OffsetDateTime.parse(\"2020-01-02T03:04:05Z\")")
        case Builtin.Unknown(_) => None
      }
    case ValueType.Union(_, _) => v.flatMembers.flatMap(sample).headOption
    case ValueType.Ref(n) =>
      model.classByName.get(n).flatMap(_.idField).map(_.valueType.dealiased) match {
        case Some(ValueType.Scalar(Builtin.Int32, _)) => Some("1L")
        case _ => Some("\"ex:sample\"")
      }
    case ValueType.Enum(n) =>
      val constant = Names.constants(model.enumByName(n)).last
      Some(s"$javaPackage.${Names.typeName(n)}.$constant")
    case ValueType.Impl(n) => Some(s"sample_${model.classByImpl(n).name}(false)")
    case ValueType.Interface(n) =>
      classes.find(c => c.name == n || c.ancestors.contains(n)).map(c => s"sample_${c.name}(false)")
  }
}

/** Compares the bridge of a model with the classes of [[JavaGenerator]]. */
object JavaApi {

  /** Returns the getters and setters that the Java generator writes and the bridge doesn't, or with
    * another type, such as `Book.getPages: Long`.
    */
  def differences(
      java: Iterable[(String, String)],
      bridge: Iterable[(String, String)],
  ): Seq[String] = {
    val getter = """ public (\S.*) (get\w+)\(\) \{""".r.unanchored
    val setter = """ public void (set\w+)\((\S.*) \w+\) \{""".r.unanchored
    val scalaGetter = """ def (get\w+)\(\): (.*?)(?: = .*)?""".r
    val scalaSetter = """ def (set\w+)\(value: (.*)\): Unit.*""".r
    val expected = java.toSeq.flatMap { (file, content) =>
      content.linesIterator.map(_.replaceFirst("^ +", " ")).collect {
        case setter(name, tpe) => s"${file.stripSuffix(".java")}.$name: $tpe"
        case getter(tpe, name) => s"${file.stripSuffix(".java")}.$name: $tpe"
      }
    }
    val found = bridge.flatMap { (file, content) =>
      val cls = file.drop(file.lastIndexOf('/') + 1).stripSuffix(".scala")
      content.linesIterator.map(_.replaceFirst("^ +", " ")).collect {
        case scalaGetter(name, tpe) => s"$cls.$name: ${javaType(tpe)}"
        case scalaSetter(name, tpe) => s"$cls.$name: ${javaType(tpe)}"
      }
    }.toSet
    expected.filterNot(found)
  }

  private def javaType(tpe: String): String =
    tpe.replaceAll("\\bJ(?=(BigDecimal|Boolean|Double|List|LocalDate|Long|Map|Offset))", "")
      .replace('[', '<').replace(']', '>')
}
