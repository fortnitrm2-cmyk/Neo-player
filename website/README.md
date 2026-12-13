# Neo Player website

Public website and local browser player for Neo Player.

## Local preview

Open `index.html` in a modern browser.

## Local audio player

- Select one or more audio files from your device.
- Play, pause, seek, and move between selected tracks.
- Audio files are played locally in the browser. They are not uploaded, stored, or sent to a server.
- The selected queue exists only for the current browser page session.

## Deployment

The GitHub Actions workflow in `.github/workflows/pages.yml` publishes this folder to GitHub Pages. In repository settings, select **Pages → Build and deployment → GitHub Actions**.

## Current scope

The website currently has a local-only audio player. It does not yet provide accounts, shared uploads, cloud storage, public playlists, moderation, or a public API. Those require a separate backend service and database. Only share audio that you own or have permission to distribute.
