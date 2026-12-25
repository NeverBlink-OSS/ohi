package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.scala.ScalaGenerator.scalaStringLiteral as lit
import eu.neverblink.linkml.generator.scala.{ScalaGenerator, ScalaModel}
import eu.neverblink.linkml.generator.scala.ScalaModel.{ClassDef, Field, Shape, ValueType, Wrapper}
import eu.neverblink.linkml.schemaview.*

import scala.collection.mutable

/** Writes RDF codecs for the classes of the Scala generator: one object with an `RdfCodec` for each
  * class, and `rootCodec` for a whole document. The code uses only the `rdf.codec` module, which is
  * pure Scala, so it works on the JVM, Scala.js and Scala Native.
  *
  * The mapping is the one that the `data.ttl` files of the model catalogue show:
  *   - An object has the `rdf:type` of its class. The type designator isn't a property, as the type
  *     says the same.
  *   - The node of an object is the IRI that its identifier gives, or a blank node without one. An
  *     identifier that is a string or a number is resolved against a base IRI, and is a property
  *     too. A `key` is only a property.
  *   - The values of a list or dict are the values of one property.
  *   - An enum value is the IRI of its meaning, and a scalar is a literal with the datatype of its
  *     type, or an IRI if it is a URI, a CURIE or has an `implicit_prefix`.
  *   - Reading rejects a property that isn't a slot of the class, unless the class allows extra
  *     slots, and a literal of another datatype.
  *
  * The codec of a class is an `RdfObjectCodec`. It reads a graph with one object of the class. For
  * a graph with any number of them use `RdfCodec.many(codec)`, and for one of them
  * `codec.decodeAt`.
  *
  * A class gets no codec if the catalogue doesn't say how to write one of its slots, or if its RDF
  * couldn't be read back. A comment in the object states the reason.
  *
  * Experimental, like the rest of [[ScalaDeriveGenerator]], and not used yet.
  *
  * @param sv
  *   the schema of the [[ScalaModel]], for the URIs that the model doesn't have
  */
final class RdfCodecDerivation(using sv: SchemaView) extends Derivation {

  override def files(model: ScalaModel): Seq[(String, String)] = {
    val name = RdfCodecDerivation.objectName(model)
    Seq(s"$name.scala" -> RdfCodecWriter(model, name).write())
  }
}

object RdfCodecDerivation {

  /** Returns the name of the object with the codecs, such as `MetaRdfCodecs`. */
  def objectName(model: ScalaModel): String = Derivation.objectName(model, "RdfCodecs")
}

/** Writes the source of the object with the codecs of the classes in `model`. */
private final class RdfCodecWriter(model: ScalaModel, objectName: String)(using sv: SchemaView) {
  import RdfCodecWriter.*

  // --- Constants and enums ---

  // Filled while the code that uses them is written

  /** The enums used, with the object and IRI of each value. */
  private val enums = mutable.LinkedHashMap.empty[String, Seq[(String, String)]]

  private val iris = mutable.LinkedHashMap.empty[String, String]

  private val iriNames = mutable.HashSet.empty[String]

  /** Returns the name of the constant that holds `iri`, such as `iri_name`, made from the last part
    * of the IRI. A name that another IRI has gets a number.
    */
  private def iri(iri: String): String = iris.getOrElseUpdate(
    iri, {
      val name = "iri_".concat(ScalaModel.ident(iri.split("[/#:]").lastOption.getOrElse("")))
      (Iterator(name) ++ Iterator.from(2).map(i => s"${name}_$i")).find(iriNames.add).get
    },
  )

  // --- Slots ---

  /** A field with the slot it holds. */
  private final case class Slot(field: Field, view: AttributeView) {
    def uri: String = view.slotView.uriStr
    def isDesignator: Boolean = view.slotView.slot.designatesType
    def isIdentifier: Boolean = view.slotView.slot.identifier

    /** Whether the slot is written as a property. An identifier that is an IRI is only the node of
      * its object.
      */
    def isProperty: Boolean = !isDesignator && !(isIdentifier && isIri)

    def isIri: Boolean = view match {
      case t: TypeAttributeView => t.subjectType.isIri
      case _ => false
    }
  }

