import { Injectable, computed, inject, signal } from '@angular/core';
import { AudioMode, Compression, ConversionService, MediaInfo, ProcessSpec } from './conversion.service';
import { JobsStore } from './jobs-store';

type ProxyState = 'none' | 'preparing' | 'ready' | 'failed';

/**
 * Shared editing session: the single selected file (uploaded once as a source),
 * its preview + metadata, and the draft edits configured across the Convert/Trim
 * tabs. The Process button submits them all as one job.
 */
@Injectable({ providedIn: 'root' })
export class EditorStore {
  private readonly conversion = inject(ConversionService);
  private readonly jobs = inject(JobsStore);

  // --- file / source / preview ---
  readonly selectedFile = signal<File | null>(null);
  readonly previewUrl = signal<string | null>(null);
  readonly proxyState = signal<ProxyState>('none');
  readonly manualFallback = signal(false);
  readonly mediaInfo = signal<MediaInfo | null>(null);
  readonly probing = signal(false);
  readonly duration = signal(0);
  readonly ready = computed(() => !!this.selectedFile());

  // --- preview audio track ---
  readonly previewTrack = signal(0);      // which audio track the preview is playing
  readonly switchingTrack = signal(false); // building a per-track proxy
  readonly audioTrackList = computed(() => this.mediaInfo()?.audioTracks ?? []);

  // --- convert / encode draft ---
  readonly convertEnabled = signal(false);
  readonly targetFormat = signal('mp4');
  readonly videoCodec = signal('');
  readonly audioCodec = signal('');
  readonly scaleHeight = signal('');   // '' = keep original resolution
  readonly fps = signal('');           // '' = keep original fps
  readonly compressionEnabled = signal(false);
  readonly compression = signal<Compression>('MEDIUM');
  readonly maxSizeMb = signal('');     // '' = no size limit (use compression/quality instead)

  // --- trim draft ---
  readonly trimEnabled = signal(false);
  readonly start = signal(0);
  readonly end = signal(0);

  // --- audio draft ---
  readonly audioEnabled = signal(false);
  readonly audioMode = signal<AudioMode>('ALL');
  readonly audioTracks = signal<number[]>([]);   // selected ordinals for SELECT/MERGE

  // --- processing ---
  readonly processing = signal(false);
  readonly error = signal<string | null>(null);

  private videoEl: HTMLVideoElement | null = null;
  private objectUrl: string | null = null;
  private sourceId: string | null = null;
  private nativeOk = false;
  private originalPlayable = false;   // browser can decode the original file directly
  private triedProxy = false;
  private pendingProxy = false;
  private resumeAt: number | null = null;
  private resumePlaying = false;
  private pollHandle?: ReturnType<typeof setInterval>;

  readonly canScrub = computed(() =>
    !!this.previewUrl() && !this.manualFallback() && this.proxyState() !== 'preparing');

  readonly selectionLength = computed(() => Math.max(0, this.end() - this.start()));

  readonly trimActive = computed(() => this.trimEnabled() && this.end() > this.start());
  readonly audioActive = computed(() => this.audioEnabled() && this.audioMode() !== 'ALL');

  readonly canProcess = computed(() =>
    this.ready() && !this.processing()
    && (this.trimActive() || this.convertEnabled() || this.audioActive()));

  selectFile(file: File | null): void {
    this.reset();
    this.selectedFile.set(file);
    if (!file) {
      return;
    }
    this.targetFormat.set(extensionOf(file.name) || 'mp4');
    this.objectUrl = URL.createObjectURL(file);
    this.previewUrl.set(this.objectUrl);

    this.probing.set(true);
    this.conversion.createSource(file).subscribe({
      next: (source) => {
        this.probing.set(false);
        this.sourceId = source.id;
        this.mediaInfo.set(source.mediaInfo);
        if (source.durationSeconds > 0 && this.duration() === 0) {
          this.duration.set(round(source.durationSeconds));
          this.end.set(round(source.durationSeconds));
        }
        if (this.pendingProxy) {
          this.pendingProxy = false;
          this.requestProxy(0, () => {
            this.proxyState.set('ready');
            this.previewUrl.set(this.conversion.sourcePreviewUrl(this.sourceId!, 0));
          });
        }
      },
      error: () => this.probing.set(false),
    });
  }

