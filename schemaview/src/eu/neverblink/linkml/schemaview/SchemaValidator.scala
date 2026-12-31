package eu.neverblink.linkml.schemaview

import eu.neverblink.linkml.metamodel.*
import eu.neverblink.linkml.runtime.{NcName, PlainText, PrefixMap, Reference, Uri, UriOrCurie}
import eu.neverblink.linkml.runtime.FastUtils.*
import eu.neverblink.linkml.schemaview.expression.ConstructorExpression
import eu.neverblink.linkml.validation.*

import java.{lang, util}
import scala.collection.mutable
import scala.compiletime.constValueTuple
import scala.deriving.Mirror

/** Performs validation for a [[SchemaView]], most importantly checking whether all references are
  * correct.
  */
final class SchemaValidator(using sv: SchemaView) {
  import SchemaValidator.macroValidator

  /** Location of an issue that is pinned to a JSON path within the root schema. */
  private def at(jsonPath: String, schemaId: Uri): IssueLocation =
    new IssueLocation(schemaId = new Some(schemaId), jsonPointer = new Some(jsonPath))

  /** Infer the location of an element, providing the schema id and a JSON pointer if possible.
    */
  private def locationOf(elementView: ElementView[?, ?]): IssueLocation = {
    new IssueLocation(
      schemaId = Some(elementView.definingSchema.id),
      jsonPointer = elementView match {
        case ClassView(cls, definingSchema) =>
          Some("/classes/" + cls.name)
        case SlotView(slot, definingSchema) =>
          // currently not possible to differentiate between attributes and slots
          None
        case EnumView(_enum, definingSchema) =>
          Some("/enums/" + _enum.name)
        case TypeView(_type, definingSchema) =>
          Some("/types/" + _type.name)
        case SubsetView(subset, definingSchema) =>
          Some("/subsets/" + subset.name)
        case FunctionView(function, definingSchema) =>
          Some("/functions/" + function.name)
      },
    )
  }

  /** Location of an issue that pertains to the root schema as a whole. */
  private def rootLocation: IssueLocation =
    new IssueLocation(schemaId = new Some(sv.root.id))

  /** Whether omitting `range` will result in a valid reference */
  private lazy val isDefaultRangeAllowed: Boolean =
    sv.root.defaultRange.isDefined || sv.types.contains(TypeName("string"))

  /** Macro validator's result */
  private lazy val macroResult = sv.schemas.foldLeft(ValidatorResult.ok) { (acc, schema) =>
    given ValidatorContext =
      ValidatorContext(isDefaultRangeAllowed, schema.id, sv.getPrefixes(schema))
    acc + macroValidator.validate(schema).prependedPath("/")
  }

  /** Any invalid references present in the schema. Empty if all references are valid. */
  lazy val unknownReferences: Seq[SchemaFatal] =
    macroResult.unknownReferences.map(ref =>
      // A dangling 'string' reference nearly always means 'linkml:types' was not imported, so it
      // gets its own issue type with a hint.
      if ref.referenceValue == "string" then
        new UnknownStringReference(location = at(ref.path, ref.fromSchema))
      else
        new UnknownReference(
          location = at(ref.path, ref.fromSchema),
          referenceValue = ref.referenceValue,
        ),
    )

  /** Any usages of an undefined `default_range`. Empty if no usages found. */
  lazy val usedUndefinedDefaultRange: Seq[SchemaFatal] =
    macroResult.invalidDefaultRanges.map(range =>
      new InvalidDefaultRange(location = at(range.path, range.fromSchema)),
    )

  lazy val schemaIdClash: Seq[SchemaFatal] = {
    val clashes = Vector.newBuilder[SchemaFatal]
    val schemas = sv.schemas
    schemas.foreach {
      val seen = util.HashMap[Uri, SchemaDefinition](schemas.size << 1, 0.5f)
      s1 =>
        val s2 = seen.putIfAbsent(s1.id, s1)
        if ((s2 ne null) && !s2.equals(s1)) { // TODO LNK-154 Robust file system importing
          clashes.addOne(
            new SchemaIdClash(location = new IssueLocation(schemaId = new Some(s1.id))),
          )
        }
    }
    clashes.result()
  }

  /** Loops in the relations that derivation follows: class and slot inheritance (`is_a` and
    * `mixins`), type inheritance (`typeof`) and type unions (`union_of`). Each loop is reported
    * once, at the element where it was found first, visiting elements by name. Empty if there are
    * no loops.
    */
  lazy val cyclicReferences: Seq[SchemaFatal] = {
    val issues = Vector.newBuilder[SchemaFatal]

    def report[E <: ElementView[?, ?]](
        relation: String,
        elements: Iterable[E],
        next: E => Iterable[E],
        location: E => IssueLocation,
    ): Unit =
      SchemaValidator.findCycles[E](elements, _.name, next).foreach { cycle =>
        issues.addOne(
          new CyclicReference(
            cycle = {
              val sb = java.lang.StringBuilder()
              var first = true
              cycle.foreach { e =>
                if (!first) sb.append(" -> ")
                first = false
                sb.append(e.name)
              }
              sb.toString
            },
            location = location(cycle.head),
            relation = relation,
          ),
        )
      }

    report[ClassView]("is_a/mixins", sv.classes.values, _.parents, locationOf)
    report[SlotView](
      "is_a/mixins",
      sv.slotDefinitions.values,
      _.parents,
      slot => at("/slots/" + slot.name, slot.definingSchema.id),
    )
    report[TypeView]("typeof", sv.types.values, _.parents, locationOf)
    // A member that is a union through `typeof` brings in the members of that union too.
    report[TypeView]("union_of", sv.types.values, _.inheritedUnionMembers, locationOf)
    issues.result()
  }

  /** Warning if defining a slot without a `range` will cause a fatal error, None otherwise
    */
  private lazy val undefinedDefaultRange: Option[SchemaWarning] =
    if isDefaultRangeAllowed then None
    else new Some(new UndefinedDefaultRange(location = rootLocation))