  private val classViews: Map[String, ClassView] =
    model.classes.map(c => c.name -> sv.classes(c.linkmlName)).toMap

  private val slotsOf: Map[String, Seq[Slot]] = model.classes.map { c =>
    // The same views, in the same order, that the fields of the model come from
    val views = classViews(c.name).sortedNarrowedAttributeViews
    c.name -> c.fields.zip(views).map(Slot(_, _))
  }.toMap

  /** Returns the classes that a value of the type `v` can be of, with the most derived first, so
    * that the first one whose type an object has is the most specific.
    */
  private def membersOf(v: ValueType): Seq[ClassDef] = v match {
    case ValueType.Impl(n) => Seq(model.classByImpl(n))
    case ValueType.Interface(n) =>
      model.classes.filter(c => c.implName.isDefined && (c.name == n || c.ancestors.contains(n)))
        .sortBy(-_.ancestors.size)
    case _ => Nil
  }

  private def uriOf(c: ClassDef): String = classViews(c.name).uriStr

  // --- Values ---

  /** Returns how to write and read the values of a slot, or why that isn't possible. */
  private def conversionOf(slot: Slot): Either[String, Conversion] =
    lostRange(slot).toLeft(()).flatMap(_ => conversionOf(slot.view, slot.field.valueType))

  /** Returns why the RDF of a slot with `any_of` or `exactly_one_of` ranges can't be told from the
    * Scala value, or None if it can. The field has the type of the slot's own `range`, so a
    * `String` can stand for the integer 5.
    */
  private def lostRange(slot: Slot): Option[String] = {
    val ranges = slot.view.rangeAlternatives
    Option.unless(ranges.forall(sameConversion(_, slot.view))) {
      val names = ranges.flatMap(_.slotView.slot.range).map(r => s"'${r.value}'").mkString(" or ")
      s"the type of its field is ${slot.field.valueType.scalaType}, but its values are of $names"
    }
  }

  private def sameConversion(a: AttributeView, b: AttributeView): Boolean = (a, b) match {
    case (a: TypeAttributeView, b: TypeAttributeView) =>
      a.typeView.uriStr == b.typeView.uriStr && a.subjectType == b.subjectType &&
      a.typeView.runtimeType == b.typeView.runtimeType && !a.typeView.isUnion &&
      !b.typeView.isUnion
    case (a: EnumAttributeView, b: EnumAttributeView) => a.enumView.name == b.enumView.name
    case (a: ClassInlineAttributeView, b: ClassInlineAttributeView) =>
      a.classView.ancestorsWithSelf.exists(_.name == b.classView.name)
    case (a: ClassReferenceAttributeView, b: ClassReferenceAttributeView) =>
      sameConversion(a.identifierView, b.identifierView)
    case _ => false
  }

  private def conversionOf(view: AttributeView, v: ValueType): Either[String, Conversion] =
    view match {
      case _: AnyView => Right(Conversion.Term(x => s"out.any($x)", n => s"in.any($n)"))
      case _: ClassInlineAttributeView => Right(Conversion.Obj(v))
      case r: ClassReferenceAttributeView =>
        identifierText(r.identifierView).map { id =>
          Conversion.Term(
            x => id.write(s"$x.value"),
            n => s"new ${v.scalaType}(${id.read(n)})",
          )
        }
      case e: EnumAttributeView =>
        v match {
          case ValueType.Enum(name) =>
            val meanings = e.enumView.derivedValues.map(_.uriStr)
            if (meanings.distinct.size != meanings.size)
              Left(s"two values of the enum '${e.enumView.name}' have the same meaning")
            else {
              def id: String = {
                enums.getOrElseUpdate(name, model.enumByName(name).cases.map(_._1).zip(meanings))
                ScalaModel.ident(name)
              }
              Right(Conversion.Term(x => s"write_$id($x)", n => s"read_$id($n, in)"))
            }
          case _ => Left(s"the enum '${e.enumView.name}' has no permissible values")
        }
      case t: TypeAttributeView =>
        if (!t.typeView.isUnion) scalar(t)
        else {
          val members = t.typeView.unionAlternatives.map(m => t.copy(typeView = m))
          val conversions = members.map(m => scalar(m).map(m -> _))
          conversions.collectFirst { case Left(p) => Left(p) }.getOrElse(
            union(t, conversions.collect { case Right(c) => c }),
          )
        }
    }