  // --- preview video wiring (called from the file-selector component) ---
  setVideo(el: HTMLVideoElement | null): void {
    this.videoEl = el;
  }

  onMetadata(): void {
    this.nativeOk = true;
    const el = this.videoEl;
    if (!el) return;
    // If we're showing the original file itself, it's natively playable.
    if (this.previewUrl() === this.objectUrl) {
      this.originalPlayable = true;
    }
    if (isFinite(el.duration)) {
      this.duration.set(round(el.duration));
      if (this.end() === 0) {
        this.end.set(round(el.duration));
      }
    }
    // Restore playback position after a track switch.
    if (this.resumeAt != null) {
      try { el.currentTime = Math.min(this.resumeAt, el.duration || this.resumeAt); } catch { /* ignore */ }
      if (this.resumePlaying) { el.play().catch(() => {}); }
      this.resumeAt = null;
    }
  }

  onVideoError(): void {
    if (this.nativeOk || this.triedProxy) {
      return;
    }
    this.triedProxy = true;
    this.previewUrl.set(null);
    this.proxyState.set('preparing');
    if (this.sourceId) {
      this.requestProxy(0, () => {
        this.proxyState.set('ready');
        this.previewUrl.set(this.conversion.sourcePreviewUrl(this.sourceId!, 0));
      });
    } else {
      this.pendingProxy = true;
    }
  }

  /** Switch which audio track the preview plays (builds a per-track proxy on demand). */
  selectPreviewTrack(track: number): void {
    if (track === this.previewTrack() || !this.sourceId) {
      return;
    }
    this.captureResume();
    this.previewTrack.set(track);

    if (track === 0 && this.originalPlayable && this.objectUrl) {
      this.switchingTrack.set(false);
      this.previewUrl.set(this.objectUrl);
      return;
    }
    this.switchingTrack.set(true);
    this.requestProxy(track, () => {
      this.switchingTrack.set(false);
      this.previewUrl.set(this.conversion.sourcePreviewUrl(this.sourceId!, track));
    });
  }

  private captureResume(): void {
    const el = this.videoEl;
    if (el) {
      this.resumeAt = el.currentTime;
      this.resumePlaying = !el.paused && !el.ended;
    }
  }

  getCurrentTime(): number {
    return this.videoEl ? round(this.videoEl.currentTime) : 0;
  }

  seek(seconds: number): void {
    if (this.videoEl) {
      this.videoEl.currentTime = seconds;
    }
  }

  process(): void {
    const sid = this.sourceId;
    if (!sid) {
      this.error.set('The file is still uploading — try again in a moment.');
      return;
    }
    const spec: ProcessSpec = {};
    if (this.trimActive()) {
      spec.trim = { startSeconds: this.start(), endSeconds: this.end() };
    }
    if (this.convertEnabled()) {
      const size = this.maxSizeMb() ? +this.maxSizeMb() : null;
      spec.convert = {
        targetFormat: this.targetFormat() || null,
        videoCodec: this.videoCodec() || null,
        audioCodec: this.audioCodec() || null,
        scaleHeight: this.scaleHeight() ? +this.scaleHeight() : null,
        fps: this.fps() ? +this.fps() : null,
        // A size target overrides the quality slider.
        compression: !size && this.compressionEnabled() ? this.compression() : null,
        maxSizeMb: size,
      };
    }
    if (this.audioActive()) {
      const tracks = this.audioMode() === 'MERGE' && this.audioTracks().length === 0
        ? this.allTrackIndices()
        : this.audioTracks();
      spec.audio = { mode: this.audioMode(), tracks };
    }
    if (!spec.trim && !spec.convert && !spec.audio) {
      this.error.set('Enable at least one edit.');
      return;
    }
    this.processing.set(true);
    this.error.set(null);
    this.conversion.process(sid, spec).subscribe({
      next: (job) => {
        this.jobs.add(job);
        this.processing.set(false);
      },
      error: (err) => {
        this.error.set(err?.error?.error ?? 'Processing failed');
        this.processing.set(false);
      },
    });
  }