  /** Any malformed URI or CURIE values in the schema. */
  private lazy val invalidUriOrCuries: Seq[SchemaFatal] =
    macroResult.invalidUriOrCuries.map(value =>
      new InvalidUriOrCurie(
        location = at(value.path, value.fromSchema),
        uriOrCurie = value.value,
      ),
    )

  /** Any CURIE values with a declared prefix that weren't expanded, in a schema built in code. */
  private lazy val unexpandedCuries: Seq[SchemaFatal] =
    macroResult.unexpandedCuries.map(value =>
      new UnexpandedCurie(
        location = at(value.path, value.fromSchema),
        uriOrCurie = value.value,
        uri = value.uri,
      ),
    )

  /** Any URI or CURIE values that look like CURIEs, but whose prefix isn't declared. */
  private lazy val undeclaredCuriePrefixes: Seq[SchemaWarning] =
    macroResult.undeclaredPrefixes.map(value =>
      new UndeclaredCuriePrefix(
        location = at(value.path, value.fromSchema),
        uriOrCurie = value.value,
        prefix = value.prefix,
      ),
    )

  /** Any URI values that writing the schema would read back as CURIEs with another meaning. */
  private lazy val unwritableUris: Seq[SchemaWarning] =
    macroResult.unwritableUris.map(value =>
      new UnwritableUri(
        location = at(value.path, value.fromSchema),
        uri = value.value,
        prefix = value.prefix,
      ),
    )

  /** Warnings for each element of the root schema, and for the root schema itself, without a value
    * for a slot that the LinkML metamodel marks as `recommended`, such as `description`. Imported
    * schemas aren't checked. Their authors must fix them, not the author of the root schema. Some
    * of them, such as `linkml:meta`, leave many elements without a description.
    */
  private lazy val missingRecommendedSlots: Seq[SchemaWarning] = {
    val warnings = Vector.newBuilder[SchemaWarning]
    val schemaId = sv.root.id
    // For each metamodel class, the recommended slots and the indexes of their fields in its case
    // class, found from the first element of the class
    val fieldsOfType = util.HashMap[String, Array[(slotName: String, index: Int)]]()

    def recommendedFields(elementType: String): Array[(slotName: String, index: Int)] = {
      var fields = fieldsOfType.get(elementType)
      if (fields eq null) {
        val found = Array.newBuilder[(slotName: String, index: Int)]
        val slotNames = SchemaValidator.recommendedSlots.get(elementType)
        if (slotNames ne null) {
          slotNames.foreach { slotName =>
            val index = SchemaValidator.fieldIndex(elementType, slotName)
            if (index >= 0) found.addOne((slotName = slotName, index = index))
          }
        }
        fields = found.result()
        fieldsOfType.put(elementType, fields)
      }
      fields
    }

    def check(
        element: Product,
        elementType: String,
        elementName: String,
        location: => IssueLocation,
    ): Unit = {
      val fields = recommendedFields(elementType)
      var i = 0
      while (i < fields.length) {
        val field = fields(i)
        if (SchemaValidator.hasNoValue(element.productElement(field.index))) {
          warnings.addOne(
            new MissingRecommendedSlot(
              location = location,
              elementName = elementName,
              elementType = elementType,
              slotName = field.slotName,
            ),
          )
        }
        i += 1
      }
    }

    val root = sv.root
    check(root, "schema_definition", root.name, rootLocation)
    root.classes.foreachEntry { (className, cls) =>
      val pointer = "/classes/".concat(className)
      check(cls, "class_definition", className, at(pointer, schemaId))
      cls.attributes.foreachEntry { (slotName, slot) =>
        check(
          slot,
          "slot_definition",
          className + "." + slotName,
          at(pointer + "/attributes/" + slotName, schemaId),
        )
      }
    }
    root.slotDefinitions.foreachEntry { (name, slot) =>
      check(slot, "slot_definition", name, at("/slots/".concat(name), schemaId))
    }
    root.enums.foreachEntry { (enumName, en) =>
      val pointer = "/enums/".concat(enumName)
      check(en, "enum_definition", enumName, at(pointer, schemaId))
      en.permissibleValues.foreachEntry { (text, pv) =>
        check(
          pv,
          "permissible_value",
          enumName + "." + text,
          at(pointer + "/permissible_values/" + text, schemaId),
        )
      }
    }
    root.types.foreachEntry { (name, tpe) =>
      check(tpe, "type_definition", name, at("/types/".concat(name), schemaId))
    }
    root.subsets.foreachEntry { (name, subset) =>
      check(subset, "subset_definition", name, at("/subsets/".concat(name), schemaId))
    }
    root.functions.foreachEntry { (name, function) =>
      check(function, "function_definition", name, at("/functions/".concat(name), schemaId))
    }
    warnings.result()
  }

  /** Warnings for each `ifabsent: string(...)` in the root schema whose value has no quotes, such
    * as `string(en)`. Imported schemas aren't checked, as with [[missingRecommendedSlots]].
    */
  private lazy val unquotedStringDefaults: Seq[SchemaWarning] = {
    val warnings = Vector.newBuilder[SchemaWarning]
    val schemaId = sv.root.id

    def check(slot: SlotDefinition, pointer: String): Unit =
      slot.ifabsent.flatMapFast(ConstructorExpression.parseString).foreachFast { s =>
        if (!s.quoted) {
          val quote = if s.value.contains('"') then "'" else "\""
          warnings.addOne(
            new UnquotedStringDefault(
              location = at(pointer + "/ifabsent", schemaId),
              value = slot.ifabsent.get,
              quotedValue = "string(" + quote + s.value + quote + ")",
            ),
          )
        }
      }

    sv.root.slotDefinitions.foreachEntry((name, slot) => check(slot, "/slots/" + name))
    sv.root.classes.foreachEntry { (className, cls) =>
      cls.attributes.foreachEntry { (name, slot) =>
        check(slot, "/classes/" + className + "/attributes/" + name)
      }
      cls.slotUsage.foreachEntry { (name, slot) =>
        check(slot, "/classes/" + className + "/slot_usage/" + name)
      }
    }
    warnings.result()
  }