  private def union(
      t: TypeAttributeView,
      members: Seq[(TypeAttributeView, Conversion)],
  ): Either[String, Conversion] = {
    val terms = members.collect { case (m, c: Conversion.Term) =>
      (ScalaGenerator().typeToRuntime(m.typeView), c)
    }
    val types = terms.map(_._1).map(t => if (t == "NcName") "String" else t)
    if (terms.size != members.size)
      Left(s"the union '${t.typeView.name}' has a localized string among its members")
    else if (types.distinct.size != types.size)
      Left(s"two members of the union '${t.typeView.name}' have the same Scala type")
    else
      Right(
        Conversion.Term(
          x =>
            types.zip(terms).map { case (tpe, (_, c)) => s"case v: $tpe => ${c.write("v")}" }
              .mkString(s"($x match { ", "; ", " })"),
          n =>
            terms.map((_, c) => s"n => ${c.read("n")}").mkString(
              s"in.firstOf[${types.mkString(" | ")}]($n, ${lit(s"a value of type ${t.typeView.name}")})(",
              ", ",
              ")",
            ),
        ),
      )
  }

  private def scalar(t: TypeAttributeView): Either[String, Conversion] = {
    val tpe = t.typeView
    def unknown = Left(s"there is no RDF form for the type '${tpe.name}'")
    t.subjectType match {
      case SubjectType.uri =>
        Right(Conversion.Term(x => s"out.uri($x.original)", n => s"new Uri(in.iri($n))"))
      case SubjectType.curie =>
        Right(Conversion.Term(x => s"out.curie($x.original)", n => s"new Curie(in.curie($n))"))
      case SubjectType.uriOrCurie =>
        Right(Conversion.Term(x => s"out.uriOrCurie($x)", n => s"new Uri(in.iri($n))"))
      case SubjectType.implicitPrefix(ns) =>
        tpe.runtimeType match {
          case StringType | NcNameType =>
            Right(
              Conversion.Term(
                x => s"out.prefixed(${lit(ns)}, $x)",
                n => s"in.prefixed(${lit(ns)}, $n)",
              ),
            )
          case _ => Left(s"the type '${tpe.name}' has an implicit prefix, but isn't a string")
        }
      case SubjectType.base =>
        def datatype = iri(tpe.uriStr)
        def literal(write: String => String, read: String): Either[String, Conversion] =
          Right(
            Conversion.Term(
              x => s"new RLiteral(${write(x)}, $datatype)",
              n => read.replace("$n", s"$n, $datatype"),
            ),
          )
        tpe.runtimeType match {
          case StringType | NcNameType => literal(identity, "in.string($n)")
          case IntegerType => literal(x => s"$x.toString", "in.int($n)")
          case BooleanType => literal(x => s"$x.toString", "in.boolean($n)")
          case DecimalType => literal(x => s"$x.bigDecimal.toPlainString", "in.decimal($n)")
          case FloatType =>
            literal(x => s"ROut.floating($x.toDouble, $x.toString)", "in.float($n)")
          case DoubleType => literal(x => s"ROut.floating($x, $x.toString)", "in.double($n)")
          case DateType => literal(x => s"$x.value", "new LinkmlDate(in.string($n))")
          case TimeType => literal(x => s"$x.value", "new LinkmlTime(in.string($n))")
          case DateTimeType => literal(x => s"$x.value", "new LinkmlDateTime(in.string($n))")
          case LocalizedTextType => Right(Conversion.Text)
          case _ => unknown
        }
    }
  }

