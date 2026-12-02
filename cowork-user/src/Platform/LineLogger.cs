using System.Text.Json.Serialization;
using System.Threading.Channels;

namespace CoworkUser.Platform;

/// <summary>
/// Writes one JSON object per event to stdout. The keys follow the other services (@timestamp, level,
/// service, module), which is what the log collection parses into Loki labels.
/// Events are queued and written by one background thread, so requests never wait on stdout. The queue is
/// bounded: when the writer falls behind, the newest events are dropped and counted, and the writer reports
/// the count as a WARN entry, so memory stays bounded and a loss is visible.
/// </summary>
public sealed class LineLoggerProvider : ILoggerProvider
{
    sealed record Entry(
        [property: JsonPropertyName("@timestamp")] string Timestamp,
        [property: JsonPropertyName("level")] string Level,
        [property: JsonPropertyName("service")] string Service,
        [property: JsonPropertyName("module")] string Module,
        [property: JsonPropertyName("message")] string Message,
        [property: JsonPropertyName("request_id"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? RequestId,
        [property: JsonPropertyName("exception_type"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? ExceptionType,
        [property: JsonPropertyName("stack_trace"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? StackTrace
        );

    internal static readonly EventId UnhandledExceptionEvent = new(1, nameof(UnhandledExceptionEvent));

    const int QueueCapacity = 8_192;

    readonly Channel<string> queue;
    readonly Task writer;
    long dropped;

    public LineLoggerProvider()
    {
        queue = Channel.CreateBounded<string>(
            new BoundedChannelOptions(QueueCapacity) { SingleReader = true, FullMode = BoundedChannelFullMode.DropWrite },
            _ => Interlocked.Increment(ref dropped));
        writer = Task.Factory.StartNew(WriteLoop, TaskCreationOptions.LongRunning);
    }

    public ILogger CreateLogger(string categoryName) => new LineLogger(this, ModuleName(categoryName));

    // The immediate parent namespace of the category, e.g. "CoworkUser.Http.Router" -> "Http",
    // so Loki can group logs by subsystem without the full type name.
    static string ModuleName(string categoryName)
    {
        var segments = categoryName.Split('.');
        return segments.Length >= 2 ? segments[^2] : segments[0];
    }

    internal static string Format(string level, string module, string message, string? requestId, EventId eventId = default, Exception? exception = null)
    {
        // Kestrel reports escaped request exceptions. The host reports exceptions escaping a background service.
        var unhandled = eventId.Name is nameof(UnhandledExceptionEvent) or "ApplicationError" or "BackgroundServiceFaulted";
        if (exception is not null && !unhandled)
        {
            message = $"{message}\n{exception}";
            exception = null;
        }
        return Json.Encode(new Entry(DateTime.UtcNow.ToString("O"), level, "cowork-user", module, message, requestId,
            exception?.GetType().Name.Split('`')[0], exception?.ToString()));
    }

    // The process can exit before the background writer drains its queue.
    internal static void WriteUnhandledException(Exception exception) =>
        Console.Out.WriteLine(Format("ERROR", "runtime", "Unhandled exception", null, UnhandledExceptionEvent, exception));

    void Write(LogLevel level, string module, string message, string? requestId, EventId eventId, Exception? exception)
    {
        var name = level switch
        {
            LogLevel.Trace or LogLevel.Debug => "DEBUG",
            LogLevel.Information => "INFO",
            LogLevel.Warning => "WARN",
            _ => "ERROR",
        };
        queue.Writer.TryWrite(Format(name, module, message, requestId, eventId, exception));
    }

    void WriteLoop()
    {
        var reader = queue.Reader;
        while (reader.WaitToReadAsync().AsTask().GetAwaiter().GetResult())
        {
            try
            {
                while (reader.TryRead(out var line)) Console.Out.WriteLine(line);
                ReportDropped();
            }
            catch (Exception)
            {
                // A failed write must not stop the writer thread.
            }
        }
        // Entries dropped after the last batch would otherwise never be reported.
        try
        {
            ReportDropped();
        }
        catch (Exception)
        {
        }
    }

    void ReportDropped()
    {
        var lost = Interlocked.Exchange(ref dropped, 0);
        if (lost == 0) return;
        var notice = Format("WARN", "logger", $"Dropped {lost} log entries because the log writer fell behind", null);
        Console.Out.WriteLine(notice);
    }

    public void Dispose()
    {
        queue.Writer.TryComplete();
        writer.Wait(TimeSpan.FromSeconds(5));
    }

    sealed class LineLogger(LineLoggerProvider provider, string module) : ILogger
    {
        public IDisposable? BeginScope<TState>(TState state) where TState : notnull => null;

        public bool IsEnabled(LogLevel logLevel) => logLevel != LogLevel.None;

        public void Log<TState>(LogLevel logLevel, EventId eventId, TState state, Exception? exception, Func<TState, Exception?, string> formatter)
        {
            var message = formatter(state, exception);
            var requestId = (state as IReadOnlyList<KeyValuePair<string, object?>>)?.FirstOrDefault(pair => pair.Key == "RequestId").Value?.ToString();
            provider.Write(logLevel, module, message, requestId, eventId, exception);
        }
    }
}
