import { Component, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { EditorStore } from './editor-store';
import { formatTimecode } from './media-format';

@Component({
  selector: 'app-trim-form',
  imports: [FormsModule],
  templateUrl: './trim-form.html',
})
export class TrimForm {
  readonly store = inject(EditorStore);
  readonly formatTimecode = formatTimecode;

  private enable(): void {
    this.store.trimEnabled.set(true);
  }

  setStart(v: number): void { this.store.start.set(v); this.enable(); }
  setEnd(v: number): void { this.store.end.set(v); this.enable(); }

  setStartToCurrent(): void { this.store.start.set(this.store.getCurrentTime()); this.enable(); }
  setEndToCurrent(): void { this.store.end.set(this.store.getCurrentTime()); this.enable(); }
}
