package eu.neverblink.linkml.generator.util

/** A name in the output of a generator, as its [[Renamer]] gives it. Different from the names in
  * the schema: use it for output, not to look up elements.
  */
opaque type TargetName <: String = String

object TargetName {
  def apply(name: String): TargetName = name
}

/** A slot name or permissible value as it is in serialized data. `JsonRenamer` gives these names,
  * which use the `alias`.
  */
opaque type DataName <: TargetName = String

object DataName {
  def apply(name: String): DataName = name
}
