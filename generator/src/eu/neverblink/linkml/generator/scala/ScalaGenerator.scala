package eu.neverblink.linkml.generator.scala

import java.util.Locale
import eu.neverblink.linkml.generator.options.{ScalaErrorHandling, ScalaGeneratorOptions}
import eu.neverblink.linkml.generator.util.*
import eu.neverblink.linkml.generator.util.metadataLanguage
import eu.neverblink.linkml.metamodel.*
import eu.neverblink.linkml.runtime.*
import eu.neverblink.linkml.runtime.FastUtils.*
import eu.neverblink.linkml.schemaview.*
import eu.neverblink.linkml.schemaview.expression.StringInterpolationExpression
import fastparse.Parsed
import java.lang
import scala.collection.mutable

final class ScalaGenerator(using sv: SchemaView) extends ScalaRenamer {
  import ScalaGenerator.*
  import CombineFunction.*

  /** Whether a class is generated as a single case class named after it, with no separate interface
    * and `...Impl` case class. Only concrete classes without children qualify, and only when
    * [[ScalaGeneratorOptions.skipLeafInterfaces]] is on.
    */
  private def isCaseClassOnly(classView: ClassView, options: ScalaGeneratorOptions): Boolean =
    options.skipLeafInterfaces && classView.isConcrete &&
      !classView.hasDescendants

  /** Name of the Scala class that holds the instances of a concrete LinkML class. */
  private def implName(classView: ClassView, options: ScalaGeneratorOptions): String = {
    val name = className(classView)
    if isCaseClassOnly(classView, options) then name else name.concat("Impl")
  }

  /** The `@typeDesignator` annotation for a class. It lists the implementations of the class, so
    * that codecs can pick one by the designator value.
    *
    * None if the class is not a
    * [[eu.neverblink.linkml.schemaview.ClassView.isTypeDesignatorUnion type designator union]].
    * Also None if the designator's range has no values that name classes, such as `integer`.
    */
  private def typeDesignatorAnnotation(
      classView: ClassView,
      options: ScalaGeneratorOptions,
  ): Option[String] =
    typeDesignatorParts(classView, options).mapFast { (key, members) =>
      members.map { member =>
        val args = member.range match {
          case UriType => member.values.map(v => s"Uri(${scalaStringLiteral(v)})")
          case CurieType => member.values.map(v => s"Curie(${scalaStringLiteral(v)})")
          case UriOrCurieType =>
            // The URI and the CURIE are the same when no prefix shortens the URI, so there may be
            // no CURIE.
            s"Uri(${scalaStringLiteral(member.values.head)})" +:
              member.values.drop(1).map(v => s"Curie(${scalaStringLiteral(v)})")
          case _ => member.values.map(scalaStringLiteral)
        }
        s"typeDesignator.Member(classOf[${member.impl}], ${args.mkString(", ")}),"
      }.mkString(s"@typeDesignator(\n  ${scalaStringLiteral(key)},\n  ", "\n  ", "\n)")
    }

  /** One implementation in a `@typeDesignator` annotation.
    *
    * @param impl
    *   the case class of the implementation
    * @param range
    *   the runtime type of the designator slot, or null if its range is not a type
    * @param values
    *   the designator values that select it, in the order of the annotation
    */
  private final case class DesignatorMember(
      impl: String,
      range: RuntimeType | Null,
      values: Seq[String],
  )

  /** Returns the key of the designator slot of a class and its implementations, in the order of the
    * `@typeDesignator` annotation. None in the same cases as [[typeDesignatorAnnotation]].
    */
  private def typeDesignatorParts(
      classView: ClassView,
      options: ScalaGeneratorOptions,
  ): Option[(String, Seq[DesignatorMember])] =
    if (classView.isTypeDesignatorUnion) {
      classView.typeDesignatorView.flatMapFast { designator =>
        val members = classView.typeDesignatorMembers
        if (members.forall(_.typeDesignatorValues.nonEmpty)) {
          val range = designator match {
            case tav: TypeAttributeView => tav.typeView.runtimeType
            case _ => null
          }
          Some(
            designator.slotView.aliasedName -> members.map { member =>
              val impl = implName(member, options)
              val values = member.typeDesignatorValues
              val count = if range == UriOrCurieType then 2 else 1 // The URI and the CURIE
              DesignatorMember(impl, range, values.take(count))
            },
          )
        } else None
      }
    } else None

  /** Generate Scala counterparts of all LinkML model elements: Classes, Types and Enums, and the
    * type of a whole document when the tree root has a `tree_root_as` other than `plain`.
    * @param options
    *   What to generate. See [[ScalaGeneratorOptions]].
    * @param inferMethods
    *   Whether each class gets an `infer()` method. Turn it off when other generated code does the
    *   inference.
    * @return
    *   Tuples of form (file name, file content) for all elements in the LinkML model
    */
  def generate(
      options: ScalaGeneratorOptions = ScalaGeneratorOptions(),
      inferMethods: Boolean = true,
  ): Iterable[(String, String)] = {
    PackageName.check(options.`package`, PackageName.Language.Scala)
    val header = GeneratedHeader("//") + "\n"
    val files = Vector.newBuilder[(String, String)]
    val fileNames = mutable.HashSet.empty[String]
    def add(file: (String, String)): Unit = {
      fileNames.addOne(file._1.toLowerCase(Locale.ROOT))
      files.addOne((file._1, header.concat(file._2)))
    }
    generateClasses(options, inferMethods).foreach(add)
    generateEnums(options).foreach(add)
    generateTypeDefinitions(options).foreach(add)
    generateFunctions(options).foreachFast(add)
    if (options.generateEmitPrefixes) generateEmitPrefixes(options.`package`).foreachFast(add)
    val root = sv.treeRoot.orNullFast
    if (root ne null) {
      // A name that another file already has gets underscores at the end until it is free. Names
      // are compared ignoring case, as macOS and Windows compare file names.
      var name = documentTypeName(sv)
      while (fileNames.contains(name.toLowerCase(Locale.ROOT).concat(".scala")))
        name = name.concat("_")
      val document = generateDocument(root, name, options)
      if (document ne null) files.addOne((name.concat(".scala"), header.concat(document)))
    }
    files.result()
  }