  /** Returns how the text of an identifier, as a reference has it, becomes an IRI and back. */
  private def identifierText(t: TypeAttributeView): Either[String, Conversion.Term] =
    if (t.typeView.isUnion) Left(s"the identifier of its class has the type '${t.typeView.name}'")
    else
      Right(t.subjectType match {
        case SubjectType.uri => Conversion.Term(x => s"out.uri($x)", n => s"in.iri($n)")
        case SubjectType.curie => Conversion.Term(x => s"out.curie($x)", n => s"in.curie($n)")
        case SubjectType.uriOrCurie =>
          Conversion.Term(x => s"out.uriOrCurie($x)", n => s"in.compact(in.iri($n))")
        case SubjectType.implicitPrefix(ns) =>
          Conversion.Term(
            x => s"out.prefixed(${lit(ns)}, $x)",
            n => s"in.prefixed(${lit(ns)}, $n)",
          )
        case SubjectType.base => Conversion.Term(x => s"out.resolved($x)", n => s"in.relative($n)")
      })

  /** Returns the function from an object of the type `v` to its key in a dict, or why there is
    * none.
    */
  private def keyOf(v: ValueType): Either[String, String] = {
    val c = v match {
      case ValueType.Impl(n) => model.classByImpl(n)
      case _ => model.classByName(v.scalaType)
    }
    slotsOf(c.name).find(s => s.view.slotView.slot.identifier || s.view.slotView.slot.key) match {
      case Some(Slot(f, t: TypeAttributeView)) if f.wrapper == Wrapper.Plain =>
        val x = s"x.${f.scalaName}"
        t.typeView.runtimeType match {
          case UriOrCurieType => Right(s"x => in.compact($x.original)")
          case UriType | CurieType => Right(s"x => $x.original")
          case StringType | NcNameType => Right(s"x => $x")
          case IntegerType => Right(s"x => $x.toString")
          case _ => Left(s"the key of '${c.linkmlName}' isn't a string, an integer or a URI")
        }
      case _ => Left(s"'${c.linkmlName}' has no required key")
    }
  }

  // --- Problems ---

  /** Returns why the class `c` itself can't have a codec, or None. */
  private def classProblem(c: ClassDef): Option[String] = {
    val slots = slotsOf(c.name)
    def sameUri = slots.filterNot(_.isDesignator).groupBy(_.uri).values.collectFirst {
      case s if s.sizeIs > 1 =>
        s"its slots ${s.map(x => s"'${x.field.key}'").sorted.mkString(" and ")} have the same URI"
    }
    slots.iterator.flatMap { s =>
      val problem =
        if (s.isDesignator)
          Option.when(s.field.default.isEmpty || s.field.default.contains("None"))(
            "the type designator has no value that stands for the class",
          )
        else if (s.isIdentifier && s.field.wrapper != Wrapper.Plain)
          Some("the identifier isn't a required single value")
        else
          conversionOf(s).left.toOption.orElse(s.field.wrapper match {
            case Wrapper.Dict(_) => keyOf(s.field.valueType).left.toOption
            case _ => None
          })
      problem.map(p => s"in '${c.linkmlName}.${s.field.key}', $p")
    }.nextOption().orElse(sameUri.map(p => s"in '${c.linkmlName}', $p"))
  }

  private val classProblems: Map[String, Option[String]] =
    model.classes.map(c => c.name -> classProblem(c)).toMap

  private def inlinedIn(c: ClassDef): Seq[ValueType] =
    slotsOf(c.name).collect { case Slot(f, _: ClassInlineAttributeView) => f.valueType }

  /** Returns why values of the type `v` can't have a codec, or None. Looks at every class that they
    * can hold.
    */
  private def problem(v: ValueType): Option[String] = {
    val seen = mutable.HashSet(v)
    val todo = mutable.Queue(v)
    var found: Option[String] = None
    while (found.isEmpty && todo.nonEmpty) {
      val t = todo.dequeue()
      val members = membersOf(t)
      found =
        if (members.isEmpty) Some(s"'${t.scalaType}' has no concrete classes")
        else if (members.map(uriOf).distinct.size != members.size)
          Some(s"two of the classes that a '${t.scalaType}' can be of have the same URI")
        else members.flatMap(m => classProblems(m.name)).headOption
      members.flatMap(inlinedIn).foreach(c => if (seen.add(c)) todo.enqueue(c))
    }
    found
  }

  // --- Codecs ---

  /** The object codecs to write, by type. */
  private val codecs = mutable.LinkedHashSet.empty[ValueType]
  private val pending = mutable.Queue.empty[ValueType]