  /** Any `range` slots pointing at invalid elements in the schema. */
  lazy val invalidRangeTypes: Seq[SchemaFatal] =
    macroResult.invalidRanges.map(range =>
      new InvalidRange(
        location = at(range.path, range.fromSchema),
        rangeValue = range.value,
        actualType = range.actualType,
      ),
    )

  /** Error when a schema has multiple `tree_root` classes, None otherwise */
  private lazy val multipleTreeRoots: Option[SchemaError] = {
    // Python implementation only looks at the root schema, not the imports:
    // tree_roots = [c for c in schema_view.all_classes(imports=False).values() if c.tree_root]
    // if len(tree_roots) > 0: # -> validation error
    val treeRoots = Vector.newBuilder[String]
    sv.root.classes.valuesIterator.foreach(x => if (x.treeRoot) treeRoots.addOne(x.name))
    val names = treeRoots.result()
    if names.size > 1 then
      new Some(
        new MultipleTreeRoots(
          location = rootLocation,
          classNames = names,
        ),
      )
    else None
  }

  /** Warning when there does not exist a `tree_root` class, None otherwise */
  private lazy val noTreeRoot: Option[SchemaWarning] =
    if (sv.root.classes.values.exists(_.treeRoot)) None
    else new Some(new NoTreeRootClass(location = rootLocation))

  /** Errors for each class with multiple identifier/key slots, empty if all classes have correct
    * identifier/key slots
    */
  private lazy val identifierAndKey: Seq[SchemaError] = {
    val errors = Seq.newBuilder[SchemaError]
    sv.classes.values.foreach { derivedCls =>
      // The first identifier or key slot, and how many there are, without a collection of them
      var first: SlotDefinition = null
      var count = 0
      val slots = derivedCls.derivedAttributes.valuesIterator
      while (slots.hasNext) {
        val s = slots.next().slot
        if (s.identifier || s.key) {
          if (first eq null) first = s
          count += 1
        }
      }
      if (count > 1) {
        val names = Seq.newBuilder[String]
        derivedCls.derivedAttributes.valuesIterator.foreach { s =>
          if (s.slot.identifier || s.slot.key) names.addOne(s.slot.name)
        }
        errors.addOne(
          new MultipleKeyOrIdSlots(
            location = locationOf(derivedCls),
            className = derivedCls.cls.name,
            slotNames = names.result(),
          ),
        )
      } else if (count == 1) {
        first.range.flatMapFast(sv.resolve).orElseFast(sv.schemas.collectFirst {
          case s if s.defaultRange.isDefined => sv.resolve(s.defaultRange.get)
        }.flatten).orNullFast match {
          case _: TypeDefinition | null =>
          case elem =>
            errors.addOne(
              new InvalidKeyOrIdSlotType(
                location = locationOf(derivedCls),
                className = derivedCls.cls.name,
                elementName = elem.name,
              ),
            )
        }
      }
    }
    errors.result()
  }

  /** Errors for an `equals_string` or `equals_string_in` value of a slot in a class that isn't a
    * valid URI or CURIE, when the range of the slot is a URI type or a class. The OWL generator
    * writes such a value as an IRI, with [[SlotView.uriValueOrNull]]. A slot with range `Any` may
    * hold text, so any value is accepted there.
    */
  private lazy val invalidEqualsStrings: Seq[SchemaError] = {
    val errors = Seq.newBuilder[SchemaError]
    sv.classes.values.foreach { cv =>
      cv.derivedAttributes.values.foreach { s =>
        val equalsString = s.slot.equalsString
        val equalsStringIn = s.slot.equalsStringIn
        if (equalsString.isDefined || equalsStringIn.nonEmpty) {
          val isIri = s.derivedRange.resolve.orNullFast match {
            case tv: TypeView => tv.isIri
            case cv: ClassView => !cv.isAny
            case _ => false
          }
          def check(metaslot: String, text: String): Unit =
            if (isIri && (s.uriValueOrNull(text) eq null)) {
              errors.addOne(
                new InvalidEqualsString(
                  location = locationOf(cv),
                  className = cv.cls.name,
                  slotName = s.slot.name,
                  metaslot = metaslot,
                  value = text,
                ),
              )
            }
          equalsString.foreachFast(check("equals_string", _))
          equalsStringIn.foreach(check("equals_string_in", _))
        }
      }
    }
    errors.result()
  }

  /** Errors for an `equals_string_in` of a slot in a class whose range doesn't hold strings, and
    * for an `equals_string` that isn't in the slot's `equals_string_in`. Both lists include those
    * of the slot's type.
    */
  private lazy val invalidEqualsStringIns: Seq[SchemaError] = {
    val errors = Seq.newBuilder[SchemaError]
    sv.classes.values.foreach { cv =>
      cv.attributeViews.values.foreach { a =>
        val slot = a.slotView.slot
        val (equalsString, equalsStringIn, range) = a match {
          case t: TypeAttributeView =>
            val holds = holdsStrings(t.typeView.runtimeType)
            (t.equalsString, t.equalsStringIn, if (holds) null else t.typeView.name)
          case _: AnyView => (slot.equalsString, slot.equalsStringIn, null)
          case _ =>
            (slot.equalsString, slot.equalsStringIn, a.slotView.allowedRanges.mkString("' or '"))
        }
        if (equalsStringIn.nonEmpty) {
          if (range ne null) {
            errors.addOne(
              new InvalidEqualsStringIn(
                location = locationOf(cv),
                className = cv.cls.name,
                slotName = slot.name,
                slotRange = range,
              ),
            )
          } else if (equalsString.exists(!equalsStringIn.contains(_))) {
            errors.addOne(
              new ConflictingEqualsString(
                location = locationOf(cv),
                className = cv.cls.name,
                slotName = slot.name,
                value = equalsString.get,
              ),
            )
          }
        }
      }
    }
    errors.result()
  }

