package eu.neverblink.linkml.generator.jsonldcontext

import eu.neverblink.linkml.generator.util.ClashCheck
import com.github.plokhotnyuk.jsoniter_scala.core.{
  JsonValueCodec,
  WriterConfig,
  writeToStream,
  writeToString,
}
import eu.neverblink.linkml.generator.{JsonDocumentGenerator, WarningGenerator}
import eu.neverblink.linkml.generator.options.{
  GeneratedDocument,
  GeneratorWarning,
  JsonLdContextGeneratorOptions,
}
import eu.neverblink.linkml.runtime.{FullIri, PrefixMap}
import eu.neverblink.linkml.schemaview.*
import eu.neverblink.linkml.schemaview.CollectionForm.SimpleDict

import scala.collection.mutable

/** Generates a JSON-LD 1.1 context for the JSON data of the schema. What a context can't express
  * goes to [[JsonLdContextDocument.warnings]].
  */
class JsonLdContextGenerator(using sv: SchemaView)
    extends JsonDocumentGenerator[JsonLdContextGeneratorOptions, JsonLdContextDocument],
      WarningGenerator[JsonLdContextGeneratorOptions] {

  override protected def defaultOptions: JsonLdContextGeneratorOptions =
    JsonLdContextGeneratorOptions()

  override protected def codec: JsonValueCodec[JsonLdContextDocument] =
    JsonLdContextDocument.codec

  override protected def writerConfig(options: JsonLdContextGeneratorOptions): WriterConfig =
    WriterConfig.withIndentionStep(options.indentationStep)

  def generate(
      options: JsonLdContextGeneratorOptions = defaultOptions,
  ): JsonLdContextDocument =
    JsonLdContextBuilder(options).document

  def writeWithWarnings(
      out: java.io.OutputStream,
      options: JsonLdContextGeneratorOptions = defaultOptions,
  ): Seq[GeneratorWarning] = {
    val document = generate(options)
    writeToStream(document, out, writerConfig(options))(using codec)
    document.warnings
  }

  def serializeWithWarnings(
      options: JsonLdContextGeneratorOptions = defaultOptions,
  ): GeneratedDocument = {
    val document = generate(options)
    GeneratedDocument(
      writeToString(document, writerConfig(options))(using codec),
      document.warnings,
    )
  }
}

private object JsonLdContextBuilder {
  val XsdString = "http://www.w3.org/2001/XMLSchema#string"

  /** Datatypes JSON-LD gives to JSON strings, integers and booleans by default. */
  val NativeTypes: Set[Option[String]] = Set(
    None,
    Some("http://www.w3.org/2001/XMLSchema#integer"),
    Some("http://www.w3.org/2001/XMLSchema#boolean"),
  )

  /** A term without its scoped context.
    *
    * @param ranges
    *   Classes of the inlined objects in its values
    */
  final case class Base(entry: Entry, ranges: Seq[ClassName] = Nil) {
    override val hashCode: Int = scala.util.hashing.MurmurHash3.productHash(this)
  }

  /** Classes of the objects at one place in a document, with their scoped terms. */
  final case class Position(classes: Seq[ClassName], terms: Seq[(String, Base)])

  /** Whether the namespace can be a simple prefix definition. */
  def endsWithDelimiter(namespace: String): Boolean =
    namespace.nonEmpty && ":/?#[]@".indexOf(namespace.last) >= 0
}

