// Positions are the native bridge's fixed 40-float ABI, not UI tab positions.
export const LABELS: string[] = [
  '曝光', '色温', '色调', '对比度', '阴影', '高光', '饱和度', '自然饱和度', '黑白',
  '白色色阶', '黑色色阶', '纹理', '清晰度', '去雾', '暗角', '锐化', '明度降噪', '色彩降噪',
  '颗粒', '褪色', '辉光', '拉直', '旋转', '镜像', '左', '上', '右', '下',
  '局部曝光', '中心 X', '中心 Y', '半径', '羽化', '高光压缩', '柔光', '光晕', '柔焦', '横向透视', '纵向透视', '畸变'
]
export const PANELS: string[] = ['光线', '色彩', '细节', '效果', '局部', '裁剪', '预设', '导出']
export const KEYS: number[][] = [
  [0, 3, 5, 4, 9, 10, 33], [1, 2, 7, 6, 8], [11, 12, 13, 15, 16, 17],
  [14, 18, 19, 20, 34, 35, 36], [28, 29, 30, 31, 32], [21, 37, 38, 39], [], []
]
export const PRESETS: string[] = ['原色', '晴日', '暗房', '银盐', '柔雾']
export const ASPECTS: string[] = ['自由', '原幅', '1:1', '4:3', '3:2', '16:9', '3:4', '2:3', '9:16']
export const CODECS: string[] = ['JPEG', 'PNG', 'TIFF 16 位']
export const GAMUTS: string[] = ['sRGB', 'Display P3', 'Adobe RGB']
export function limit(n: number, lo: number, hi: number): number {
  return Math.max(lo, Math.min(n, hi))
}
export function neutral(): number[] {
  const a: number[] = []
  for (let i = 0; i < 40; i++) a.push(0)
  a[26] = 1
  a[27] = 1
  a[29] = 0.5
  a[30] = 0.5
  a[31] = 0.25
  a[32] = 0.45
  return a
}
export function maximum(i: number): number {
  if (i === 0) return 5
  if (i === 21) return 45
  if (i === 28) return 3
  return 1
}
export function minimum(i: number): number {
  if (i === 31) return 0.03
  if (i === 32) return 0.02
  return [8,15,16,17,18,19,20,29,30,34,35,36].includes(i) ? 0 : -maximum(i)
}
export function styled(old: number[], index: number): number[] {
  const next = neutral()
  // Preserve geometry and any local edit.
  for (let i = 21; i <= 32; i++) next[i] = old[i]
  for (let i = 37; i <= 39; i++) next[i] = old[i]
  if (index === 1) {
    next[0] = 0.23; next[1] = 0.11; next[4] = 0.15; next[5] = -0.21; next[7] = 0.18
  } else if (index === 2) {
    next[0] = -0.31; next[1] = -0.09; next[3] = 0.29; next[7] = -0.16; next[14] = -0.18
  } else if (index === 3) {
    next[8] = 1; next[3] = 0.21; next[18] = 0.18; next[19] = 0.05; next[11] = 0.16
  } else if (index === 4) {
    next[1] = 0.05; next[12] = -0.12; next[19] = 0.13; next[20] = 0.19; next[34] = 0.11
  }
  return next
}
export function uncropped(a: number[]): number[] {
  const b = a.slice()
  b[24] = 0; b[25] = 0; b[26] = 1; b[27] = 1
  return b
}
export function centered(a: number[], w: number, h: number, choice: number): number[] {
  if (choice === 0 || w <= 0 || h <= 0) return a.slice()
  const ratio = [0, w/h, 1, 4/3, 3/2, 16/9, 3/4, 2/3, 9/16][choice] * h/w
  const sx = Math.min(1, ratio)
  const sy = Math.min(1, 1/ratio)
  const b = a.slice()
  b[24] = (1-sx)/2; b[25] = (1-sy)/2; b[26] = (1+sx)/2; b[27] = (1+sy)/2
  return b
}
// When no corner is grabbed, move the rectangle without changing its aspect ratio.
export function dragCrop(a: number[], handle: number, dx: number, dy: number): number[] {
  const b = a.slice()
  if (handle === 4) {
    const x = limit(dx, -a[24], 1-a[26]), y = limit(dy, -a[25], 1-a[27])
    b[24] += x; b[26] += x; b[25] += y; b[27] += y
  } else {
    if (handle % 2 === 0) b[24] = limit(a[24]+dx, 0, a[26]-0.025)
    else b[26] = limit(a[26]+dx, a[24]+0.025, 1)
    if (handle < 2) b[25] = limit(a[25]+dy, 0, a[27]-0.025)
    else b[27] = limit(a[27]+dy, a[25]+0.025, 1)
  }
  return b
}
export class History {
  private past: number[][] = []
  private future: number[][] = []
  record(previous: number[], next: number[]): void {
    if (previous.join(',') === next.join(',')) return
    this.past.push(previous.slice())
    if (this.past.length > 50) this.past.shift()
    this.future = []
  }
  undo(current: number[]): number[] {
    if (this.past.length === 0) return current
    this.future.push(current.slice())
    return this.past.pop() as number[]
  }
  redo(current: number[]): number[] {
    if (this.future.length === 0) return current
    this.past.push(current.slice())
    return this.future.pop() as number[]
  }
}
