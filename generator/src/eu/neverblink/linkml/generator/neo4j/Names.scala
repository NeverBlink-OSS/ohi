package eu.neverblink.linkml.generator.neo4j

import eu.neverblink.linkml.generator.util.SourceName
import eu.neverblink.linkml.schemaview.ClassName
import eu.neverblink.linkml.yaml.LinkmlYamlCodec

/** A label of a node. */
opaque type Label <: SourceName = SourceName

object Label {
  def apply(name: String): Label = SourceName(name)
  given LinkmlYamlCodec[Label] = SourceName.codec
}

/** The type of a relationship, such as `ACTED_IN`. */
opaque type RelType <: SourceName = SourceName

object RelType {
  def apply(name: String): RelType = SourceName(name)
  given LinkmlYamlCodec[RelType] = SourceName.codec
}

/** The name of a property in the database. */
opaque type PropertyKey <: SourceName = SourceName

object PropertyKey {
  def apply(name: String): PropertyKey = SourceName(name)
}

/** A class name in the schema that the generator read. The importer can give the class another
  * name, so look it up there.
  */
opaque type OriginalClass = String

object OriginalClass {
  def apply(name: String): OriginalClass = name
  extension (name: OriginalClass) {
    def verbatim: String = name

    /** The same name for the class in the new schema. It was a class name before, so it doesn't
      * need [[SourceName.encoded]].
      */
    def className: ClassName = ClassName(name)
  }
  given LinkmlYamlCodec[OriginalClass] = SourceName.stringCodec
}