private final class JsonLdContextBuilder(options: JsonLdContextGeneratorOptions)(using
    sv: SchemaView,
) {
  import JsonLdContextBuilder.*

  // Places of each kind of warning
  private val warnings = mutable.LinkedHashMap.empty[String, mutable.LinkedHashSet[String]]

  // Only what a frame can't turn back into JSON
  private def frameWarn(where: String, kind: String): Unit = if options.frame then warn(where, kind)

  private def warn(where: String, kind: String): Unit =
    warnings.getOrElseUpdate(kind, mutable.LinkedHashSet.empty) += where

  private def generatorWarnings: Seq[GeneratorWarning] =
    warnings.toSeq.map((kind, places) => GeneratorWarning(kind, places.toSeq))

  // Root schema's prefixes win
  private val declaredPrefixes: Seq[(String, String)] = {
    val seen = mutable.LinkedHashMap.empty[String, String]
    sv.schemas.foreach(_.prefixes.values.foreach { p =>
      seen.getOrElseUpdate(p.prefixPrefix, p.prefixReference.original)
    })
    seen.toSeq
  }

  private val declaredPrefixMap = PrefixMap(declaredPrefixes)

  private val treeRoot: Option[ClassView] = sv.treeRootWithOverride(options.treeRoot).get

  treeRoot.foreach { root =>
    root.treeRootInlineType(None) match {
      case _: InlineType.dict =>
        warn(root.name, "Tree root that is a dict")
      case _ =>
    }
  }

  private def classesAt(cv: ClassView): Seq[ClassName] =
    if cv.typeDesignator.isEmpty || cv.typeDesignatorMembers.isEmpty then Seq(cv.name)
    else cv.typeDesignatorMembers.map(_.name)

  private val rootClasses: Seq[ClassName] =
    treeRoot.fold(sv.sortedClasses.filter(_.isConcrete).map(_.name))(classesAt)

  // Terms

  private val clashes = ClashCheck("JSON-LD")

  private val termsCache = mutable.HashMap.empty[ClassName, Seq[(String, Base)]]

  private def termsOf(className: ClassName): Seq[(String, Base)] =
    termsCache.getOrElseUpdate(
      className, {
        val cls = sv.classes(className)
        clashes.dataNames(cls)
        clashes.defaultSlotUris(cls)
        cls.sortedAttributeViews.flatMap { av =>
          val key = av.slotView.aliasedName
          val where = s"${cls.name}.${av.slotView.name}"
          if validKey(key, av.slotView.uriStr) then Some(key -> term(where, key, av))
          else {
            warn(s"$where ('$key')", "Key that isn't a valid term")
            None
          }
        }
      },
    )

  /** JSON-LD 1.1 requires a term with `:` or `/` to expand to its own IRI. */
  private def validKey(key: String, iri: FullIri): Boolean =
    key.nonEmpty && !key.startsWith("@") && {
      val looksLikeIri = key.indexOf('/') >= 0 || key.lastIndexOf(':', key.length - 2) > 0
      !looksLikeIri || key == iri || declaredPrefixMap.expandOrNull(key) == iri
    }

  private def term(where: String, key: String, av: AttributeView): Base = {
    val base = termWithoutSet(where, key, av)
    // @set keeps lists of one value as lists when compacting
    base.entry match {
      case t: Entry.Term if av.slotView.slot.multivalued && t.container.isEmpty =>
        base.copy(entry = t.copy(container = Some("@set")))
      case _ => base
    }
  }

  private def termWithoutSet(where: String, key: String, av: AttributeView): Base = {
    val slot = av.slotView
    if slot.slot.identifier then Base(identifier(where, av))
    else if slot.slot.designatesType then Base(Entry.Simple("@type"))
    else {
      val alternatives = rangeAlternatives(av)
      if alternatives.isEmpty then single(where, key, av)
      else
        combine(where, slot.uriStr, alternatives.map(a => single(where, key, a) -> stringValues(a)))
    }
  }

  private def identifier(where: String, av: AttributeView): Entry =
    av match {
      case tav: TypeAttributeView if !isJsonString(tav.typeView) =>
        warn(where, "Number or boolean identifier")
        Entry.Term(av.slotView.uriStr, `type` = datatype(where, tav.typeView))
      case tav: TypeAttributeView =>
        tav.subjectType match {
          case SubjectType.base =>
            warn(where, "String identifier without its literal value")
            frameWarn(where, "String identifier or reference, framed as a full IRI")
          case _: SubjectType.implicitPrefix =>
            warn(where, "Identifier with an implicit prefix")
          case SubjectType.curie =>
          case _ => frameWarn(where, "URI, framed as a CURIE")
        }
        Entry.Simple("@id")
      case _ => Entry.Simple("@id")
    }

  private def isJsonString(tv: TypeView): Boolean =
    tv.isUnion || (tv.runtimeType match {
      case IntegerType | FloatType | DoubleType | DecimalType | BooleanType => false
      case _ => true
    })

  private def single(where: String, key: String, av: AttributeView): Base = {
    val slot = av.slotView
    val iri = slot.uriStr
    av match {
      case _: AnyView =>
        warn(where, "Value of range Any")
        Base(Entry.Term(iri))
      case tav: TypeAttributeView =>
        val tv = tav.typeView
        if !tv.isUnion && (tv.runtimeType eq LocalizedTextType) then {
          if slot.slot.multivalued then warn(where, "List of language maps")
          frameWarn(where, "Text without a language, framed as @none")
          Base(Entry.Term(iri, container = Some("@language")))
        } else Base(literalOrIri(where, key, iri, tav.subjectType, tv))
      case EnumAttributeView(_, _, ev) =>
        Base(Entry.Term(iri, `type` = Some("@vocab"), context = Some(enumValues(where, ev))))
      case ClassReferenceAttributeView(_, _, _, id) if !isJsonString(id.typeView) =>
        warn(where, "Number or boolean reference")
        Base(Entry.Term(iri))
      case ClassReferenceAttributeView(_, _, _, id) =>
        val reference = id.subjectType match {
          case implicitPrefix: SubjectType.implicitPrefix => implicitPrefix
          case SubjectType.base =>
            frameWarn(where, "String identifier or reference, framed as a full IRI")
            SubjectType.curie
          case SubjectType.curie => SubjectType.curie
          case _ =>
            frameWarn(where, "URI, framed as a CURIE")
            SubjectType.curie
        }
        Base(literalOrIri(where, key, iri, reference, id.typeView))
      case ClassInlineAttributeView(_, _, cv, inlineType) =>
        val entry = inlineType match {
          case InlineType.dict(form) =>
            if form.isInstanceOf[SimpleDict] then warn(where, "SimpleDict")
            val keySlot = cv.derivedAttributes(form.key)
            if keySlot.slot.identifier then Entry.Term(iri, container = Some("@id"))
            else Entry.Term(iri, container = Some("@index"), index = Some(keySlot.aliasedName))
          case _ => Entry.Term(iri)
        }
        Base(entry, classesAt(cv))
    }
  }

  private def literalOrIri(
      where: String,
      key: String,
      iri: FullIri,
      subjectType: SubjectType,
      tv: TypeView,
  ): Entry.Term =
    subjectType match {
      case SubjectType.implicitPrefix(namespace) =>
        // Reset so that no other term expands the value, but keep this term for its @type
        val inner = Entry.Term(iri, `type` = Some("@vocab"))
        val scoped = Context(Seq(key -> inner), reset = true, vocab = Some(namespace))
        Entry.Term(iri, `type` = Some("@vocab"), context = Some(scoped))
      case SubjectType.base =>
        if !tv.isUnion then Entry.Term(iri, `type` = datatype(where, tv))
        else {
          val members = tv.unionAlternatives.map { member =>
            if member.isIri then Some("@id") else datatype(where, member)
          }.distinct
          if members.sizeIs == 1 then Entry.Term(iri, `type` = members.head)
          else {
            if !members.forall(NativeTypes.contains) then
              warn(s"$where (${tv.name})", "Union type with conflicting members")
            Entry.Term(iri)
          }
        }
      case other =>
        if other != SubjectType.curie then frameWarn(where, "URI, framed as a CURIE")
        Entry.Term(iri, `type` = Some("@id"))
    }

  private def datatype(where: String, tv: TypeView): Option[String] = {
    if tv.runtimeType eq DecimalType then warn(where, "Decimal, written as \"1.5E0\"^^xsd:decimal")
    tv.runtimeType match {
      case FloatType | DoubleType | DecimalType =>
        frameWarn(where, "Float, double or decimal, framed under the slot IRI")
      case _ =>
    }
    // JSON-LD gives JSON integers and booleans these datatypes, and compacts them only uncoerced
    Option.when(tv.uriStr != XsdString && !NativeTypes.contains(Some(tv.uriStr)))(tv.uriStr)
  }

  private def enumValues(where: String, ev: EnumView): Context =
    Context(ev.derivedValues.flatMap { pv =>
      val value = pv.aliasedName
      if validKey(value, pv.uriStr) then Some(value -> Entry.Simple(pv.uriStr))
      else {
        warn(s"$where ('$value')", "Enum value that isn't a valid term")
        None
      }
    })

  /** One term for several ranges, each flagged with whether its values are strings. `@type` doesn't
    * affect objects, and `@id` and `@vocab` don't affect numbers and booleans.
    */
  private def combine(where: String, iri: FullIri, alternatives: Seq[(Base, Boolean)]): Base = {
    val ranges = alternatives.flatMap(_._1.ranges).distinct
    val plain = alternatives.filter(_._1.ranges.isEmpty)
    val strings = plain.filter(_._2).map(_._1.entry).distinct
    val others = plain.filterNot(_._2).map(_._1.entry).distinct
    val enums = strings.collect {
      case Entry.Term(_, Some("@vocab"), None, None, Some(values), false) if !values.reset => values
    }
    val forStrings = strings match {
      case Seq() => None
      case Seq(only) => Some(only)
      case _ if enums.sizeIs == strings.size =>
        val values = enums.flatMap(_.entries).distinct
        val clashes = values.groupBy(_._1).collect { case (v, e) if e.sizeIs > 1 => v }
        if clashes.nonEmpty then
          warn(s"$where (${clashes.toSeq.sorted.mkString(", ")})", "Enum value with two meanings")
        val unique = values.distinctBy(_._1)
        Some(Entry.Term(iri, `type` = Some("@vocab"), context = Some(Context(unique))))
      case _ =>
        warn(where, "Slot with conflicting ranges")
        Some(Entry.Term(iri))
    }
    val entry = (forStrings, others) match {
      case (None, Seq()) => Entry.Term(iri)
      case (None, Seq(only)) => only
      case _ =>
        val stringType = forStrings.collect { case t: Entry.Term => t.`type` }.flatten
        val keepsNative = stringType.forall(t => t == "@id" || t == "@vocab")
        val native = others.forall {
          case t: Entry.Term =>
            t.context.isEmpty && t.container.isEmpty && NativeTypes.contains(t.`type`)
          case _ => false
        }
        if others.nonEmpty && !(native && keepsNative) then
          warn(where, "Slot with conflicting ranges")
        // A coerced term doesn't match a number or boolean when framing
        if others.nonEmpty && stringType.nonEmpty then
          frameWarn(where, "Number or boolean in a slot with coerced strings")
        forStrings.getOrElse(Entry.Term(iri))
    }
    entry match {
      case t: Entry.Term if t.context.isDefined && ranges.nonEmpty =>
        warn(where, "Slot with both objects and enum values")
        Base(entry)
      case _ => Base(entry, ranges)
    }
  }

  private def stringValues(av: AttributeView): Boolean = av match {
    case tav: TypeAttributeView => isJsonString(tav.typeView)
    case ClassReferenceAttributeView(_, _, _, id) => isJsonString(id.typeView)
    case _ => true
  }

  /** `any_of` and `exactly_one_of` ranges, unless the slot's own range covers them. */
  private def rangeAlternatives(av: AttributeView): Seq[AttributeView] = {
    val alternatives = av.rangeAlternatives
    val ownWithin = av.slotView.slot.range.exists { own =>
      val ancestors = sv.classes.get(ClassName(own.value)).map(_.ancestorsWithSelf.map(_.name))
        .orElse(sv.types.get(TypeName(own.value)).map(_.ancestorsWithSelf.map(_.name)))
        .getOrElse(Seq(ElementName.of(own)))
      alternatives.exists(_.slotView.slot.range.exists(r => ancestors.exists(_ == r.value)))
    }
    if ownWithin then Nil else alternatives
  }

  // Keys with different meanings in different classes

  private val reachable: Seq[ClassName] = {
    val seen = mutable.LinkedHashSet.empty[ClassName]
    def visit(name: ClassName): Unit =
      if seen.add(name) then termsOf(name).foreach(_._2.ranges.foreach(visit))
    rootClasses.foreach(visit)
    seen.toSeq
  }

  private val versions: Map[String, Seq[Base]] =
    reachable.flatMap(termsOf).groupMap(_._1)(_._2).view.mapValues(_.distinct).toMap

  private val positionCache =
    mutable.HashMap.empty[Seq[ClassName], Seq[(String, Seq[(ClassName, Base)])]]

  private def positionVersions(classes: Seq[ClassName]): Seq[(String, Seq[(ClassName, Base)])] =
    positionCache.getOrElseUpdate(
      classes, {
        val byKey = mutable.LinkedHashMap.empty[String, mutable.ListBuffer[(ClassName, Base)]]
        classes.foreach(c =>
          termsOf(c).foreach((k, b) => byKey.getOrElseUpdate(k, mutable.ListBuffer.empty) += c -> b),
        )
        byKey.toSeq.map((k, v) => k -> v.toSeq)
      },
    )

  /** Groups term versions that give the same RDF, and finds the keys with more than one group.
    * Versions are split by entry, then by the groups of their objects' terms, until stable.
    */
  private val (sameRdf: Map[Base, Int], contested: Set[String]) = {
    val all = versions.values.flatten.toSeq.distinct
    // An alias of @type only goes where a class has it, or the alias names every @type
    def contestedBy(ids: Map[Base, Int]): Set[String] =
      versions.collect {
        case (k, v)
            if v.map(ids).distinct.sizeIs > 1 || v.exists(_.entry == Entry.Simple("@type")) =>
          k
      }.toSet
    def numbered[K](keyOf: Base => K): Map[Base, Int] = {
      val numbers = mutable.HashMap.empty[K, Int]
      all.map(b => b -> numbers.getOrElseUpdate(keyOf(b), numbers.size)).toMap
    }
    var ids = numbered(_.entry)
    var keys = contestedBy(ids)
    var size = -1
    while size != ids.values.toSet.size do {
      size = ids.values.toSet.size
      val previous = ids
      val needed = keys
      ids = numbered { b =>
        val objects = positionVersions(b.ranges).collect {
          case (k, v) if needed.contains(k) => k -> v.map(x => previous(x._2)).distinct.sorted
        }
        (previous(b), objects.sortBy(_._1))
      }
      keys = contestedBy(ids)
    }
    (ids, keys)
  }

  // Type-scoped terms of classes with a type designator
  private val typeScoped =
    mutable.LinkedHashMap.empty[ClassName, mutable.LinkedHashMap[String, Base]]

  private val positionTermsCache = mutable.HashMap.empty[Seq[ClassName], Seq[(String, Base)]]

  /** Terms at a place with objects of `classes`. Where they disagree, the first wins, and a type
    * designator gets type-scoped terms.
    */
  private def positionTerms(classes: Seq[ClassName]): Seq[(String, Base)] =
    positionTermsCache.getOrElseUpdate(classes, positionTermsUncached(classes))

  private def positionTermsUncached(classes: Seq[ClassName]): Seq[(String, Base)] =
    positionVersions(classes).map { (key, byClass) =>
      val distinct = byClass.map(_._2).distinctBy(sameRdf)
      if distinct.sizeIs > 1 then {
        val designated = classes.forall(c => sv.classes(c).typeDesignator.isDefined)
        if designated then
          byClass.foreach((c, b) =>
            typeScoped.getOrElseUpdate(c, mutable.LinkedHashMap.empty).update(key, b),
          )
        else
          warn(
            s"$key (${byClass.map(_._1).mkString(", ")})",
            "Key with different meanings at the top",
          )
      }
      key -> distinct.head
    }

  private def finalEntry(base: Base, stack: List[Position]): Entry =
    if base.ranges.isEmpty then base.entry
    else
      scoped(base.ranges, stack).fold(base.entry) { context =>
        base.entry match {
          case t: Entry.Term => t.copy(context = Some(context))
          case Entry.Simple(id) => Entry.Term(id, context = Some(context))
        }
      }

  // Scoped contexts are copied for every place they apply, which can grow exponentially

  private var budget = 10000

  private def size(entry: Entry): Int = entry match {
    case t: Entry.Term => 1 + t.context.fold(0)(_.entries.map(e => size(e._2)).sum)
    case _ => 1
  }

  /** Terms of contested keys for objects of `classes`. Propagates to nested objects. */
  private def scoped(classes: Seq[ClassName], stack: List[Position]): Option[Context] = {
    val terms = positionTerms(classes).filter((k, _) => contested.contains(k))
    if terms.isEmpty then None
    else if stack.exists(_.classes == classes) then {
      // The outer context still applies, unless one in between changed these keys
      val between = stack.takeWhile(_.classes != classes)
      val own = terms.toMap
      val changed = between.flatMap(_.terms).collect {
        case (k, b) if own.get(k).exists(o => sameRdf(o) != sameRdf(b)) => k
      }.distinct
      if changed.nonEmpty then
        warn(
          s"${classes.mkString(", ")} (${changed.mkString(", ")})",
          "Key with different meanings in nested objects",
        )
      None
    } else if budget < terms.map((_, b) => size(b.entry)).sum then {
      if budget >= 0 then warn(sv.root.name, "Too many keys with different meanings")
      budget = -1
      None
    } else {
      budget -= terms.map((_, b) => size(b.entry)).sum
      val position = Position(classes, terms)
      Some(Context(terms.map((k, b) => k -> finalEntry(b, position :: stack))))
    }
  }

  // The document

  // Every place, so that type-scoped terms are complete before the class terms are written
  (rootClasses +: reachable.flatMap(termsOf).map(_._2.ranges).filter(_.nonEmpty)).distinct
    .foreach(positionTerms)

  private val terms: Seq[(String, Entry)] = {
    val root = positionTerms(rootClasses)
    val rootPosition = Position(rootClasses, root.filter((k, _) => contested.contains(k)))
    val rootKeys = root.map(_._1).toSet
    val fromRoot = root.map((k, b) => k -> finalEntry(b, rootPosition :: Nil))
    // Contested keys elsewhere come from scoped contexts
    val others = versions.toSeq.sortBy(_._1).collect {
      case (k, v) if !rootKeys.contains(k) && !contested.contains(k) => k -> finalEntry(v.head, Nil)
    }
    val slotTerms = fromRoot ++ others
    val slotKeys = versions.keySet
    val classTerms = for
      name <- reachable
      cls = sv.classes(name)
      if cls.typeDesignator.isDefined
      value <- cls.typeDesignatorValues
      if !slotKeys.contains(value) || {
        warn(s"${cls.name} ('$value')", "Type designator value that is also a key")
        false
      }
      if validKey(value, cls.uriStr)
    yield {
      val own = typeScoped.get(name).map { ts =>
        Context(ts.toSeq.map((k, b) => k -> finalEntry(b, Nil)))
      }
      value -> own.fold(Entry.Simple(cls.uriStr))(c => Entry.Term(cls.uriStr, context = Some(c)))
    }
    (slotTerms ++ classTerms.distinctBy(_._1)).sortBy(_._1)
  }

  private val emittedPrefixes: Seq[(String, String)] = sv.root.emitPrefixes.flatMap { prefix =>
    Option(sv.rootPrefixes.namespaceOrNull(prefix)).map(prefix -> _)
  }

  /** Prefixes the schema doesn't declare, but the data may use, as in LinkML-Python: the root's
    * `emit_prefixes`, and prefixes from `default_curi_maps` or the metamodel whose namespaces the
    * terms use.
    */
  private lazy val undeclaredPrefixes: Seq[(String, String)] = {
    val iris = mutable.HashSet.empty[String]
    def collect(context: Context): Unit = context.entries.foreach {
      case (_, Entry.Simple(id)) => iris += id
      case (_, t: Entry.Term) =>
        iris += t.id
        iris ++= t.`type`
        t.context.foreach(collect)
    }
    collect(Context(terms))
    val declaredNamespaces = declaredPrefixes.map(_._2).toSet
    val used = sv.schemas.flatMap(SchemaCodec.defaultPrefixes).distinctBy(_._2).filter {
      (_, namespace) =>
        !declaredNamespaces.contains(namespace) &&
        iris.exists(iri => iri.length > namespace.length && iri.startsWith(namespace))
    }
    val declared = declaredPrefixes.map(_._1).toSet
    (emittedPrefixes ++ used).filterNot((prefix, _) => declared.contains(prefix)).distinctBy(_._1)
  }

  // With full URIs, only the prefixes the schema asks for, for CURIEs in the data. A prefix such as
  // `@import` or `@vocab` would be a keyword, so it is left out.
  private val prefixes: Seq[(String, String)] = {
    val keys = terms.map(_._1).toSet ++ versions.keySet
    val all = if options.fullUris then emittedPrefixes else declaredPrefixes ++ undeclaredPrefixes
    all.filter { (prefix, _) =>
      if prefix.isEmpty || prefix.startsWith("@") then {
        warn(prefix, "Prefix that isn't a valid term")
        false
      } else
        !keys.contains(prefix) || {
          warn(prefix, "Prefix that is also a key")
          false
        }
    }.sortBy(_._1)
  }

  private val compaction: PrefixMap =
    if options.fullUris then PrefixMap.empty else PrefixMap(prefixes)

  private def compact(iri: String): String =
    if iri.startsWith("@") then iri
    else Option(compaction.compactOrNull(iri)).getOrElse(iri)

  // Enum and implicit prefix contexts stay in full: their terms can shadow prefixes

  private def compacted(context: Context): Context =
    context.copy(entries = context.entries.map { (key, entry) =>
      key -> (entry match {
        case Entry.Simple(id) => Entry.Simple(compact(id))
        case t: Entry.Term =>
          t.copy(
            id = compact(t.id),
            `type` = t.`type`.map(compact),
            context = if t.`type`.contains("@vocab") then t.context else t.context.map(compacted),
          )
      })
    })

  private def readsEnumValues(term: Entry.Term): Boolean =
    term.`type`.contains("@vocab") && term.context.exists(!_.reset)

  /** Enum values that can move to the outer context, so big enums are written once. */
  private val enumValues: Seq[(String, String)] = {
    val iris = mutable.LinkedHashMap.empty[String, mutable.Set[String]]
    def collect(context: Context): Unit = context.entries.foreach {
      case (_, t: Entry.Term) if readsEnumValues(t) =>
        t.context.get.entries.foreach {
          case (value, Entry.Simple(iri)) => iris.getOrElseUpdate(value, mutable.Set.empty) += iri
          case _ =>
        }
      case (_, t: Entry.Term) => t.context.filterNot(_.reset).foreach(collect)
      case _ =>
    }
    collect(Context(terms))
    val taken = terms.map(_._1).toSet ++ versions.keySet ++ prefixes.map(_._1)
    iris.toSeq.collect {
      case (value, i) if i.sizeIs == 1 && !taken.contains(value) => value -> i.head
    }
      .sortBy(_._1)
  }

  private val outerEnumValues = enumValues.toMap

  private def withoutEnumValues(context: Context): Context =
    context.copy(entries = context.entries.map {
      case (key, t: Entry.Term) if readsEnumValues(t) =>
        val rest = t.context.get.entries.filterNot {
          case (value, Entry.Simple(iri)) => outerEnumValues.get(value).contains(iri)
          case _ => false
        }
        key -> t.copy(context = Option.when(rest.nonEmpty)(t.context.get.copy(entries = rest)))
      case (key, t: Entry.Term) if t.context.exists(!_.reset) =>
        key -> t.copy(context = t.context.map(withoutEnumValues))
      case other => other
    })

  // Frame

  private var frameBudget = 10000

  /** Embeds inlined objects down to the first cycle, and never embeds references. A slot with both
    * embeds them all, so no inlined object is lost. Keys are IRIs, as a term with a map container
    * would read the frame as a map.
    */
  private def frameProperties(
      classes: Seq[ClassName],
      path: Set[Seq[ClassName]],
  ): Seq[(String, Frame)] =
    positionTerms(classes).flatMap { (term, base) =>
      val key = base.entry match {
        case t: Entry.Term => t.id
        case Entry.Simple(id) => id
      }
      base.entry match {
        case Entry.Term(_, Some("@id"), _, _, _, _) if base.ranges.isEmpty =>
          Some(key -> Frame(embed = Some("@never"), omitDefault = true))
        case _ if base.ranges.nonEmpty =>
          base.entry match {
            case Entry.Term(_, Some("@id"), _, _, _, _) =>
              frameWarn(
                s"$term (${classes.mkString(", ")})",
                "Slot with both references and inlined objects, framed as embedded",
              )
            case _ =>
          }
          val nested =
            if path.contains(base.ranges) || frameBudget <= 0 then Nil
            else {
              frameBudget -= 1
              frameProperties(base.ranges, path + base.ranges)
            }
          val frame = Frame(
            anyType = nested.nonEmpty,
            embed = Some("@always"),
            omitDefault = true,
            properties = nested,
          )
          Some(key -> frame)
        case _ => None
      }
    }

  private lazy val frame: Frame = {
    if treeRoot.isEmpty then warn(sv.root.name, "Frame without a tree root")
    // The frame matches the root class everywhere, not only at the top
    val roots = rootClasses.toSet
    val nested = (reachable.filterNot(roots).flatMap(termsOf) ++ rootClasses.flatMap(termsOf))
      .flatMap(_._2.ranges).toSet
    rootClasses.filter(nested.contains).foreach(
      frameWarn(_, "Tree root class inside other objects"),
    )
    val types = rootClasses.map(c => compact(sv.classes(c).uriStr))
    Frame(types = types, properties = frameProperties(rootClasses, Set(rootClasses)))
  }

  val document: JsonLdContextDocument = {
    val prefixEntries = prefixes.map { (prefix, namespace) =>
      prefix ->
        (if endsWithDelimiter(namespace) then Entry.Simple(namespace)
         else Entry.Term(namespace, prefix = true))
    }
    val termEntries = compacted(withoutEnumValues(Context(terms))).entries
    val valueEntries = enumValues.map((value, iri) => value -> Entry.Simple(compact(iri)))
    val context = Context(prefixEntries ++ termEntries ++ valueEntries)
    if !options.frame then JsonLdContextDocument(context, generatorWarnings)
    else {
      val built = frame
      val list = treeRoot.exists(_.treeRootInlineType(None) == InlineType.list)
      JsonLdContextDocument(context, generatorWarnings, Some(built), options.contextUrl, !list)
    }
  }
}
