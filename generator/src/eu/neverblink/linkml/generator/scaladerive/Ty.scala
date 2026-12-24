package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.scala.ScalaModel.*

/** A value type without aliases, alone or in an `Option`, a `Seq` or a `Map`. A derivation makes
  * one method for each `Ty` and uses its [[key]] in the method name.
  */
private[scaladerive] enum Ty {
  case One(v: ValueType)
  case Opt(v: ValueType)
  case Many(v: ValueType)
  case Dict(v: ValueType)

  def value: ValueType = this match {
    case One(v) => v
    case Opt(v) => v
    case Many(v) => v
    case Dict(v) => v
  }

  def shape: Shape = this match {
    case One(_) => Shape.One
    case Opt(_) => Shape.Opt
    case Many(_) => Shape.Many
    case Dict(_) => Shape.Dict
  }

  def key: String = this match {
    case One(v) => v.key
    case Opt(v) => "O".concat(v.key)
    case Many(v) => "L".concat(v.key)
    case Dict(v) => "M".concat(v.key)
  }

  def scalaType: String = shape.scalaType(value.scalaType)
}

private[scaladerive] object Ty {
  def of(field: Field): Ty = of(field.valueType, field.wrapper)

  /** Returns the `Ty` of values of type `v`, [[ValueType.dealiased]], held as `wrapper` says.
    * Aliases of the same type then share one method.
    */
  def of(v: ValueType, wrapper: Wrapper): Ty = {
    val d = v.dealiased
    wrapper.shape match {
      case Shape.One => One(d)
      case Shape.Opt => Opt(d)
      case Shape.Many => Many(d)
      case Shape.Dict => Dict(d)
    }
  }
}
