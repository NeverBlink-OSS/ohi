package eu.neverblink.linkml.generator.owl

import eu.neverblink.linkml.generator.util.LanguageTags
import eu.neverblink.linkml.rdf.{Iri, LanguageLiteral, Literal, Node}
import eu.neverblink.linkml.runtime.FullIri

/** An in-memory OWL 2 ontology, close to the structural specification
  * ([[https://www.w3.org/TR/owl2-syntax/]]): a header and a flat list of axioms. Used by both the
  * OWL importer and the OWL generator.
  *
  * It differs from the specification in two ways:
  *   - Expressions don't split properties into object and data properties. A restriction is a data
  *     restriction when its filler is a [[DataRange]]. Each property's kind comes from its
  *     [[Axiom.Declaration]].
  *   - Anonymous individuals can only be annotation values.
  */
final case class Ontology(
    iri: Option[FullIri] = None,
    versionIri: Option[FullIri] = None,
    imports: Seq[FullIri] = Nil,
    annotations: Seq[Annotation] = Nil,
    prefixes: Seq[(String, String)] = Nil,
    axioms: Seq[Axiom] = Nil,
)

final case class Annotation(property: FullIri, value: Node)

object Annotation {
  def text(property: FullIri, value: String, language: Option[String] = None): Annotation =
    Annotation(property, language.fold(Literal(value))(LanguageTags.literal(value, _)))
}

enum EntityKind:
  case Class, Datatype, ObjectProperty, DataProperty, AnnotationProperty, NamedIndividual

/** What a restriction ranges over. */
type Filler = ClassExpr | DataRange

final case class PropertyRef(iri: FullIri, inverse: Boolean = false)

/** An individual or a literal, as in `owl:hasValue` or a property assertion. */
type Value = Iri | Literal | LanguageLiteral

sealed trait ClassExpr extends Product

object ClassExpr {
  final case class Named(iri: FullIri) extends ClassExpr
  final case class IntersectionOf(operands: Seq[ClassExpr]) extends ClassExpr
  final case class UnionOf(operands: Seq[ClassExpr]) extends ClassExpr
  final case class ComplementOf(operand: ClassExpr) extends ClassExpr
  final case class OneOf(individuals: Seq[FullIri]) extends ClassExpr
  final case class SomeValuesFrom(property: PropertyRef, filler: Filler) extends ClassExpr
  final case class AllValuesFrom(property: PropertyRef, filler: Filler) extends ClassExpr
  final case class HasValue(property: PropertyRef, value: Value) extends ClassExpr
  final case class HasSelf(property: PropertyRef) extends ClassExpr

  /** `owl:minCardinality` and the like. With a filler, it's the qualified form. */
  final case class Cardinality(
      bound: Bound,
      n: Int,
      property: PropertyRef,
      filler: Option[Filler] = None,
  ) extends ClassExpr

  enum Bound:
    case Min, Max, Exact

  val Thing: Named = Named("http://www.w3.org/2002/07/owl#Thing")
  val Nothing: Named = Named("http://www.w3.org/2002/07/owl#Nothing")
}

sealed trait DataRange extends Product

object DataRange {
  final case class Datatype(iri: FullIri) extends DataRange
  final case class IntersectionOf(operands: Seq[DataRange]) extends DataRange
  final case class UnionOf(operands: Seq[DataRange]) extends DataRange
  final case class ComplementOf(operand: DataRange) extends DataRange
  final case class OneOf(values: Seq[Literal | LanguageLiteral]) extends DataRange

  /** A datatype narrowed by facets, e.g. `xsd:integer[>= 1]`. */
  final case class Restriction(datatype: FullIri, facets: Seq[(FullIri, Literal)]) extends DataRange

  val Literal: Datatype = Datatype("http://www.w3.org/2000/01/rdf-schema#Literal")
}

/** An OWL axiom. See [[OwlRdfWriter]] for the RDF triples each one maps to. */
sealed trait Axiom extends Product {

  /** Annotations on the axiom itself. In RDF they go on an `owl:Axiom` node. */
  def annotations: Seq[Annotation]
}

object Axiom {
  final case class Declaration(kind: EntityKind, iri: FullIri, annotations: Seq[Annotation] = Nil)
      extends Axiom

