import { Component, computed, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { AudioMode, AudioStreamInfo } from './conversion.service';
import { EditorStore } from './editor-store';

@Component({
  selector: 'app-audio-form',
  imports: [FormsModule],
  templateUrl: './audio-form.html',
})
export class AudioForm {
  readonly store = inject(EditorStore);

  readonly tracks = computed<AudioStreamInfo[]>(() => this.store.mediaInfo()?.audioTracks ?? []);
  readonly showTracks = computed(() => this.store.audioMode() !== 'ALL');

  readonly modes: { value: AudioMode; label: string }[] = [
    { value: 'ALL', label: 'Keep all' },
    { value: 'SELECT', label: 'Select tracks' },
    { value: 'MERGE', label: 'Merge into one' },
  ];

  setMode(mode: AudioMode): void {
    this.store.audioMode.set(mode);
    this.store.audioEnabled.set(true);
  }

  isSelected(index: number): boolean {
    return this.store.audioTracks().includes(index);
  }

  toggleTrack(index: number): void {
    const next = this.isSelected(index)
      ? this.store.audioTracks().filter((i) => i !== index)
      : [...this.store.audioTracks(), index].sort((a, b) => a - b);
    this.store.audioTracks.set(next);
    this.store.audioEnabled.set(true);
  }

  trackLabel(t: AudioStreamInfo): string {
    const parts = [`Track ${(t.index ?? 0) + 1}`, t.codec ?? ''];
    if (t.channels) parts.push(`${t.channels}ch`);
    if (t.language) parts.push(t.language);
    if (t.title) parts.push(`“${t.title}”`);
    return parts.filter(Boolean).join(' · ');
  }
}
