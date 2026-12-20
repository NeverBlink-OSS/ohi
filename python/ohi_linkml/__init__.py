"""Python bindings for ohi LinkML.

ohi LinkML compiled to a native shared library, called through ctypes. No JVM, no Python
implementation of LinkML, no subprocess per schema.

Load a schema once, then run as many generators over it as you like::

    import ohi_linkml

    with ohi_linkml.load_file("model.yaml") as schema:
        print(schema.json_schema())
        print(schema.shacl())

Install it with ``pip install neverblink-linkml``. See https://linkml.ohi.dev/docs/python-bindings/
for more information, including how to build the library yourself.
"""

from __future__ import annotations

import json
import os
from pathlib import Path
from typing import Any, Literal, Mapping, NamedTuple, Union

from ._generated import (
    Generators,
    from_ossie,
    from_owl,
    load_neo4j_ontology,
    load_ossie,
    load_owl,
    load_shacl,
)
from ._runtime import (
    LinkMlError,
    NativeLibraryNotFound,
    Runtime,
    SchemaConversionError,
    library_path,
    runtime,
)
from ._version import __version__

__all__ = [
    "FATAL",
    "ERROR",
    "WARNING",
    "__version__",
    "BuildInfo",
    "GeneratedDocument",
    "GeneratorWarning",
    "ImportMap",
    "LinkMlError",
    "NativeLibraryNotFound",
    "NotImported",
    "Runtime",
    "Schema",
    "SchemaConversionError",
    "SchemaLoadError",
    "build_info",
    "from_ossie",
    "from_owl",
    "library_path",
    "load_file",
    "load_neo4j_ontology",
    "load_ossie",
    "load_owl",
    "load_path",
    "load_shacl",
    "load_string",
    "runtime",
]

FATAL = "FATAL"
ERROR = "ERROR"
WARNING = "WARNING"

Report = dict[str, Any]
"""A validation report, following the `validation-report.yaml` LinkML model.

``report["issues"]`` is a list of issues, each with at least an ``issue_type``, a ``severity``
(one of :data:`FATAL`, :data:`ERROR`, :data:`WARNING`) and a ``location``.
"""

NotImported = dict[str, Any]
"""What an importer could not import, following ``NotImported`` in ``model/converter``.

``not_imported["warnings"]`` has one line for each kind of thing, and ``not_imported["report"]``
one entry for each thing, as an ``ImportReport`` of ``model/import-warnings.yaml``.
"""

GeneratorWarning = dict[str, Any]
"""One kind of thing a generator could not express, following ``GeneratorWarning`` in
``model/converter``: ``warning["kind"]`` says what, and ``warning["places"]`` lists where.
"""


class GeneratedDocument(NamedTuple):
    """A document from a ``*_with_warnings`` method, and what the generator could not express."""

    document: str
    warnings: list[GeneratorWarning]


BuildInfo = dict[str, Any]
"""Build metadata, following the `build-info.yaml` LinkML model.

Always has ``linkml_scala_version``, ``metamodel_version``, ``scala_version`` and ``platform``.
Here ``platform`` is always ``"SCALA_NATIVE"`` and ``abi_version`` is filled in as well. See
:func:`build_info`.
"""


class SchemaLoadError(LinkMlError):
    """Fatal problems stopped a schema from loading.

    The report says what they were, in the same shape as :attr:`Schema.report`.
    """

    def __init__(self, report: Report) -> None:
        issues = report.get("issues", [])
        first = issues[0].get("message") if issues else None
        super().__init__(
            f"Could not load the schema: {first}"
            if first
            else "Could not load the schema, and the report says nothing about why"
        )
        self.report = report


