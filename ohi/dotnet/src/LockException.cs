using System;

namespace NeverBlink.Ohi;

/// <summary>A failure to decode, encode, read or write a lock, with its details.</summary>
public sealed class LockException(LockError error, Exception? cause = null)
    : Exception(error.Message, cause)
{
    /// <summary>The details of the failure.</summary>
    public LockError Error { get; } = error;
}
