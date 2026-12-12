using Microsoft.UI.Xaml;
using System;
using System.IO;

namespace NeoPlayer;

public partial class App : Application
{
    private Window? _window;

    public App()
    {
        StartupDiagnostics.Write("App constructor: entered.");
        AppDomain.CurrentDomain.UnhandledException += (_, e) =>
            StartupDiagnostics.Write("AppDomain unhandled exception: " + e.ExceptionObject);

        TaskScheduler.UnobservedTaskException += (_, e) =>
            StartupDiagnostics.Write("Unobserved task exception: " + e.Exception);

        UnhandledException += (_, e) =>
            StartupDiagnostics.Write("WinUI unhandled exception: " + e.Exception);

        try
        {
            InitializeComponent();
            StartupDiagnostics.Write("App InitializeComponent: completed.");
        }
        catch (Exception ex)
        {
            StartupDiagnostics.Write("App InitializeComponent FAILED: " + ex);
            throw;
        }
    }

    protected override void OnLaunched(LaunchActivatedEventArgs args)
    {
        StartupDiagnostics.Write("OnLaunched: entered.");
        try
        {
            StartupDiagnostics.Write("Creating MainWindow.");
            _window = new MainWindow();
            StartupDiagnostics.Write("MainWindow created; activating.");
            _window.Activate();
            StartupDiagnostics.Write("Window activated successfully.");
        }
        catch (Exception ex)
        {
            StartupDiagnostics.Write("OnLaunched FAILED: " + ex);
            throw;
        }
    }
}

internal static class StartupDiagnostics
{
    private static readonly object Sync = new();

    public static string LogPath =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "NeoPlayer", "startup.log");

    public static void Write(string message)
    {
        try
        {
            lock (Sync)
            {
                string directory = Path.GetDirectoryName(LogPath)!;
                Directory.CreateDirectory(directory);
                File.AppendAllText(LogPath,
                    $"[{DateTime.Now:yyyy-MM-dd HH:mm:ss.fff}] {message}{Environment.NewLine}");
            }
        }
        catch
        {
            // Diagnostics must never prevent the application from starting.
        }
    }
}
