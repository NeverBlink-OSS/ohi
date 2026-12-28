package eu.neverblink.linkml.scalafix

import scala.meta._
import scalafix.v1._

// ohi's own Scalafix rules. They are in one file because Scalafix compiles a `file:` rule for every
// module it runs on, and each file takes a few seconds.

/** Where a source file is. */
object Sources {

  /** Whether `input` is in a test module. */
  def isTest(input: Input): Boolean = path(input).contains("/test/src")

  /** Whether `input` is a generator source, other than a renamer. */
  def inGenerator(input: Input): Boolean = {
    val p = path(input)
    p.contains("/generator/src/") && !p.endsWith("Renamer.scala")
  }

  private def path(input: Input): String = (input match {
    case Input.VirtualFile(path, _) => path
    case Input.File(path, _) => path.toString
    case _ => ""
  }).replace('\\', '/')
}

/** Make case classes `final`. A subclass would inherit `equals`, `hashCode` and `copy`, which know
  * nothing about its own fields.
  */
class RequireFinalCaseClass extends SyntacticRule("RequireFinalCaseClass") {

  override def fix(implicit doc: SyntacticDocument): Patch =
    doc.tree.collect {
      case cls: Defn.Class
          if cls.mods.exists(_.is[Mod.Case]) &&
            !cls.mods.exists(m => m.is[Mod.Final] || m.is[Mod.Abstract] || m.is[Mod.Sealed]) =>
        Patch.addLeft(cls.mods.find(_.is[Mod.Case]).get, "final ")
    }.asPatch
}

/** Forbid `???` outside of tests. It throws `NotImplementedError` when the code runs. */
class NoUnimplemented extends SemanticRule("NoUnimplemented") {

  override def fix(implicit doc: SemanticDocument): Patch =
    if (Sources.isTest(doc.input)) Patch.empty
    else
      doc.tree.collect {
        case name @ Term.Name("???") if name.symbol.value.startsWith("scala/Predef.") =>
          Patch.lint(
            Diagnostic(
              id = "",
              message = "`???` throws NotImplementedError when it runs. Implement the case, or " +
                "throw an error that says what is not supported.",
              position = name.pos,
            ),
          )
      }.asPatch
}

/** Remove `new` where Scala 3 calls the constructor without it.
  *
  * Without `new`, Scala 3 calls the companion's `apply` if there is one, so the rule leaves `new`
  * of a class with such a companion, and of classes it knows nothing about.
  */
class NoRedundantNew extends SemanticRule("NoRedundantNew") {

  override def fix(implicit doc: SemanticDocument): Patch =
    doc.tree.collect {
      case term @ Term.New(init) if constructorOnly(init.tpe.symbol) =>
        val newToken = term.tokens.head
        val space = term.tokens.tail.takeWhile(_.is[Token.Space])
        val parens = if (init.argClauses.isEmpty) Patch.addRight(init.tpe, "()") else Patch.empty
        Patch.removeToken(newToken) + Patch.removeTokens(space) + parens
    }.asPatch

  /** Whether `Class(...)` can only mean the constructor. */
  private def constructorOnly(cls: Symbol)(implicit doc: SemanticDocument): Boolean =
    cls.info.exists { info =>
      info.isClass && !info.isAbstract && !info.isTrait &&
      // Scala companion (`Foo.`), or a Scala 3 one that is read as a Java class (`Foo$#`)
      !Seq(".", "$#").exists(suffix => hasApply(Symbol(cls.value.stripSuffix("#") + suffix)))
    }

  private def hasApply(companion: Symbol)(implicit doc: SemanticDocument): Boolean =
    companion.info.exists(_.signature match {
      case ClassSignature(_, _, _, declarations) => declarations.exists(_.displayName == "apply")
      case _ => false
    })
}

/** Flag `PermissibleValue.text` in generators outside of their renamers. `text` is the value as
  * written in the schema, while a name in generated code comes from the renamer.
  */
class PermissibleValueName extends SemanticRule("PermissibleValueName") {

  override def fix(implicit doc: SemanticDocument): Patch =
    if (!Sources.inGenerator(doc.input)) Patch.empty
    else
      doc.tree.collect {
        case name @ Term.Name("text")
            if name.symbol.value == "eu/neverblink/linkml/metamodel/PermissibleValue#text." &&
              !inRenamer(name) =>
          Patch.lint(
            Diagnostic(
              id = "",
              message = "For a name in generated code, use the renamer's `permissibleValueName` " +
                "instead of `text`. Where the value itself is meant, such as in data or docs, " +
                "add `// scalafix:ok PermissibleValueName`.",
              position = name.pos,
            ),
          )
      }.asPatch