class Schema(Generators):
    """A loaded, import-resolved LinkML schema.

    Parsing a schema is the expensive part, so this holds on to the parsed form inside the library
    and every generator call reuses it. Create one with :func:`load_file`, :func:`load_string` or
    :func:`load_path`, or import one with :func:`load_owl`, :func:`load_ossie`,
    :func:`load_neo4j_ontology` or :func:`load_shacl`.

    Release it with :meth:`close`, or use it as a context manager. Dropping the last reference also
    releases it, but only whenever the garbage collector gets round to it.
    """

    def __init__(
        self,
        runtime_: Runtime,
        handle: int,
        report: Report,
        not_imported: NotImported | None = None,
    ) -> None:
        self._runtime = runtime_
        self._handle: int | None = handle
        self._report = report
        self._not_imported = not_imported

    @property
    def report(self) -> Report:
        """What linting the schema found while loading it.

        Loading only fails on fatal problems, so a schema can load and still have errors and
        warnings against it. This is exactly what :meth:`lint` returns for the same schema.
        """
        return self._report

    @property
    def not_imported(self) -> NotImported | None:
        """What the importer could not import, for a schema from :func:`load_owl`,
        :func:`load_ossie`, :func:`load_neo4j_ontology` or :func:`load_shacl`. None for a schema
        loaded from LinkML.
        """
        return self._not_imported

    def issues(self, severity: str | None = None) -> list[dict[str, Any]]:
        """The issues from :attr:`report`, optionally only those of one severity.

        :param severity: :data:`FATAL`, :data:`ERROR` or :data:`WARNING`; all of them if omitted.
        """
        issues = self._report.get("issues", [])
        if severity is None:
            return issues
        return [issue for issue in issues if issue.get("severity") == severity]

    def lint(self, *, infer_messages: bool = True) -> Report:
        """Lint the schema again, and return the report.

        The same thing :attr:`report` already holds, so this is only worth calling to get a report
        with different settings.

        :param infer_messages: fill in each issue's human-readable ``message`` and ``details``. Turn
            it off for only the structured fields, which is a little faster.
        """
        return self._json("linkml_lint", infer_messages=infer_messages)

    def serialize(
        self, *, format: Literal["yaml", "json"] = "yaml", full_uris: bool = False
    ) -> str:
        """The schema as it was loaded, without its imports merged in.

        :param format: The serialization of the schema.
        :param full_uris: Whether to write URIs in full, instead of compacting them to CURIEs with
            the schema's prefixes.
        """
        return self._document("linkml_serialize", format=format, full_uris=full_uris)

    # Lifecycle

    def close(self) -> None:
        """Release the schema. Calling it more than once is fine."""
        handle, self._handle = self._handle, None
        if handle is not None:
            self._runtime.close(handle)

    def __enter__(self) -> Schema:
        return self

    def __exit__(self, *exception: object) -> None:
        self.close()

    def __del__(self) -> None:
        try:
            self.close()
        except Exception:
            # Interpreter shutdown can pull the library out from under us. Nothing useful to do.
            pass

    def __repr__(self) -> str:
        state = "closed" if self._handle is None else f"handle={self._handle}"
        return f"<ohi_linkml.Schema {state}, {len(self._report.get('issues', []))} issue(s)>"

    def _document(self, function: str, **options: Any) -> str:
        """Call a generator that returns a document, by its exported name."""
        return self._runtime.document(function, self._live(), options)

    def _document_with_warnings(self, function: str, **options: Any) -> GeneratedDocument:
        """Call a generator that also returns what it could not express, by its exported name."""
        return GeneratedDocument(
            *self._runtime.document_with_warnings(function, self._live(), options)
        )

    def _json(self, function: str, **options: Any) -> Any:
        """Call a generator whose result is JSON, and return it parsed."""
        return self._runtime.json_document(function, self._live(), options)

    def _live(self) -> int:
        if self._handle is None:
            raise LinkMlError("this schema is closed")
        return self._handle


ImportMap = Union[Mapping[str, str], str, "os.PathLike[str]"]
"""An import map: a mapping from an import to its location, or the path of a JSON file with one."""


def _import_map_entries(import_map: ImportMap | None) -> dict[str, Any]:
    if import_map is None:
        return {}
    if isinstance(import_map, (str, os.PathLike)):
        with open(import_map, encoding="utf-8") as file:
            entries = json.load(file)
        if not isinstance(entries, dict):
            raise ValueError(f"the import map in {os.fspath(import_map)} is not a JSON object")
        return entries
    return dict(import_map)


def _load_options(
    infer_messages: bool,
    import_map: ImportMap | None,
    base_dir: str | os.PathLike[str] | None = None,
) -> dict[str, Any]:
    options: dict[str, Any] = {"infer_messages": infer_messages}
    entries = _import_map_entries(import_map)
    if entries:
        options["import_map"] = entries
    if base_dir is not None:
        options["read_files"] = True
        options["base_dir"] = os.fspath(base_dir)
    return options


def load_file(
    path: str | Path,
    *,
    imports: Mapping[str, str] | None = None,
    infer_messages: bool = True,
    import_map: ImportMap | None = None,
) -> Schema:
    """Load a schema from the file system, reading its ``imports`` from disk too.

    Imports resolve exactly as they do for ``ohi linkml``: relative ones against the
    importing schema's directory, and ``linkml:`` ones against the metamodel built into the library.

    :param path: path to the schema file.
    :param imports: location to YAML text, for schemas to read from memory instead of from disk.
        Locations are written as in an import map: a relative one is relative to the current
        directory.
    :param infer_messages: fill in each issue's human-readable ``message`` and ``details``.
    :param import_map: import to the location to load it from, as a mapping such as
        ``{"https://example.org/units/": "deps/units/"}``, or the path of a JSON file with such an
        object. Keys are full URIs, paths or CURIEs. CURIE imports and CURIE keys are expanded
        with the prefixes of the schema that contains the import before they are matched. A key
        that ends with ``/``, ``#`` or, for a CURIE, ``:`` matches every import that starts with
        it. A relative location is relative to the current directory.
    :raises SchemaLoadError: if fatal problems stopped the schema from loading.
    :raises ValueError: if a text contains a NUL character.
    """
    current = runtime()
    options = _load_options(infer_messages, import_map)
    if not imports:
        return _schema(current, *current.load_file(str(path), options))
    options["read_files"] = True
    return _schema(current, *current.load_string(str(path), None, imports, options))


