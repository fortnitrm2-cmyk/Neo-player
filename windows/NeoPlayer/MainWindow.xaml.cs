using Microsoft.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.UI.Xaml.Shapes;
using NAudio.Wave;
using System.Collections.ObjectModel;
using System.Numerics;
using System.Text.RegularExpressions;
using Windows.Media.Core;
using Windows.UI;
using Windows.Media.Playback;
using Windows.Storage;
using Windows.Storage.FileProperties;
using Windows.Storage.Pickers;
using WinRT.Interop;

namespace NeoPlayer;

public sealed partial class MainWindow : Window
{
    private const int SpectrumBands = 56;
    private readonly ObservableCollection<string> _playlist = new();
    private readonly List<string> _paths = new();
    private readonly List<Rectangle> _bars = new();
    private readonly List<Ellipse> _particles = new();
    private readonly float[] _barLevels = new float[SpectrumBands];
    private readonly List<(TimeSpan Time, string Text)> _lyrics = new();
    private AudioFileReader? _reader;
    private AudioSpectrumProvider? _spectrumProvider;
    private WaveOutEvent? _output;
    private MediaPlayer? _videoPlayer;
    private DispatcherTimer? _timer;
    private float _level;
    private int _currentIndex = -1;
    private bool _changingSelection;
    private int _lastLyric = -1;

