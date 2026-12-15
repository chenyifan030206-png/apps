import { common } from '@kit.AbilityKit'
import { fileIo as fs, picker } from '@kit.CoreFileKit'
import { image } from '@kit.ImageKit'
import { colorSpaceManager } from '@kit.ArkGraphics2D'
import { photoAccessHelper } from '@kit.MediaLibraryKit'
import * as engine from 'libqingying.so'

const RAW: string[] = ['arw','cr2','cr3','nef','nrw','dng','raf','orf','rw2','pef','srw','rwl','iiq','raw']
export class Opened {
  info: engine.SourceInfo
  path: string
  original: string
  kind: string
  constructor(info: engine.SourceInfo, path: string, uri: string, kind: string) {
    this.info = info
    this.path = path
    this.original = uri
    this.kind = kind
  }
  async dispose(): Promise<void> {
    engine.close(this.info.id)
    await discard(this.path)
  }
}
export async function discard(path: string): Promise<void> {
  try { await fs.unlink(path) } catch { /* A failed open or OS cache eviction may leave no file. */ }
}
export async function prune(cache: string): Promise<void> {
  for (const name of await fs.listFile(cache)) {
    if (/^qy-[0-9]+-(input|output)$/.test(name)) await discard(cache + '/' + name)
  }
}
export async function selectOne(ctx: common.UIAbilityContext, files: boolean): Promise<string> {
  if (files) {
    const dialog = new picker.DocumentViewPicker(ctx)
    const options = new picker.DocumentSelectOptions()
    options.maxSelectNumber = 1
    const selected = await dialog.select(options)
    return selected.length > 0 ? selected[0] : ''
  }
  const options = new photoAccessHelper.PhotoSelectOptions()
  options.MIMEType = photoAccessHelper.PhotoViewMIMETypes.IMAGE_TYPE
  options.maxSelectNumber = 1
  const result = await new photoAccessHelper.PhotoViewPicker().select(options)
  return result.photoUris.length > 0 ? result.photoUris[0] : ''
}

async function orient(source: image.ImageSource, map: image.PixelMap): Promise<void> {
  let orientation: string = ''
  try { orientation = await source.getImageProperty(image.PropertyKey.ORIENTATION) } catch { return }
  const names: string[] = ['','Top-left','Top-right','Bottom-right','Bottom-left','Left-top','Right-top','Right-bottom','Left-bottom']
  const code = orientation.length === 1 ? Number(orientation) : names.indexOf(orientation)
  if (code === 2 || code === 5 || code === 7) await map.flip(true, false)
  if (code === 4) await map.flip(false, true)
  if (code === 3) await map.rotate(180)
  if (code === 6 || code === 7) await map.rotate(90)
  if (code === 8 || code === 5) await map.rotate(270)
}
async function raster(input: fs.File, stage: string): Promise<engine.SourceInfo> {
  const source = image.createImageSource(input.fd)
  try {
    const original = await source.getImageInfo()
    if (original.size.width * original.size.height > 45000000) throw new Error('超过 4500 万像素')
    const opt: image.DecodingOptions = {
      desiredPixelFormat: image.PixelMapFormat.RGBA_8888, editable: true,
      desiredColorSpace: colorSpaceManager.create(colorSpaceManager.ColorSpace.SRGB)
    }
    const map = await source.createPixelMap(opt)
    try {
      await orient(source, map)
      const meta = await map.getImageInfo()
      if (meta.pixelFormat !== image.PixelMapFormat.RGBA_8888) throw new Error('需要 8 位 RGBA 解码')
      const n = meta.size.width * meta.size.height * 4
      const pixels = new ArrayBuffer(n)
      await map.readPixelsToBuffer(pixels)
      const tmp = await fs.open(stage, fs.OpenMode.CREATE | fs.OpenMode.WRITE_ONLY | fs.OpenMode.TRUNC)
      try {
        if (await fs.write(tmp.fd, pixels) !== n) throw new Error('缓存空间不足')
      } finally { await fs.close(tmp) }
      const mode = meta.alphaType === image.AlphaType.PREMUL ? 3 : (meta.alphaType === image.AlphaType.UNPREMUL ? 4 : 0)
      return await engine.open(stage, mode, meta.size.width, meta.size.height)
    } finally { await map.release() }
  } finally { await source.release() }
}

export async function importOne(ctx: common.UIAbilityContext, uri: string): Promise<Opened> {
  const stage = ctx.cacheDir + '/qy-' + Date.now() + '-input'
  const input = await fs.open(uri, fs.OpenMode.READ_ONLY)
  try {
    const stat = await fs.stat(input.fd)
    if (stat.size < 1 || stat.size > 536870912) throw new Error('文件为空或超过 512 MB')
    const ext = input.name.slice(input.name.lastIndexOf('.')+1).toLowerCase()
    const mode = RAW.includes(ext) ? 1 : (['tif','tiff'].includes(ext) ? 2 : 0)
    if (mode === 0) return new Opened(await raster(input,stage), stage, uri, '照片')
    await fs.copyFile(input.fd, stage)
    return new Opened(await engine.open(stage, mode, 0, 0), stage, uri, ext.toUpperCase())
  } catch (error) {
    await discard(stage)
    throw error
  } finally { await fs.close(input) }
}

export async function toPixelMap(frame: engine.Preview): Promise<image.PixelMap> {
  const opts: image.InitializationOptions = {
    size: { width: frame.width, height: frame.height }, alphaType: image.AlphaType.OPAQUE,
    sourcePixelFormat: image.PixelMapFormat.RGBA_8888,
    pixelFormat: image.PixelMapFormat.RGBA_8888, editable: false
  }
  return await image.createPixelMap(frame.rgba, opts)
}

export async function saveCopy(ctx: common.UIAbilityContext, stage: string, original: string, codec: number): Promise<boolean> {
  const dialog = new picker.DocumentViewPicker(ctx)
  const opts = new picker.DocumentSaveOptions()
  opts.newFileNames = ['Qingying-' + Date.now() + ['.jpg', '.png', '.tif'][codec]]
  const uris = await dialog.save(opts)
  if (uris.length === 0) return false
  if (uris[0] === original) throw new Error('请另选新文件')
  const output = await fs.open(uris[0], fs.OpenMode.WRITE_ONLY)
  try {
    if ((await fs.stat(output.fd)).size !== 0) throw new Error('请选择空白新文件')
    await fs.copyFile(stage, output.fd)
    await fs.fsync(output.fd)
    const length = (await fs.stat(output.fd)).size
    if (!length || length !== (await fs.stat(stage)).size) throw new Error('写入不完整')
    return true
  } finally { await fs.close(output) }
}
