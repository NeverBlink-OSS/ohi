package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.rdf.{Owl, Rdf, XmlSchema}

/** How the importers that read RDF map datatypes to LinkML types. */
object Datatypes {

  /** The built-in LinkML type of each datatype that has one. */
  val builtInTypes: Map[String, String] = Map(
    XmlSchema.string.value -> "string",
    XmlSchema.integer.value -> "integer",
    XmlSchema.boolean.value -> "boolean",
    XmlSchema.float.value -> "float",
    XmlSchema.double.value -> "double",
    XmlSchema.decimal.value -> "decimal",
    XmlSchema.time.value -> "time",
    XmlSchema.date.value -> "date",
    XmlSchema.dateTime.value -> "datetime",
    Rdf.langString.value -> "langstring",
    Rdf.get("PlainLiteral").value -> "langstring",
    XmlSchema.get("NCName").value -> "ncname",
    "https://w3id.org/linkml/DateOrDatetime" -> "date_or_datetime",
  )

  /** Other XSD datatypes become types of their own, based on these LinkML types. */
  val derivedTypes: Map[String, String] = {
    val types = Map.newBuilder[String, String]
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
    ).foreach(local => types.addOne(XmlSchema.get(local).value -> "integer"))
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
    ).foreach(local => types.addOne(XmlSchema.get(local).value -> "string"))
    types.addOne(XmlSchema.get("dateTimeStamp").value -> "datetime")
    types.addOne(Rdf.get("XMLLiteral").value -> "string")
    types.addOne(Rdf.get("HTML").value -> "string")
    types.addOne(Rdf.get("JSON").value -> "string")
    types.addOne(Owl.get("real").value -> "decimal")
    types.addOne(Owl.get("rational").value -> "decimal")
    types.result()
  }
}