  /** Whether values of the type are strings. An unknown type may be one. */
  private def holdsStrings(runtimeType: RuntimeType): Boolean = runtimeType match {
    case StringType | NcNameType | UriType | CurieType | UriOrCurieType | LocalizedTextType |
        AnyType | UnknownType =>
      true
    case _ => false
  }

  /** Errors for classes, types, and enums that have non-unique names
    */
  private def nonUniqueName(name: String, renamed: String, usedFor: String): SchemaError =
    new NonUniqueName(
      location = rootLocation,
      elementName = name,
      transformedName = renamed,
      usedFor = usedFor,
    )

  private lazy val nonUniqueNames: Seq[SchemaError] = {
    val errors = Seq.newBuilder[SchemaError]
    val enumNames =
      util.HashMap[String, String](sv.schemas.foldLeft(0)(_ + _.enums.size) << 1, 0.5f)
    sv.schemas.foreach(s =>
      s.enums.foreach { (enumName, _) =>
        val renamed = Case.base(enumName)
        val enumSchemaName = enumNames.put(renamed, s.name)
        if (enumSchemaName != null && enumSchemaName != s.name) {
          errors.addOne(
            nonUniqueName(
              enumName,
              renamed,
              s"enum from '$enumSchemaName' and '${s.name}' schemas",
            ),
          )
        }
      },
    )
    val typeNames =
      util.HashMap[String, String](sv.schemas.foldLeft(0)(_ + _.types.size) << 1, 0.5f)
    sv.schemas.foreach(s =>
      s.types.foreach { (typeName, _) =>
        val renamed = Case.base(typeName)
        val typeSchemaName = typeNames.put(renamed, s.name)
        val enumSchemaName = enumNames.get(renamed)
        if (enumSchemaName ne null) {
          errors.addOne(
            nonUniqueName(
              typeName,
              renamed,
              if (typeSchemaName != null && typeSchemaName != s.name) {
                s"type from '$typeSchemaName' and '${s.name}' schemas, and enum from '$enumSchemaName' schema"
              } else {
                s"enum from '$enumSchemaName' schema and type from '${s.name}' schema"
              },
            ),
          )
        } else if (typeSchemaName != null && typeSchemaName != s.name) {
          errors.addOne(
            nonUniqueName(
              typeName,
              renamed,
              s"type from '$typeSchemaName' and '${s.name}' schemas",
            ),
          )
        }
      },
    )
    val classNames =
      util.HashMap[String, String](sv.schemas.foldLeft(0)(_ + _.classes.size) << 1, 0.5f)
    sv.schemas.foreach(s =>
      s.classes.foreach { (className, _) =>
        val renamed = Case.base(className)
        val classSchemaName = classNames.put(renamed, s.name)
        val typeSchemaName = typeNames.get(renamed)
        val enumSchemaName = enumNames.get(renamed)
        if (enumSchemaName ne null) {
          errors.addOne(
            nonUniqueName(
              className,
              renamed, {
                if (typeSchemaName ne null) {
                  if (classSchemaName != null && classSchemaName != s.name) {
                    s"class from '${s.name}' and '$classSchemaName' schemas, enum from '$enumSchemaName' schema, and type from '$typeSchemaName' schema"
                  } else {
                    s"class from '${s.name}' schema, enum from '$enumSchemaName' schema, and type from '$typeSchemaName' schema"
                  }
                } else if (classSchemaName != null && classSchemaName != s.name) {
                  s"class from '${s.name}' and '$classSchemaName' schemas, and enum from '$enumSchemaName' schema"
                } else {
                  s"class from '${s.name}' schema and enum from '$enumSchemaName' schema"
                }
              },
            ),
          )
        } else if (typeSchemaName ne null) {
          errors.addOne(
            nonUniqueName(
              className,
              renamed, {
                if (classSchemaName != null && classSchemaName != s.name) {
                  s"class from '${s.name}' schema, class from '$classSchemaName' schema and type from '$typeSchemaName' schema"
                } else {
                  s"class from '${s.name}' schema and type from '$typeSchemaName' schema"
                }
              },
            ),
          )
        } else if (classSchemaName != null && classSchemaName != s.name) {
          errors.addOne(
            nonUniqueName(
              className,
              renamed,
              s"class from '${s.name}' and '$classSchemaName' schemas",
            ),
          )
        }
      },
    )
    val slotNames =
      util.HashMap[String, String](
        sv.schemas.foldLeft(0)(_ + _.slotDefinitions.size) << 1,
        0.5f,
      )
    sv.schemas.foreach(s =>
      s.slotDefinitions.foreach { (slotName, _) =>
        val renamed = Case.base(slotName)
        val slotSchemaName = slotNames.put(renamed, s.name)
        if (slotSchemaName != null && slotSchemaName != s.name) {
          errors.addOne(
            nonUniqueName(
              slotName,
              renamed,
              s"slot from '${s.name}' and '$slotSchemaName' schemas",
            ),
          )
        }
      },
    )
    val subsetNames =
      util.HashMap[String, String](sv.schemas.foldLeft(0)(_ + _.subsets.size) << 1, 0.5f)
    sv.schemas.foreach(s =>
      s.subsets.foreach { (subsetName, _) =>
        val renamed = Case.base(subsetName)
        val subsetSchemaName = subsetNames.put(renamed, s.name)
        if (subsetSchemaName != null && subsetSchemaName != s.name) {
          errors.addOne(
            nonUniqueName(
              subsetName,
              renamed,
              s"subset from '${s.name}' and '$subsetSchemaName' schemas",
            ),
          )
        }
      },
    )
    sv.schemas.foreach { s =>
      def inSchema(kind: String, pointer: String, names: Iterable[String]): Unit =
        clashes(names) { (name, renamed, all) =>
          errors.addOne(
            new NonUniqueName(
              location = at(pointer + name, s.id),
              elementName = name,
              transformedName = renamed,
              usedFor = s"$kind ${quotedList(all)} from '${s.name}' schema",
            ),
          )
        }
      inSchema("classes", "/classes/", s.classes.keys)
      inSchema("enums", "/enums/", s.enums.keys)
      inSchema("types", "/types/", s.types.keys)
      inSchema("slots", "/slots/", s.slotDefinitions.keys)
      inSchema("subsets", "/subsets/", s.subsets.keys)
      inSchema("functions", "/functions/", s.functions.keys)
    }
    // A class's slots include those of its ancestors, so a clash is reported only once. Clashes
    // between two global slots are reported above.
    val reportedSlots = util.HashSet[Set[String]]()
    sv.sortedClasses.foreach { cls =>
      clashes(cls.derivedAttributes.keys) { (name, renamed, all) =>
        if (
          !all.forall(n => sv.slotDefinitions.contains(SlotName(n))) && reportedSlots.add(all.toSet)
        )
          errors.addOne(
            new NonUniqueName(
              location = withName(locationOf(cls), name),
              elementName = name,
              transformedName = renamed,
              usedFor = s"slots ${quotedList(all)} of class '${cls.name}'",
            ),
          )
      }
    }
    // Two slots of a class can have the same `alias`
    val reportedAliases = util.HashSet[Set[String]]()
    sv.sortedClasses.foreach { cls =>
      cls.derivedAttributes.values.groupBy(_.aliasedName).foreachEntry { (alias, slots) =>
        val names = slots.map(_.name).toSeq
        // Slots with the same base name are reported above
        if (
          names.sizeIs > 1 && names.map(Case.base(_)).distinct.sizeIs > 1 &&
          reportedAliases.add(names.toSet)
        )
          errors.addOne(
            new NonUniqueName(
              location = withName(locationOf(cls), names.last),
              elementName = alias,
              transformedName = alias,
              usedFor = s"slots ${quotedList(names)} of class '${cls.name}'",
            ),
          )
      }
    }
    // Likewise, an enum's values include those of the enums it inherits from.
    val reportedValues = util.HashSet[Set[String]]()
    sv.enums.values.foreach { enumView =>
      clashes(enumView.derivedValues.map(_.pv.text)) { (text, renamed, all) =>
        if (reportedValues.add(all.toSet))
          errors.addOne(
            new NonUniqueName(
              location = withName(locationOf(enumView), text),
              elementName = text,
              transformedName = renamed,
              usedFor = s"permissible values ${quotedList(all)} of enum '${enumView.name}'",
            ),
          )
      }
    }
    errors.result()
  }

