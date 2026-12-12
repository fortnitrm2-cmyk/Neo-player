using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using Microsoft.UI;
using NAudio.Wave;
using NAudio.Wave.SampleProviders;
using System.Collections.ObjectModel;
using System.Numerics;
using Windows.Storage.Pickers;
using WinRT.Interop;

namespace NeoPlayer;

public sealed partial class MainWindow : Window
{
    private readonly ObservableCollection<string> _playlist = new();
    private readonly List<string> _paths = new();
    private readonly List<Rectangle> _bars = new();
    private AudioFileReader? _reader;
    private WaveOutEvent? _output;
    private DispatcherTimer? _timer;
    private float _level;
    private float _smoothed;
    private int _currentIndex = -1;
    private bool _changingSelection;

    public MainWindow()
    {
        InitializeComponent();
        PlaylistView.ItemsSource = _playlist;
        BuildSpectrum();
        _timer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(33) };
        _timer.Tick += Animation_Tick;
        _timer.Start();
    }

    private void BuildSpectrum()
    {
        for (int i = 0; i < 56; i++)
        {
            var bar = new Rectangle
            {
                Width = 5,
                Height = 5,
                RadiusX = 2.5,
                RadiusY = 2.5,
                Fill = new LinearGradientBrush
                {
                    StartPoint = new Vector2(0, 1),
                    EndPoint = new Vector2(0, 0),
                    GradientStops =
                    {
                        new GradientStop { Color = Color.FromArgb(255, 53, 172, 220), Offset = 0 },
                        new GradientStop { Color = Color.FromArgb(255, 117, 247, 255), Offset = 1 }
                    }
                },
                Opacity = 0.65
            };
            _bars.Add(bar);
            SpectrumCanvas.Children.Add(bar);
        }
        SpectrumCanvas.SizeChanged += (_, _) => PositionBars();
        PositionBars();
    }

    private void PositionBars()
    {
        double width = SpectrumCanvas.ActualWidth;
        double gap = 3;
        double barWidth = Math.Max(2, (width - gap * (_bars.Count - 1)) / _bars.Count);
        for (int i = 0; i < _bars.Count; i++)
        {
            _bars[i].Width = barWidth;
            Canvas.SetLeft(_bars[i], i * (barWidth + gap));
        }
    }

    private void Animation_Tick(object? sender, object e)
    {
        _smoothed += (_level - _smoothed) * 0.24f;
        double h = Math.Max(2, SpectrumCanvas.ActualHeight);
        for (int i = 0; i < _bars.Count; i++)
        {
            double centerBias = 0.35 + 0.65 * Math.Sin((i + 1) * Math.PI / (_bars.Count + 1));
            double idle = 3 + 2 * Math.Abs(Math.Sin(Environment.TickCount / 850.0 + i * 0.35));
            double audio = _smoothed * h * centerBias * (0.35 + 0.65 * Math.Abs(Math.Sin(i * 0.72 + Environment.TickCount / 170.0)));
            double height = Math.Clamp(idle + audio, 3, h);
            _bars[i].Height = height;
            Canvas.SetTop(_bars[i], (h - height) / 2);
            _bars[i].Opacity = 0.48 + Math.Min(0.52, _smoothed * 1.8);
        }

        AmbientGlow.Opacity = 0.12 + Math.Min(0.34, _smoothed * 0.8);
        double pulse = 1.0 + _smoothed * 0.10;
        AmbientGlow.RenderTransform = new ScaleTransform
        {
            ScaleX = pulse,
            ScaleY = pulse,
            CenterX = AmbientGlow.Width / 2,
            CenterY = AmbientGlow.Height / 2
        };

        if (_reader is not null && _reader.TotalTime.TotalSeconds > 0)
        {
            TrackProgress.Value = 100 * _reader.CurrentTime.TotalSeconds / _reader.TotalTime.TotalSeconds;
            ElapsedText.Text = FormatTime(_reader.CurrentTime);
        }
    }

    private async void AddMusic_Click(object sender, RoutedEventArgs e)
    {
        var picker = new FileOpenPicker();
        picker.FileTypeFilter.Add(".mp3");
        picker.FileTypeFilter.Add(".wav");
        picker.FileTypeFilter.Add(".flac");
        picker.FileTypeFilter.Add(".m4a");
        picker.FileTypeFilter.Add(".aiff");
        InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(this));
        var files = await picker.PickMultipleFilesAsync();
        if (files is null) return;

        foreach (var file in files)
        {
            if (_paths.Contains(file.Path, StringComparer.OrdinalIgnoreCase)) continue;
            _paths.Add(file.Path);
            _playlist.Add(Path.GetFileNameWithoutExtension(file.Name));
        }

        if (_currentIndex < 0 && _paths.Count > 0)
            PlayTrack(0);
    }

    private void Playlist_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_changingSelection || PlaylistView.SelectedIndex < 0) return;
        PlayTrack(PlaylistView.SelectedIndex);
    }

    private void PlayTrack(int index)
    {
        if (index < 0 || index >= _paths.Count) return;
        try
        {
            _output?.Stop();
            _output?.Dispose();
            _reader?.Dispose();

            _reader = new AudioFileReader(_paths[index]);
            var meter = new MeteringSampleProvider(_reader.ToSampleProvider(), 1024);
            meter.StreamVolume += (_, args) =>
            {
                if (args.MaxSampleValues.Length > 0)
                    _level = Math.Clamp(args.MaxSampleValues.Max(), 0f, 1f);
            };

            _output = new WaveOutEvent();
            _output.Init(meter);
            _output.PlaybackStopped += (_, _) => DispatcherQueue.TryEnqueue(() =>
            {
                if (_reader is not null && _reader.Position >= _reader.Length - 4)
                    PlayPauseButton.Content = "▶";
            });
            _output.Play();
            _currentIndex = index;
            TrackTitle.Text = _playlist[index];
            TrackArtist.Text = "NOW PLAYING  ·  NEO PLAYER";
            DurationText.Text = FormatTime(_reader.TotalTime);
            ElapsedText.Text = "00:00";
            TrackProgress.Value = 0;
            PlayPauseButton.Content = "Ⅱ";
            _changingSelection = true;
            PlaylistView.SelectedIndex = index;
            _changingSelection = false;
        }
        catch (Exception ex)
        {
            TrackArtist.Text = "Unable to play this file: " + ex.Message;
        }
    }

    private void PlayPause_Click(object sender, RoutedEventArgs e)
    {
        if (_output is null)
        {
            if (_paths.Count > 0) PlayTrack(Math.Max(0, _currentIndex));
            return;
        }

        if (_output.PlaybackState == PlaybackState.Playing)
        {
            _output.Pause();
            PlayPauseButton.Content = "▶";
        }
        else
        {
            _output.Play();
            PlayPauseButton.Content = "Ⅱ";
        }
    }

    private void Stop_Click(object sender, RoutedEventArgs e)
    {
        _output?.Stop();
        if (_reader is not null) _reader.Position = 0;
        TrackProgress.Value = 0;
        ElapsedText.Text = "00:00";
        PlayPauseButton.Content = "▶";
        _level = 0;
    }

    private static string FormatTime(TimeSpan time) =>
        $"{(int)time.TotalMinutes:00}:{time.Seconds:00}";
}