  allTrackIndices(): number[] {
    return (this.mediaInfo()?.audioTracks ?? []).map((_, i) => i);
  }

  /** One-click preset filling the convert draft to fit a platform's size limit. */
  applyPreset(name: 'discord' | 'twitter'): void {
    this.convertEnabled.set(true);
    this.fps.set('');
    this.compressionEnabled.set(false); // size target drives the bitrate instead
    if (name === 'discord') {
      // HEVC + Opus in MKV, capped at 15 MB.
      this.targetFormat.set('mkv');
      this.videoCodec.set('libx265');
      this.audioCodec.set('libopus');
      this.scaleHeight.set('720');
      this.maxSizeMb.set('15');
    } else {
      // H.264 + AAC in MP4, capped at 500 MB.
      this.targetFormat.set('mp4');
      this.videoCodec.set('libx264');
      this.audioCodec.set('aac');
      this.scaleHeight.set('1080');
      this.maxSizeMb.set('500');
    }
  }

  dispose(): void {
    this.stopPolling();
    this.revokeObjectUrl();
  }

  private requestProxy(track: number, onReady: () => void): void {
    if (!this.sourceId) {
      return;
    }
    this.stopPolling();
    this.conversion.ensureProxy(this.sourceId, track).subscribe({
      next: () => { this.pollHandle = setInterval(() => this.pollProxy(track, onReady), 1000); },
      error: () => this.proxyFailed(track),
    });
  }

  private pollProxy(track: number, onReady: () => void): void {
    if (!this.sourceId) {
      return;
    }
    this.conversion.getSource(this.sourceId, track).subscribe({
      next: (source) => {
        if (source.mediaInfo) {
          this.mediaInfo.set(source.mediaInfo);
        }
        if (source.status === 'READY') {
          this.stopPolling();
          this.nativeOk = false; // allow onMetadata to fire for the proxy
          onReady();
        } else if (source.status === 'FAILED') {
          this.stopPolling();
          this.error.set(source.errorMessage ?? 'Preview generation failed');
          this.proxyFailed(track);
        }
      },
      error: () => {/* transient; keep polling */},
    });
  }

  private proxyFailed(track: number): void {
    this.switchingTrack.set(false);
    if (track === 0) {
      this.proxyState.set('failed');
      this.manualFallback.set(true);
    }
  }

  private reset(): void {
    this.stopPolling();
    this.revokeObjectUrl();
    this.previewUrl.set(null);
    this.proxyState.set('none');
    this.manualFallback.set(false);
    this.mediaInfo.set(null);
    this.probing.set(false);
    this.duration.set(0);
    this.previewTrack.set(0);
    this.switchingTrack.set(false);
    this.originalPlayable = false;
    this.resumeAt = null;
    this.resumePlaying = false;
    this.error.set(null);
    this.trimEnabled.set(false);
    this.convertEnabled.set(false);
    this.start.set(0);
    this.end.set(0);
    this.videoCodec.set('');
    this.audioCodec.set('');
    this.scaleHeight.set('');
    this.fps.set('');
    this.compressionEnabled.set(false);
    this.compression.set('MEDIUM');
    this.maxSizeMb.set('');
    this.audioEnabled.set(false);
    this.audioMode.set('ALL');
    this.audioTracks.set([]);
    this.sourceId = null;
    this.nativeOk = false;
    this.triedProxy = false;
    this.pendingProxy = false;
  }

  private stopPolling(): void {
    if (this.pollHandle) {
      clearInterval(this.pollHandle);
      this.pollHandle = undefined;
    }
  }

  private revokeObjectUrl(): void {
    if (this.objectUrl) {
      URL.revokeObjectURL(this.objectUrl);
      this.objectUrl = null;
    }
  }
}

function round(seconds: number): number {
  return Math.round(seconds * 100) / 100;
}

function extensionOf(filename: string): string {
  const dot = filename.lastIndexOf('.');
  return dot >= 0 ? filename.slice(dot + 1).toLowerCase() : '';
}