  /** Returns the classes, enums and document type that [[generate]] generates, as a [[ScalaModel]].
    *
    * @throws IllegalStateException
    *   if the type of a field in the model differs from the type that [[generate]] prints for it,
    *   which is a bug in this generator
    */
  def model(options: ScalaGeneratorOptions = ScalaGeneratorOptions()): ScalaModel = {
    import ScalaModel as M
    PackageName.check(options.`package`, PackageName.Language.Scala)
    val classes = sv.sortedClasses.filterNot(_.isAny).map { classView =>
      val collectionForm = CollectionForm.of(classView)
      val fields = classView.sortedNarrowedAttributeViews.map { attribute =>
        val printed = makeScalaField(attribute, collectionForm, classView, options)
        val annotations = printed.annotations
        val wrapper = InlineType(shapeOf(attribute)) match {
          case InlineType.plain => M.Wrapper.Plain
          case InlineType.optional
              if isPlainBoolean(attribute.slotView, baseRange(attribute, options).scalaType) =>
            M.Wrapper.FalseByDefault
          case InlineType.optional => M.Wrapper.Optional
          case InlineType.list => M.Wrapper.Many
          case InlineType.dict(form) => dictWrapper(form)
        }
        val field = M.Field(
          scalaName = printed.name,
          key = attribute.slotView.aliasedName,
          valueType = valueTypeOf(attribute, options),
          wrapper = wrapper,
          role =
            if annotations.contains("@id") then M.Role.Id
            else if annotations.contains("@value") then M.Role.Value
            else M.Role.Regular,
          default = printed.default,
          serializeDefault = annotations.contains("@serializeDefault"),
          required = annotations.contains("@required"),
          rank = attribute.slotView.slot.rank,
        )
        if (field.scalaType != printed.typeName) {
          throw IllegalStateException(
            s"The model of '${classView.name}.${attribute.slotView.name}' has type " +
              s"'${field.scalaType}', but the field is printed as '${printed.typeName}'",
          )
        }
        field
      }
      M.ClassDef(
        name = className(classView),
        linkmlName = classView.name,
        implName = Option.when(classView.isConcrete)(implName(classView, options)),
        fields = fields,
        extraSlotsAllowed = classView.allowsExtraSlots,
        inferred = makeInferredFields(classView, options, receiver = "x").map { f =>
          M.Inferred(f.name, f.slotName, f.optional, f.expression)
        },
        ancestors = classView.ancestorsWithSelf.iterator.filterNot(_ eq classView)
          .map(className).toSeq.distinct,
        designator = typeDesignatorParts(classView, options).mapFast { (key, members) =>
          M.Designator(key, members.map(m => (m.impl, m.values)))
        },
      )
    }
    val enums = sv.enums.values.toSeq.filter(ScalaGenerator.definesEnum).map { ev =>
      M.EnumDef(
        enumName(ev),
        ev.derivedValues.map(v => (permissibleValueName(ev, v.pv), v.aliasedName)),
      )
    }
    val root = sv.treeRoot.filterNot(_.isAny)
    // As in `generateDocument`, the codec can read the interface only if it has `@typeDesignator`
    def elementOf(cv: ClassView): Option[M.ValueType] =
      if (typeDesignatorParts(cv, options).isDefined) Some(M.ValueType.Interface(className(cv)))
      else if (cv.isConcrete) Some(M.ValueType.Impl(implName(cv, options)))
      else None
    val document = root.flatMapFast { r =>
      val wrapper = r.treeRootInlineType(None) match {
        case InlineType.plain => None
        case InlineType.optional => Some(M.Wrapper.Optional)
        case InlineType.list => Some(M.Wrapper.Many)
        case InlineType.dict(form) => Some(dictWrapper(form))
      }
      wrapper.flatMapFast(w => elementOf(r).mapFast(e => M.Document(documentName(options), e, w)))
    }
    ScalaModel(
      options.`package`,
      sv.root.name,
      schemaTypeName(sv),
      classes.toSeq,
      enums,
      root.mapFast(r => elementOf(r).getOrElseFast(M.ValueType.Interface(className(r)))),
      document,
    )
  }

  /** Returns the [[ScalaModel.Wrapper]] of a field or document in the dict form [[form]]. */
  private def dictWrapper(form: CollectionForm): ScalaModel.Wrapper = form match {
    case _: CollectionForm.SimpleDict => ScalaModel.Wrapper.Dict(ScalaModel.DictForm.Simple)
    case _ => ScalaModel.Wrapper.Dict(ScalaModel.DictForm.Compact)
  }

  /** Returns the name that [[generate]] gives the document type. */
  private def documentName(options: ScalaGeneratorOptions): String = {
    val fileNames = mutable.HashSet.empty[String]
    fileNames.addAll(fileNamesBeforeDocument(options).map(_.toLowerCase(Locale.ROOT)))
    var name = documentTypeName(sv)
    while (fileNames.contains(name.toLowerCase(Locale.ROOT).concat(".scala")))
      name = name.concat("_")
    name
  }

  /** Returns the names of the files that [[generate]] generates before the document type. */
  private def fileNamesBeforeDocument(options: ScalaGeneratorOptions): Seq[String] =
    sv.classes.values.filterNot(_.isAny).map(cv => className(cv).concat(".scala")).toSeq ++
      sv.enums.values.filter(ScalaGenerator.definesEnum).map(ev => enumName(ev).concat(".scala")) ++
      sv.types.values.filterNot(_.isPrimitive).map(tv => typeName(tv).concat(".scala")) ++
      Option.when(sv.functions.nonEmpty)(functionsTraitName(sv).concat(".scala")) ++
      Option.when(options.generateEmitPrefixes && sv.root.emitPrefixes.nonEmpty)("Prefixes.scala")

  /** Returns the [[ScalaModel.ValueType]] of an attribute, matching the type that [[baseRange]]
    * prints.
    */
  private def valueTypeOf(
      attribute: AttributeView,
      options: ScalaGeneratorOptions,
  ): ScalaModel.ValueType = {
    import ScalaModel.ValueType as V
    attribute match {
      case AnyView(_, _) => V.Scalar(ScalaModel.Builtin.Any)
      case ClassInlineAttributeView(_, _, classView, _) =>
        if (classView.isConcrete && !classView.isTypeDesignatorUnion)
          V.Impl(implName(classView, options))
        else V.Interface(className(classView))
      case ClassReferenceAttributeView(_, _, classView, _) => V.Ref(className(classView))
      case TypeAttributeView(_, _, typeView) =>
        runtimeValueType(typeView, Option.unless(typeView.isPrimitive)(typeName(typeView)))
      case EnumAttributeView(_, _, enumView) =>
        if (!ScalaGenerator.definesEnum(enumView)) V.Scalar(ScalaModel.Builtin.Str)
        else V.Enum(enumName(enumView))
    }
  }

  /** Returns the [[ScalaModel.ValueType]] of a type, matching the type that [[typeToRuntime]]
    * prints.
    */
  private def runtimeValueType(tv: TypeView, alias: Option[String]): ScalaModel.ValueType = {
    import ScalaModel.Builtin as S
    if (tv.isUnion) {
      ScalaModel.ValueType.Union(
        tv.unionAlternatives
          .map(m => runtimeValueType(m, Option.unless(m.isPrimitive)(typeName(m))))
          .distinctBy(_.scalaType),
        alias,
      )
    } else {
      val scalar = tv.runtimeType match {
        case StringType => S.Str
        case IntegerType => S.Int32
        case FloatType => S.Float32
        case DoubleType => S.Float64
        case BooleanType => S.Bool
        case DecimalType => S.Decimal
        case AnyType => S.Any
        case DateType => S.Date
        case DateTimeType => S.DateTime
        case TimeType => S.Time
        case UriOrCurieType => S.UriOrCurie
        case UriType => S.Uri
        case CurieType => S.Curie
        case NcNameType => S.NcName
        case LocalizedTextType => S.Text
        case UnknownType => S.Unknown(tv.derivedType.base.getOrElseFast("Unknown"))
      }
      ScalaModel.ValueType.Scalar(scalar, alias)
    }
  }

  /** Generates the file with the type of a whole document: an `Option` or `Seq` of the class that
    * holds the tree root's instances, or a class with one `Map` field of them, marked with the dict
    * form. `LinkmlYamlCodec.derived` reads and writes it.
    *
    * @param name
    *   the name of the document type
    * @return
    *   the content of the file, or null if `tree_root_as` is `plain`, if the tree root is
    *   `linkml:Any` (no class is generated for it), or if it is abstract or a mixin and has no type
    *   designator whose values name classes
    */
  private def generateDocument(
      root: ClassView,
      name: String,
      options: ScalaGeneratorOptions,
  ): String = {
    // Read `tree_root_as` first, so that a bad value is an error for an abstract tree root too
    val inlineType = root.treeRootInlineType(None)
    val collection = inlineType match {
      case _: InlineType.plain.type => return null
      case _: InlineType.optional.type => "Option["
      case _: InlineType.list.type => "Seq["
      case _ => null
    }
    // The codec can read the interface only if it has `@typeDesignator`
    val element =
      if (root.isAny) return null
      else if (typeDesignatorAnnotation(root, options).isDefined) className(root)
      else if (root.isConcrete) implName(root, options)
      else return null
    val sb = java.lang.StringBuilder(256)
    sb.append("package ").append(options.`package`).append("\n\n")
    if (collection eq null) sb.append("import eu.neverblink.linkml.runtime.*\n\n")
    val description = docText(TreeRootDocument.description(root, inlineType))
    sb.append("/** ").append(description).append(" */\n")
    if (collection ne null) {
      sb.append("type ").append(name).append(" = ").append(collection).append(element)
        .append("]\n")
    } else {
      // A type alias of a `Map` can't say which dict form to read and write, but a field can
      val form = inlineType match {
        case d: InlineType.dict if d.form.isInstanceOf[CollectionForm.SimpleDict] => "@simpleDict"
        case _ => "@compactDict"
      }
      sb.append("@flatten\nfinal case class ").append(name).append('(').append(form)
        .append(" entries: Map[String, ").append(element).append("])\n")
    }
    sb.toString
  }

