import { Component, computed, inject } from '@angular/core';
import { TitleCasePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Compression } from './conversion.service';
import { EditorStore } from './editor-store';
import { JobsStore } from './jobs-store';

interface Option { value: string; label: string; }

@Component({
  selector: 'app-convert-form',
  imports: [FormsModule, TitleCasePipe],
  templateUrl: './convert-form.html',
})
export class ConvertForm {
  readonly store = inject(EditorStore);
  private readonly jobs = inject(JobsStore);

  readonly formats = computed(() => this.jobs.capabilities()?.formats ?? []);
  readonly videoCodecs = computed(() => this.jobs.capabilities()?.videoCodecs ?? []);
  readonly audioCodecs = computed(() => this.jobs.capabilities()?.audioCodecs ?? []);

  readonly resolutions: Option[] = [
    { value: '', label: 'Original' },
    { value: '2160', label: '2160p (4K)' },
    { value: '1440', label: '1440p (2K)' },
    { value: '1080', label: '1080p' },
    { value: '720', label: '720p' },
    { value: '480', label: '480p' },
    { value: '360', label: '360p' },
  ];

  readonly framerates: Option[] = [
    { value: '', label: 'Original' },
    { value: '60', label: '60 fps' },
    { value: '30', label: '30 fps' },
    { value: '24', label: '24 fps' },
    { value: '15', label: '15 fps' },
  ];

  readonly levels: Compression[] = ['LOSSLESS', 'LOW', 'MEDIUM', 'HIGH', 'ULTRA'];
  readonly descriptions: Record<Compression, string> = {
    LOSSLESS: 'No quality loss · largest file',
    LOW: 'Light compression · high quality',
    MEDIUM: 'Balanced quality and size',
    HIGH: 'Strong compression · smaller file',
    ULTRA: 'Maximum compression · smallest file',
  };

  readonly compressionIndex = computed(() => this.levels.indexOf(this.store.compression()));

  private enable(): void {
    this.store.convertEnabled.set(true);
  }

  setFormat(v: string): void { this.store.targetFormat.set(v); this.enable(); }
  setVideoCodec(v: string): void { this.store.videoCodec.set(v); this.enable(); }
  setAudioCodec(v: string): void { this.store.audioCodec.set(v); this.enable(); }
  setResolution(v: string): void { this.store.scaleHeight.set(v); this.enable(); }
  setFps(v: string): void { this.store.fps.set(v); this.enable(); }
  setMaxSize(v: string): void { this.store.maxSizeMb.set(v); this.enable(); }

  toggleCompression(on: boolean): void {
    this.store.compressionEnabled.set(on);
    if (on) this.enable();
  }

  setCompressionIndex(i: number): void {
    this.store.compression.set(this.levels[i]);
    this.store.compressionEnabled.set(true);
    this.enable();
  }
}
