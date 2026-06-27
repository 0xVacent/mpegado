import {
  Component, ElementRef, effect, inject, viewChild,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { AudioStreamInfo } from './conversion.service';
import { EditorStore } from './editor-store';
import { formatBitrate, formatSize, formatTimecode } from './media-format';

@Component({
  selector: 'app-file-selector',
  imports: [FormsModule],
  templateUrl: './file-selector.html',
})
export class FileSelector {
  readonly store = inject(EditorStore);

  private readonly video = viewChild<ElementRef<HTMLVideoElement>>('video');

  readonly formatTimecode = formatTimecode;
  readonly formatSize = formatSize;
  readonly formatBitrate = formatBitrate;

  constructor() {
    // Keep the store's reference to the preview <video> in sync as it appears/disappears.
    effect(() => this.store.setVideo(this.video()?.nativeElement ?? null));
  }

  onFileSelected(event: Event): void {
    const input = event.target as HTMLInputElement;
    this.store.selectFile(input.files?.[0] ?? null);
  }

  trackLabel(t: AudioStreamInfo): string {
    const parts = [`Track ${(t.index ?? 0) + 1}`, t.codec ?? ''];
    if (t.channels) parts.push(`${t.channels}ch`);
    if (t.language) parts.push(t.language);
    if (t.title) parts.push(`“${t.title}”`);
    return parts.filter(Boolean).join(' · ');
  }
}