  /** Whether `tree` is in a renamer's `permissibleValueName`. */
  private def inRenamer(tree: Tree): Boolean = tree.parent match {
    case Some(d: Defn.Def) if d.name.value == "permissibleValueName" => true
    case Some(parent) => inRenamer(parent)
    case None => false
  }
}

/** Flag names of the generated output that a generator makes or changes itself, outside of its
  * renamer. The translation dictionary comes from the renamer, so it would have other names than the
  * output.
  */
class NamesInRenamer extends SyntacticRule("NamesInRenamer") {

  private val methods = Set(
    "className",
    "classAttributeName",
    "slotName",
    "typeName",
    "enumName",
    "permissibleValueName",
    "functionName",
  )

  private val changes =
    Set("concat", "capitalize", "replace", "stripPrefix", "stripSuffix", "toLowerCase", "toUpperCase")

  override def fix(implicit doc: SyntacticDocument): Patch =
    if (!Sources.inGenerator(doc.input)) Patch.empty
    else
      doc.tree.collect {
        case call @ Term.Apply(Term.Name("TargetName" | "DataName"), _) => lint(call)
        case change @ Term.Select(name: Term.Apply, Term.Name(method))
            if changes(method) && isName(name) =>
          lint(change)
        case sum: Term.ApplyInfix if sum.op.value == "+" && isName(sum.lhs) => lint(sum)
      }.asPatch

  /** Whether `tree` is the call of a renamer's method. */
  private def isName(tree: Tree): Boolean = tree match {
    case Term.Apply(Term.Name(method), _) => methods(method)
    case Term.Apply(Term.Select(_, Term.Name(method)), _) => methods(method)
    case _ => false
  }

  private def lint(tree: Tree): Patch =
    Patch.lint(
      Diagnostic(
        id = "",
        message = "This makes a name outside of the renamer, so the translation dictionary doesn't " +
          "have it. Add a method to the generator's renamer instead.",
        position = tree.pos,
      ),
    )
}

/** Flag what gets around the types of names, outside of tests:
  *
  *   - `ClassName(name.verbatim)`, and the same for the other kinds of elements. It skips the
  *     encoding of non-ASCII characters.
  *   - Casts to a type of name.
  */
class TypedNames extends SyntacticRule("TypedNames") {

  private val elementNames = Set(
    "ElementName",
    "ClassName",
    "EnumName",
    "TypeName",
    "SlotName",
    "SubsetName",
    "FunctionName",
  )

  private val names = elementNames ++ Set(
    "BaseName",
    "AliasedName",
    "ValueText",
    "FullIri",
    "SourceName",
    "TargetName",
    "DataName",
    "ConceptName",
    "Label",
    "RelType",
    "PropertyKey",
    "OriginalClass",
  )

  override def fix(implicit doc: SyntacticDocument): Patch =
    if (Sources.isTest(doc.input)) Patch.empty
    else
      doc.tree.collect {
        case call: Term.Apply =>
          (call.fun, call.argClause.values) match {
            case (Term.Name(tpe), List(Term.Select(_, name @ Term.Name("verbatim"))))
                if elementNames(tpe) =>
              lint(
                name,
                "`verbatim` can have characters that element names can't. Use `encoded` instead. " +
                  "Where the name must stay as it is, turn the rule off with " +
                  "`// scalafix:off TypedNames` and say why.",
              )
            case _ => Patch.empty
          }
        case cast: Term.ApplyType =>
          (cast.fun, cast.argClause.values) match {
            case (Term.Select(_, Term.Name("asInstanceOf")), List(tpe)) =>
              val name = tpe match {
                case Type.Name(n) => n
                case Type.Select(_, Type.Name(n)) => n
                case _ => ""
              }
              if (!names(name)) Patch.empty
              else
                lint(tpe, s"This cast gets around the checks of `$name`. Convert the value instead.")
            case _ => Patch.empty
          }
      }.asPatch

  private def lint(tree: Tree, message: String): Patch =
    Patch.lint(Diagnostic(id = "", message = message, position = tree.pos))
}

/** Forbid public `var`s, and public `val`s of mutable collections, outside of tests. Other code can
  * change them behind the owner's back.
  *
  * Members of private classes and objects, and `private[pkg]` members, are not public.
  */
class NoPublicMutableState extends SemanticRule("NoPublicMutableState") {