  /** Generate Scala counterparts of LinkML classes: case class implementations for instantiable
    * classes, abstract class interfaces for non-mixin classes, traits for mixins, with LinkML
    * inheritance modeled in abstract classes and traits. Instantiable classes without children
    * become a single case class when [[ScalaGeneratorOptions.skipLeafInterfaces]] is on.
    * @return
    *   Tuples of form (file name, file content) for all LinkML classes
    */
  private def generateClasses(
      options: ScalaGeneratorOptions,
      inferMethods: Boolean,
  ): Iterable[(String, String)] = {
    sv.classes.values.flatMap { classView =>
      // Let's treat linkml:Any as a built-in: no type aliasing
      if classView.isAny then None
      else {
        val cls = classView.cls
        val collectionForm = CollectionForm.of(classView)
        // The interface declares the slots that the class lists or changes itself
        val interfaceFields = Set.newBuilder[String]
        val scalaFields = for attribute <- classView.sortedNarrowedAttributeViews yield {
          val field = makeScalaField(attribute, collectionForm, classView, options)
          val name = attribute.slotView.name
          if (
            cls.slotUsage.contains(name) || cls.attributes.contains(name) ||
            cls.slots.exists(_.value == name)
          ) interfaceFields.addOne(field.name)
          field
        }
        val caseClassOnly = isCaseClassOnly(classView, options)
        val shouldBeTrait =
          cls.mixin || classView.uriStr == "https://w3id.org/linkml/EnumExpression"
        val isSlotDefinitionClass = classView.uriStr == "https://w3id.org/linkml/SlotDefinition"
        val name = className(classView)
        Some(
          name.concat(".scala") -> ScalaClassInfo(
            name,
            options.`package`,
            scalaFields,
            (cls.isA ++ cls.mixins).map(ref => className(sv.classes(ref.value))).toSeq,
            interfaceFields.result(),
            !classView.isConcrete,
            caseClassOnly,
            shouldBeTrait,
            isSlotDefinitionClass,
            makeInferredFields(classView, options),
            inferMethods,
            // Data matching `range_expression` has to be allowed, but is not checked against it.
            classView.allowsExtraSlots,
            typeDesignatorAnnotation(classView, options),
            ScalaDoc(classView.materialize, classView.definingSchema.id, options),
          ).print,
        )
      }
    }
  }

  /** Generate Scala counterparts of regular (static) LinkML enums.
    * @return
    *   Tuples of form (file name, file content) for all LinkML classes
    */
  private def generateEnums(options: ScalaGeneratorOptions): Iterable[(String, String)] =
    sv.enums.values.flatMap { ev =>
      val en = ev._enum
      if (!ScalaGenerator.definesEnum(ev)) None
      else {
        val name = enumName(ev)
        val enumCases = ev.derivedValues.map(v =>
          ScalaEnumCase(
            caseName = v.aliasedName,
            objectName = permissibleValueName(ev, v.pv),
            enumName = name,
            doc = ScalaDoc(v.pv, ev.definingSchema.id, options),
          ),
        )
        val enumInfo =
          ScalaEnumInfo(
            name,
            options.`package`,
            enumCases,
            !en.`abstract`,
            en.mixin,
            ScalaDoc(en, ev.definingSchema.id, options),
          )
            .generate()
        Some(name.concat(".scala") -> enumInfo)
      }
    }

  /** The functions of the schema, as one trait with a method for each. The trait is named after the
    * schema, such as `SearchFunctions`.
    */
  private def generateFunctions(options: ScalaGeneratorOptions): Option[(String, String)] = {
    if (sv.functions.isEmpty) return None
    val functions = sv.functions.values.toVector.sortBy(fv => sv.elementOrder(fv.function))
    val name = functionsTraitName(sv)
    val errorClasses =
      if (options.errorHandling != ScalaErrorHandling.Annotation) Vector.empty
      else functions.flatMap(_.errors).distinctBy(_.name).sortBy(cv => sv.elementOrder(cv.cls))
    val exceptions = errorClasses.map { cv =>
      val doc = ScalaDoc(
        s"The error `${cv.name}`, thrown by a function that lists it in its `errors`.",
        Seq("From schema: ".concat(cv.definingSchema.id.original)),
        Nil,
        Nil,
        Nil,
      )
      s"${doc.print}final case class ${exceptionName(cv)}(error: ${valueType(cv)})\n" +
        "    extends RuntimeException"
    }
    val traitDoc = ScalaDoc(
      s"The functions of the `${sv.root.name}` schema.",
      Seq("From schema: ".concat(sv.root.id.original)),
      Nil,
      Nil,
      Nil,
    )
    val methods = functions.map(fv => generateFunction(fv, options)).mkString("\n\n")
    val body = (exceptions :+ s"${traitDoc.print}trait $name {\n$methods\n}").mkString("\n\n")
    Some(
      name.concat(".scala") -> margin"""package ${options.`package`}
         |
         |import eu.neverblink.linkml.runtime.*
         |
         |$body
         |""",
    )
  }

  private def generateFunction(fv: FunctionView, options: ScalaGeneratorOptions): String = {
    val parameters = fv.parameters.foldFast(Seq.empty[ScalaField]) { cv =>
      val collectionForm = CollectionForm.of(cv)
      cv.sortedAttributeViews.map(av => makeScalaField(av, collectionForm, cv, options))
    }
    val arguments = parameters.map { field =>
      field.default.foldFast(s"${field.name}: ${field.typeName}")(d =>
        s"${field.name}: ${field.typeName} = $d",
      )
    }
    val valueReturned = fv.returns.foldFast("Unit") {
      case cv: ClassView => valueType(cv)
      case tv: TypeView => if (tv.isPrimitive) typeToRuntime(tv) else typeName(tv)
      case ev: EnumView => if (ScalaGenerator.definesEnum(ev)) enumName(ev) else "String"
      case _ => "LinkmlAny" // should not happen
    }
    val onEither = options.errorHandling == ScalaErrorHandling.Either && fv.errors.nonEmpty
    val returnType =
      if (!onEither) valueReturned
      else s"Either[${fv.errors.map(valueType).mkString(" | ")}, $valueReturned]"
    val doc = ScalaDoc(fv.function, fv.definingSchema.id, options)
      .withParams(parameters.map(field => (field.name, field.doc.main)))
    val throws =
      if (options.errorHandling != ScalaErrorHandling.Annotation) ""
      else fv.errors.map(cv => s"  @throws[${exceptionName(cv)}]\n").mkString
    // One argument per line
    val argumentList =
      if (arguments.isEmpty) "()"
      else arguments.mkString("(\n      ", ",\n      ", ",\n  )")
    val signature = s"  def ${functionName(fv)}$argumentList: $returnType"
    val docLines = doc.print.linesIterator.map("  ".concat).mkString("\n")
    s"$docLines\n$throws$signature"
  }

  /** The Scala name of [[cv]] where a value of it is returned or stored, such as a function's
    * return type.
    */
  private def valueType(cv: ClassView): String =
    if (cv.isAny) "LinkmlAny" else className(cv)

