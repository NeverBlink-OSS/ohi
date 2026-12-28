package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.rdf.{Owl, Rdf, XmlSchema}
import eu.neverblink.linkml.runtime.FullIri
import eu.neverblink.linkml.schemaview.TypeName

/** How the importers that read RDF map datatypes to LinkML types. */
object Datatypes {

  /** The built-in LinkML type of each datatype that has one. */
  val builtInTypes: Map[FullIri, TypeName] = Map(
    XmlSchema.string.full -> "string",
    XmlSchema.integer.full -> "integer",
    XmlSchema.boolean.full -> "boolean",
    XmlSchema.float.full -> "float",
    XmlSchema.double.full -> "double",
    XmlSchema.decimal.full -> "decimal",
    XmlSchema.time.full -> "time",
    XmlSchema.date.full -> "date",
    XmlSchema.dateTime.full -> "datetime",
    Rdf.langString.full -> "langstring",
    Rdf.get("PlainLiteral").full -> "langstring",
    XmlSchema.get("NCName").full -> "ncname",
    FullIri("https://w3id.org/linkml/DateOrDatetime") -> "date_or_datetime",
  )

  /** Other XSD datatypes become types of their own, based on these LinkML types. */
  val derivedTypes: Map[FullIri, TypeName] = {
    val types = Map.newBuilder[FullIri, TypeName]
    Array(
      "int",
      "long",
      "short",
      "byte",
      "nonNegativeInteger",
      "positiveInteger",
      "nonPositiveInteger",
      "negativeInteger",
      "unsignedLong",
      "unsignedInt",
      "unsignedShort",
      "unsignedByte",
    ).foreach(local => types.addOne(XmlSchema.get(local).full -> "integer"))
    Array(
      "normalizedString",
      "token",
      "language",
      "Name",
      "NMTOKEN",
      "duration",
      "dayTimeDuration",
      "yearMonthDuration",
      "gYear",
      "gYearMonth",
      "gMonth",
      "gDay",
      "gMonthDay",
      "hexBinary",
      "base64Binary",
      // Not `uri`: a LinkML `uri` is an IRI in RDF, not an `xsd:anyURI` literal.
      "anyURI",
    ).foreach(local => types.addOne(XmlSchema.get(local).full -> "string"))
    types.addOne(XmlSchema.get("dateTimeStamp").full -> "datetime")
    types.addOne(Rdf.get("XMLLiteral").full -> "string")
    types.addOne(Rdf.get("HTML").full -> "string")
    types.addOne(Rdf.get("JSON").full -> "string")
    types.addOne(Owl.get("real").full -> "decimal")
    types.addOne(Owl.get("rational").full -> "decimal")
    types.result()
  }
}
