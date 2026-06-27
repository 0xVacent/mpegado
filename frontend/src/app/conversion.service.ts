import { Injectable, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable } from 'rxjs';

export type JobStatus = 'QUEUED' | 'RUNNING' | 'COMPLETED' | 'FAILED';
export type JobOperation = 'CONVERT' | 'TRIM' | 'AUDIO';
export type Compression = 'LOSSLESS' | 'LOW' | 'MEDIUM' | 'HIGH' | 'ULTRA';
export type AudioMode = 'ALL' | 'SELECT' | 'MERGE';

export interface Job {
  id: string;
  operations: JobOperation[];
  status: JobStatus;
  progress: number;
  originalFilename: string;
  outputFilename: string;
  targetFormat: string;
  videoCodec: string | null;
  audioCodec: string | null;
  scaleHeight: number | null;
  fps: number | null;
  compression: Compression | null;
  audioMode: AudioMode | null;
  startSeconds: number | null;
  endSeconds: number | null;
  errorMessage: string | null;
  createdAt: string;
}

export interface FormatOption {
  value: string;
  label: string;
}

export interface CodecOption {
  value: string;
  label: string;
  hardware: boolean;
}

export interface Capabilities {
  formats: FormatOption[];
  videoCodecs: CodecOption[];
  audioCodecs: CodecOption[];
}

export type SourceStatus = 'NONE' | 'PREPARING' | 'READY' | 'FAILED';

export interface VideoStreamInfo {
  codec: string | null;
  width: number | null;
  height: number | null;
  fps: number | null;
  pixelFormat: string | null;
  bitRate: number | null;
}

export interface AudioStreamInfo {
  index: number | null;
  codec: string | null;
  channels: number | null;
  channelLayout: string | null;
  sampleRate: number | null;
  bitRate: number | null;
  language: string | null;
  title: string | null;
}

export interface MediaInfo {
  container: string | null;
  durationSeconds: number | null;
  sizeBytes: number | null;
  bitRate: number | null;
  video: VideoStreamInfo | null;
  audio: AudioStreamInfo | null;
  audioTracks: AudioStreamInfo[];
}

export interface Source {
  id: string;
  status: SourceStatus;
  durationSeconds: number;
  hasProxy: boolean;
  errorMessage: string | null;
  mediaInfo: MediaInfo | null;
}

export interface TrimSpec {
  startSeconds: number;
  endSeconds: number;
}

export interface ConvertSpec {
  targetFormat?: string | null;
  videoCodec?: string | null;
  audioCodec?: string | null;
  scaleHeight?: number | null;
  fps?: number | null;
  compression?: Compression | null;
  maxSizeMb?: number | null;
}

export interface AudioSpec {
  mode: AudioMode;
  tracks: number[];
}

export interface ProcessSpec {
  trim?: TrimSpec | null;
  convert?: ConvertSpec | null;
  audio?: AudioSpec | null;
}

@Injectable({ providedIn: 'root' })
export class ConversionService {
  private readonly http = inject(HttpClient);
  private readonly base = '/api/jobs';

  capabilities(): Observable<Capabilities> {
    return this.http.get<Capabilities>('/api/capabilities');
  }

  /** Apply all configured edits to a source in a single job. */
  process(sourceId: string, spec: ProcessSpec): Observable<Job> {
    return this.http.post<Job>(`${this.base}/process`, {
      sourceId,
      trim: spec.trim ?? null,
      convert: spec.convert ?? null,
      audio: spec.audio ?? null,
    });
  }

  get(id: string): Observable<Job> {
    return this.http.get<Job>(`${this.base}/${id}`);
  }

  list(): Observable<Job[]> {
    return this.http.get<Job[]>(this.base);
  }

  downloadUrl(id: string): string {
    return `${this.base}/${id}/download`;
  }

  /** Upload an original so the server can probe it (and build a preview proxy on demand). */
  createSource(file: File): Observable<Source> {
    const form = new FormData();
    form.append('file', file);
    return this.http.post<Source>('/api/sources', form);
  }

  getSource(id: string, track = 0): Observable<Source> {
    return this.http.get<Source>(`/api/sources/${id}?track=${track}`);
  }

  /** Ask the server to build the preview proxy for an audio track (lazy, cached). */
  ensureProxy(id: string, track = 0): Observable<Source> {
    return this.http.post<Source>(`/api/sources/${id}/proxy?track=${track}`, null);
  }

  sourcePreviewUrl(id: string, track = 0): string {
    return `/api/sources/${id}/preview?track=${track}`;
  }
}
