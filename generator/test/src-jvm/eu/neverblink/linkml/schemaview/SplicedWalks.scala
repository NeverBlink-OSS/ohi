package eu.neverblink.linkml.schemaview

import eu.neverblink.linkml.metamodel.*
import eu.neverblink.linkml.nav.{Hit, PathCollector}
import eu.neverblink.linkml.runtime.*
import eu.neverblink.linkml.runtime.walk.*
import eu.neverblink.linkml.schemaview.SchemaReachabilityQuery.{ElementTypeTag, TaggedReference}

import scala.collection.mutable
import scala.compiletime.erasedValue

/** The three walks of `MetaWalksSpec` as actions for the generated [[MetaWalk]]: collectors of
  * references, a validator, and a collector of references with their paths.
  */
object SplicedWalks {

  // --- ReferenceCollector ---

  final class References(val out: mutable.Growable[TaggedReference], sv: SchemaView) {
    def add(tag: ElementTypeTag, r: Reference[?]): Unit = out.addOne((tag, r.value))

    /** Adds a reference to an element whose kind is known only from the schema. */
    def addElement(r: Reference[?]): Unit =
      sv.elements.get(r.value).foreach(ev => add(ElementTypeTag(ev.inner), r))
  }

  trait ReferenceActions
      extends NoResult[References],
        SameContext[References, Unit],
        IgnoreMissing[References, Unit] {
    inline def handles[T]: Boolean = inline erasedValue[T] match {
      case _: Reference[SubsetDefinition] => false
      case _: Reference[Element] => true
      case _ => false
    }
    inline def value[T](inline kind: ValueKind[T], x: T, c: References): Unit = inline x match {
      case r: Reference[ClassDefinition] => c.add(ElementTypeTag.classDef, r)
      case r: Reference[TypeDefinition] => c.add(ElementTypeTag.typeDef, r)
      case r: Reference[SlotDefinition] => c.add(ElementTypeTag.slotDef, r)
      case r: Reference[EnumDefinition] => c.add(ElementTypeTag.enumDef, r)
      case r: Reference[FunctionDefinition] => c.add(ElementTypeTag.functionDef, r)
      case r: Reference[Element] => c.addElement(r)
      case _ => ()
    }
  }

  /** Returns false for `domain_of` and `owner`, which SchemaView fills in when it loads a schema.
    */
  private inline def isRead(inline key: String): Boolean = key != "domain_of" && key != "owner"

  object AllReferences extends ReferenceActions {
    inline def enters(inline className: String, inline key: String): Boolean = isRead(key)
  }

  /** For a class, without its attributes. */
  object UnderivedClassReferences extends ReferenceActions {
    inline def enters(inline className: String, inline key: String): Boolean =
      isRead(key) && key != "attributes"
  }

  /** For a class, without the fields that are merged into its attributes. */
  object DerivedClassReferences extends ReferenceActions {
    inline def enters(inline className: String, inline key: String): Boolean =
      isRead(key) && (inline key match {
        case "is_a" | "mixins" | "slots" | "attributes" | "slot_usage" => false
        case _ => true
      })
  }

  val references: MetaWalk[References, Unit] = MetaWalk(AllReferences)

  def underivedClassReferences(x: ClassDefinition, c: References): Unit =
    MetaWalk.fields(
      UnderivedClassReferences,
      MetaWalk.kindsOf(UnderivedClassReferences),
      references,
      x,
      c,
    )

  def derivedClassReferences(x: ClassDefinition, c: References): Unit =
    MetaWalk.fields(
      DerivedClassReferences,
      MetaWalk.kindsOf(DerivedClassReferences),
      references,
      x,
      c,
    )

  // --- MacroValidator ---

  final class Validation(val sv: SchemaView, val vc: ValidatorContext) {
    def in(vc: ValidatorContext): Validation = new Validation(sv, vc)

    def check[T](validator: MacroValidator[T], x: T): ValidatorResult =
      validator.validate(x)(using sv, vc)

    /** Checks a missing `range`, which means the default range. The schema may not allow that. */
    def missingRange: ValidatorResult =
      if (vc.defaultRangeAllowed) ValidatorResult.ok
      else ValidatorResult(invalidDefaultRanges = Seq(InvalidDefaultRange("", vc.fromSchema)))
  }

