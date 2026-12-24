package eu.neverblink.linkml.runtime

import eu.neverblink.linkml.runtime.FastUtils.*

/** Thrown when a slot's value contradicts the value inferred from its `equals_expression`, or when
  * an expression references a slot that has no value.
  */
final class InferenceException(message: String) extends RuntimeException(message)

/** Fill in an optional slot from its `equals_expression`, or check that the value already there
  * agrees with the inferred one.
  *
  * @param slotName
  *   Name of the slot being inferred, for error messages
  * @param current
  *   The slot's current value
  * @param inferred
  *   The value computed from the slot's `equals_expression`
  * @return
  *   The inferred value if the slot was empty, otherwise its current value
  */
def inferOptional[T](slotName: String, current: Option[T], inferred: T): Option[T] =
  current.foldFast(new Some(inferred)) { value =>
    if (value == inferred) current
    else {
      throw InferenceException(
        s"Slot '$slotName' is set to '$value', but its expression infers '$inferred'",
      )
    }
  }

/** Check that a required slot's value agrees with its `equals_expression`. A required slot is never
  * empty, so there is nothing to fill in.
  *
  * @param slotName
  *   Name of the slot being checked, for error messages
  * @param current
  *   The slot's current value
  * @param inferred
  *   The value computed from the slot's `equals_expression`
  * @return
  *   The slot's current value
  */
def inferRequired[T](slotName: String, current: T, inferred: T): T =
  if current == inferred then current
  else
    throw InferenceException(
      s"Slot '$slotName' is set to '$current', but its expression infers '$inferred'",
    )

/** Read the value of a slot referenced by an `equals_expression`. The referenced slot must have a
  * value, as there is no sensible way to interpolate an absent one.
  *
  * @param slotName
  *   Name of the referenced slot, for error messages
  * @param value
  *   The referenced slot's current value
  */
def inferenceInput[T](slotName: String, value: Option[T]): T =
  value.getOrElseFast(
    throw InferenceException(
      s"Slot '$slotName' is referenced by an expression, but has no value",
    ),
  )

/** Fills in the slots that have an `equals_expression`, at any depth, and checks the values already
  * set, like the generated `infer()` methods do for a single class.
  *
  * `InferDerivation` generates one instance per model, for the union of its classes without
  * parents, such as `Infer[A | B]`. Inference keeps the class of a value, so `infer` returns the
  * same type it is given, even when the instance is for a supertype.
  */
trait Infer[-T]:
  /** Returns `value` with its inferred slots filled in, or `value` itself if nothing changes.
    *
    * @throws InferenceException
    *   if a slot's value contradicts the value inferred for it, or if an expression references a
    *   slot that has no value
    */
  def infer[A <: T](value: A): A

object Infer:
  /** Creates an instance from `f`, which must return a value of the same class as its argument.
    * Otherwise the caller of `infer` gets a `ClassCastException`.
    */
  def apply[T](f: T => T): Infer[T] = new Infer[T]:
    def infer[A <: T](value: A): A = f(value).asInstanceOf[A]

  /** An instance that returns every value unchanged, for models with nothing to infer. */
  val identity: Infer[Any] = new Infer[Any]:
    def infer[A](value: A): A = value

/** Infers the slots of `value` with the `Infer` instance for its type. Classes that have an
  * `infer()` method use that method instead.
  */
extension [T](value: T)(using i: Infer[T]) def infer(): T = i.infer(value)