    public MainWindow()
    {
        StartupDiagnostics.Write("MainWindow constructor: entered.");
        try
        {
            StartupDiagnostics.Write("MainWindow: before InitializeComponent.");
            InitializeComponent();
            StartupDiagnostics.Write("MainWindow: InitializeComponent completed.");

            PlaylistView.ItemsSource = _playlist;
            StartupDiagnostics.Write("MainWindow: playlist binding completed.");

            BuildSpectrum();
            StartupDiagnostics.Write("MainWindow: spectrum created.");

            BuildParticles();
            StartupDiagnostics.Write("MainWindow: particles created.");

            _timer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(33) };
            _timer.Tick += Animation_Tick;
            _timer.Start();
            Closed += (_, _) => DisposePlayers();
            StartupDiagnostics.Write("MainWindow constructor: completed.");
        }
        catch (Exception ex)
        {
            StartupDiagnostics.Write("MainWindow constructor FAILED: " + ex);
            throw;
        }
    }

    private void BuildSpectrum()
    {
        for (int i = 0; i < SpectrumBands; i++)
        {
            var bar = new Rectangle
            {
                Width = 5, Height = 5, RadiusX = 2.5, RadiusY = 2.5,
                Fill = new LinearGradientBrush
                {
                    StartPoint = new Windows.Foundation.Point(0, 1), EndPoint = new Windows.Foundation.Point(0, 0),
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

    private void BuildParticles()
    {
        for (int i = 0; i < 34; i++)
        {
            var particle = new Ellipse
            {
                Width = 2 + (i % 4), Height = 2 + (i % 4),
                Fill = new SolidColorBrush(Color.FromArgb(255, 92, 226, 246)),
                Opacity = 0.04
            };
            _particles.Add(particle);
            FxCanvas.Children.Add(particle);
        }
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
        var spectrum = _spectrumProvider?.Bands;
        float peak = 0f;
        double h = Math.Max(2, SpectrumCanvas.ActualHeight);
        for (int i = 0; i < _bars.Count; i++)
        {
            float target = spectrum is not null ? spectrum[i] : 0f;
            float speed = target > _barLevels[i] ? 0.58f : 0.16f;
            _barLevels[i] += (target - _barLevels[i]) * speed;
            peak = Math.Max(peak, _barLevels[i]);
            double height = Math.Clamp(3 + _barLevels[i] * h * 0.94, 3, h);
            _bars[i].Height = height;
            Canvas.SetTop(_bars[i], (h - height) / 2);
            _bars[i].Opacity = 0.48 + Math.Min(0.52, _barLevels[i] * 0.8);
        }

        _level += (peak - _level) * (peak > _level ? 0.42f : 0.12f);
        AmbientGlow.Opacity = 0.10 + Math.Min(0.42, _level * 0.8);
        double pulse = 1.0 + _level * 0.16;
        AmbientGlow.RenderTransform = new ScaleTransform
        {
            ScaleX = pulse, ScaleY = pulse,
            CenterX = AmbientGlow.Width / 2, CenterY = AmbientGlow.Height / 2
        };

        double canvasWidth = Math.Max(1, FxCanvas.ActualWidth);
        double canvasHeight = Math.Max(1, FxCanvas.ActualHeight);
        double t = Environment.TickCount / 1000.0;
        float bassEnergy = 0f;
        if (spectrum is not null)
        {
            for (int band = 0; band < 7; band++) bassEnergy += spectrum[band];
            bassEnergy /= 7f;
        }

        for (int i = 0; i < _particles.Count; i++)
        {
            // Each particle follows its own frequency band, not just the master volume.
            float bandEnergy = spectrum is not null ? spectrum[(i * 7) % spectrum.Length] : 0f;
            double phase = i * 2.399 + t * (0.10 + _level * 0.42 + bandEnergy * 1.35);
            double orbit = 0.075 + (i % 7) * 0.072 + bandEnergy * 0.19 + bassEnergy * 0.08;
            double x = canvasWidth * (0.5 + Math.Cos(phase) * orbit);
            double y = canvasHeight * (0.5 + Math.Sin(phase * 0.83) * orbit * 0.72)
                       - bandEnergy * canvasHeight * 0.10;

            double particleSize = 1.6 + bandEnergy * 7.5 + bassEnergy * 2.5;
            _particles[i].Width = particleSize;
            _particles[i].Height = particleSize;
            Canvas.SetLeft(_particles[i], x);
            Canvas.SetTop(_particles[i], y);
            _particles[i].Opacity = 0.025 + Math.Min(0.58,
                bandEnergy * 0.48 + bassEnergy * 0.12 + _level * 0.08);
        }

        if (_reader is not null && _reader.TotalTime.TotalSeconds > 0)
        {
            TrackProgress.Value = 100 * _reader.CurrentTime.TotalSeconds / _reader.TotalTime.TotalSeconds;
            ElapsedText.Text = FormatTime(_reader.CurrentTime);
            UpdateLyrics(_reader.CurrentTime);
        }
    }

    private async void AddMusic_Click(object sender, RoutedEventArgs e)
    {
        var picker = new FileOpenPicker();
        foreach (var ext in new[] { ".mp3", ".wav", ".flac", ".m4a", ".aiff" })
            picker.FileTypeFilter.Add(ext);
        InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(this));
        var files = await picker.PickMultipleFilesAsync();
        if (files is null) return;

        foreach (var file in files)
        {
            if (_paths.Contains(file.Path, StringComparer.OrdinalIgnoreCase)) continue;
            _paths.Add(file.Path);
            _playlist.Add(System.IO.Path.GetFileNameWithoutExtension(file.Name));
        }
        if (_currentIndex < 0 && _paths.Count > 0)
            await PlayTrackAsync(0);
    }

    private async void Playlist_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_changingSelection || PlaylistView.SelectedIndex < 0) return;
        await PlayTrackAsync(PlaylistView.SelectedIndex);
    }

    private async Task PlayTrackAsync(int index)
    {
        if (index < 0 || index >= _paths.Count) return;
        try
        {
            _output?.Stop();
            _output?.Dispose();
            _reader?.Dispose();

            _reader = new AudioFileReader(_paths[index]);
            _spectrumProvider = new AudioSpectrumProvider(_reader.ToSampleProvider());
            _output = new WaveOutEvent();
            _output.Init(_spectrumProvider);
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
            _lastLyric = -1;
            _changingSelection = true;
            PlaylistView.SelectedIndex = index;
            _changingSelection = false;
            await LoadTrackArtworkAndMetadataAsync(_paths[index]);
        }
        catch (Exception ex)
        {
            TrackArtist.Text = "Unable to play this file: " + ex.Message;
        }
    }

    private async Task LoadTrackArtworkAndMetadataAsync(string path)
    {
        try
        {
            var file = await StorageFile.GetFileFromPathAsync(path);
            var properties = await file.Properties.GetMusicPropertiesAsync();
            if (!string.IsNullOrWhiteSpace(properties.Title)) TrackTitle.Text = properties.Title;
            if (!string.IsNullOrWhiteSpace(properties.Artist)) TrackArtist.Text = properties.Artist;
            using var thumbnail = await file.GetThumbnailAsync(ThumbnailMode.MusicView, 512);
            if (thumbnail is not null && thumbnail.Size > 0)
            {
                var bitmap = new BitmapImage();
                await bitmap.SetSourceAsync(thumbnail);
                CoverImage.Source = bitmap;
            }
            else CoverImage.Source = null;
        }
        catch { CoverImage.Source = null; }
    }

    private async void LoadLyrics_Click(object sender, RoutedEventArgs e)
    {
        var picker = new FileOpenPicker();
        picker.FileTypeFilter.Add(".lrc");
        InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(this));
        var file = await picker.PickSingleFileAsync();
        if (file is null) return;

        _lyrics.Clear();
        _lastLyric = -1;
        string content = await FileIO.ReadTextAsync(file);
        var pattern = new Regex(@"^\[(\d{2}):(\d{2})(?:[\.:](\d{1,3}))?\](.*)$",
            RegexOptions.Multiline);
        foreach (Match match in pattern.Matches(content))
        {
            int minutes = int.Parse(match.Groups[1].Value);
            int seconds = int.Parse(match.Groups[2].Value);
            string fraction = match.Groups[3].Value;
            int milliseconds = fraction.Length switch
            {
                1 => int.Parse(fraction) * 100,
                2 => int.Parse(fraction) * 10,
                3 => int.Parse(fraction),
                _ => 0
            };
            _lyrics.Add((TimeSpan.FromMinutes(minutes) + TimeSpan.FromSeconds(seconds)
                + TimeSpan.FromMilliseconds(milliseconds), match.Groups[4].Value.Trim()));
        }
        _lyrics.Sort((a, b) => a.Time.CompareTo(b.Time));
        LyricsText.Text = _lyrics.Count > 0 ? "Lyrics loaded" : "No timed lines found";
        NextLyricText.Text = file.Name;
        UpdateLyrics(_reader?.CurrentTime ?? TimeSpan.Zero);
    }

    private void UpdateLyrics(TimeSpan position)
    {
        if (_lyrics.Count == 0) return;
        int found = -1;
        for (int i = 0; i < _lyrics.Count; i++)
        {
            if (_lyrics[i].Time > position) break;
            found = i;
        }
        if (found == _lastLyric) return;
        _lastLyric = found;
        LyricsText.Text = found >= 0 ? _lyrics[found].Text : "♪";
        NextLyricText.Text = found + 1 < _lyrics.Count ? _lyrics[found + 1].Text : " ";
    }

    private async void LoadVideo_Click(object sender, RoutedEventArgs e)
    {
        var picker = new FileOpenPicker();
        foreach (var ext in new[] { ".mp4", ".mkv", ".wmv", ".mov" })
            picker.FileTypeFilter.Add(ext);
        InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(this));
        var file = await picker.PickSingleFileAsync();
        if (file is null) return;

        _videoPlayer?.Dispose();
        _videoPlayer = new MediaPlayer { IsMuted = true, AutoPlay = false };
        _videoPlayer.Source = MediaSource.CreateFromStorageFile(file);
        VideoElement.SetMediaPlayer(_videoPlayer);
        _videoPlayer.Play();
    }

    private void PlayPause_Click(object sender, RoutedEventArgs e)
    {
        if (_output is null)
        {
            if (_paths.Count > 0) _ = PlayTrackAsync(Math.Max(0, _currentIndex));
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
        Array.Clear(_barLevels);
    }

    private void DisposePlayers()
    {
        _timer?.Stop();
        _output?.Stop();
        _output?.Dispose();
        _reader?.Dispose();
        _videoPlayer?.Dispose();
    }

    private static string FormatTime(TimeSpan time) =>
        $"{(int)time.TotalMinutes:00}:{time.Seconds:00}";
}