  object ValidatorActions
      extends WalkActions[Validation, ValidatorResult],
        AllFields[Validation, ValidatorResult] {
    inline def handles[T]: Boolean = inline erasedValue[T] match {
      case _: UriOrCurie => true
      case _: Reference[Element] => true
      case _ => false
    }
    inline def value[T](inline kind: ValueKind[T], x: T, c: Validation): ValidatorResult =
      inline x match {
        case u: Uri => c.check(MacroValidator.uriValidator, u)
        case u: Curie => c.check(MacroValidator.curieValidator, u)
        case u: UriOrCurie => c.check(MacroValidator.uriOrCurieValidator, u)
        case r: Reference[Element] => c.check(MacroValidator.referenceValidator[Element], r)
        case _ => ValidatorResult.ok
      }
    inline def missing(
        inline className: String,
        inline key: String,
        c: Validation,
    ): ValidatorResult = inline key match {
      case "range" => c.missingRange
      case _ => ValidatorResult.ok
    }

    // Some slot references are scoped to the enclosing class and may refer to its attributes
    inline def enterObject[T](x: T, c: Validation): Validation = inline x match {
      case d: ClassDefinition => c.in(c.vc.withClassScope(d.name))
      case _ => c
    }
    inline def enterField(
        inline className: String,
        inline key: String,
        c: Validation,
    ): Validation = inline key match {
      case "range" => c.in(c.vc.asRange)
      case "returns" => c.in(c.vc.asOptionalRange)
      case "imports" => c.in(c.vc.asImport)
      case "unique_key_slots" | "defining_slots" | "slot_group" => c.in(c.vc.asLocalSlotRef)
      case _ => c
    }
    inline def enterItem(i: Int, c: Validation): Validation = c
    inline def enterEntry(k: String, c: Validation): Validation = c

    inline def empty: ValidatorResult = ValidatorResult.ok
    inline def isEmpty(r: ValidatorResult): Boolean = r.isEmpty
    inline def plus(a: ValidatorResult, b: ValidatorResult): ValidatorResult = a + b
    inline def fromField(r: ValidatorResult, inline key: String): ValidatorResult =
      r.prependedPath(key + "/")
    inline def fromItem(r: ValidatorResult, i: Int): ValidatorResult =
      r.prependedPath(i.toString.concat("/"))
    inline def fromEntry(r: ValidatorResult, k: String): ValidatorResult =
      r.prependedPath(k.concat("/"))
  }

  val validator: MetaWalk[Validation, ValidatorResult] = MetaWalk(ValidatorActions)

  // --- PathCollector ---

  final class Paths(path: String, out: mutable.Growable[Hit]) {
    def in(step: String): Paths = new Paths(path + "/" + step, out)
    def add(kind: String, r: Reference[?]): Unit = out.addOne(Hit(kind, r.value, path))
  }

  object PathActions extends NoResult[Paths], IgnoreMissing[Paths, Unit] {
    inline def handles[T]: Boolean = inline erasedValue[T] match {
      case _: Reference[Element] => true
      case _ => false
    }
    inline def value[T](inline kind: ValueKind[T], x: T, c: Paths): Unit = inline x match {
      case r: Reference[ClassDefinition] => c.add("class", r)
      case r: Reference[TypeDefinition] => c.add("type", r)
      case r: Reference[SlotDefinition] => c.add("slot", r)
      case r: Reference[EnumDefinition] => c.add("enum", r)
      case r: Reference[SubsetDefinition] => c.add("subset", r)
      case r: Reference[FunctionDefinition] => c.add("function", r)
      case r: Reference[Element] => c.add("element", r)
      case _ => ()
    }
    inline def enters(inline className: String, inline key: String): Boolean = isRead(key)
    inline def enterObject[T](x: T, c: Paths): Paths = c
    inline def enterField(inline className: String, inline key: String, c: Paths): Paths = c.in(key)
    inline def enterItem(i: Int, c: Paths): Paths = c.in(i.toString)
    inline def enterEntry(k: String, c: Paths): Paths = c.in(PathCollector.escape(k))
  }

  val paths: MetaWalk[Paths, Unit] = MetaWalk(PathActions)
}
