export interface SourceInfo {
  id: number;
  ev: number;
  width: number;
  height: number;
}
export interface Preview {
  width: number;
  height: number;
  rgba: ArrayBuffer;
}
export function open(path: string, mode: number, width: number, height: number): Promise<SourceInfo>;
export function render(id: number, edits: ArrayBuffer): Promise<Preview>;
export function save(id: number, edits: ArrayBuffer, output: string, codec: number,
  quality: number, gamut: number, stamp: ArrayBuffer): Promise<void>;
export function progress(id: number): number;
export function cancel(id: number): number;
export function close(id: number): number;
