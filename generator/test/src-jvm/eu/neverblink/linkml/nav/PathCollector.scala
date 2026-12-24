// A macro that collects the references in a metamodel value with the JSON pointer to each.
// MetaWalksSpec checks that the generated MetaPathCollectors finds the same references.
package eu.neverblink.linkml.nav

import eu.neverblink.linkml.metamodel.{
  ClassDefinition,
  Definition as MetaDefinition,
  Element,
  EnumDefinition,
  FunctionDefinition,
  SlotDefinition,
  SubsetDefinition,
  TypeDefinition,
}
import eu.neverblink.linkml.runtime.{MacroUtils, Reference}

import scala.collection.mutable
import scala.quoted.*

/** A reference found in a schema: the kind of element it points to, the name it uses, and the JSON
  * pointer of the value that holds it, like `/classes/Person/slots/0`.
  *
  * @param kind
  *   `class`, `slot`, `type`, `enum`, `subset` or `function`, or `element` when the metamodel
  *   allows more than one kind there, as for `range`.
  */
final case class Hit(kind: String, name: String, path: String)

/** Records every reference in a value of a metamodel class, at any depth, with its path.
  *
  * Works like `ReferenceCollector` in schemaview, which only collects the names. The code that
  * reads the fields is generated from the metamodel classes, so a reference is found wherever the
  * metamodel allows one, such as in `any_of` lists or in the slot conditions of rules.
  */
trait PathCollector[T] {
  def collect(t: T, path: String, out: mutable.Growable[Hit]): Unit
}

object PathCollector {
  inline def derived[T]: PathCollector[T] = ${ PathCollectorImpl.make[T] }

  /** Escapes a JSON pointer segment (RFC 6901). */
  def escape(segment: String): String =
    if (segment.indexOf('~') < 0 && segment.indexOf('/') < 0) segment
    else segment.replace("~", "~0").replace("/", "~1")
}

private object PathCollectorImpl {
  def make[T: Type](using Quotes): Expr[PathCollector[T]] = PathCollectorImpl().make[T]
}

private class PathCollectorImpl(using Quotes) extends MacroUtils {
  import quotes.reflect.*

  private type Out = mutable.Growable[Hit]

  def make[T: Type]: Expr[PathCollector[T]] = {
    val rootTpe = TypeRepr.of[T].dealias
    val collectorDef = '{
      new PathCollector[T] {
        override def collect(t: T, path: String, out: mutable.Growable[Hit]): Unit = ${
          genFields[T](rootTpe, 't, 'path, 'out)
        }
      }
    }
    Block(defs.toList, collectorDef.asTerm).asExprOf[PathCollector[T]]
  }