  /** Calls [[report]] for each group of names with the same base name, with the last name of the
    * group, the base name, and all names of the group. An empty base name is left to [[EmptyName]].
    */
  private def clashes(
      names: Iterable[String],
  )(report: (String, String, Seq[String]) => Unit): Unit = {
    val groups = mutable.LinkedHashMap.empty[String, mutable.ArrayBuffer[String]]
    names.foreach(n => groups.getOrElseUpdate(Case.base(n), mutable.ArrayBuffer.empty).addOne(n))
    groups.foreachEntry { (renamed, group) =>
      if (renamed.nonEmpty && group.sizeIs > 1) report(group.last, renamed, group.toSeq)
    }
  }

  /** `'a', 'b' and 'c'` */
  private def quotedList(names: Seq[String]): String = {
    val quoted = names.map(n => s"'$n'")
    quoted.init.mkString(", ") + " and " + quoted.last
  }

  /** Ensure that any declared slot usages are refining some applicable slot (top level slot or
    * attribute)
    */
  private lazy val invalidSlotUsage: Seq[SchemaWarning] = {
    val warnings = Seq.newBuilder[SchemaWarning]
    sv.classes.values.foreach { cls =>
      // Most classes have no `slot_usage`, and need no set of the slot names that apply to them.
      if (cls.cls.slotUsage.nonEmpty) {
        // Collect all slot names that are applicable to this class definition.
        val applicableSlotNames = util.HashSet[String]()
        cls.ancestorsWithSelf.foreach { anc =>
          val keys = anc.cls.attributes.keysIterator
          while (keys.hasNext) applicableSlotNames.add(keys.next())
          val slots = anc.cls.slots.iterator
          while (slots.hasNext) applicableSlotNames.add(slots.next().value)
        }
        // Filter problematic slots for the warning per class
        val problemSlots = Seq.newBuilder[String]
        val usages = cls.cls.slotUsage.keysIterator
        while (usages.hasNext) {
          val name = usages.next()
          if (!applicableSlotNames.contains(name)) problemSlots.addOne(name)
        }
        val names = problemSlots.result()
        if (names.nonEmpty) {
          warnings.addOne(
            new InvalidSlotUsage(
              location = locationOf(cls),
              className = cls.cls.name,
              slotNames = names,
            ),
          )
        }
      }
    }
    warnings.result()
  }

