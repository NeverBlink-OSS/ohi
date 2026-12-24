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

  def key: String = this match {
    case One(v) => v.key
    case Opt(v) => "O".concat(v.key)
    case Many(v) => "L".concat(v.key)
    case Dict(v) => "M".concat(v.key)
  }

  def scalaType: String = this match {
    case One(v) => v.scalaType
    case Opt(v) => s"Option[${v.scalaType}]"
    case Many(v) => s"Seq[${v.scalaType}]"
    case Dict(v) => s"Map[String, ${v.scalaType}]"
  }
}

private[scaladerive] object Ty {
  def of(field: Field): Ty = of(field.valueType, field.wrapper)

  /** Returns `v` without type aliases, with `NcName` as `String` and nested unions flattened, as
    * the macros resolve it. Aliases of the same type then share one method.
    */
  def dealias(v: ValueType): ValueType = v match {
    case ValueType.Scalar(Builtin.NcName, _) => ValueType.Scalar(Builtin.Str)
    case ValueType.Scalar(s, _) => ValueType.Scalar(s)
    case ValueType.Union(ms, _) =>
      def flat(t: ValueType): Seq[ValueType] = t match {
        case ValueType.Union(ms, _) => ms.flatMap(flat)
        case other => Seq(dealias(other))
      }
      ValueType.Union(ms.flatMap(flat).distinct, None)
    case other => other
  }

  def of(v0: ValueType, wrapper: Wrapper): Ty = {
    val v = dealias(v0)
    wrapper match {
      case Wrapper.Plain | Wrapper.FalseByDefault => One(v)
      case Wrapper.Optional => Opt(v)
      case Wrapper.Many => Many(v)
      case Wrapper.Dict(_) => Dict(v)
    }
  }
}