  private def codecOf(v: ValueType): String = {
    if (codecs.add(v)) pending.enqueue(v)
    s"object_${ScalaModel.ident(v.scalaType)}"
  }

  private def writeSlot(s: Slot): String = {
    val x = s"x.${s.field.scalaName}"
    val pred = iri(s.uri)
    def value(v: String): String = conversionOf(s).toOption.get match {
      case Conversion.Term(write, _) => s"out.triple(s, $pred, ${write(v)})"
      case Conversion.Text => s"out.text(s, $pred, $v)"
      case Conversion.Obj(t) => s"${codecOf(t)}.writeObject(s, $pred, $v, out)"
    }
    s.field.wrapper match {
      case Wrapper.FalseByDefault if s.field.skippedDefault.contains("false") =>
        s"if ($x) ${value(x)}"
      case Wrapper.Plain | Wrapper.FalseByDefault => value(x)
      case Wrapper.Optional | Wrapper.Many => s"$x.foreach(v => ${value("v")})"
      case Wrapper.Dict(_) => s"$x.valuesIterator.foreach(v => ${value("v")})"
    }
  }

  /** Returns the expression that reads the field of `s` from the object at `s`. */
  private def readSlot(slot: Slot): String = {
    val f = slot.field
    val pred = iri(slot.uri)
    if (slot.isDesignator) f.default.get
    else if (!slot.isProperty) {
      val Conversion.Term(_, read) = conversionOf(slot).toOption.get: @unchecked
      read("s")
    } else {
      val required = f.mustBePresent
      def withRead(read: String => String): String = f.wrapper.shape match {
        case Shape.One =>
          if (required) s"in.one(s, $pred)(n => ${read("n")})"
          else s"in.oneOr(s, $pred, ${f.default.get})(n => ${read("n")})"
        case Shape.Opt =>
          s"in.option(s, $pred, $required, ${f.default.getOrElse("None")})(n => ${read("n")})"
        case Shape.Many => s"in.many(s, $pred, $required)(n => ${read("n")})"
        case Shape.Dict =>
          s"in.dict(s, $pred, $required)(n => ${read("n")})(${keyOf(f.valueType).toOption.get})"
      }
      conversionOf(slot).toOption.get match {
        case Conversion.Term(_, read) => withRead(read)
        case Conversion.Obj(t) => withRead(n => s"${codecOf(t)}.readObject($n, in)")
        case Conversion.Text =>
          f.wrapper.shape match {
            case Shape.One if f.default.isEmpty => s"in.oneText(s, $pred)"
            case Shape.One =>
              s"in.optionText(s, $pred, $required, Some(${f.default.get})).get"
            case Shape.Opt =>
              s"in.optionText(s, $pred, $required, ${f.default.getOrElse("None")})"
            case _ => s"in.manyTexts(s, $pred, $required)"
          }
      }
    }
  }

  private def writeCodec(v: ValueType): String = {
    val members = membersOf(v)
    val types = members.map(m => iri(uriOf(m))).mkString("Seq(", ", ", ")")
    val header =
      s"  private object ${codecOf(v)} extends RObject[${v.scalaType}](context, $types, inlining) {\n"
    val body = v match {
      case ValueType.Impl(n) => classBody(model.classByImpl(n), n)
      case _ => interfaceBody(v.scalaType, members)
    }
    s"$header$body  }\n\n"
  }

  private def classBody(c: ClassDef, impl: String): String = {
    val slots = slotsOf(c.name)
    val tpe = iri(uriOf(c))
    val id = slots.find(_.isIdentifier)
    val node = id.fold("null") { s =>
      if (s.isIri) {
        val Conversion.Term(write, _) = conversionOf(s).toOption.get: @unchecked
        write(s"x.${s.field.scalaName}")
      } else s"out.resolved(x.${s.field.scalaName}.toString)"
    }
    val properties = slots.filter(_.isProperty)
    val writes = properties.map(s => s"      ${writeSlot(s)}\n").mkString
    val known =
      if (c.extraSlotsAllowed) "null"
      else slots.filterNot(_.isDesignator).map(s => iri(s.uri)).distinct.mkString("Set(", ", ", ")")
    val checkId = id.filter(_.isIri).fold("")(s => s"      in.checkIdentifier(s, ${iri(s.uri)})\n")
    val reads = slots.map(s => s"        ${s.field.scalaName} = ${readSlot(s)},\n").mkString
    s"""    private val properties: Set[RIri] = $known
       |    override def iriOrNull(x: $impl, out: ROut): RIri = $node
       |    override def writeProperties(x: $impl, s: RResource, out: ROut): Unit = {
       |      out.triple(s, RRdf.`type`, $tpe)
       |$writes    }
       |    override def readProperties(s: RResource, in: RIn): $impl = {
       |      in.check(s, $tpe, properties)
       |$checkId      new $impl(
       |$reads      )
       |    }
       |""".stripMargin
  }