  /** Report each slot of a class in the root schema that doesn't narrow what a parent gives the
    * slot: its range is not derived from the parent's range, it allows more values or requires
    * fewer values, or its `equals_string_in` has values that the parent's doesn't. Each slot gets
    * at most one issue of each kind, with the first such parent.
    */
  private lazy val widenedInheritedSlots: Seq[SchemaError] = {
    val errors = Vector.newBuilder[SchemaError]
    val schemaId = sv.root.id
    sv.root.classes.foreachEntry { (className, _) =>
      val cls = sv.classes(ClassName(className))
      val parents = cls.parents
      if (parents.nonEmpty) {
        val derived = cls.derivedAttributes
        var names: Array[String] = null
        var count = 0
        // Collect the slots that can differ from a parent. With one parent, these are the slots
        // that the class changes with `slot_usage` or `attributes`. With more parents, merging
        // them can change a slot that the class or any ancestor changes.
        if (parents.lengthCompare(1) == 0) {
          val usage = cls.cls.slotUsage
          val attributes = cls.cls.attributes
          names = new Array[String](usage.size + attributes.size)
          usage.foreachEntry { (name, _) =>
            if (derived.contains(SlotName(name))) {
              names(count) = name
              count += 1
            }
          }
          attributes.foreachEntry { (name, _) =>
            if (derived.contains(SlotName(name)) && !usage.contains(name)) {
              names(count) = name
              count += 1
            }
          }
        } else {
          val changes = cls.slotChanges
          names = new Array[String](changes.size)
          changes.foreachEntry { (name, _) =>
            if (derived.contains(name)) {
              names(count) = name
              count += 1
            }
          }
        }
        util.Arrays.sort(names, 0, count, Ordering.String)
        var i = 0
        while (i < count) {
          val name = SlotName(names(i))
          val own = derived(name)
          var location: IssueLocation = null
          var rangeReported = false
          var cardinalityReported = false
          var valuesReported = false
          parents.foreach { parent =>
            val inherited = parent.derivedAttributes.getOrElse(name, null)
            // A slot that no class changes is the same object in the class and the parent
            if ((inherited ne null) && (own ne inherited)) {
              if (!rangeReported && !own.hasRangeDerivedFrom(inherited)) {
                rangeReported = true
                if (location eq null) location = slotLocation(className, cls, name, schemaId)
                errors.addOne(
                  new UnrelatedSlotRange(
                    location = location,
                    className = className,
                    slotName = name,
                    slotRange = rangeNames(own),
                    parentName = parent.name,
                    parentRange = rangeNames(inherited),
                  ),
                )
              }
              if (!cardinalityReported && !own.hasCardinalityWithin(inherited)) {
                cardinalityReported = true
                val exactFirst = !SlotView.isWider(own.slot, inherited.slot, exactFirst = false)
                if (location eq null) location = slotLocation(className, cls, name, schemaId)
                errors.addOne(
                  new WiderSlotCardinality(
                    location = location,
                    className = className,
                    slotName = name,
                    slotCardinality = cardinality(own.slot, exactFirst),
                    parentName = parent.name,
                    parentCardinality = cardinality(inherited.slot, exactFirst),
                  ),
                )
              }
              val parentValues = inherited.slot.equalsStringIn
              if (!valuesReported && parentValues.nonEmpty) {
                val wider = own.slot.equalsStringIn.filterNot(parentValues.contains)
                if (wider.nonEmpty) {
                  valuesReported = true
                  if (location eq null) location = slotLocation(className, cls, name, schemaId)
                  errors.addOne(
                    new WiderEqualsStringIn(
                      location = location,
                      className = className,
                      slotName = name,
                      values = wider,
                      parentName = parent.name,
                    ),
                  )
                }
              }
            }
          }
          i += 1
        }
      }
    }
    errors.result()
  }

  /** Where a class changes a slot: its `slot_usage` or `attributes` entry, or else the class. */
  private def slotLocation(
      className: String,
      cls: ClassView,
      name: String,
      schemaId: Uri,
  ): IssueLocation = {
    val pointer =
      if (cls.cls.slotUsage.contains(name)) s"/classes/$className/slot_usage/$name"
      else if (cls.cls.attributes.contains(name)) s"/classes/$className/attributes/$name"
      else s"/classes/$className"
    at(pointer, schemaId)
  }

  /** The number of values that the slot allows, as `min..max`, with `*` for no limit. */
  private def cardinality(slot: SlotDefinition, exactFirst: Boolean): String = {
    val max = SlotView.maxValues(slot, exactFirst)
    s"${SlotView.minValues(slot, exactFirst)}..${if (max == Int.MaxValue) "*" else max.toString}"
  }

  private def rangeNames(slot: SlotView): String =
    slot.allowedRanges.mkString("'", "' or '", "'")

  private def undefinedPrefix(prefix: NcName, position: String, schemaId: Uri): SchemaError =
    UndefinedPrefix(location = at(position, schemaId), prefix = prefix)

  private def slotImplicitPrefix(
      slotDefinition: SlotDefinition,
      prefixes: PrefixMap,
      locationPrefix: String,
      schemaId: Uri,
  ): Option[SchemaError] = {
    slotDefinition.implicitPrefix match {
      case Some(prefix) if prefixes.namespaceOrNull(prefix) eq null =>
        new Some(
          undefinedPrefix(
            prefix,
            s"$locationPrefix/${slotDefinition.name}/implicit_prefix",
            schemaId,
          ),
        )
      case _ => None
    }
  }

  private lazy val unknownPrefixes: Seq[SchemaError] = {
    val undefinedEmitPrefixes = Vector.newBuilder[SchemaError]
    var idx = 0
    sv.root.emitPrefixes.foreach { prefix =>
      if (sv.rootPrefixes.namespaceOrNull(prefix) eq null) {
        undefinedEmitPrefixes.addOne(undefinedPrefix(prefix, s"/emit_prefixes/$idx", sv.root.id))
      }
      idx += 1
    }
    undefinedEmitPrefixes.result() ++
      sv.types.values.flatMap(tv => {
        tv._type.implicitPrefix match {
          case Some(prefix) if tv.definingPrefixes.namespaceOrNull(prefix) eq null =>
            new Some(
              undefinedPrefix(
                prefix,
                s"/types/${tv._type.name}/implicit_prefix",
                tv.definingSchema.id,
              ),
            )
          case _ => None
        }
      }) ++
      sv.slotDefinitions.values.flatMap(slotView =>
        slotImplicitPrefix(
          slotView.inner,
          slotView.definingPrefixes,
          "/slots",
          slotView.definingSchema.id,
        ),
      ) ++
      sv.classes.values.flatMap(classView =>
        classView.cls.slotUsage.values.flatMap(
          slotImplicitPrefix(
            _,
            classView.definingPrefixes,
            s"/classes/${classView.cls.name}/slot_usage",
            classView.definingSchema.id,
          ),
        ) ++
          classView.cls.attributes.values.flatMap(
            slotImplicitPrefix(
              _,
              classView.definingPrefixes,
              s"/classes/${classView.cls.name}/attributes",
              classView.definingSchema.id,
            ),
          ),
      )
  }

