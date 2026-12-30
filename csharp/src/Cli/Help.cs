namespace Maat.CommandLine;

/// <summary>The help and the release of a tool, for the flags that print
/// them.</summary>
internal static class Help
{
    /// <summary>
    /// Prints text where args has -help, -h or --help, or else the release of
    /// the tool where it has -version or --version. Returns whether it
    /// printed one of them, and the tool then exits.
    /// </summary>
    internal static bool Printed(string tool, string text, string[] args)
    {
        if (args.Contains("-help") || args.Contains("-h") || args.Contains("--help"))
        {
            Console.Out.Write(text + "\n");
            return true;
        }
        if (args.Contains("-version") || args.Contains("--version"))
        {
            Console.Out.Write($"{tool} {Version()}\n");
            return true;
        }
        return false;
    }

    /// <summary>The release of the tools, such as 0.5.8. It is in
    /// go/internal/help/version.txt, which the build embeds.</summary>
    private static string Version()
    {
        using Stream file = typeof(Help).Assembly.GetManifestResourceStream("version.txt")
                ?? throw new InvalidOperationException("the build did not embed version.txt");
        using var read = new StreamReader(file);
        return read.ReadToEnd().Trim();
    }
}
