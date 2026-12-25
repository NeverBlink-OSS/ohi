using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net;
using System.Text;
using System.Threading;
using System.Threading.Tasks;

namespace NeverBlink.Ohi.Tests;

/// <summary>
/// The response of a path. If it stalls, the server doesn't send all of the body, and with
/// <paramref name="Cut"/> it closes the connection instead.
/// </summary>
internal sealed record Route(
    byte[] Body, int Status = 200, (string Name, string Value)? Header = null, bool Stall = false, bool Cut = false);

/// <summary>A request that the server got.</summary>
internal sealed record Request(string Url, string? Encoding)
{
    internal string Path => Url.Split('?')[0];

    /// <summary>The query parameters, in order.</summary>
    internal IEnumerable<(string, string)> Parameters => Url.Split('?', 2)[1].Split('&')
        .Select(p => p.Split('=', 2)).Select(p => (p[0], Uri.UnescapeDataString(p[1])));

    internal string this[string parameter] => Parameters.Single(p => p.Item1 == parameter).Item2;
}

/// <summary>An HTTP server on this machine with a fixed response for each path.</summary>
internal sealed class TestServer : IDisposable
{
    private readonly HttpListener _listener = new();
    private readonly CancellationTokenSource _stopped = new();
    private readonly ConcurrentDictionary<string, Route> _routes = [];
    private readonly ConcurrentQueue<Request> _requests = [];

    internal TestServer()
    {
        using (var socket = new System.Net.Sockets.TcpListener(IPAddress.Loopback, 0))
        {
            socket.Start();
            Url = $"http://127.0.0.1:{((IPEndPoint)socket.LocalEndpoint).Port}";
        }
        _listener.Prefixes.Add(Url + "/");
        _listener.Start();
        _ = Task.Run(Serve);
    }

    /// <summary>The URL of the server, without a slash at the end.</summary>
    internal string Url { get; }

    internal IEnumerable<Request> Requests => _requests;

    internal IEnumerable<string> Paths => _requests.Select(r => r.Path);

    /// <summary>Sets the response of a path, and returns its URL.</summary>
    internal string Add(string path, Route route)
    {
        _routes[path] = route;
        return Url + path;
    }

    internal string Add(string path, string body, int status = 200) =>
        Add(path, new Route(Encoding.UTF8.GetBytes(body), status));

    public void Dispose()
    {
        _stopped.Cancel();
        _listener.Close();
    }

    private async Task Serve()
    {
        while (!_stopped.IsCancellationRequested)
        {
            try
            {
                _ = Answer(await _listener.GetContextAsync());
            }
            catch (Exception e) when (e is HttpListenerException or ObjectDisposedException)
            {
                return;
            }
        }
    }

    private async Task Answer(HttpListenerContext context)
    {
        var request = new Request(context.Request.RawUrl!, context.Request.Headers["Accept-Encoding"]);
        _requests.Enqueue(request);
        var route = _routes.GetValueOrDefault(request.Path, new Route([], 500));
        var response = context.Response;
        try
        {
            response.StatusCode = route.Status;
            if (route.Header is { } header)
            {
                response.Headers[header.Name] = header.Value;
            }
            response.ContentLength64 = route.Body.Length + (route.Stall || route.Cut ? 1 : 0);
            await response.OutputStream.WriteAsync(route.Body);
            await response.OutputStream.FlushAsync();
            if (route.Cut)
            {
                response.Abort();
                return;
            }
            if (route.Stall)
            {
                await Task.Delay(Timeout.Infinite, _stopped.Token);
            }
            response.Close();
        }
        catch (Exception e) when (e is HttpListenerException or IOException or OperationCanceledException)
        {
            response.Abort();
        }
    }
}