  override def fix(implicit doc: SemanticDocument): Patch =
    if (Sources.isTest(doc.input)) Patch.empty
    else
      doc.tree.collect {
        case v: Defn.Var if isMember(v) && isPublic(v.mods) && ownersPublic(v) =>
          lint(v.pats.head, "a public `var`. Make it private")
        case v: Defn.Val if isMember(v) && isPublic(v.mods) && ownersPublic(v) && mutable(v.pats) =>
          lint(v.pats.head, "a public mutable collection. Make it private")
        case p: Term.Param if isField(p) && isPublic(p.mods) && ownersPublic(p) =>
          if (p.mods.exists(_.is[Mod.VarParam])) lint(p.name, "a public `var`. Make it private")
          else if (mutableSymbol(p.name.symbol))
            lint(p.name, "a public mutable collection. Make it private")
          else Patch.empty
      }.asPatch

  private def lint(tree: Tree, what: String): Patch =
    Patch.lint(
      Diagnostic(
        id = "",
        message = s"This is $what, or give access through methods that keep the owner in charge.",
        position = tree.pos,
      ),
    )

  /** Whether `defn` is a member of a class, trait or object, or a top-level definition. */
  private def isMember(defn: Tree): Boolean = defn.parent match {
    case Some(_: Template.Body) | Some(_: Template) | Some(_: Pkg.Body) | Some(_: Pkg) |
        Some(_: Source) =>
      true
    case _ => false
  }

  /** Whether `param` is a field of a class: a case class parameter, or one marked `val` or `var`. */
  private def isField(param: Term.Param): Boolean =
    param.mods.exists(m => m.is[Mod.ValParam] || m.is[Mod.VarParam]) || (param.parent
      .flatMap(_.parent)
      .flatMap(_.parent)
      .flatMap(_.parent) match {
      case Some(cls: Defn.Class) => cls.mods.exists(_.is[Mod.Case]) && !param.mods.exists(isHidden)
      case _ => false
    })

  private def isHidden(mod: Mod): Boolean = mod.is[Mod.Private] || mod.is[Mod.Protected]

  private def isPublic(mods: List[Mod]): Boolean = !mods.exists(isHidden)

  /** Whether no class, trait or object around `tree` is private or local. */
  private def ownersPublic(tree: Tree): Boolean = tree.parent match {
    case None => true
    case Some(_: Defn.Def | _: Term.Block | _: Term.Function) => false
    case Some(d: Defn.Class) => isPublic(d.mods) && ownersPublic(d)
    case Some(d: Defn.Trait) => isPublic(d.mods) && ownersPublic(d)
    case Some(d: Defn.Object) => isPublic(d.mods) && ownersPublic(d)
    case Some(parent) => ownersPublic(parent)
  }

  private def mutable(pats: List[Pat])(implicit doc: SemanticDocument): Boolean = pats.exists {
    case Pat.Var(name) => mutableSymbol(name.symbol)
    case _ => false
  }

  private def mutableSymbol(symbol: Symbol)(implicit doc: SemanticDocument): Boolean =
    symbol.info.exists(_.signature match {
      case ValueSignature(tpe) => isMutableType(tpe)
      case MethodSignature(_, Nil, tpe) => isMutableType(tpe)
      case _ => false
    })

  private def isMutableType(tpe: SemanticType): Boolean = tpe match {
    case TypeRef(_, symbol, _) =>
      symbol.value.startsWith("scala/collection/mutable/") || symbol.value == "scala/Array#"
    case _ => false
  }
}

/** Forbid `String.toLowerCase` and `toUpperCase` without a locale outside of tests. They use the
  * JVM's default locale, so with a Turkish one, `"TITLE".toLowerCase` is `"tıtle"`.
  */
class NoDefaultLocale extends SemanticRule("NoDefaultLocale") {

  override def fix(implicit doc: SemanticDocument): Patch =
    if (Sources.isTest(doc.input)) Patch.empty
    else
      doc.tree.collect {
        case name @ Term.Name(method @ ("toLowerCase" | "toUpperCase"))
            if name.symbol.value.startsWith(s"java/lang/String#$method(") && !hasArguments(name) =>
          Patch.lint(
            Diagnostic(
              id = "",
              message = s"`$method` uses the default locale. Use `$method(Locale.ROOT)`.",
              position = name.pos,
            ),
          )
      }.asPatch

  /** Whether `name` is called with arguments, as `s.name(locale)` or `name(locale)`. */
  private def hasArguments(name: Term.Name): Boolean = {
    val callee = name.parent match {
      case Some(select: Term.Select) if select.name eq name => select
      case _ => name
    }
    callee.parent match {
      case Some(call: Term.Apply) if call.fun eq callee => call.argClause.values.nonEmpty
      case _ => false
    }
  }
}