  /** Add the issues with the name [[name]] of an element at [[location]] to [[builder]]. The
    * location is made only for an issue.
    */
  private def checkNaming(
      builder: mutable.Builder[SchemaIssue, Seq[SchemaIssue]],
      name: String,
      location: => IssueLocation,
  ): Unit =
    if (name.isEmpty) {
      builder.addOne(EmptyName(elementName = name, transformedName = "", location = location))
    } else {
      // What the checks below need, from one pass over the characters of the name
      var nonAscii = false
      var alphanumeric = false
      var repeatedSeparator = false
      // The characters that are not letters, digits or `_`
      val separators = Seq.newBuilder[String]
      var nonStandard = false
      var previousSeparator = false
      var i = 0
      while (i < name.length) {
        val c = name.charAt(i)
        if (!Case.isAllowedAscii(c)) nonAscii = true
        val separator = !Case.isAlphanumeric(c)
        if (separator) {
          if (previousSeparator) repeatedSeparator = true
          if (!Case.isStandard(c)) {
            nonStandard = true
            separators.addOne(c.toString)
          }
        } else alphanumeric = true
        previousSeparator = separator
        i += 1
      }
      // chain of complaining: complain about non-ASCII first, then about empty transformed name, then about non-standard separators
      if (nonAscii) builder.addOne(NonAsciiName(elementName = name, location = location))
      // The base name of an element has the letters and digits of its name, so it is empty if the
      // name has none, and the name doesn't have to be turned into its base name to check that.
      else if (!alphanumeric) {
        builder.addOne(EmptyName(elementName = name, transformedName = "", location = location))
      } else if (nonStandard) {
        builder.addOne(
          NonStandardSeparator(
            elementName = name,
            location = location,
            separators = separators.result(),
          ),
        )
      }
      if (
        !Case.isAlphanumeric(name.charAt(0)) || !Case.isAlphanumeric(name.charAt(name.length - 1))
      ) {
        builder.addOne(FlankingSeparator(elementName = name, location = location))
      }
      if (repeatedSeparator)
        builder.addOne(RepeatedSeparator(elementName = name, location = location))
    }

  private lazy val namingIssues: Seq[SchemaIssue] = {
    val builder = Seq.newBuilder[SchemaIssue]
    sv.elements.values.foreach(el => checkNaming(builder, el.name, locationOf(el)))
    sv.classes.values.foreach { cls =>
      cls.cls.attributes.values.foreach { attr =>
        checkNaming(builder, attr.name, withName(locationOf(cls), attr.name))
      }
    }
    sv.enums.values.foreach { enumView =>
      enumView.derivedValues.foreach { value =>
        val text = value.pv.text
        checkNaming(builder, text, withName(locationOf(enumView), text))
      }
    }
    builder.result()
  }

  /** [[location]] with [[name]] added to its JSON pointer, for an attribute or a permissible value.
    */
  private def withName(location: IssueLocation, name: String): IssueLocation =
    location.copy(jsonPointer = location.jsonPointer.mapFast(_ + "/" + name))

  /** Any fatal problems that block further processing / validation, if any. */
  lazy val fatalProblems: Seq[SchemaFatal] = {
    val problems = unknownReferences ++
      invalidRangeTypes ++
      invalidUriOrCuries ++
      unexpandedCuries ++
      usedUndefinedDefaultRange ++
      schemaIdClash
    // Looking for loops follows references, so it needs all of them to resolve.
    if problems.nonEmpty then problems else cyclicReferences
  }

  /** Any errors found in the schema, if any. */
  private lazy val errors: Seq[SchemaError] =
    identifierAndKey ++
      multipleTreeRoots ++
      nonUniqueNames ++
      unknownPrefixes ++
      invalidEqualsStrings ++
      invalidEqualsStringIns ++
      widenedInheritedSlots ++
      namingIssues.collect { case e: SchemaError => e }

  /** Any warnings found in the schema, if any. */
  private lazy val warnings: Seq[SchemaWarning] =
    invalidSlotUsage ++
      undefinedDefaultRange ++
      noTreeRoot ++
      undeclaredCuriePrefixes ++
      unwritableUris ++
      namingIssues.collect { case e: SchemaWarning => e } ++
      unquotedStringDefaults ++
      missingRecommendedSlots

  /** Any validation problems (fatal + error) found in the schema, empty if the schema is valid.
    * Warnings are not included - see [[lintProblems]] for those.
    *
    * As elsewhere, the issues' messages are left for the consumer to `infer()`.
    */
  lazy val validationProblems: Seq[SchemaError | SchemaFatal] = {
    val fatal: Seq[SchemaFatal] = fatalProblems
    if fatal.nonEmpty then fatal else errors
  }

  /** Any lint problems found in the schema (fatal + error + warning) */
  lazy val lintProblems: Seq[SchemaIssue] = {
    if fatalProblems.nonEmpty then fatalProblems
    else errors ++ warnings
  }

  /** Create a validation report of all detected issues, formatting problems appropriately.
    *
    * @param maxProblems
    *   Max number of problems to format
    * @param verbose
    *   Whether to use the more verbose error message
    * @return
    *   None if no problems were
    */
  def lint(maxProblems: Int = 5, verbose: Boolean = false): Option[String] =
    if (lintProblems.isEmpty) None
    else {
      val formattedProblems = SchemaIssues.format(
        lintProblems.map(_.infer()),
        maxProblems,
        verbose,
        showLevel = true,
      )
      new Some(s"Found ${lintProblems.size} problems in the schema:\n$formattedProblems")
    }
}

