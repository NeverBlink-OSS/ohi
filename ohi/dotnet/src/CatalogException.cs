using System;

namespace NeverBlink.Ohi;

/// <summary>A failure of a <see cref="CatalogClient"/> operation, with its details.</summary>
public sealed class CatalogException(CatalogError error, Exception? cause = null)
    : Exception(error.Message, cause)
{
    /// <summary>The details of the failure.</summary>
    public CatalogError Error { get; } = error;
}