  private def interfaceBody(name: String, members: Seq[ClassDef]): String = {
    def cases(call: (String, String) => String): String = members.map { m =>
      val impl = ValueType.Impl(m.implName.get)
      s"      case x: ${impl.scalaType} => ${call(codecOf(impl), "x")}\n"
    }.mkString
    // The interface isn't sealed, so it can have other implementations
    val other =
      s"""      case _ => throw new REncodeError(s"Unknown implementation of $name: $$x")\n"""
    val reads = members.map { m =>
      s"      if (in.hasType(s, ${iri(uriOf(m))})) " +
        s"${codecOf(ValueType.Impl(m.implName.get))}.readProperties(s, in)\n      else "
    }.mkString.replace("else       if", "else if")
    s"""    override def iriOrNull(x: $name, out: ROut): RIri = x match {
       |${cases((c, x) => s"$c.iriOrNull($x, out)")}$other    }
       |    override def writeProperties(x: $name, s: RResource, out: ROut): Unit = x match {
       |${cases((c, x) => s"$c.writeProperties($x, s, out)")}$other    }
       |    override def readProperties(s: RResource, in: RIn): $name =
       |${reads}in.wrongType(s, ${members.map(m => iri(uriOf(m))).mkString(", ")})
       |""".stripMargin
  }

  private def writeEnum(name: String, values: Seq[(String, String)]): String = {
    val id = ScalaModel.ident(name)
    val writes = values.map((o, uri) => s"    case $name.$o => ${iri(uri)}\n").mkString
    val reads = values.map((o, uri) => s"    case `${iri(uri)}` => $name.$o\n").mkString
    s"""  private def write_$id(x: $name): RIri = x match {
       |$writes  }
       |
       |  private def read_$id(n: RNode, in: RIn): $name = n match {
       |$reads    case _ => in.unexpected(n, ${lit(s"a value of the enum $name")})
       |  }
       |
       |""".stripMargin
  }

  // --- The file ---

  /** The prefixes that the root schema declares, and its default namespace. */
  private def prefixes: Seq[(String, String)] = {
    val declared = sv.root.prefixes.values.map(p => p.prefixPrefix -> p.prefixReference.original)
    val emitted =
      sv.root.emitPrefixes.flatMap(p => Option(sv.rootPrefixes.namespaceOrNull(p)).map(p -> _))
    (declared.toSeq ++ emitted :+ ("" -> sv.getDefaultPrefix(sv.root))).distinctBy(_._1)
      .distinctBy(_._2)
  }

