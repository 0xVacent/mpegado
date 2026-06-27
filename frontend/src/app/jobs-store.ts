import { Injectable, inject, signal } from '@angular/core';
import { Capabilities, ConversionService, Job } from './conversion.service';

/**
 * Shared job state for the whole app: the job list (with background polling) and
 * the server-reported capabilities. Forms add new jobs here; the shell renders them.
 */
@Injectable({ providedIn: 'root' })
export class JobsStore {
  private readonly conversion = inject(ConversionService);

  readonly jobs = signal<Job[]>([]);
  readonly capabilities = signal<Capabilities | null>(null);

  private pollHandle?: ReturnType<typeof setInterval>;

  start(): void {
    this.loadCapabilities();
    this.refresh();
    this.pollHandle ??= setInterval(() => this.pollActive(), 1000);
  }

  stop(): void {
    if (this.pollHandle) {
      clearInterval(this.pollHandle);
      this.pollHandle = undefined;
    }
  }

  add(job: Job): void {
    this.jobs.update((list) => [job, ...list]);
  }

  isActive(job: Job): boolean {
    return job.status === 'QUEUED' || job.status === 'RUNNING';
  }

  downloadUrl(job: Job): string {
    return this.conversion.downloadUrl(job.id);
  }

  private loadCapabilities(): void {
    this.conversion.capabilities().subscribe({
      next: (caps) => this.capabilities.set(caps),
      error: () => {/* surfaced by forms that need it */},
    });
  }

  private refresh(): void {
    this.conversion.list().subscribe({
      next: (jobs) => this.jobs.set(jobs),
      error: () => {/* server may not be up yet; ignore */},
    });
  }

  private pollActive(): void {
    for (const job of this.jobs().filter((j) => this.isActive(j))) {
      this.conversion.get(job.id).subscribe({
        next: (updated) =>
          this.jobs.update((list) => list.map((j) => (j.id === updated.id ? updated : j))),
        error: () => {/* transient; keep polling */},
      });
    }
  }
}