def load_string(
    schema: str,
    imports: Mapping[str, str] | None = None,
    *,
    base_dir: str | os.PathLike[str] | None = None,
    infer_messages: bool = True,
    import_map: ImportMap | None = None,
) -> Schema:
    """Load a schema from YAML text, resolving ``imports`` against an in-memory map.

    The schema itself has no path, so an import that (transitively) imports the root back by
    filename cannot be matched to it and loads a second copy. Use :func:`load_path` when the root
    takes part in an import cycle.

    See :func:`load_path` for the correct key format.

    :param schema: the schema, as YAML.
    :param imports: filename to YAML text, covering everything the schema imports.
    :param base_dir: the directory to read the schema's relative imports from. When it is given,
        the schemas that are not in ``imports`` are read from disk, and the keys of ``imports`` are
        locations as in :func:`load_file`.
    :param infer_messages: fill in each issue's human-readable ``message`` and ``details``.
    :param import_map: import to the location to load it from, as a mapping such as
        ``{"https://example.org/units/": "deps/units/"}``, or the path of a JSON file with such an
        object. Keys are full URIs, paths or CURIEs. CURIE imports and CURIE keys are expanded
        with the prefixes of the schema that contains the import before they are matched. A key
        that ends with ``/``, ``#`` or, for a CURIE, ``:`` matches every import that starts with
        it. A relative location is relative to the current directory.
    :raises SchemaLoadError: if fatal problems stopped the schema from loading.
    :raises ValueError: if a text contains a NUL character.
    """
    current = runtime()
    return _schema(
        current,
        *current.load_string(
            None, schema, imports, _load_options(infer_messages, import_map, base_dir)
        ),
    )


def load_path(
    path: str,
    imports: Mapping[str, str],
    *,
    infer_messages: bool = True,
    import_map: ImportMap | None = None,
) -> Schema:
    """Load a schema from an in-memory map, by its path within that map.

    Unlike :func:`load_string`, the root schema is read through the map under its own path, so it is
    tracked from the start of import resolution and cyclic imports involving the root resolve back
    to it.

    Keys in ``imports`` are import paths as seen from the root schema. The ``.yaml`` and ``.yml``
    extensions are optional and interchangeable, and each imported schema is loaded only once, even
    when it is reached through different relative paths.

    :param path: the root schema's key in ``imports``.
    :param imports: path to YAML text, including the root schema itself.
    :param infer_messages: fill in each issue's human-readable ``message`` and ``details``.
    :param import_map: import to the location to load it from, as a mapping such as
        ``{"https://example.org/units/": "deps/units/"}``, or the path of a JSON file with such an
        object. Keys are full URIs, paths or CURIEs. CURIE imports and CURIE keys are expanded
        with the prefixes of the schema that contains the import before they are matched. A key
        that ends with ``/``, ``#`` or, for a CURIE, ``:`` matches every import that starts with
        it. A relative location is relative to the current directory.
        The locations are keys of ``imports``.
    :raises SchemaLoadError: if fatal problems stopped the schema from loading.
    :raises ValueError: if a text contains a NUL character.
    """
    current = runtime()
    return _schema(
        current,
        *current.load_string(
            path, None, imports, _load_options(infer_messages, import_map)
        ),
    )


def build_info() -> BuildInfo:
    """Version and build metadata for the native library these bindings loaded.

    Note that ``__version__`` is the version of this Python package, while
    ``build_info()["linkml_scala_version"]`` is the version of the library it is talking to. They
    match in a released wheel, but not when you point ``$LINKML_SCALA_LIB`` at a library you built
    yourself. Worth quoting both in a bug report.
    """
    return runtime().build_info()


def _load_imported(function: str, document: str, options: Mapping[str, Any] | None) -> Schema:
    """Call a loader, such as ``linkml_load_owl``, by its exported name."""
    current = runtime()
    return _schema(current, *current.load_imported(function, document, options))


def _schema(
    current: Runtime, handle: int, report: Report, not_imported: NotImported | None = None
) -> Schema:
    """Wrap a load result, turning a refused load into an exception.

    The library returns handle 0 when fatal problems stopped the schema loading, and a report either
    way, so the report is what explains the failure.
    """
    if handle == 0:
        raise SchemaLoadError(report)
    return Schema(current, handle, report, not_imported)
