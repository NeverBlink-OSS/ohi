using System.Collections.Generic;
using System.Linq;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace NeverBlink.LinkML;

/// <summary>How to load a schema.</summary>
public sealed record LoadOptions
{
    /// <summary>
    /// Whether to fill in the human-readable <c>message</c> and <c>details</c> of each issue.
    /// </summary>
    public bool InferMessages { get; init; } = true;

    /// <summary>
    /// The locations to load imports from, such as <c>https://example.org/units/</c> to
    /// <c>deps/units/</c>. Keys are full URIs, paths or CURIEs. CURIE imports and CURIE keys are
    /// expanded with the prefixes of the schema that contains the import before they are matched. A
    /// key that ends with <c>/</c>, <c>#</c> or, for a CURIE, <c>:</c> matches every import that
    /// starts with it. A relative location is relative to the current directory, or a key of
    /// <see cref="Imports"/> for <see cref="Schema.LoadPath"/>.
    /// </summary>
    public IReadOnlyDictionary<string, string> ImportMap { get; init; } = new Dictionary<string, string>();

    /// <summary>
    /// The YAML text of the schemas to read from memory instead of from disk, by location. For
    /// <see cref="Schema.LoadFile"/>, locations are written as in <see cref="ImportMap"/>. For
    /// <see cref="Schema.LoadString"/>, they are file names, and cover everything the schema imports
    /// unless <see cref="BaseDir"/> is set. For <see cref="Schema.LoadPath"/>, they are import paths
    /// as seen from the root schema, and include the root.
    /// </summary>
    public IReadOnlyDictionary<string, string> Imports { get; init; } = new Dictionary<string, string>();

    /// <summary>
    /// For <see cref="Schema.LoadString"/>: the directory to read the schema's relative imports from.
    /// Then the schemas that are not in <see cref="Imports"/> are read from disk, and the keys of
    /// <see cref="Imports"/> are locations as for <see cref="Schema.LoadFile"/>.
    /// </summary>
    public string? BaseDir { get; init; }

    internal string ToJson(bool readFiles)
    {
        var options = new JsonObject { ["infer_messages"] = InferMessages };
        if (ImportMap.Count > 0)
        {
            options["import_map"] = JsonSerializer.SerializeToNode(ImportMap.ToDictionary());
        }
        if (readFiles || BaseDir is not null)
        {
            options["read_files"] = true;
        }
        if (BaseDir is not null)
        {
            options["base_dir"] = BaseDir;
        }
        return options.ToJsonString();
    }
}