internal sealed class AudioSpectrumProvider : ISampleProvider
{
    private const int FftSize = 1024;
    private readonly ISampleProvider _source;
    private readonly float[] _frame = new float[FftSize];
    private int _framePosition;
    private int _channelPosition;
    private float _channelSum;
    private float[] _bands = new float[56];

    public AudioSpectrumProvider(ISampleProvider source) => _source = source;
    public WaveFormat WaveFormat => _source.WaveFormat;
    public float[] Bands => Volatile.Read(ref _bands);

    public int Read(float[] buffer, int offset, int count)
    {
        int read = _source.Read(buffer, offset, count);
        int channels = Math.Max(1, WaveFormat.Channels);
        for (int i = 0; i < read; i++)
        {
            _channelSum += buffer[offset + i];
            _channelPosition++;
            if (_channelPosition >= channels)
            {
                _frame[_framePosition++] = _channelSum / channels;
                _channelSum = 0;
                _channelPosition = 0;
                if (_framePosition == FftSize)
                {
                    AnalyzeFrame();
                    _framePosition = 0;
                }
            }
        }
        return read;
    }

    private void AnalyzeFrame()
    {
        var real = new float[FftSize];
        var imaginary = new float[FftSize];
        for (int i = 0; i < FftSize; i++)
        {
            float window = 0.5f - 0.5f * MathF.Cos(2f * MathF.PI * i / (FftSize - 1));
            real[i] = _frame[i] * window;
        }

        for (int i = 1, j = 0; i < FftSize; i++)
        {
            int bit = FftSize >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j)
            {
                (real[i], real[j]) = (real[j], real[i]);
                (imaginary[i], imaginary[j]) = (imaginary[j], imaginary[i]);
            }
        }