  private def generateEmitPrefixes(pkg: String): Option[(String, String)] = {
    if sv.root.emitPrefixes.isEmpty then return None

    val sb = java.lang.StringBuilder()
    sv.root.emitPrefixes.foreach { prefix =>
      val uri = sv.rootPrefixes.namespaceOrNull(prefix)
      if (uri eq null) sys.error(s"Unknown prefix to emit: $prefix")
      sb.append('"').append(prefix).append("\" -> \"").append(uri).append("\",\n")
    }
    val prefixes = sb.toString
    Some(
      "Prefixes.scala" ->
        indentMargin"""package $pkg
           |
           |/** Prefixes emitted from the `emit_prefixes` schema slot.
           |  */
           |object Prefixes {
           |  val map: Map[String, String] = Map(
           |    $prefixes
           |  )
           |}
           |""",
    )
  }

  /** Generate type aliases for schema type definitions. Skips aliases for types defined in
    * linkml:types and points to the runtime classes directly.
    */
  private def generateTypeDefinitions(
      options: ScalaGeneratorOptions,
  ): Iterable[(String, String)] = {
    sv.types.values.collect {
      case tv if !tv.isPrimitive =>
        val name = typeName(tv)
        s"$name.scala" -> typeDef(
          options.`package`,
          name,
          typeToRuntime(tv),
          ScalaDoc(tv._type, tv.definingSchema.id, options),
        )
    }
  }

  /** Generate a type alias for custom types and classes with the linkml:Any class URI, aliasing
    * them to [[typeRange]].
    *
    * @param pkg
    *   Package to generate file in
    * @param typeName
    *   Name of the type/class to alias
    * @param typeRange
    *   Name of the type/class to alias to
    */
  private def typeDef(pkg: String, typeName: String, typeRange: String, doc: ScalaDoc): String = {
    margin"""package $pkg
       |
       |import eu.neverblink.linkml.runtime.*
       |${doc.print}
       |type $typeName = $typeRange
       |"""
  }

  def typeToRuntime(tv: TypeView): String =
    if tv.isUnion then
      // Duplicates collapse, as the same Scala type can stand for more than one member.
      tv.unionAlternatives.map(m => if m.isPrimitive then typeToRuntime(m) else typeName(m))
        .distinct.mkString(" | ")
    else nonUnionTypeToRuntime(tv)

  private def nonUnionTypeToRuntime(tv: TypeView): String = tv.runtimeType match {
    case StringType => "String"
    case IntegerType => "Int"
    case FloatType => "Float"
    case DoubleType => "Double"
    case BooleanType => "Boolean"
    case DecimalType => "BigDecimal"
    case AnyType => "LinkmlAny"

    case DateType => "LinkmlDate"
    case DateTimeType => "LinkmlDateTime"
    case TimeType => "LinkmlTime"

    case UriOrCurieType => "UriOrCurie"
    case UriType => "Uri"
    case CurieType => "Curie"
    case NcNameType => "NcName"
    case LocalizedTextType => "LocalizedText"
    case UnknownType => tv.derivedType.base.getOrElseFast("Unknown")
  }

  /** Translates an attribute's resolved range to the appropriate Scala type.
    *
    * @param attribute
    *   AttributeView of the slot we are generating the Scala type for
    * @return
    *   (Scala type which best represents the range, default value for the type if applicable)
    */
  private def baseRange(
      attribute: AttributeView,
      options: ScalaGeneratorOptions,
  ): (scalaType: String, baseDefault: Option[String]) = {
    attribute match {
      // Redirect classes with uri == linkml:Any to the runtime class, as by spec it's not a builtin class:
      // From https://linkml.io/linkml/schemas/advanced.html#linkml-any-type
      // "but any class in the schema can take on this roll be being declared as linkml:Any using class_uri"
      case AnyView(_, _) =>
        ("LinkmlAny", None)
      case ClassInlineAttributeView(_, _, classView, _) =>
        // Abstract classes and mixins have no case class, so the slot uses the interface type.
        // A type designator union also uses the interface type, so that the slot can hold any
        // implementation. A concrete class uses its case class. The `def` of the field uses the
        // interface type (see `interfaceRange`).
        (
          if (classView.isConcrete && !classView.isTypeDesignatorUnion) implName(classView, options)
          else className(classView),
          None,
        )
      case ClassReferenceAttributeView(_, _, classView, _) =>
        val name = className(classView)
        (s"Reference[$name]", None)
      case TypeAttributeView(slotView, _, typeView) =>
        val scalaType = if typeView.isPrimitive then typeToRuntime(typeView) else typeName(typeView)
        val default = slotView.ifAbsent(typeView).mapFast {
          case s: String => scalaStringLiteral(s)
          case v => v.toString
        }
        (scalaType, default)
      case EnumAttributeView(slotView, _, enumView) =>
        if (!ScalaGenerator.definesEnum(enumView))
          ("String", None) // fallback to String for dynamic enums
        else {
          val name = enumName(enumView)
          val default: Option[PermissibleValue] = slotView.ifAbsent(enumView)
          (name, default.mapFast(p => s"$name.${permissibleValueName(enumView, p)}"))
        }
    }
  }

  /** Create a [[TypedDefault]] containing all the type-level information for a slot's range / Scala
    * field type. Handles implicit / explicit inlines, inline styles, combining functions and
    * default values.
    * @param attribute
    *   Attribute to derive the type-level information for
    * @return
    *   The inferred [[TypedDefault]]
    */
  private def makeTypedDefault(
      attribute: AttributeView,
      options: ScalaGeneratorOptions,
  ): TypedDefault = {
    val slot = attribute.slotView
    val shape = shapeOf(attribute)
    val (scalaType, defaultValue) = baseRange(attribute, options)
    val defType = interfaceRange(attribute, scalaType)
    // Defaults coming from 'ifabsent' are meaningful and must survive serialization, unlike the
    // implicit "empty" defaults (None / Seq() / Map()) that codecs are free to omit.
    val ifAbsentAnnotation =
      if defaultValue.isDefined then Seq("@serializeDefault") else Seq()
    // A slot that a `slot_usage` makes required keeps the parent's `Option`, `Seq` or `Map`
    val requiredAnnotation =
      if slot.slot.required && !shape.slot.required then Seq("@required") else Seq()
    InlineType(shape) match {
      case InlineType.plain =>
        TypedDefault(scalaType, defType, defaultValue, annotations = ifAbsentAnnotation)
      case InlineType.optional if isPlainBoolean(slot, scalaType) =>
        TypedDefault(
          scalaType,
          defType,
          default = Some(defaultValue.getOrElseFast("false")),
          annotations = ifAbsentAnnotation.concat(requiredAnnotation),
          combineFunc = combineBoolean,
        )
      case InlineType.optional =>
        TypedDefault(
          s"Option[$scalaType]",
          s"Option[$defType]",
          default = Some(defaultValue.foldFast("None")(v => s"Some($v)")),
          annotations = ifAbsentAnnotation.concat(requiredAnnotation),
          combineFunc = combineOption(combineFallback),
        )
      case InlineType.list =>
        TypedDefault(
          s"Seq[$scalaType]",
          s"Seq[$defType]",
          default = if shape.slot.required then None else Some("Seq()"),
          annotations = requiredAnnotation,
          combineFunc = combineSeq,
        )
      case InlineType.dict(style) =>
        val annotation = style match {
          case _: CollectionForm.SimpleDict => "@simpleDict"
          case _: CollectionForm.CompactDict => "@compactDict"
        }
        TypedDefault(
          s"Map[String, $scalaType]",
          s"Map[String, $defType]",
          default = if shape.slot.required then None else Some("Map()"),
          annotations = annotation +: requiredAnnotation,
          combineFunc = combineMap,
        )
    }
  }

