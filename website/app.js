const tabs = document.querySelectorAll(".tab");
tabs.forEach((tab) => {
  tab.addEventListener("click", () => {
    tabs.forEach((item) => item.classList.remove("active"));
    tab.classList.add("active");
  });
});

const audio = document.getElementById("audio");
const filePicker = document.getElementById("audio-files");
const title = document.getElementById("track-title");
const subtitle = document.getElementById("track-subtitle");
const playButton = document.getElementById("play-pause");
const previousButton = document.getElementById("previous");
const nextButton = document.getElementById("next");
const seek = document.getElementById("seek");
const currentTime = document.getElementById("current-time");
const duration = document.getElementById("duration");
const equalizer = document.getElementById("equalizer");

let tracks = [];
let activeIndex = -1;
let objectUrl = null;

function formatTime(value) {
  if (!Number.isFinite(value)) return "00:00";
  const minutes = Math.floor(value / 60);
  const seconds = Math.floor(value % 60);
  return `${String(minutes).padStart(2, "0")}:${String(seconds).padStart(2, "0")}`;
}

function setPlayingState(playing) {
  playButton.textContent = playing ? "Ⅱ" : "▶";
  playButton.setAttribute("aria-label", playing ? "Пауза" : "Воспроизвести");
  equalizer.classList.toggle("is-playing", playing);
}

function loadTrack(index, autoplay = false) {
  if (!tracks.length) return;
  activeIndex = (index + tracks.length) % tracks.length;
  const track = tracks[activeIndex];
  if (objectUrl) URL.revokeObjectURL(objectUrl);
  objectUrl = URL.createObjectURL(track);
  audio.src = objectUrl;
  title.textContent = track.name.replace(/\.[^.]+$/, "");
  subtitle.textContent = `Трек ${activeIndex + 1} из ${tracks.length} · Только на этом устройстве`;
  playButton.disabled = false;
  seek.value = "0";
  currentTime.textContent = "00:00";
  duration.textContent = "00:00";
  setPlayingState(false);
  if (autoplay) {
    audio.play().then(() => setPlayingState(true)).catch(() => {
      subtitle.textContent = "Не удалось воспроизвести этот файл";
    });
  }
}

filePicker.addEventListener("change", () => {
  const selected = Array.from(filePicker.files || []).filter((file) => file.type.startsWith("audio/"));
  if (!selected.length) return;
  tracks = selected;
  loadTrack(0);
  subtitle.textContent = `${tracks.length} аудиофайл(ов) добавлено · Файлы не загружаются на сервер`;
});

playButton.addEventListener("click", () => {
  if (activeIndex < 0) return;
  if (audio.paused) {
    audio.play().then(() => setPlayingState(true)).catch(() => {
      subtitle.textContent = "Браузер не смог открыть этот аудиофайл";
    });
  } else {
    audio.pause();
    setPlayingState(false);
  }
});

previousButton.addEventListener("click", () => {
  if (activeIndex < 0) return;
  loadTrack(activeIndex - 1, true);
});

nextButton.addEventListener("click", () => {
  if (activeIndex < 0) return;
  loadTrack(activeIndex + 1, true);
});

audio.addEventListener("loadedmetadata", () => {
  duration.textContent = formatTime(audio.duration);
});

audio.addEventListener("timeupdate", () => {
  currentTime.textContent = formatTime(audio.currentTime);
  if (Number.isFinite(audio.duration) && audio.duration > 0) {
    seek.value = String(Math.round((audio.currentTime / audio.duration) * 1000));
  }
});

seek.addEventListener("input", () => {
  if (Number.isFinite(audio.duration) && audio.duration > 0) {
    audio.currentTime = (Number(seek.value) / 1000) * audio.duration;
  }
});

audio.addEventListener("play", () => setPlayingState(true));
audio.addEventListener("pause", () => setPlayingState(false));
audio.addEventListener("ended", () => {
  if (activeIndex < tracks.length - 1) loadTrack(activeIndex + 1, true);
  else setPlayingState(false);
});

window.addEventListener("beforeunload", () => {
  if (objectUrl) URL.revokeObjectURL(objectUrl);
});