  final case class SubClassOf(
      sub: ClassExpr,
      sup: ClassExpr,
      annotations: Seq[Annotation] = Nil,
  ) extends Axiom

  final case class EquivalentClasses(
      operands: Seq[ClassExpr],
      annotations: Seq[Annotation] = Nil,
  ) extends Axiom

  final case class DisjointClasses(operands: Seq[ClassExpr], annotations: Seq[Annotation] = Nil)
      extends Axiom

  final case class DisjointUnion(
      cls: FullIri,
      operands: Seq[ClassExpr],
      annotations: Seq[Annotation] = Nil,
  ) extends Axiom

  final case class SubPropertyOf(sub: FullIri, sup: FullIri, annotations: Seq[Annotation] = Nil)
      extends Axiom

  /** `owl:propertyChainAxiom`: the chain implies `sup`. */
  final case class PropertyChain(
      sup: FullIri,
      chain: Seq[PropertyRef],
      annotations: Seq[Annotation] = Nil,
  ) extends Axiom

  final case class EquivalentProperties(
      operands: Seq[FullIri],
      annotations: Seq[Annotation] = Nil,
  ) extends Axiom

  final case class DisjointProperties(operands: Seq[FullIri], annotations: Seq[Annotation] = Nil)
      extends Axiom

  final case class InverseProperties(
      first: FullIri,
      second: FullIri,
      annotations: Seq[Annotation] = Nil,
  ) extends Axiom

  final case class Domain(property: FullIri, domain: ClassExpr, annotations: Seq[Annotation] = Nil)
      extends Axiom

  final case class Range(property: FullIri, range: Filler, annotations: Seq[Annotation] = Nil)
      extends Axiom

  /** A property characteristic, written as an `rdf:type` of the property. */
  final case class Characteristic(
      property: FullIri,
      characteristic: PropertyCharacteristic,
      annotations: Seq[Annotation] = Nil,
  ) extends Axiom

  final case class DatatypeDefinition(
      datatype: FullIri,
      range: DataRange,
      annotations: Seq[Annotation] = Nil,
  ) extends Axiom

  final case class HasKey(
      cls: ClassExpr,
      properties: Seq[FullIri],
      annotations: Seq[Annotation] = Nil,
  ) extends Axiom

  final case class ClassAssertion(
      cls: ClassExpr,
      individual: FullIri,
      annotations: Seq[Annotation] = Nil,
  ) extends Axiom

  /** An object or data property assertion: `individual property value`. */
  final case class PropertyAssertion(
      property: FullIri,
      individual: FullIri,
      value: Value,
      annotations: Seq[Annotation] = Nil,
  ) extends Axiom

  final case class SameIndividual(operands: Seq[FullIri], annotations: Seq[Annotation] = Nil)
      extends Axiom

  final case class DifferentIndividuals(
      operands: Seq[FullIri],
      annotations: Seq[Annotation] = Nil,
  ) extends Axiom

  /** The subject doesn't have to be declared in this ontology. */
  final case class AnnotationAssertion(
      subject: FullIri,
      annotation: Annotation,
      annotations: Seq[Annotation] = Nil,
  ) extends Axiom
}

enum PropertyCharacteristic(val iri: Iri):
  case Functional extends PropertyCharacteristic(eu.neverblink.linkml.rdf.Owl.FunctionalProperty)
  case InverseFunctional
      extends PropertyCharacteristic(eu.neverblink.linkml.rdf.Owl.InverseFunctionalProperty)
  case Transitive extends PropertyCharacteristic(eu.neverblink.linkml.rdf.Owl.TransitiveProperty)
  case Symmetric extends PropertyCharacteristic(eu.neverblink.linkml.rdf.Owl.SymmetricProperty)
  case Asymmetric extends PropertyCharacteristic(eu.neverblink.linkml.rdf.Owl.AsymmetricProperty)
  case Reflexive extends PropertyCharacteristic(eu.neverblink.linkml.rdf.Owl.ReflexiveProperty)
  case Irreflexive extends PropertyCharacteristic(eu.neverblink.linkml.rdf.Owl.IrreflexiveProperty)