  /** The version of a slot that sets the wrapper of its field: `Option`, `Seq`, `Map` or none. A
    * field has to override the `def`s of its parents, so a `slot_usage` that makes the slot
    * required or single-valued doesn't change the wrapper, as for other changes of the number of
    * values.
    */
  private def shapeOf(attribute: AttributeView): SlotView =
    slotShapes.of(attribute.definingClassView, attribute.slotView.name)

  private val slotShapes = new SlotShapes((a, b) => InlineType(a) == InlineType(b))

  /** The Scala type of the `def` of a field, without its wrapper. An inlined class uses its
    * interface, not its case class, so that a subclass can narrow the range to a subclass.
    */
  private def interfaceRange(attribute: AttributeView, scalaType: String): String =
    attribute match {
      case c: ClassInlineAttributeView => className(c.classView)
      case _ => scalaType
    }

  /** Rewrite the [[TypedDefault]] of a type designator slot (`designates_type: true`). Its value is
    * fixed to the identifier of the containing class.
    *
    * @param attribute
    *   The type designator attribute
    * @param owner
    *   The class the field is generated into (not necessarily where the slot is declared)
    * @param fromRange
    *   The [[TypedDefault]] inferred from the range alone, returned unchanged when the designator
    *   gets no special handling
    * @see
    *   https://linkml.io/linkml/schemas/type-designators.html
    */
  private def designatorDefault(
      attribute: AttributeView,
      owner: ClassView,
      fromRange: TypedDefault,
  ): TypedDefault = {
    val literal = attribute match {
      case TypeAttributeView(_, _, typeView) =>
        typeView.runtimeType match {
          case StringType => Some(scalaStringLiteral(owner.cls.name))
          // A `uriorcurie` value is a URI once it is read, so it is a `Uri` too
          case UriType | UriOrCurieType => Some(s"Uri(${scalaStringLiteral(owner.uriStr)})")
          case CurieType => Some(s"Curie(${scalaStringLiteral(owner.compactUri)})")
          case _ => None
        }
      case _ => None
    }
    literal.foldFast(fromRange) { value =>
      InlineType(shapeOf(attribute)) match {
        case InlineType.plain =>
          fromRange.copy(default = Some(value), annotations = Seq("@serializeDefault"))
        case InlineType.optional =>
          fromRange.copy(default = Some(s"Some($value)"), annotations = Seq("@serializeDefault"))
        case _ => fromRange
      }
    }
  }

  /** Remap the [[CombineFunction]] if necessary, handles special metamodel slots.
    *
    * The boolean slots (`any_of`, `all_of`, `exactly_one_of`, `none_of`) are combined in a stricter
    * way than in the LinkML specification and LinkML-Python, so that a subclass accepts only values
    * that its parent classes accept. See the combining functions in the runtime `Combining.scala`.
    *
    * @param slot
    *   Slot to remap the combining function
    * @param rangeCombineFunc
    *   The type-level inferred [[CombineFunction]]
    * @param scalaType
    *   The Scala type of the slot's values, without the collection
    * @return
    *   The remapped combine functions, or [[rangeCombineFunc]] if no change was necessary
    * @see
    *   https://linkml.io/linkml-model/latest/docs/specification/04derived-schemas/#algorithm-combine-slots
    */
  private def remapMetamodelCombineFunctions(
      slot: SlotView,
      rangeCombineFunc: CombineFunction,
      scalaType: => String,
  ): CombineFunction =
    slot.uriStr match {
      case "https://w3id.org/linkml/maximum_value" => combineOption(combineMax)
      case "https://w3id.org/linkml/minimum_value" => combineOption(combineMin)
      case "https://w3id.org/linkml/pattern" => combineOption(combinePattern)
      case "https://w3id.org/linkml/range" => combineOption(combineRange)
      case "https://w3id.org/linkml/any_of" | "https://w3id.org/linkml/exactly_one_of" |
          "https://w3id.org/linkml/equals_string_in" =>
        combineNonEmpty
      case "https://w3id.org/linkml/all_of" => combineAllOf(scalaType)
      case "https://w3id.org/linkml/none_of" => combineDistinct
      case _ => rangeCombineFunc
    }

  /** Test whether an attribute is a single-valued `string`. That is the only shape a slot can have
    * to *carry* an `equals_expression`, and the one substitution that needs no [[stringify]]
    * wrapper.
    */
  private def isSingleValuedString(attribute: AttributeView): Boolean =
    attribute match {
      case TypeAttributeView(_, _, typeView) =>
        (typeView.runtimeType eq StringType) && (InlineType(shapeOf(attribute)) match {
          case InlineType.plain | InlineType.optional => true
          case _ => false
        })
      case _ => false
    }

  /** Describe why `attribute` cannot be substituted into an expression, or None if it can.
    */
  private def substitutionProblem(attribute: AttributeView): Option[String] =
    attribute match {
      case _: ClassInlineAttributeView =>
        Some("is an inlined class, which has no string representation")
      case _ => None
    }

  /** Whether a slot's Scala field is wrapped in `Option`, and so has to be unwrapped before its
    * value can be read. Optional booleans are the exception: they are emitted as a plain `Boolean`
    * defaulting to `false`. Mirrors [[makeTypedDefault]].
    */
  private def isOptionField(attribute: AttributeView, options: ScalaGeneratorOptions): Boolean = {
    InlineType(shapeOf(attribute)) == InlineType.optional &&
    !isPlainBoolean(attribute.slotView, baseRange(attribute, options).scalaType)
  }

  /** Whether an optional slot of the given Scala type is emitted as a plain `Boolean` defaulting to
    * `false`, instead of an `Option[Boolean]`.
    *
    * The metamodel's `allowed` is kept as an `Option`, because its absence means something else
    * than `false`: `extra_slots` with a `range_expression` and no `allowed` allows extra data, but
    * with `allowed: false` it forbids it.
    */
  private def isPlainBoolean(slot: SlotView, scalaType: String): Boolean =
    scalaType == "Boolean" && slot.uriStr != "https://w3id.org/linkml/allowed"

  /** Build the [[InferredField]]s for a class – one per in-scope slot that has an
    * `equals_expression`.
    *
    * @throws RuntimeException
    *   if an in-scope slot's expression fails to parse, or references an out-of-scope slot
    */
  private def makeInferredFields(
      classView: ClassView,
      options: ScalaGeneratorOptions,
      receiver: String = "",
  ): Seq[InferredField] =
    classView.sortedNarrowedAttributeViews
      .filter(isSingleValuedString)
      .flatMap(attribute => attribute.equalsExpression.mapFast(attribute -> _))
      .map { (attribute, parsed) =>
        val slot = attribute.slotView
        val expression = parsed match {
          case Parsed.Success(value, _) => value
          case f: Parsed.Failure =>
            throw RuntimeException(
              s"Invalid equals_expression on '${classView.name}.${slot.name}': " +
                f.trace().longAggregateMsg,
            )
        }
        InferredField(
          slotName(slot),
          slot.name,
          isOptionField(attribute, options),
          renderExpression(classView, attribute, expression, options, receiver),
        )
      }

  /** Render a parsed interpolation expression as a Scala string-concatenation expression.
    *
    * @throws RuntimeException
    *   if the expression references an out-of-scope slot
    */
  private def renderExpression(
      classView: ClassView,
      target: AttributeView,
      expression: StringInterpolationExpression,
      options: ScalaGeneratorOptions,
      receiver: String,
  ): String = {
    import StringInterpolationExpression.{Literal, Substitution}
    if expression.elements.isEmpty then "\"\""
    else
      expression.elements.map {
        case Literal(value) => scalaStringLiteral(value)
        case substitution: Substitution =>
          substitutionProblem(substitution.target).foreach { problem =>
            throw RuntimeException(
              s"The equals_expression on '${classView.name}.${target.slotView.slot.name}' " +
                s"references slot '${substitution.pathString}', which $problem",
            )
          }
          renderPath(substitution.path, options, receiver)
      }.mkString(" + ")
  }

