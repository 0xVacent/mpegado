import { Component, OnDestroy, OnInit, computed, inject, signal } from '@angular/core';
import { ConvertForm } from './convert-form';
import { TrimForm } from './trim-form';
import { AudioForm } from './audio-form';
import { FileSelector } from './file-selector';
import { Job } from './conversion.service';
import { JobsStore } from './jobs-store';
import { EditorStore } from './editor-store';
import { formatTimecode } from './media-format';

type Tab = 'convert' | 'trim' | 'audio';

@Component({
  selector: 'app-root',
  imports: [FileSelector, ConvertForm, TrimForm, AudioForm],
  templateUrl: './app.html',
})
export class App implements OnInit, OnDestroy {
  readonly store = inject(JobsStore);
  readonly editor = inject(EditorStore);
  readonly tab = signal<Tab>('convert');

  /** Human summary of the edits that the Process button will apply. */
  readonly editSummary = computed(() => {
    const e = this.editor;
    const parts: string[] = [];
    if (e.trimActive()) {
      parts.push(`Trim ${formatTimecode(e.start())}–${formatTimecode(e.end())}`);
    }
    if (e.convertEnabled()) {
      let c = `Convert → ${e.targetFormat()}`;
      if (e.scaleHeight()) c += ` · ${e.scaleHeight()}p`;
      if (e.fps()) c += ` · ${e.fps()}fps`;
      if (e.maxSizeMb()) c += ` · ≤${e.maxSizeMb()}MB`;
      else if (e.compressionEnabled()) c += ` · ${titleCase(e.compression())}`;
      parts.push(c);
    }
    if (e.audioActive()) {
      parts.push(e.audioMode() === 'MERGE'
        ? 'Audio: merge'
        : `Audio: ${e.audioTracks().length} track(s)`);
    }
    return parts;
  });

  ngOnInit(): void {
    this.store.start();
  }

  ngOnDestroy(): void {
    this.store.stop();
    this.editor.dispose();
  }

  jobLabel(job: Job): string {
    let label = job.originalFilename;
    if (job.startSeconds != null && job.endSeconds != null) {
      label += ` · ${job.startSeconds}s–${job.endSeconds}s`;
    }
    if (job.operations.includes('CONVERT')) {
      label += ` · → ${job.targetFormat}`;
      if (job.scaleHeight) label += ` ${job.scaleHeight}p`;
    }
    if (job.operations.includes('AUDIO')) {
      label += ` · audio ${(job.audioMode ?? '').toLowerCase()}`;
    }
    return label;
  }
}

function titleCase(s: string): string {
  return s.charAt(0) + s.slice(1).toLowerCase();
}