        for (int length = 2; length <= FftSize; length <<= 1)
        {
            int half = length >> 1;
            float angle = -2f * MathF.PI / length;
            float stepReal = MathF.Cos(angle);
            float stepImaginary = MathF.Sin(angle);
            for (int start = 0; start < FftSize; start += length)
            {
                float wr = 1f, wi = 0f;
                for (int j = 0; j < half; j++)
                {
                    int even = start + j;
                    int odd = even + half;
                    float tr = wr * real[odd] - wi * imaginary[odd];
                    float ti = wr * imaginary[odd] + wi * real[odd];
                    real[odd] = real[even] - tr;
                    imaginary[odd] = imaginary[even] - ti;
                    real[even] += tr;
                    imaginary[even] += ti;
                    float nextWr = wr * stepReal - wi * stepImaginary;
                    wi = wr * stepImaginary + wi * stepReal;
                    wr = nextWr;
                }
            }
        }

        var result = new float[56];
        const int maxBin = FftSize / 2;
        for (int band = 0; band < result.Length; band++)
        {
            int first = Math.Max(1, (int)Math.Pow(maxBin, band / (double)result.Length));
            int last = Math.Max(first + 1, (int)Math.Pow(maxBin, (band + 1) / (double)result.Length));
            last = Math.Min(maxBin, last);
            float maximum = 0;
            for (int bin = first; bin <= last; bin++)
            {
                float magnitude = MathF.Sqrt(real[bin] * real[bin] + imaginary[bin] * imaginary[bin]);
                maximum = Math.Max(maximum, magnitude);
            }
            float normalized = maximum / (FftSize * 0.22f);
            result[band] = Math.Clamp(MathF.Sqrt(normalized) * 1.35f, 0f, 1f);
        }
        Volatile.Write(ref _bands, result);
    }
}