  /** Render a resolved slot path as a Scala expression producing the string at its end. Optional
    * links along the way are unwrapped with `inferenceInput`, which fails at runtime if the value
    * is absent. Nested `equals_expression`s are not applied – the value is read as it is.
    */
  private def renderPath(
      path: Seq[AttributeView],
      options: ScalaGeneratorOptions,
      receiver: String,
  ): String = {
    val access = path.foldLeft((receiver, "")) { case ((expression, prefix), attribute) =>
      val name = attribute.slotView.slot.name
      val qualified = if prefix.isEmpty then name else s"$prefix.$name"
      val fieldName = slotName(attribute.slotView)
      val field = if expression.isEmpty then fieldName else s"$expression.$fieldName"
      val unwrapped =
        if isOptionField(attribute, options) then
          s"inferenceInput(${scalaStringLiteral(qualified)}, $field)"
        else field
      (unwrapped, qualified)
    }._1
    // A string is already what the expression needs. Every other range – numbers, URIs, CURIEs,
    // dates, references, multivalued slots – goes through the `Stringify` typeclass.
    if isSingleValuedString(path.last) then access else s"stringify($access)"
  }

  /** Create a [[ScalaField]] instance, by inferring the [[TypedDefault]] and additional annotations
    * @param attribute
    *   Attribute to construct the [[ScalaField]] instance for
    * @param collectionForm
    *   Collection form of the owner class
    * @param owner
    *   The containing class for the field
    */
  private def makeScalaField(
      attribute: AttributeView,
      collectionForm: CollectionForm,
      owner: ClassView,
      options: ScalaGeneratorOptions,
  ): ScalaField = {
    val view = attribute.slotView
    val slot = view.slot
    val name = slotName(view)
    val thisAnnotation = collectionForm match {
      case CollectionForm.SimpleDict(key, value) if slot.name == key => Some("@id")
      case CollectionForm.SimpleDict(key, value) if slot.name == value => Some("@value")
      case CollectionForm.CompactDict(key) if slot.name == key => Some("@id")
      case _ => None
    }
    val aliasAnnotation =
      if view.aliasedName != name then Some(s"@named(${scalaStringLiteral(view.aliasedName)})")
      else None
    val typedDefault = {
      val fromRange = makeTypedDefault(attribute, options)
      if slot.designatesType then designatorDefault(attribute, owner, fromRange) else fromRange
    }
    ScalaField(
      name,
      typedDefault.typeName,
      typedDefault.interfaceTypeName,
      typedDefault.default,
      Seq() ++ thisAnnotation ++ aliasAnnotation ++ typedDefault.annotations,
      remapMetamodelCombineFunctions(
        view,
        typedDefault.combineFunc,
        baseRange(attribute, options).scalaType,
      ),
      slot.inherited,
      ScalaDoc(slot, view.definingSchema.id, options),
    )
  }
}

object ScalaGenerator {

  /** Quote and escape a string so it can be emitted as a Scala string literal. */
  private[scala] def scalaStringLiteral(value: String): String = {
    val escaped = value
      .replace("\\", "\\\\")
      .replace("\"", "\\\"")
      .replace("\n", "\\n")
      .replace("\r", "\\r")
      .replace("\t", "\\t")
    s""""$escaped""""
  }