  def write(): String = {
    val public = new StringBuilder
    def skipped(tpe: String, why: String): Unit =
      public.append(s"  // No codec for $tpe: $why\n\n")
    def entry(tpe: String, codec: String): Unit =
      public.append(
        s"  implicit lazy val ${Derivation.valueName(tpe, "RdfCodec")}: RObject[$tpe] = $codec\n\n",
      )

    val document = model.document.map { d =>
      (
        d.name,
        d.element,
        d.wrapper match {
          case Wrapper.Optional => Right(s"RCodec.optional(${codecOf(d.element)})")
          case Wrapper.Dict(_) =>
            keyOf(d.element).map { key =>
              s"RCodec.mapped(RCodec.many(${codecOf(d.element)}))((all, in) => " +
                s"new ${d.name}(in.byKey(all)($key)))(_.entries.values.toSeq)"
            }
          case _ => Right(s"RCodec.many(${codecOf(d.element)})")
        },
      )
    }
    // `codecOf` queued the element, which is only written if it has no problem
    codecs.clear()
    pending.clear()

    val rootType = document.map((name, element, codec) =>
      (name, problem(element).toLeft(()).flatMap(_ => codec)),
    )
      .orElse(model.treeRoot.map(t => (t.scalaType, problem(t).toLeft(()).map(_ => ""))))
    rootType.foreach {
      case (tpe, Left(why)) => skipped(s"the document type $tpe", why)
      case (tpe, Right(codec)) =>
        val value = if (codec.isEmpty) codecOf(model.treeRoot.get) else codec
        public.append(
          s"""  /** The codec of a whole document. */
             |  lazy val rootCodec: RCodec[$tpe] = $value
             |
             |""".stripMargin,
        )
    }
    document.foreach((_, element, codec) =>
      if (problem(element).isEmpty && codec.isRight) codecOf(element),
    )
    val types = model.classes.flatMap { c =>
      c.implName.map(ValueType.Impl(_)).toSeq ++
        Option.when(c.designator.isDefined)(ValueType.Interface(c.name))
    }
    types.foreach { t =>
      problem(t) match {
        case Some(why) => skipped(t.scalaType, why)
        case None => entry(t.scalaType, codecOf(t))
      }
    }

    val objects = new StringBuilder
    while (pending.nonEmpty) objects.append(writeCodec(pending.dequeue()))
    val enumCode = enums.map(writeEnum).mkString
    val inlining = model.classes.flatMap(c => slotsOf(c.name))
      .collect { case s @ Slot(_, _: ClassInlineAttributeView) => iri(s.uri) }.distinct
    val code = s"$objects$enumCode"
    val constants = iris.map((value, name) => s"  private val $name = new RIri(${lit(value)})\n")
    val context = prefixes.map((p, ns) => s"      ${lit(p)} -> ${lit(ns)},\n").mkString

    val body =
      s"""  private val context = RContext(
         |    Seq(
         |$context    ),
         |  )
         |
         |$public${constants.mkString}
         |  /** The properties whose values are inlined objects. */
         |  private lazy val inlining: Set[RIri] = Set(${inlining.mkString(", ")})
         |
         |$code""".stripMargin
    // Imports only what the code uses, so that `-Wunused:imports` doesn't warn
    def used(pkg: String, names: (String, String)*): String = {
      val found = names.collect {
        case (n, alias) if s"\\b$alias\\b".r.findFirstIn(body).isDefined => s"$n as $alias"
      }
      if (found.isEmpty) "" else found.mkString(s"import $pkg.{", ", ", "}\n")
    }
    val runtime =
      if ("\\b(Uri|Curie|Reference|Linkml\\w+)\\b".r.findFirstIn(body).isDefined)
        "import eu.neverblink.linkml.runtime.*\n"
      else ""
    val imports = used(
      "eu.neverblink.linkml.rdf",
      "Iri" -> "RIri",
      "Literal" -> "RLiteral",
      "Node" -> "RNode",
      "Rdf" -> "RRdf",
      "Resource" -> "RResource",
    ) + used(
      "eu.neverblink.linkml.rdf.codec",
      "RdfCodec" -> "RCodec",
      "RdfContext" -> "RContext",
      "RdfDataReader" -> "RIn",
      "RdfDataWriter" -> "ROut",
      "RdfEncodeError" -> "REncodeError",
      "RdfObjectCodec" -> "RObject",
    ) + runtime
    s"""package ${model.pkg}
       |
       |$imports
       |/** RDF codecs for the classes of the `${model.schemaName}` schema. */
       |object $objectName {
       |$body}
       |""".stripMargin
  }
}

private object RdfCodecWriter {

  /** How the values of a slot are written to `out` and read from a node with `in`. */
  enum Conversion {

    /** One RDF term. `write` makes the expression of the term of a value, and `read` the expression
      * of the value of a node.
      */
    case Term(write: String => String, read: String => String)

    /** Literals in different languages. */
    case Text

    /** An inlined object of the type `v`. */
    case Obj(v: ValueType)
  }
}