  private def gen[T: Type](
      tpe: TypeRepr,
      x: Expr[T],
      path: Expr[String],
      out: Expr[Out],
  ): Expr[Unit] =
    if (!mayHoldReferences(tpe, Nil)) '{ () }
    else if (tpe <:< referenceOfWildcardTpe) {
      val kind = Expr(kindOf(typeArg1(tpe)).getOrElse("element"))
      '{ $out.addOne(Hit($kind, ${ x.asExprOf[Reference[?]] }.value, $path)) }
    } else if (tpe <:< optionOfWildcardTpe) {
      val tpe1 = typeArg1(tpe)
      tpe1.asType match {
        case '[t1] =>
          '{ ${ x.asExprOf[Option[t1]] }.foreach(v => ${ gen[t1](tpe1, 'v, path, out) }) }
      }
    } else if (tpe <:< seqOfWildcardTpe) {
      val tpe1 = typeArg1(tpe)
      tpe1.asType match {
        case '[t1] =>
          '{
            var i = 0
            ${ x.asExprOf[Seq[t1]] }.foreach { v =>
              val p = $path + "/" + i
              ${ gen[t1](tpe1, 'v, 'p, out) }
              i += 1
            }
          }
      }
    } else if (tpe <:< mapOfWildcardsTpe) {
      val tpe2 = typeArg2(tpe)
      (typeArg1(tpe).asType, tpe2.asType) match {
        case ('[t1], '[t2]) =>
          '{
            ${ x.asExprOf[Map[t1, t2]] }.foreachEntry { (k, v) =>
              val p = $path + "/" + PathCollector.escape(k.toString)
              ${ gen[t2](tpe2, 'v, 'p, out) }
            }
          }
      }
    } else withCollectorFor(tpe, x, path, out)((x, path, out) => genFields(tpe, x, path, out))

  private def genFields[T: Type](
      tpe: TypeRepr,
      x: Expr[T],
      path: Expr[String],
      out: Expr[Out],
  ): Expr[Unit] =
    Block(
      fieldsToRead(tpe).filter(f => mayHoldReferences(f.resolvedTpe, Nil)).map { f =>
        val fTpe = f.resolvedTpe
        val name = Expr("/" + f.mappedName)
        fTpe.asType match {
          case '[ft] =>
            val p = '{ $path + $name }
            gen[ft](fTpe, Select(x.asTerm, f.getterOrField).asExprOf[ft], p, out).asTerm
        }
      },
      '{ () }.asTerm,
    ).asExprOf[Unit]

  /** The fields of a metamodel class, without the ones that are derived when a schema is loaded and
    * so never written in a schema file.
    */
  private def fieldsToRead(tpe: TypeRepr): List[FieldInfo] =
    getClassInfo(tpe).fields.filter { f =>
      f.mappedName != "domain_of" && f.mappedName != "owner"
    }

  private def kindOf(target: TypeRepr): Option[String] =
    if (target =:= TypeRepr.of[ClassDefinition]) Some("class")
    else if (target =:= TypeRepr.of[TypeDefinition]) Some("type")
    else if (target =:= TypeRepr.of[SlotDefinition]) Some("slot")
    else if (target =:= TypeRepr.of[EnumDefinition]) Some("enum")
    else if (target =:= TypeRepr.of[SubsetDefinition]) Some("subset")
    else if (target =:= TypeRepr.of[FunctionDefinition]) Some("function")
    else None

  private def mayHoldReferences(tpe: TypeRepr, visiting: List[TypeRepr]): Boolean =
    if (holdsReferences.contains(tpe)) true
    else if (holdsNoReferences.contains(tpe)) false
    else {
      val result =
        if (tpe <:< referenceOfWildcardTpe) {
          val target = typeArg1(tpe)
          kindOf(target).isDefined ||
          target =:= TypeRepr.of[Element] ||
          target =:= TypeRepr.of[MetaDefinition]
        } else if (tpe <:< optionOfWildcardTpe || tpe <:< seqOfWildcardTpe)
          mayHoldReferences(typeArg1(tpe), visiting)
        else if (tpe <:< mapOfWildcardsTpe) mayHoldReferences(typeArg2(tpe), visiting)
        else if (isMetamodelClass(tpe) && !visiting.exists(_ =:= tpe)) {
          fieldsToRead(tpe).exists(f => mayHoldReferences(f.resolvedTpe, tpe :: visiting))
        } else false
      // A `false` found while other classes are still being checked can be wrong, as one of them
      // may still turn out to hold references, so only those found at the top are kept.
      if (result) holdsReferences.addOne(tpe)
      else if (visiting.isEmpty) holdsNoReferences.addOne(tpe)
      result
    }

  private def isMetamodelClass(tpe: TypeRepr): Boolean =
    isNonAbstractClass(tpe) && tpe.typeSymbol.fullName.startsWith("eu.neverblink.linkml.metamodel.")

  /** Calls the method that collects from a value of `tpe`, and defines it first if needed. One
    * method per type keeps the code small and makes recursive types, like nested `any_of`, work.
    */
  private def withCollectorFor[T: Type](
      tpe: TypeRepr,
      x: Expr[T],
      path: Expr[String],
      out: Expr[Out],
  )(
      f: (Expr[T], Expr[String], Expr[Out]) => Expr[Unit],
  ): Expr[Unit] =
    Apply(
      collectors.getOrElse(
        tpe, {
          val sym = Symbol.newMethod(
            Symbol.spliceOwner,
            s"c${collectors.size}",
            MethodType("x" :: "path" :: "out" :: Nil)(
              _ => tpe :: TypeRepr.of[String] :: TypeRepr.of[Out] :: Nil,
              _ => TypeRepr.of[Unit],
            ),
          )
          val ref = Ref(sym)
          collectors.update(tpe, ref)
          defs.addOne(
            DefDef(
              sym,
              params => {
                val List(x, path, out) = params.head: @unchecked
                Some(
                  f(x.asExprOf[T], path.asExprOf[String], out.asExprOf[Out]).asTerm
                    .changeOwner(sym),
                )
              },
            ),
          )
          ref
        },
      ),
      List(x.asTerm, path.asTerm, out.asTerm),
    ).asExprOf[Unit]

  private val holdsReferences = new mutable.HashSet[TypeRepr]
  private val holdsNoReferences = new mutable.HashSet[TypeRepr]
  private val collectors = new mutable.HashMap[TypeRepr, Ref]
  private val defs = new mutable.ListBuffer[Definition]
  private val referenceOfWildcardTpe: TypeRepr =
    TypeRepr.of[Reference].appliedTo(wildcardBounds)
}