  /** `text` for a Scaladoc comment. Scala comments nest, so `/*` would open another one and `*/`
    * would end this one early.
    */
  private[scala] def docText(text: String): String =
    text.replace("*/", "*&#47;").replace("/*", "&#47;*")

  /** Whether the generated code has an enum for [[ev]]. An enum without permissible values is a
    * `String` instead.
    */
  def definesEnum(ev: EnumView): Boolean = ev._enum.permissibleValues.nonEmpty

  /** Contains all information necessary for generating a Scala class/trait file analogous to a
    * LinkML [[ClassDefinition]]
    * @param name
    *   Name of the class/trait
    * @param pkg
    *   Scala package to generate the class/trait in
    * @param fields
    *   Fields of the class/trait
    * @param inheritsFrom
    *   List of fields this class/trait should inherit from. Note: single inheritance (is_a /
    *   abstract class) must be first in the list.
    * @param interfaceFields
    *   Names of the [[fields]] that the interface declares: those that the class lists or changes
    *   itself.
    * @param skipImpl
    *   Whether to skip the case class implementation for instantiable classes.
    * @param caseClassOnly
    *   Whether to generate only a case class named [[name]], with no separate interface. Used for
    *   instantiable classes without children.
    * @param traitInterface
    *   Whether the interface should be a trait. If false, then the interface will be an abstract
    *   class.
    * @param generateSlotCombining
    *   Whether to generate the slot combining methods for this class.
    * @param inferredFields
    *   Fields whose value can be computed from an `equals_expression`. May be empty, in which case
    *   `infer()`, if [[inferMethods]] is on, does nothing.
    * @param inferMethods
    *   Whether to generate `infer()` at all.
    * @param extraSlotsAllowed
    *   Whether the class' `extra_slots` allows data beyond its slots, so that decoding ignores it
    *   instead of failing. Only the class' own `extra_slots` counts, as it is not inherited.
    * @param typeDesignator
    *   The `@typeDesignator` annotation of the interface. None if the class doesn't need one.
    * @param docs
    *   ScalaDoc for generating Scaladoc for this class.
    */
  final case class ScalaClassInfo(
      name: String,
      pkg: String,
      fields: Seq[ScalaField],
      inheritsFrom: Seq[String],
      interfaceFields: Set[String],
      skipImpl: Boolean,
      caseClassOnly: Boolean,
      traitInterface: Boolean,
      generateSlotCombining: Boolean,
      inferredFields: Seq[InferredField],
      inferMethods: Boolean,
      extraSlotsAllowed: Boolean,
      typeDesignator: Option[String],
      docs: ScalaDoc,
  ) extends Printable:
    /** Builds the Scala representation of a LinkML [[ClassDefinition]]
      * @return
      *   Generated Scala code
      */
    def print: String = {
      val sb = lang.StringBuilder()

      val header =
        margin"""package $pkg
           |
           |import eu.neverblink.linkml.runtime.*
           |"""
      sb.append(header)
      if caseClassOnly then {
        val classDocs = docs.withParams(fields.map(f => f.name -> f.doc.main))
        val constructorEnd =
          if inheritsFrom.nonEmpty then inheritsFrom.mkString(") extends ", ", ", "") else ")"
        // Without parents there is no `infer()` declaration to override.
        val body = caseClassBody(name, inferDoc, overridesInfer = inheritsFrom.nonEmpty)
        sb.append(indentMargin"""
          |$classDocs
          |${caseClassHeader(name)}
          |    ${fields.map(_.generateCaseClassField).mkString("\n")}
          |$constructorEnd $body
          |""")
        return sb.toString
      }
      if !skipImpl then {
        val caseClassConstructor =
          indentMargin"""
            |/** Base implementation of the [[$name]] LinkML class
            |  * 
            |  * @inheritdoc
            |  */
            |${caseClassHeader(s"${name}Impl")}
            |    ${fields.map(_.generateCaseClassField).mkString("\n")}
            |) extends $name
            |"""
        sb.append(
          indent"$caseClassConstructor ${caseClassBody(s"${name}Impl", "", overridesInfer = true)}\n\n",
        )
      }
      val interfaceDef =
        if traitInterface then "trait"
        else "abstract class"
      val inheritanceList = if inheritsFrom.nonEmpty then {
        inheritsFrom.mkString(" extends ", ", ", "")
      } else ""
      val interfaceBody = fields
        .collect { case x if interfaceFields.contains(x.name) => x.generateInterfaceField }
        .mkString("\n")
      // Declared on the interface so callers can infer without knowing the implementation type.
      // The implementation narrows the return type to its own `${name}Impl`.
      val inferDeclaration =
        if inferMethods then indentMargin"""${inferDoc}def infer(): $name
                |"""
        else ""
      // `indent` drops a trailing newline of an interpolated value. So the annotation and the
      // declaration go into one value.
      val declaration = typeDesignator.foldFast(interfaceDef)(_ + "\n" + interfaceDef)
      sb.append(indentMargin"""$docs
                |$declaration $name $inheritanceList {
                |  $interfaceBody
                |
                |  $inferDeclaration
                |}
                |""")
      sb.toString
    }

    /** The opening line of the case class declaration, up to the open parenthesis. */
    private def caseClassHeader(caseClassName: String): String =
      s"${
          if extraSlotsAllowed then "@extraSlotsAllowed\nfinal" else "final"
        } case class $caseClassName("

    /** The body of the case class: slot combining (if enabled), `infer()` and `hashCode`.
      *
      * `hashCode` calls `caseClassHash`. The compiler's own `hashCode` hashes each field inline, so
      * its code is much larger.
      *
      * @param caseClassName
      *   Name of the case class, used as the parameter and return types
      * @param inferDoc
      *   Scaladoc of `infer()`, or empty to inherit it
      * @param overridesInfer
      *   Whether `infer()` overrides a declaration in a parent
      */
    private def caseClassBody(
        caseClassName: String,
        inferDoc: String,
        overridesInfer: Boolean,
    ): String = {
      // TODO LNK-170: consider making infer() a typeclass, so that the generated classes are not
      // bound to inference logic.
      val inferMethod =
        if !inferMethods then ""
        else
          indentMargin"""
          |$inferDoc
          |${if overridesInfer then "override def" else "def"} infer(): $caseClassName =
          |  ${
              if inferredFields.isEmpty then "this"
              else indentMargin"""copy(
                |  ${inferredFields.map(_.generateInferPart).mkString(",\n")}
                |)"""
            }
          |"""
      val combining =
        if !generateSlotCombining then ""
        else {
          val combineRange =
            "combineRange: (Reference[Element], Reference[Element]) => Reference[Element]"
          indentMargin"""
          |/** Unfolded slot combining procedure `for metaslot in metaslots` from the spec. This variant
          |  * merges ALL SlotDefinition slots.
          |  * @see
          |  *   https://linkml.io/linkml-model/latest/docs/specification/04derived-schemas/#algorithm-combine-slots
          |  * @param combineRange
          |  *   Injected range combination function to resolve a circular dependency between metamodel and
          |  *   schema view
          |  */
          |def combineWith(other: $caseClassName, $combineRange): $caseClassName =
          |  ${generateCombining(fields)}
          |
          |/** Unfolded slot combining procedure `for metaslot in metaslots` from the spec. This variant
          |  * merges INHERITED SlotDefinition slots only.
          |  * @see
          |  *   https://linkml.io/linkml-model/latest/docs/specification/04derived-schemas/#algorithm-combine-slots
          |  * @param combineRange
          |  *   Injected range combination function to resolve a circular dependency between metamodel and
          |  *   schema view
          |  */
          |def combineInherited(other: $caseClassName, $combineRange): $caseClassName =
          |  ${generateCombining(fields.filter(_.inherited))}
          |"""
        }
      indentMargin"""
      |{
      |  $combining
      |  $inferMethod
      |
      |  override def hashCode: Int = _root_.scala.util.hashing.MurmurHash3.caseClassHash(this)
      |}
      |"""
    }

  /** The body of a slot combining method that combines [[fields]] of `this` and `other`.
    *
    * Each combined value is computed once, into a local value. If all of them are the values that
    * `this` has, which is the case for most combinations in large schemas, `this` is returned as it
    * is. Otherwise `this` is copied with the combined values.
    */
  private def generateCombining(fields: Seq[ScalaField]): String =
    if (fields.isEmpty) "this"
    else
      indentMargin"""
      |{
      |  ${fields.map(f => s"val ${f.combinedName} = ${f.generateCombinedValue}").mkString("\n")}
      |  if (
      |    ${fields.map(_.generateUnchangedCheck).mkString(" &&\n")}
      |  ) this
      |  else
      |    copy(
      |      ${fields.map(f => s"${f.name} = ${f.combinedName}").mkString(",\n")}
      |    )
      |}"""

  /** Scaladoc of the `infer()` method. */
  private val inferDoc: String =
    """/** Fill in the slots that have an `equals_expression` with their computed values, and
      |  * check that the values already present agree with what their expressions infer.
      |  *
      |  * @throws eu.neverblink.linkml.runtime.InferenceException
      |  *   if a slot's value contradicts the value inferred for it, or if an expression
      |  *   references a slot that has no value
      |  */
      |""".stripMargin

  /** Contains all information necessary for generating a Scala enum file analogous to a LinkML
    * [[EnumDefinition]]
    * @param name
    *   Name of the enum
    * @param pkg
    *   Scala package to generate the enum in
    * @param cases
    *   Cases of the enum
    * @param traitInterface
    *   Whether the enum should be a trait. If false, then the enum will be an abstract class.
    * @param docs
    *   ScalaDoc for generating Scaladoc for this class.
    */
  final case class ScalaEnumInfo(
      name: String,
      pkg: String,
      cases: Seq[ScalaEnumCase],
      sealedInterface: Boolean,
      traitInterface: Boolean,
      docs: ScalaDoc,
  ):
    /** Builds the Scala representation of a LinkML [[EnumDefinition]]
      * @return
      *   Generated Scala code
      */
    def generate(): String = {

      val extensibleKind =
        if (sealedInterface) "sealed "
        else ""
      val baseKind =
        if (traitInterface) "trait"
        else "abstract class"

      val kind = extensibleKind + baseKind
      val declaration =
        if (sealedInterface) s"$kind $name derives Stringify"
        else s"$kind $name"

      indentMargin"""package $pkg
         |
         |import eu.neverblink.linkml.runtime.*
         |
         |$docs
         |$declaration
         |
         |object $name {
         |  ${cases.map(_.generateCase).mkString("\n")}
         |}
         |"""
    }

  /** Contains elements to include when generating a Scaladoc for a Scala field
    * @param main
    *   Main body of the ScalaDoc
    * @param see
    *   Strings to include in `@see` tags
    * @param notes
    *   Strings to include in `@note` tags
    * @param todos
    *   Strings to include in `@todo` tags
    * @param examples
    *   Strings to include in `@example` tags
    */
  final case class ScalaDoc(
      main: String,
      see: Iterable[String],
      notes: Iterable[String],
      todos: Iterable[String],
      examples: Iterable[String],
      params: Seq[(String, String)] = Seq(),
  ) extends Printable:
    /** This ScalaDoc with `@param` tags for the given (name, description) pairs. Pairs with an
      * empty description are left out.
      */
    def withParams(params: Seq[(String, String)]): ScalaDoc =
      copy(params = params.filter(_._2.nonEmpty))

    private def formatTag(sb: lang.StringBuilder, tag: String, content: String): Unit = {
      sb.append(s"  * @$tag\n")
      sb.append(s"  *   ${docText(content)}\n")
    }

    /** Generates code for the Scaladoc */
    def print: String = {
      val sb = lang.StringBuilder()
      val hasAddition =
        params.nonEmpty || see.nonEmpty || notes.nonEmpty || todos.nonEmpty || examples.nonEmpty
      if (main.nonEmpty || hasAddition) {
        sb.append(s"/** ${docText(main)}\n")
        if (hasAddition) {
          sb.append("  *\n")
          params.foreach((name, description) =>
            formatTag(sb, s"param $name", description.replace("\n", "\n  *   ")),
          )
          see.foreach(formatTag(sb, "see", _))
          notes.foreach(formatTag(sb, "note", _))
          todos.foreach(formatTag(sb, "todo", _))
          examples.foreach(formatTag(sb, "example", _))
        }
        sb.append("  */\n")
      }
      sb.toString
    }

  object ScalaDoc {
    def apply(
        metadata: CommonMetadata,
        fromSchema: Uri,
        options: ScalaGeneratorOptions,
    ): ScalaDoc = {
      given ScalaGeneratorOptions = options
      new ScalaDoc(
        metadata.description.localized
          .mapFast(_.capitalize)
          .getOrElseFast(""),
        metadata.seeAlso.map(_.original) ++
          metadata.aliases.localized
            .reduceOption(_ + ", " + _)
            .mapFast("Aliases: ".concat) ++
          Seq("From schema: ".concat(fromSchema.original)),
        (metadata.notes ++ metadata.comments).localized
          .map(_.capitalize),
        metadata.todos.map(_.capitalize),
        metadata.examples.flatMap(ex =>
          for
            value <- ex.value
            desc <- ex.valueDescription.localized
          yield s"`$value`: $desc",
        ),
      )
    }
  }

  /** Contains all information necessary for generating a Scala field. Can be used to generate a
    * case class, a getter interface or a combining function.
    *
    * @param name
    *   Name of the field, in camelCase.
    * @param typeName
    *   Name of the Scala type.
    * @param interfaceTypeName
    *   Name of the Scala type of the `def` in the interface. It differs from [[typeName]] for an
    *   inlined class, which the `def` gives as its interface.
    * @param default
    *   The default value for the case class field, if applicable.
    * @param annotations
    *   Annotations to add to the case class.
    * @param combineFunc
    *   The runtime function to use for slot combining.
    * @param inherited
    *   If true, include this field in the inherited slot combining.
    * @param doc
    *   [[ScalaDoc]] to provide for the interface field.
    */
  final case class ScalaField(
      name: String,
      typeName: String,
      interfaceTypeName: String,
      default: Option[String],
      annotations: Seq[String],
      combineFunc: CombineFunction,
      inherited: Boolean,
      doc: ScalaDoc,
  ):
    /** Generate code for a case class field string with annotations and default values */
    def generateCaseClassField: String = {
      val field = default.foldFast(s"$name: $typeName,")(dv => s"$name: $typeName = $dv,")
      margin"""${annotations.mkString("\n")}
         |$field
         |""".strip()
    }

    /** Generate code for an interface getter for the field with documentation */
    def generateInterfaceField: String =
      s"${doc.print}def $name: $interfaceTypeName"

    /** Generate code for the combined value of the field. */
    def generateCombinedValue: String = combineFunc.generate(name, "this", "other")

    /** The name of the local value that holds the combined value of the field. */
    def combinedName: String = "combined" + name.stripPrefix("`").stripSuffix("`").capitalize

    /** Generate code that checks whether the combined value of the field is the value that `this`
      * has. The combining functions return the first value as it is when it does not change, so
      * `same` (`eq`) is enough, and `==` is used for values of primitive types.
      */
    def generateUnchangedCheck: String =
      if (ScalaField.primitiveTypes.contains(typeName)) s"$combinedName == this.$name"
      else s"same($combinedName, this.$name)"

  private object ScalaField {

    /** The Scala types whose values are compared with `==` rather than `eq`. */
    val primitiveTypes: Set[String] =
      Set("Boolean", "Byte", "Short", "Int", "Long", "Float", "Double", "Char")
  }

  /** A field whose value can be computed from the slot's `equals_expression`.
    *
    * @param name
    *   Name of the field, in camelCase.
    * @param slotName
    *   Name of the slot as written in the schema, used in error messages at runtime.
    * @param optional
    *   Whether the field is an `Option`, and so can be filled in. Required fields can only be
    *   checked for consistency.
    * @param expression
    *   Scala expression computing the field's value from the other fields of the class.
    */
  final case class InferredField(
      name: String,
      slotName: String,
      optional: Boolean,
      expression: String,
  ):
    /** Generate the `copy()` argument that infers or checks this field. */
    def generateInferPart: String =
      if optional then s"$name = inferOptional(${scalaStringLiteral(slotName)}, $name, $expression)"
      else s"$name = inferRequired(${scalaStringLiteral(slotName)}, $name, $expression)"

  /** Contains all information necessary for generating a Scala enum cases.
    *
    * @param caseName
    *   Name of the enum case.
    * @param objectName
    *   Name of the Scala enum value object.
    * @param enumName
    *   Name of the Scala enum class.
    * @param doc
    *   [[ScalaDoc]] to provide for the enum case.
    */
  final case class ScalaEnumCase(
      caseName: String,
      objectName: String,
      enumName: String,
      doc: ScalaDoc,
  ):
    /** Generate code for an enum case */
    def generateCase: String =
      if (caseName == objectName) s"${doc.print}case object $objectName extends $enumName"
      else
        s"${doc.print}@named(${scalaStringLiteral(caseName)}) case object $objectName extends $enumName"

  /** Enum containing information about runtime-provided functions which facilitate the slot
    * combining algorithm.
    *
    * @see
    *   https://linkml.io/linkml-model/latest/docs/specification/04derived-schemas/#algorithm-combine-slots
    */
  enum CombineFunction:
    def generate(fieldName: String, param1: String = "v1", param2: String = "v2"): String =
      this match {
        case combineOption(fallback) =>
          s"combineOption($param1.$fieldName, $param2.$fieldName, $fallback)"
        case combineAllOf(expressionType) =>
          val joined = s"combineDistinct($param1.$fieldName, $param2.$fieldName)"
          val withAnyOf = s"combineDistinct($joined, wrapIfNotSubset($param1.anyOf, " +
            s"$param2.anyOf, v => $expressionType(anyOf = v)))"
          s"combineDistinct($withAnyOf, wrapIfDifferent($param1.exactlyOneOf, " +
            s"$param2.exactlyOneOf, v => $expressionType(exactlyOneOf = v)))"
        case _ => s"$this($param1.$fieldName, $param2.$fieldName)"
      }

    case combineOption(fallback: CombineFunction)

    /** Joins the `all_of` lists of two slots. The `any_of` and `exactly_one_of` slots keep only the
      * list of the more specific slot, so the lists of the other slot are also added to `all_of`.
      * As a result, a value must match the `any_of` and `exactly_one_of` lists of both slots.
      *
      * The class with the `allOf` field must also have the `anyOf` and `exactlyOneOf` fields.
      *
      * @param expressionType
      *   The Scala type of the members, which has the `anyOf` and `exactlyOneOf` fields
      */
    case combineAllOf(expressionType: String)
    case combineBoolean, combineSeq, combineNonEmpty, combineDistinct, combineMap, combineFallback,
      combineMax, combineMin, combinePattern, combineRange

  /** Scala type-level information for a field, which has to be inferred together to work correctly.
    *
    * @param typeName
    *   Name of the Scala type to use.
    * @param interfaceTypeName
    *   Name of the Scala type of the `def` in the interface.
    * @param default
    *   The default value to provide for the field, or None if the field should be required. Must be
    *   compatible with [[typeName]]
    * @param annotations
    *   Annotations implied by the type-level information, e.g. the dict inline style to use, or
    *   whether the default value must be serialized. Empty if none apply.
    * @param combineFunc
    *   The combining function appropriate for the [[typeName]].
    */
  final case class TypedDefault(
      typeName: String,
      interfaceTypeName: String,
      default: Option[String] = None,
      annotations: Seq[String] = Seq(),
      combineFunc: CombineFunction = CombineFunction.combineFallback,
  )
}
