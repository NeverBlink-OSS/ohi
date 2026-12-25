package eu.neverblink.linkml.runtime.walk

/** What a generated walk does with the values it finds.
  *
  * The generated walk of a schema, such as `MetaWalk`, only goes through the values. Its `apply`
  * copies the code of these methods into the walk at compile time, so they must be defined in an
  * `object`. The parts of a value that hold nothing the actions handle are left out of the compiled
  * walk.
  *
  * The compiler doesn't let an `inline` method have a default that can be overridden. Instead, the
  * defaults are in traits to mix in: [[NoResult]], [[SameContext]], [[AllFields]] and
  * [[IgnoreMissing]].
  *
  * Code in these methods is copied to every place that uses it. Keep them short and call an
  * ordinary method for longer code, which also gives that code correct line numbers in stack
  * traces.
  *
  * Class names are those of the generated Scala classes. Keys are the names of the fields in YAML.
  *
  * @tparam C
  *   the context passed down, such as a buffer to add to
  * @tparam R
  *   the result of each part, such as a list of problems, or `Unit`
  */
trait WalkActions[C, R] {

  /** Returns true if [[value]] does something with values of type `T`. Must be known at compile
    * time, such as an `inline match` on `scala.compiletime.erasedValue[T]`.
    */
  inline def handles[T]: Boolean

  /** Returns the result for `x`. Called for each value of a type that [[handles]] accepts. An
    * object comes before its fields. For other types it may be compiled but is never called, so an
    * `inline match` needs a last case that returns [[empty]].
    *
    * @param kind
    *   the kind of the value, for code that needs it at run time
    */
  inline def value[T](inline kind: ValueKind[T], x: T, c: C): R

  /** Returns the result for an optional field without a value. Called only for the fields that can
    * hold something the actions handle.
    */
  inline def missing(inline className: String, inline key: String, c: C): R

  /** Returns true if the walk goes into the field. Must be known at compile time. */
  inline def enters(inline className: String, inline key: String): Boolean

  /** Returns the context for the fields of the object `x`. */
  inline def enterObject[T](x: T, c: C): C

  /** Returns the context for the value of a field. */
  inline def enterField(inline className: String, inline key: String, c: C): C

  /** Returns the context for the element of a list at index `i`. */
  inline def enterItem(i: Int, c: C): C

  /** Returns the context for the entry of a map with the key `k`. */
  inline def enterEntry(k: String, c: C): C

  /** Returns the result of a part where nothing was found. */
  inline def empty: R

  /** Returns true if nothing was found. */
  inline def isEmpty(r: R): Boolean

  /** Combines the results of two parts, in the order of the walk. */
  inline def plus(a: R, b: R): R

  /** Returns the result of a field as seen from its object. */
  inline def fromField(r: R, inline key: String): R

  /** Returns the result of a list element as seen from the list. */
  inline def fromItem(r: R, i: Int): R

  /** Returns the result of a map entry as seen from the map. */
  inline def fromEntry(r: R, k: String): R
}

object WalkActions {

  /** Returns true if the walk should go into a part that can hold values of the kinds `kinds`.
    * Called by the generated code.
    *
    * @param handled
    *   the bits of the kinds that the actions handle, see [[ValueKind.bit]]
    */
  inline def reaches[C](inline handled: Long, inline kinds: Long, c: C): Boolean =
    (handled & kinds) != 0L && (inline c match {
      case s: SelectiveContext => (s.kinds & kinds) != 0L
      case _ => true
    })
}

/** A context that chooses at run time which kinds of values the walk looks for. */
trait SelectiveContext {

  /** The bits of the kinds to look for, see [[ValueKind.bit]]. */
  def kinds: Long
}

/** Actions that only have side effects. */
trait NoResult[C] extends WalkActions[C, Unit] {
  inline def empty: Unit = ()
  inline def isEmpty(r: Unit): Boolean = true
  inline def plus(a: Unit, b: Unit): Unit = ()
  inline def fromField(r: Unit, inline key: String): Unit = ()
  inline def fromItem(r: Unit, i: Int): Unit = ()
  inline def fromEntry(r: Unit, k: String): Unit = ()
}

/** Actions that use the same context everywhere. */
trait SameContext[C, R] extends WalkActions[C, R] {
  inline def enterObject[T](x: T, c: C): C = c
  inline def enterField(inline className: String, inline key: String, c: C): C = c
  inline def enterItem(i: Int, c: C): C = c
  inline def enterEntry(k: String, c: C): C = c
}

/** Actions that go into every field. */
trait AllFields[C, R] extends WalkActions[C, R] {
  inline def enters(inline className: String, inline key: String): Boolean = true
}

/** Actions that do nothing for optional fields without a value. */
trait IgnoreMissing[C, R] extends WalkActions[C, R] {
  inline def missing(inline className: String, inline key: String, c: C): R = empty
}
