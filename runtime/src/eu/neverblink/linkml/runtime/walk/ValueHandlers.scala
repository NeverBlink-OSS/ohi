package eu.neverblink.linkml.runtime.walk

/** An action for the values of one kind, chosen at run time. Can be a lambda in Scala, Java and
  * Kotlin.
  */
trait ValueHandler[-T] {
  def handle(value: T, path: WalkPath): Unit
}

/** The path from the object where the walk started to a value. */
trait WalkPath {

  /** Returns the path as a JSON pointer (RFC 6901), such as `/classes/Person/slots/0`. It follows
    * the fields of the objects, so it can differ from the YAML where a map is written in a short
    * form.
    */
  def pointer: String
}

/** The handlers of a generated visitor, such as `MetaVisitor`. Immutable.
  *
  * @param all
  *   the kinds of the visitor's schema, by index
  */
final class ValueHandlers private (
    all: IndexedSeq[ValueKind[?]],
    handlers: Vector[Vector[ValueHandler[Nothing]]],
    private[walk] val kinds: Long,
) {

  /** Returns these handlers and `handler`, which runs after the others of the same kind.
    *
    * @throws IllegalArgumentException
    *   if `kind` belongs to another schema
    */
  def on[T](kind: ValueKind[T], handler: ValueHandler[T]): ValueHandlers = {
    val i = kind.index
    if (!all.isDefinedAt(i) || (all(i) ne kind)) {
      throw IllegalArgumentException(
        s"The kind '$kind' belongs to another schema. Use the kinds generated with this visitor.",
      )
    }
    new ValueHandlers(all, handlers.updated(i, handlers(i) :+ handler), kinds | kind.bit)
  }

  /** Returns the context at the start of a walk. */
  def start: VisitorContext = new VisitorContext(this, null, null, 0)

  private[walk] def run[T](kind: ValueKind[T], x: T, path: WalkPath): Unit =
    // `on` only stores a `ValueHandler[T]` at the index of a `ValueKind[T]`
    handlers(kind.index).foreach(_.asInstanceOf[ValueHandler[T]].handle(x, path))
}

object ValueHandlers {
  def apply(all: IndexedSeq[ValueKind[?]]): ValueHandlers =
    new ValueHandlers(all, Vector.fill(all.size)(Vector.empty), 0L)
}

/** The context of [[VisitorActions]]: the handlers, and the path so far as a linked list.
  *
  * @param key
  *   the last step if it is a field or a map entry, null for a list element
  * @param i
  *   the last step if it is a list element
  */
final class VisitorContext private[walk] (
    handlers: ValueHandlers,
    parent: VisitorContext | Null,
    key: String | Null,
    i: Int,
) extends SelectiveContext,
      WalkPath {
  def kinds: Long = handlers.kinds
  def handle[T](kind: ValueKind[T], x: T): Unit = handlers.run(kind, x, this)
  def at(key: String): VisitorContext = new VisitorContext(handlers, this, key, 0)
  def at(i: Int): VisitorContext = new VisitorContext(handlers, this, null, i)

  def pointer: String = {
    val sb = new java.lang.StringBuilder
    write(sb)
    sb.toString
  }

  private def write(sb: java.lang.StringBuilder): Unit = if (parent ne null) {
    parent.write(sb)
    sb.append('/')
    if (key eq null) sb.append(i) else sb.append(key.replace("~", "~0").replace("/", "~1"))
  }

  override def toString: String = pointer
}

/** Actions that run [[ValueHandlers]]. A generated visitor is a walk with these actions. */
object VisitorActions
    extends NoResult[VisitorContext],
      AllFields[VisitorContext, Unit],
      IgnoreMissing[VisitorContext, Unit] {
  // The handlers are known only at run time
  inline def handles[T]: Boolean = true
  inline def value[T](inline kind: ValueKind[T], x: T, c: VisitorContext): Unit = c.handle(kind, x)
  inline def enterObject[T](x: T, c: VisitorContext): VisitorContext = c
  inline def enterField(
      inline className: String,
      inline key: String,
      c: VisitorContext,
  ): VisitorContext = c.at(key)
  inline def enterItem(i: Int, c: VisitorContext): VisitorContext = c.at(i)
  inline def enterEntry(k: String, c: VisitorContext): VisitorContext = c.at(k)
}