object SchemaValidator {

  /** Names of the slots that the LinkML metamodel marks as `recommended`, for each class of the
    * metamodel that has any, such as `description` for `class_definition`.
    */
  private lazy val recommendedSlots: util.HashMap[String, Seq[String]] = {
    val meta = SchemaIssues.orThrow(SchemaView.loadSchemaViewFromUri("linkml:meta"))
    val slots = util.HashMap[String, Seq[String]]()
    meta.classes.values.foreach { cv =>
      val names = Vector.newBuilder[String]
      cv.derivedAttributes.values.foreach { s =>
        if (s.slot.recommended) names.addOne(s.slot.name)
      }
      val result = names.result()
      if (result.nonEmpty) slots.put(cv.cls.name, result)
    }
    slots
  }

  /** The field names of the metamodel classes that can have recommended slots. They come from the
    * `Mirror`, as calling `productElementName` on a `Product` needs that method in every case
    * class, which adds to the code size.
    */
  private val fieldNames: Map[String, Array[String]] = Map(
    "schema_definition" -> names[SchemaDefinition],
    "class_definition" -> names[ClassDefinition],
    "slot_definition" -> names[SlotDefinition],
    "enum_definition" -> names[EnumDefinition],
    "permissible_value" -> names[PermissibleValue],
    "type_definition" -> names[TypeDefinition],
    "subset_definition" -> names[SubsetDefinition],
    "function_definition" -> names[FunctionDefinition],
  )

  private inline def names[T](using mirror: Mirror.ProductOf[T]): Array[String] =
    constValueTuple[mirror.MirroredElemLabels].toArray.map(_.toString)

  /** The index of the field of an element of [[elementType]] for the slot [[slotName]], such as
    * `description` or `alias_predicate`, or -1 if it has none. Field names are the slot names in
    * camel case, so the names are compared without case and without `_`.
    */
  private def fieldIndex(elementType: String, slotName: String): Int =
    fieldNames.get(elementType).fold(-1)(_.indexWhere(isFieldOf(_, slotName)))

  /** Whether [[fieldName]] is the name of the field for the slot [[slotName]], as `aliasPredicate`
    * is for `alias_predicate`: the same letters and digits, in any case, without the `_`.
    */
  private def isFieldOf(fieldName: String, slotName: String): Boolean = {
    var i = 0
    var j = 0
    var same = true
    while (same && (i < fieldName.length || j < slotName.length)) {
      if (j < slotName.length && slotName.charAt(j) == '_') j += 1
      else if (i < fieldName.length && j < slotName.length) {
        same =
          Character.toLowerCase(fieldName.charAt(i)) == Character.toLowerCase(slotName.charAt(j))
        i += 1
        j += 1
      } else same = false
    }
    same
  }

  /** Whether [[value]], the value of a field of an element, is missing or empty, as
    * `description: ""` is.
    */
  private def hasNoValue(value: Any): Boolean = value match {
    case None => true
    case Some(v) => hasNoValue(v)
    case s: String => s.isEmpty
    case t: PlainText => t.value.isEmpty
    case i: Iterable[?] => i.isEmpty
    case _ => false
  }

  /** Find the loops in a relation between elements with a depth-first search, in O(V + E) time for
    * V elements and E references between them, or O(V log V + E) if there are loops.
    *
    * A search from the elements in any order finds a loop if there is one. Only then are they
    * sorted by their keys, and searched again, so that the same loops are reported from the same
    * elements whatever the order of the collection.
    *
    * @param elements
    *   Elements to start from. They are visited in the order of their keys, so that the result does
    *   not depend on the order of the collection.
    * @param key
    *   Unique key of an element
    * @param next
    *   Elements that an element refers to through the relation
    * @return
    *   Each loop once, as the elements on it, starting and ending with the same element
    */
  private[schemaview] def findCycles[E <: AnyRef](
      elements: Iterable[E],
      key: E => String,
      next: E => Iterable[E],
  ): Seq[Seq[E]] = {
    val unsorted = CycleFinder[E](key, next, elements.size)
    elements.foreach(unsorted)
    if (!unsorted.foundCycles) Nil
    else {
      val sorted = elements.toArray[AnyRef]
      util.Arrays.sort(
        sorted,
        (x: AnyRef, y: AnyRef) => key(x.asInstanceOf[E]).compareTo(key(y.asInstanceOf[E])),
      )
      val finder = CycleFinder[E](key, next, sorted.length)
      var i = 0
      while (i < sorted.length) {
        finder(sorted(i).asInstanceOf[E])
        i += 1
      }
      finder.cycles.result()
    }
  }

  /** State of [[findCycles]]. It is the function that visits an element, so that it can be passed
    * to `foreach` for each element without allocating a closure.
    */
  private final class CycleFinder[E](key: E => String, next: E => Iterable[E], size: Int)
      extends (E => Unit) {
    val cycles = Vector.newBuilder[Seq[E]]
    private var foundCycle = false

    def foundCycles: Boolean = foundCycle
    private val path = new mutable.ArrayBuffer[E]
    // Key of each visited element -> its index in `path` while it is there, `done` after that
    private val states = util.HashMap[String, Integer](size << 1, 0.5f)
    private val done = Integer.valueOf(-1)

    def apply(e: E): Unit = {
      val k = key(e)
      val state = states.get(k)
      if (state eq null) {
        states.put(k, path.length)
        path.addOne(e)
        next(e).foreach(this)
        path.dropRightInPlace(1)
        states.put(k, done)
      } else if (state ne done) {
        val cycle = Vector.newBuilder[E]
        var i: Int = state
        while (i < path.length) {
          cycle.addOne(path(i))
          i += 1
        }
        cycles.addOne(cycle.addOne(e).result())
        foundCycle = true
      }
    }
  }

  /** Macro validator instance which will be used in the [[SchemaValidator]] */
  private val macroValidator: MacroValidator[SchemaDefinition] =
    MacroValidator.derived
}
