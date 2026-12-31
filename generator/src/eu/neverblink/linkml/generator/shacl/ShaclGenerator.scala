package eu.neverblink.linkml.generator.shacl

import eu.neverblink.linkml.generator.util.ClashCheck
import eu.neverblink.linkml.generator.options.{
  GeneratedDocument,
  GeneratorWarning,
  ShaclGeneratorOptions,
}
import eu.neverblink.linkml.generator.{RdfGeneratorBase, WarningGenerator}
import eu.neverblink.linkml.rdf.*
import eu.neverblink.linkml.metamodel.SlotExpression
import eu.neverblink.linkml.runtime.FastUtils.*
import eu.neverblink.linkml.runtime.*
import eu.neverblink.linkml.schemaview.*

import scala.collection.mutable

import ShaclGenerator.Check

class ShaclGenerator(using sv: SchemaView)
    extends RdfGeneratorBase[ShaclGeneratorOptions],
      WarningGenerator[ShaclGeneratorOptions] {

  override protected def defaultOptions: ShaclGeneratorOptions = ShaclGeneratorOptions()

  // Places of each kind of warning from the last `generate`
  private val warnings = mutable.LinkedHashMap.empty[String, mutable.LinkedHashSet[String]]

  private def warn(where: String, kind: String): Unit =
    warnings.getOrElseUpdate(kind, mutable.LinkedHashSet.empty) += where

  def writeWithWarnings(
      out: java.io.OutputStream,
      options: ShaclGeneratorOptions = defaultOptions,
  ): Seq[GeneratorWarning] = {
    writeTo(out, options)
    generatorWarnings
  }

  def serializeWithWarnings(options: ShaclGeneratorOptions = defaultOptions): GeneratedDocument = {
    val document = serialize(options)
    GeneratedDocument(document, generatorWarnings)
  }

  private def generatorWarnings: Seq[GeneratorWarning] =
    warnings.toSeq.map((kind, places) => GeneratorWarning(kind, places.toSeq))

  /** Emit the slot's range on its PropertyShape. A slot without `range` gets the schema's
    * `default_range`.
    *
    * Nothing is emitted if an `any_of` or `exactly_one_of` member sets a range, because the member
    * NodeShapes already list the allowed ranges. LinkML-Python does the same for `any_of`.
    *
    * For example, a slot without `range` would otherwise get both `sh:datatype xsd:string` (from
    * `default_range`) and `sh:or ( [ sh:class A ] ... )`. No value can match both.
    *
    * The `default_range` is also not emitted if an `all_of` member sets a range.
    *
    * @param slotView
    *   The defining slot's view, used to find the `default_range`
    */
  private def processMainRange(
      sink: RdfSink,
      slotView: SlotView,
      slot: SlotExpression,
      subject: Resource,
  ): Unit =
    if (!slot.anyOf.exists(_.range.isDefined) && !slot.exactlyOneOf.exists(_.range.isDefined))
      slot.range match {
        case Some(r) => processRange(sink, r, slot.implicitPrefix.isDefined, subject)
        case _ =>
          if (!slot.allOf.exists(_.range.isDefined))
            processRange(
              sink,
              sv.getDefaultRange(slotView.definingSchema),
              slot.implicitPrefix.isDefined,
              subject,
            )
      }

  /** Emit `sh:datatype`, `sh:class` or `sh:in` for a range.
    *
    * A class range gets `sh:class`, also for a class with a type designator. A value typed with a
    * subclass, such as `a :Circle` for a `Shape`, conforms only when the data graph has the
    * `rdfs:subClassOf` triples, such as the output of the RDFS generator. This way, subclasses from
    * other schemas are accepted too.
    *
    * A `LocalizedText` range, such as `langstring`, gets `sh:or ( [ sh:datatype xsd:string ] [
    * sh:datatype rdf:langString ] )`: a plain string is an `xsd:string` literal, and a text in a
    * language is an `rdf:langString` literal.
    *
    * @param isIri
    *   Whether values are IRIs even for a literal type (e.g. with `implicit_prefix`)
    */
  private def processRange(
      sink: RdfSink,
      range: Reference[?],
      isIri: Boolean,
      subject: Resource,
  ): Unit =
    range.asInstanceOf[Reference[ElementView[?, ?]]].resolve.foreachFast {
      case typeView: TypeView =>
        if (!typeView.isIri && !isIri) {
          if (typeView.runtimeType eq LocalizedTextType) {
            sink.beginList(subject, Shacl.or)
            datatypeMember(sink, XmlSchema.string)
            datatypeMember(sink, Rdf.langString)
            sink.endList()
          } else sink.triple(subject, Shacl.datatype, Iri(typeView.uriStr))
          sink.triple(subject, Shacl.nodeKind, Shacl.Literal)
        } else sink.triple(subject, Shacl.nodeKind, Shacl.IRI)
      case classView: ClassView =>
        val iri = Iri(classView.uriStr)
        if (iri == Rdf.List) sink.triple(subject, Shacl.nodeKind, Shacl.BlankNodeOrIRI)
        else if (!classView.isAny && !ShaclGenerator.anyValue(iri)) {
          sink.triple(subject, Shacl.`class`, iri)
          sink.triple(subject, Shacl.nodeKind, Shacl.BlankNodeOrIRI)
        }
      case enumView: EnumView =>
        sink.list(subject, Shacl.in, enumView.derivedValues.map(value => Iri(value.uriStr)))
      case _ => throw RuntimeException(s"Couldn't map range $range")
    }

  /** Add `[ sh:datatype <datatype> ]` to the list started with `sink.beginList`. */
  private def datatypeMember(sink: RdfSink, datatype: Iri): Unit = {
    val shape = inlineBlankNode()
    sink.listMember(shape)
    sink.triple(shape, Shacl.datatype, datatype)
  }

  /** Emit the value count check of a single-valued slot with a `LocalizedText` range, such as
    * `langstring`. It replaces the `sh:maxCount 1` of other single-valued slots, as a text in
    * several languages is one `rdf:langString` literal per language.
    *
    * The value must be one plain string, or texts in different languages:
    * {{{
    * sh:or (
    *   [ sh:property [ sh:path <slot>; sh:maxCount 1; sh:datatype xsd:string ] ]
    *   [ sh:property [ sh:path <slot>; sh:datatype rdf:langString; sh:uniqueLang true ] ]
    * )
    * }}}
    *
    * @param path
    *   The slot's property
    * @param subject
    *   The class's NodeShape
    */
  private def processSingleText(sink: RdfSink, path: Iri, subject: Resource): Unit = {
    sink.beginList(subject, Shacl.or)
    val plain = inlineBlankNode()
    sink.listMember(plain)
    val plainProperty = inlineBlankNode()
    sink.triple(plain, Shacl.property, plainProperty)
    sink.triple(plainProperty, Shacl.path, path)
    sink.triple(plainProperty, Shacl.maxCount, Literal("1", XmlSchema.integer))
    sink.triple(plainProperty, Shacl.datatype, XmlSchema.string)
    val tagged = inlineBlankNode()
    sink.listMember(tagged)
    val taggedProperty = inlineBlankNode()
    sink.triple(tagged, Shacl.property, taggedProperty)
    sink.triple(taggedProperty, Shacl.path, path)
    sink.triple(taggedProperty, Shacl.datatype, Rdf.langString)
    sink.triple(taggedProperty, Shacl.uniqueLang, Literal("true", XmlSchema.boolean))
    sink.endList()
  }

  /** Emit `sh:minCount` and `sh:maxCount`. Cardinality metaslots have precedence over `required`.
    *
    * @param impliedMax
    *   Max count to use if no cardinality metaslot sets one
    */
  private def processCardinality(
      sink: RdfSink,
      expression: SlotExpression,
      impliedMax: Option[Int],
      subject: Resource,
  ): Unit = {
    expression.minimumCardinality
      .orElseFast(expression.exactCardinality)
      .orElseFast(if (expression.required) ShaclGenerator.one else None)
      .foreachFast { c =>
        sink.triple(subject, Shacl.minCount, Literal(c.toString, XmlSchema.integer))
      }
    expression.maximumCardinality
      .orElseFast(expression.exactCardinality)
      .orElseFast(impliedMax)
      .foreachFast { c =>
        sink.triple(subject, Shacl.maxCount, Literal(c.toString, XmlSchema.integer))
      }
  }

  /** Whether the expression or anything nested in it limits the number of values.
    *
    * @param expression
    *   A slot or a member of a boolean slot
    */
  private def hasCardinality(expression: SlotExpression): Boolean =
    hasOwnCardinality(expression) || checkOf(expression.anyOf) == Check.PerInstance ||
      checkOf(expression.exactlyOneOf) == Check.PerInstance ||
      checkOf(expression.allOf) == Check.PerInstance ||
      checkOf(expression.noneOf) == Check.PerInstance

  /** Whether the expression itself limits the number of values. `multivalued` is ignored, as an
    * explicit `false` looks the same as the default.
    *
    * @param expression
    *   A slot or a member of a boolean slot
    */
  private def hasOwnCardinality(expression: SlotExpression): Boolean =
    expression.required || expression.minimumCardinality.isDefined ||
      expression.maximumCardinality.isDefined || expression.exactCardinality.isDefined

  /** Whether the expression sets a range, `pattern`, `minimum_value` or `maximum_value`.
    *
    * @param expression
    *   A member of a boolean slot
    */
  private def hasValueConstraints(expression: SlotExpression): Boolean =
    expression.range.isDefined || expression.pattern.isDefined ||
      expression.minimumValue.isDefined || expression.maximumValue.isDefined

  /** How a boolean slot with these members is checked: per instance if a member limits the number
    * of values, otherwise per value. See [[processBooleanSlots]].
    *
    * @param members
    *   The members of the boolean slot
    */
  private def checkOf(members: Seq[SlotExpression]): Check =
    if (members.exists(hasCardinality)) Check.PerInstance
    else Check.PerValue

  /** Whether the expression has a non-empty boolean slot that is checked per value.
    *
    * @param expression
    *   A member of a boolean slot
    */
  private def hasPerValueSlot(expression: SlotExpression): Boolean =
    isPerValue(expression.anyOf) || isPerValue(expression.exactlyOneOf) ||
      isPerValue(expression.allOf) || isPerValue(expression.noneOf)

  /** Whether a boolean slot has members and is checked per value.
    *
    * @param members
    *   The members of the boolean slot
    */
  private def isPerValue(members: Seq[SlotExpression]): Boolean =
    members.nonEmpty && checkOf(members) == Check.PerValue

  /** Emit the boolean slots of a slot that are checked in the given way, as logical constraint
    * components: `any_of` as `sh:or`, `exactly_one_of` as `sh:xone`, `all_of` as `sh:and`, and
    * `none_of` as one `sh:not` per member. Each member becomes a NodeShape, written inline right
    * where it is referenced. Members may have boolean slots of their own, nested to any depth.
    *
    * A boolean slot is checked in one of two ways, see [[checkOf]]:
    *
    *   - Per value, if no member limits the number of values. The logical constraint component goes
    *     on the slot's PropertyShape, and each value of the slot is checked against the member
    *     NodeShapes: `[ sh:path <slot>; sh:or ( [ sh:datatype xsd:integer ] ... ) ]`.
    *   - Per instance, if a member limits the number of values. Only a PropertyShape can count
    *     values, so the logical constraint component goes on the class's NodeShape, and each member
    *     is a NodeShape with a PropertyShape for the slot: `sh:or ( [ sh:property [ sh:path <slot>;
    *     sh:maxCount 1 ] ] ... )`. This PropertyShape is checked against the instance, so it can
    *     count the values of the slot.
    *
    * So [[processSlot]] calls this twice, once for each check and with a different `subject`.
    *
    * The work is done by nested methods, which use the parameters of the methods they are in
    * instead of taking them again:
    *
    *   - `emitBooleanSlots` emits the boolean slots of the slot or of a member. Members call it
    *     again for their own boolean slots, with their own range, shape and check.
    *   - `emitBooleanSlot` emits one boolean slot.
    *   - `emitMember` emits one member, as a per-value or a per-instance member.
    *
    * @param sink
    *   Receives the triples
    * @param path
    *   The slot's property
    * @param range
    *   The slot's range
    * @param slot
    *   The slot whose boolean slots to emit
    * @param subject
    *   The slot's PropertyShape for per-value checks, or the class's NodeShape for per-instance
    *   checks
    * @param check
    *   Which boolean slots to emit: those checked per value or those checked per instance
    */
  private def processBooleanSlots(
      sink: RdfSink,
      path: Iri,
      range: Reference[?],
      slot: SlotExpression,
      subject: Resource,
      check: Check,
  ): Unit = {

    /** Emit the boolean slots of the slot or a member that are checked in the given way.
      *
      * @param expression
      *   The slot or a member
      * @param range
      *   The range of `expression`, or the nearest enclosing one if it has none
      * @param subject
      *   The shape to put the logical constraint components on
      * @param check
      *   Which boolean slots to emit
      */
    def emitBooleanSlots(
        expression: SlotExpression,
        range: Reference[?],
        subject: Resource,
        check: Check,
    ): Unit = {

      /** Emit one boolean slot of `expression`, if it has members and is checked as `check` says:
        * one `sh:not` per member, or an RDF list of members for the other logical constraint
        * components.
        *
        * @param component
        *   The logical constraint component: `sh:or`, `sh:xone`, `sh:and` or `sh:not`
        * @param members
        *   The members of the boolean slot
        */
      def emitBooleanSlot(component: Iri, members: Seq[SlotExpression]): Unit = {

        /** Emit a member as an inline NodeShape, and link it from `subject` with `component`: as a
          * list member, or directly for `sh:not`. The NodeShape is per value or per instance, as
          * `check` says.
          *
          * @param member
          *   The member to emit
          */
        def emitMember(member: SlotExpression): Unit = {
          val shape = inlineBlankNode()
          val memberRange = member.range.getOrElseFast(range)

          /** Emit the range, `pattern`, `minimum_value` and `maximum_value` of the member. A member
            * without a range gets no `default_range`. The value bounds are typed by the member's
            * range, or the nearest enclosing one if it has none.
            *
            * @param target
            *   The shape to put the value constraints on
            */
          def emitValueConstraints(target: Resource): Unit = {
            member.range.foreachFast { r =>
              processRange(sink, r, member.implicitPrefix.isDefined, target)
            }
            member.pattern.foreachFast { p =>
              sink.triple(target, Shacl.pattern, Literal(p))
            }
            if (
              (member.minimumValue.isDefined || member.maximumValue.isDefined) &&
              member.implicitPrefix.isEmpty
            ) {
              memberRange
                .asInstanceOf[Reference[ElementView[?, ?]]]
                .resolve
                .flatMapFast {
                  case typeView: TypeView => datatypeForValueBound(typeView)
                  case _ => None
                }
                .foreachFast { datatype =>
                  member.minimumValue.foreachFast { v =>
                    sink.triple(target, Shacl.minInclusive, Literal(v.value.strip, datatype))
                  }
                  member.maximumValue.foreachFast { v =>
                    sink.triple(target, Shacl.maxInclusive, Literal(v.value.strip, datatype))
                  }
                }
            }
          }

          /** Emit a per-value member: a NodeShape that values of the slot are checked against, with
            * the member's value constraints and its nested boolean slots.
            */
          def emitValueMember(): Unit = {
            emitValueConstraints(shape)
            // Nothing nested in a per-value member limits the number of values, so its boolean
            // slots are checked per value too
            emitBooleanSlots(member, memberRange, shape, Check.PerValue)
          }

          /** Emit a per-instance member: a NodeShape with a PropertyShape for the slot. The
            * PropertyShape has the member's cardinality, value constraints and per-value boolean
            * slots. The member's per-instance boolean slots go on the NodeShape.
            */
          def emitInstanceMember(): Unit = {
            // No PropertyShape if the member only has per-instance boolean slots
            if (
              hasOwnCardinality(member) || hasValueConstraints(member) || hasPerValueSlot(member)
            ) {
              val property = inlineBlankNode()
              sink.triple(shape, Shacl.property, property)
              sink.triple(property, Shacl.path, path)
              processCardinality(sink, member, None, property)
              emitValueConstraints(property)
              emitBooleanSlots(member, memberRange, property, Check.PerValue)
            }
            emitBooleanSlots(member, memberRange, shape, Check.PerInstance)
          }

          // sh:not takes one NodeShape, not a list
          if (component eq Shacl.not) sink.triple(subject, Shacl.not, shape)
          else sink.listMember(shape)
          check match {
            case Check.PerValue => emitValueMember()
            case _ => emitInstanceMember()
          }
        }

        if (members.nonEmpty && checkOf(members) == check) {
          if (component eq Shacl.not) members.foreach(emitMember)
          else {
            sink.beginList(subject, component)
            members.foreach(emitMember)
            sink.endList()
          }
        }
      }

      emitBooleanSlot(Shacl.or, expression.anyOf)
      emitBooleanSlot(Shacl.xone, expression.exactlyOneOf)
      emitBooleanSlot(Shacl.and, expression.allOf)
      emitBooleanSlot(Shacl.not, expression.noneOf)
    }

    emitBooleanSlots(slot, range, subject, check)
  }

  /** Emit the value constraints of an attribute: `pattern`, `minimum_value`, `maximum_value`,
    * `equals_string` and `equals_string_in`.
    *
    * @param attributeView
    *   The attribute to generate triples for
    * @param subject
    *   The subject to generate triples for
    */
  private def processConstraints(
      sink: RdfSink,
      attributeView: AttributeView,
      subject: Resource,
  ): Unit = attributeView match {
    case typeAttribute: TypeAttributeView =>
      typeAttribute.pattern.foreachFast { p =>
        sink.triple(subject, Shacl.pattern, Literal(p.linkml))
      }
      typeAttribute.minimumLength.foreachFast { n =>
        sink.triple(subject, Shacl.minLength, Literal(n.toString, XmlSchema.integer))
      }
      typeAttribute.maximumLength.foreachFast { n =>
        sink.triple(subject, Shacl.maxLength, Literal(n.toString, XmlSchema.integer))
      }
      // A text in a language is a different literal, so `sh:in` can't list it
      val allowed = typeAttribute.allowedStrings
      if (allowed.nonEmpty && (typeAttribute.typeView.runtimeType ne LocalizedTextType)) {
        val values = typeAttribute.subjectType match {
          case SubjectType.implicitPrefix(namespace) => allowed.map(v => Iri(namespace + v))
          case SubjectType.base =>
            val datatype = Iri(typeAttribute.typeView.uriStr)
            allowed.map(v => Literal(v, datatype))
          case _ =>
            // `InvalidEqualsString` reports a value that isn't a URI
            allowed.flatMap(v => Option(typeAttribute.slotView.uriValueOrNull(v)).map(Iri(_)))
        }
        sink.list(subject, Shacl.in, values)
      }
      // Bounds (min / max values) only make sense for ordered literal ranges.
      if (typeAttribute.implicitPrefix.isEmpty)
        datatypeForValueBound(typeAttribute.typeView).foreachFast { datatype =>
          typeAttribute.minimumValue.foreachFast { v =>
            sink.triple(subject, Shacl.minInclusive, Literal(v.value.strip, datatype))
          }
          typeAttribute.maximumValue.foreachFast { v =>
            sink.triple(subject, Shacl.maxInclusive, Literal(v.value.strip, datatype))
          }
        }
    case _ => ()
  }

  /** The datatype to tag `minimum_value` / `maximum_value` bounds with.
    *
    * SHACL compares the value bound against the data, and it needs one of the XSD datatypes to do
    * that validation. The type's own URI is no good here, as the validator does not know how to
    * validate it. We must coerce it to a base XSD type.
    *
    * @return
    *   The datatype to use, or None if this type has no meaningful ordering.
    */
  private def datatypeForValueBound(typeView: TypeView): Option[Iri] = typeView.runtimeType match {
    case IntegerType => new Some(XmlSchema.integer)
    case FloatType => new Some(XmlSchema.float)
    case DoubleType => new Some(XmlSchema.double)
    case DecimalType => new Some(XmlSchema.decimal)
    case DateType => new Some(XmlSchema.date)
    case DateTimeType => new Some(XmlSchema.dateTime)
    case TimeType => new Some(XmlSchema.time)
    case StringType => new Some(XmlSchema.string)
    case _ => None
  }

  /** Whether the slot holds one text, in any number of languages. See [[processSingleText]]. */
  private def isSingleText(attributeView: AttributeView): Boolean = {
    val slot = attributeView.slotView.slot
    !slot.multivalued && (attributeView match {
      case t: TypeAttributeView =>
        (t.typeView.runtimeType eq LocalizedTextType) && !t.typeView.isIri &&
        slot.implicitPrefix.isEmpty
      case _ => false
    })
  }

  private def rangeOf(s: SlotView): Reference[?] =
    s.slot.range.getOrElseFast(sv.getDefaultRange(s.definingSchema))

  /** Generate the triples of a slot that go on the class's NodeShape: the `sh:property` link, and
    * the checks that need the whole instance.
    *
    * @param nodeShape
    *   The class's NodeShape
    * @param property
    *   The IRI of the slot's PropertyShape
    */
  private def processSlotOnClass(
      sink: RdfSink,
      attributeView: AttributeView,
      nodeShape: Resource,
      property: Iri,
  ): Unit = {
    val s = attributeView.slotView
    val path = new Iri(s.uriStr)
    sink.triple(nodeShape, Shacl.property, property)
    processBooleanSlots(sink, path, rangeOf(s), s.slot, nodeShape, Check.PerInstance)
    if (isSingleText(attributeView)) processSingleText(sink, path, nodeShape)
  }

  /** Generate the PropertyShape of a slot.
    *
    * @param sink
    *   Receives the triples
    * @param attributeView
    *   Attribute to generate SHACL triples for.
    * @param order
    *   The slot's sh:order, if it has one
    * @param property
    *   The IRI of the PropertyShape.
    * @param groups
    *   Collects the slots referenced via `slot_group`, so that their sh:PropertyGroup declarations
    *   can be emitted once at the end.
    */
  private def processSlot(
      sink: RdfSink,
      attributeView: AttributeView,
      order: Option[Int],
      property: Iri,
      groups: mutable.Map[FullIri, SlotView],
  ): Unit = {
    val s = attributeView.slotView
    val slot = s.slot
    sink.triple(property, Rdf.`type`, Shacl.PropertyShape)
    slot.title.foreachFast { t =>
      langStringProperty(sink, property, Shacl.name, t)
    }
    slot.description.foreachFast { d =>
      langStringProperty(sink, property, Shacl.description, d)
    }
    slot.slotGroup.foreachFast { groupRef =>
      sv.resolve(groupRef.asInstanceOf[Reference[SlotView]]).foreachFast { groupView =>
        groups.getOrElseUpdate(groupView.uriStr, groupView)
        sink.triple(property, Shacl.group, new Iri(groupView.uriStr))
      }
    }
    processCardinality(
      sink,
      if (isIriIdentifier(attributeView)) slot.copy(required = false) else slot,
      if (slot.multivalued || isSingleText(attributeView)) None else ShaclGenerator.one,
      property,
    )
    val path = new Iri(s.uriStr)
    sink.triple(property, Shacl.path, path)
    processMainRange(sink, s, slot, property)
    processBooleanSlots(sink, path, rangeOf(s), slot, property, Check.PerValue)
    processConstraints(sink, attributeView, property)
    order.foreachFast(o =>
      sink.triple(property, Shacl.order, Literal(o.toString, XmlSchema.integer)),
    )
  }

  /** Whether the slot is an identifier whose values are IRIs. The identifier is then the node's
    * IRI, so stating it as a property is optional.
    */
  private def isIriIdentifier(attributeView: AttributeView): Boolean =
    attributeView.slotView.slot.identifier && (attributeView match {
      case t: TypeAttributeView => t.subjectType.isIri
      case _ => false
    })

  /** Whether the PropertyShape of the slot has `sh:minCount` above 0. */
  private def requiresValue(attributeView: AttributeView): Boolean = {
    val slot = attributeView.slotView.slot
    slot.minimumCardinality
      .orElseFast(slot.exactCardinality)
      .orElseFast(
        if (slot.required && !isIriIdentifier(attributeView)) ShaclGenerator.one else None,
      )
      .exists(_ > 0)
  }

  /** Declare the slots used as `slot_group` targets as sh:PropertyGroup instances, so that the
    * sh:group references made by PropertyShapes point at well-typed, labeled nodes.
    */
  private def processGroups(sink: RdfSink, groups: mutable.Map[FullIri, SlotView]): Unit =
    groups.values.foreach { g =>
      val groupIri = new Iri(g.uriStr)
      sink.triple(groupIri, Rdf.`type`, Shacl.PropertyGroup)
      langStringProperty(
        sink,
        groupIri,
        Rdfs.label,
        g.slot.title.getOrElseFast(PlainText(g.name)),
      )
      g.slot.description.foreachFast { d =>
        langStringProperty(sink, groupIri, Rdfs.comment, d)
      }
      g.slot.rank.foreachFast { r =>
        sink.triple(groupIri, Shacl.order, Literal(r.toString, XmlSchema.integer))
      }
    }

  /** Generates SHACL shapes and pushes the namespaces and triples into the provided [[RdfSink]].
    *
    * @param sink
    *   The sink that receives namespace declarations and triples.
    * @param options
    *   What to generate. See [[ShaclGeneratorOptions]].
    */
  override final def generate(
      sink: RdfSink,
      options: ShaclGeneratorOptions,
  ): Unit = {
    import options.{declareClasses, onlyClassesFromRootSchema, open}
    warnings.clear()
    addNamespaces(sink, defaultPrefixes)
    val classes =
      if (onlyClassesFromRootSchema) sv.classes.filter {
        val root = sv.root
        kv => kv._2.definingSchema eq root
      }
      else sv.classes
    val clashes = ClashCheck("SHACL")
    clashes.defaultUris(classes.values)
    classes.values.foreach(clashes.defaultSlotUris)
    val groups = mutable.LinkedHashMap.empty[FullIri, SlotView]
    // IRIs that a PropertyShape must not get
    val taken = mutable.HashSet.empty[String]
    sv.classes.values.foreach(c => taken.add(c.uriStr))
    sv.slotDefinitions.values.foreach(s => taken.add(s.uriStr))
    // Names of the classes that are parents of other classes, including in imported schemas.
    val parentNames = java.util.HashSet[String]()
    sv.classes.values.foreach(_.parents.foreach(p => parentNames.add(p.name)))
    // In declaration order: the class's own slots, then its ancestors'. The type designator gets
    // no PropertyShape: in RDF, the class of an instance is its `rdf:type`, which closed shapes
    // list in sh:ignoredProperties.
    def viewsOf(c: ClassView): Vector[AttributeView] = {
      val declared = c.ancestorsWithSelf.iterator
        .flatMap(a => a.cls.attributes.keysIterator ++ a.cls.slots.iterator.map(_.value))
        .distinct
        .zipWithIndex
        .toMap
      c.attributeViews.values.toVector
        .filterNot(_.slotView.slot.designatesType)
        .sortBy(av => declared.getOrElse(av.slotView.name, Int.MaxValue))
    }
    val orders = mutable.HashMap.empty[ClassName, Map[SlotName, Int]]
    def ordersOf(c: ClassView): Map[SlotName, Int] =
      orders.getOrElseUpdate(c.name, slotOrders(viewsOf(c)))
    // A class shares the PropertyShape of a parent that has the same slot, as the same object, and
    // the same sh:order. The shape then only exists once, on the topmost class that has it.
    def sharedFrom(c: ClassView, name: SlotName): ClassView = {
      val slot = c.derivedAttributes(name)
      val order = ordersOf(c).get(name)
      c.parents.find { p =>
        classes.contains(p.name) && p.derivedAttributes.get(name).exists(_ eq slot) &&
        ordersOf(p).get(name) == order
      }.orNull
    }
    val ownShapeIris = mutable.HashMap.empty[ClassName, Map[SlotName, Iri]]
    def ownShapeIrisOf(c: ClassView): Map[SlotName, Iri] =
      ownShapeIris.getOrElseUpdate(
        c.name,
        propertyShapeIris(
          c.uriStr,
          viewsOf(c).filter(av => sharedFrom(c, av.slotView.name) eq null),
          taken,
        ),
      )
    def shapeIri(c: ClassView, name: SlotName): Iri = {
      val from = sharedFrom(c, name)
      if (from ne null) shapeIri(from, name) else ownShapeIrisOf(c)(name)
    }
    // A class can give a parent's slot another `slot_uri`, which SHACL can't express. If the parent
    // requires the slot, its shape rejects every instance of the class, so the class doesn't get
    // `rdfs:subClassOf` that parent. Returns the IRIs of these parents.
    def conflictingParents(c: ClassView): Set[FullIri] = {
      val views = c.attributeViews
      c.parents.filter { p =>
        var requires = false
        p.attributeViews.foreach { (name, parentView) =>
          views.get(name).foreachFast { view =>
            if (
              !view.slotView.slot.designatesType && view.slotView.uriStr != parentView.slotView.uriStr
            ) {
              warn(s"${c.name}.$name", ShaclGenerator.ChangedSlotUri)
              if (declareClasses && requiresValue(parentView)) requires = true
            }
          }
        }
        if (requires) warn(s"${c.name} (${p.name})", ShaclGenerator.ConflictingParent)
        requires
      }.map(_.uriStr).toSet
    }
    // With `declare_classes`, the shape is also the class, so it applies to the class's instances
    // without `sh:targetClass`.
    def declareClass(c: ClassView, iri: Iri, conflicting: Set[FullIri]): Unit = {
      sink.triple(iri, Rdf.`type`, Rdfs.Class)
      // `is_a` first, as the SHACL importer reads the first parent as `is_a`. A parent can have the
      // same `class_uri`.
      (c.cls.isA.toList ++ c.cls.mixins)
        .flatMap(r => sv.resolve(r.asInstanceOf[Reference[ClassView]]))
        .map(_.uriStr)
        .distinct
        .filter(p => p != c.uriStr && !conflicting(p))
        .foreach(p => sink.triple(iri, Rdfs.subClassOf, Iri(p)))
    }
    classes.values.foreach { c =>
      // The shape also applies to instances of subclasses when the data graph has the
      // `rdfs:subClassOf` triples, and these instances can have more slots. So a class with
      // subclasses gets an open shape.
      val closed = !open && c.isConcrete && !c.allowsExtraSlots && !parentNames.contains(c.name)
      val views = viewsOf(c)
      val classNameIri = new Iri(c.uriStr)
      val conflicting = conflictingParents(c)
      // A shape that checks nothing is left out, such as one for `rdf:List`, which an ontology
      // only uses as a range. The class still gets its `rdfs:subClassOf`.
      if (!closed && views.isEmpty) {
        if (declareClasses && c.parents.exists(_.uriStr != c.uriStr))
          declareClass(c, classNameIri, conflicting)
      } else {
        sink.triple(classNameIri, Rdf.`type`, Shacl.NodeShape)
        if (declareClasses) declareClass(c, classNameIri, conflicting)
        c.cls.title.foreachFast { t =>
          langStringProperty(sink, classNameIri, Rdfs.label, t)
        }
        c.cls.description.foreachFast { d =>
          langStringProperty(sink, classNameIri, Rdfs.comment, d)
        }
        // `false` is the default. Leaving it out lets another graph close the shape.
        if (closed) {
          sink.triple(classNameIri, Shacl.closed, Literal("true", XmlSchema.boolean))
          sink.list(classNameIri, Shacl.ignoredProperties, Seq(Rdf.`type`))
        }
        val own = ownShapeIrisOf(c)
        // The NodeShape comes first, then its own PropertyShapes, so Turtle can write each in one
        // block.
        views.foreach { av =>
          processSlotOnClass(sink, av, classNameIri, shapeIri(c, av.slotView.name))
        }
        if (!declareClasses) sink.triple(classNameIri, Shacl.targetClass, classNameIri)
        views.foreach { av =>
          own.get(av.slotView.name).foreachFast { iri =>
            processSlot(sink, av, ordersOf(c).get(av.slotView.name), iri, groups)
          }
        }
      }
    }
    processGroups(sink, groups)
  }

  /** The sh:order of each slot, by name. Only a class that ranks some of its slots has an order:
    * the ranked slots by `rank`, then the others in declaration order.
    */
  private def slotOrders(views: Seq[AttributeView]): Map[SlotName, Int] = {
    val ranks = views.flatMap(_.slotView.slot.rank)
    if (ranks.isEmpty) Map.empty
    else {
      var next = math.max(0, ranks.max + 1)
      views.map { av =>
        av.slotView.name -> av.slotView.slot.rank.getOrElse { next += 1; next - 1 }
      }.toMap
    }
  }

  /** PropertyShape IRIs by slot name, like `<class IRI>-<local name of the path>`, so other graphs
    * can refer to a shape, e.g. to deactivate it. Clashes are numbered: `-1`, `-2`, and so on.
    */
  private def propertyShapeIris(
      classIri: FullIri,
      views: Iterable[AttributeView],
      taken: mutable.HashSet[String],
  ): Map[SlotName, Iri] = {
    val out = Map.newBuilder[SlotName, Iri]
    views
      .groupBy(av => s"$classIri-${localName(av.slotView.uriStr, av.slotView.name)}")
      .toSeq
      .sortBy(_._1)
      .foreach { (base, group) =>
        if (group.sizeIs == 1 && taken.add(base)) out.addOne(group.head.slotView.name -> Iri(base))
        else {
          var i = 0
          group.toSeq.sortBy(av => (av.slotView.uriStr, av.slotView.name)).foreach { av =>
            var iri = base
            while ({ i += 1; iri = s"$base-$i"; !taken.add(iri) }) ()
            out.addOne(av.slotView.name -> Iri(iri))
          }
        }
      }
    out.result()
  }

  /** The part of `iri` after the last `#`, `/` or `:`, or `fallback` if that is empty. */
  private def localName(iri: FullIri, fallback: String): String = {
    val start = math.max(math.max(iri.lastIndexOf('#'), iri.lastIndexOf('/')), iri.lastIndexOf(':'))
    if (start == iri.length - 1) fallback else iri.substring(start + 1)
  }

  private val defaultPrefixes = Array(
    ("rdf", "http://www.w3.org/1999/02/22-rdf-syntax-ns#"),
    ("sh", "http://www.w3.org/ns/shacl#"),
    ("xsd", "http://www.w3.org/2001/XMLSchema#"),
    ("rdfs", "http://www.w3.org/2000/01/rdf-schema#"),
  )
}

object ShaclGenerator {

  /** Classes that hold any value. */
  private[shacl] val anyValue: Set[Iri] = Set(Rdfs.Resource, Owl.Thing, Rdfs.Literal)

  /** Warning about a class that gives a slot of a parent another `slot_uri`. */
  val ChangedSlotUri = "Slot with another `slot_uri` than in a parent class"

  /** Warning about a parent that the class doesn't get `rdfs:subClassOf` for. */
  val ConflictingParent =
    "Parent class that requires a slot that the class gives another `slot_uri`, so it isn't in " +
      "the class's `rdfs:subClassOf`"

  /** The implied cardinality of a `required` / single-valued slot. */
  private val one: Option[Int] = new Some(1)

  /** How a boolean slot is checked. See [[ShaclGenerator.processBooleanSlots]]. */
  private enum Check {
    case PerValue, PerInstance
  }

}
