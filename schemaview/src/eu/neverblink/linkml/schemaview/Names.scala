package eu.neverblink.linkml.schemaview

import eu.neverblink.linkml.metamodel.*
import eu.neverblink.linkml.runtime.Reference

import scala.annotation.implicitNotFound
import scala.compiletime.requireConst
import scala.language.implicitConversions

// Types for the different kinds of names, so that the compiler finds mix-ups. They are strings at
// runtime. Each can be used as a String, except for ValueText, but a String needs an explicit
// conversion. A string literal can be used as the name of an element, as in `sv.classes("Person")`.

/** Shows that the type of a text is `String` itself. The name types ask for it, so that a name of
  * one kind isn't turned into another kind by accident.
  */
@implicitNotFound(
  "This text already has a type of its own, ${S}. To use the name of an element as one of another " +
    "kind, use `narrow`.",
)
final class PlainString[S] private ()

object PlainString {
  given PlainString[String] = PlainString()
}

/** A name in strict snake_case, as [[Case.base]] returns it. Two elements of one kind must not have
  * the same one.
  */
opaque type BaseName <: String = String

object BaseName {

  /** Use only for a text that already is a base name. */
  def unchecked(name: String): BaseName = name
}

/** The name of an element in a LinkML schema, as written there. */
opaque type ElementName >: Null <: String = String

object ElementName {
  def apply[S <: String](name: S)(using PlainString[S]): ElementName = name
  def of(ref: Reference[Element | ElementView[?, ?]]): ElementName = ref.value

  implicit inline def fromLiteral(inline name: String): ElementName = {
    requireConst(name)
    ElementName(name)
  }
}

opaque type ClassName >: Null <: ElementName = String

object ClassName {
  def apply[S <: String](name: S)(using PlainString[S]): ClassName = name

  /** [[name]] as the name of a class, to look it up as one, or if it is known to be one. */
  def narrow(name: ElementName): ClassName = name

  def of(ref: Reference[ClassDefinition | ClassView]): ClassName = ref.value

  /** The name in PascalCase, as is usual for classes. */
  def from(base: BaseName): ClassName = Case.baseToPascal(base)

  implicit inline def fromLiteral(inline name: String): ClassName = {
    requireConst(name)
    ClassName(name)
  }
}

opaque type EnumName >: Null <: ElementName = String

object EnumName {
  def apply[S <: String](name: S)(using PlainString[S]): EnumName = name

  /** [[name]] as the name of an enum, to look it up as one, or if it is known to be one. */
  def narrow(name: ElementName): EnumName = name

  def of(ref: Reference[EnumDefinition | EnumView]): EnumName = ref.value

  /** The name in PascalCase, as is usual for enums. */
  def from(base: BaseName): EnumName = Case.baseToPascal(base)

  implicit inline def fromLiteral(inline name: String): EnumName = {
    requireConst(name)
    EnumName(name)
  }
}

opaque type TypeName >: Null <: ElementName = String

object TypeName {
  def apply[S <: String](name: S)(using PlainString[S]): TypeName = name

  /** [[name]] as the name of a type, to look it up as one, or if it is known to be one. */
  def narrow(name: ElementName): TypeName = name

  def of(ref: Reference[TypeDefinition | TypeView]): TypeName = ref.value

  implicit inline def fromLiteral(inline name: String): TypeName = {
    requireConst(name)
    TypeName(name)
  }
}

opaque type SlotName >: Null <: ElementName = String

object SlotName {
  def apply[S <: String](name: S)(using PlainString[S]): SlotName = name

  /** [[name]] as the name of a slot, to look it up as one, or if it is known to be one. */
  def narrow(name: ElementName): SlotName = name

  def of(ref: Reference[SlotDefinition | SlotView]): SlotName = ref.value
  def from(base: BaseName): SlotName = base

  implicit inline def fromLiteral(inline name: String): SlotName = {
    requireConst(name)
    SlotName(name)
  }
}

opaque type SubsetName >: Null <: ElementName = String

object SubsetName {
  def apply[S <: String](name: S)(using PlainString[S]): SubsetName = name

  /** [[name]] as the name of a subset, to look it up as one, or if it is known to be one. */
  def narrow(name: ElementName): SubsetName = name

  def of(ref: Reference[SubsetDefinition | SubsetView]): SubsetName = ref.value

  implicit inline def fromLiteral(inline name: String): SubsetName = {
    requireConst(name)
    SubsetName(name)
  }
}

opaque type FunctionName >: Null <: ElementName = String

object FunctionName {
  def apply[S <: String](name: S)(using PlainString[S]): FunctionName = name

  /** [[name]] as the name of a function, to look it up as one, or if it is known to be one. */
  def narrow(name: ElementName): FunctionName = name

  def of(ref: Reference[FunctionDefinition | FunctionView]): FunctionName = ref.value

  implicit inline def fromLiteral(inline name: String): FunctionName = {
    requireConst(name)
    FunctionName(name)
  }
}

/** The text of a permissible value: its key in the schema, as in `ifabsent`. Data has the
  * [[AliasedName]] instead, which is different if the value has an `alias`. Not a String, so that
  * the two aren't mixed up.
  */
opaque type ValueText = String

object ValueText {
  def apply(text: String): ValueText = text

  extension (text: ValueText) {

    /** The text as a String, for a message or as a key in the schema. */
    def verbatim: String = text
    def base: BaseName = Case.base(text)
  }
}

/** The name of an element or a permissible value in serialized data: its `alias`, or else its name
  * or text.
  */
opaque type AliasedName >: Null <: String = String

object AliasedName {
  def apply(name: String): AliasedName = name

  implicit inline def fromLiteral(inline name: String): AliasedName = {
    requireConst(name)
    AliasedName(name)
  }
}
