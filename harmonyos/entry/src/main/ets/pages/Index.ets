import { common } from '@kit.AbilityKit'
import { image } from '@kit.ImageKit'
import * as engine from 'libqingying.so'
import { Opened, selectOne, importOne, saveCopy, toPixelMap, discard, prune } from '../PhotoStore'
import { LABELS, PANELS, KEYS, PRESETS, ASPECTS, CODECS, GAMUTS, History, maximum, minimum, neutral, styled,
  uncropped, centered, dragCrop, limit } from '../Recipe'

const INK: string = '#0E1217'
const PANEL: string = '#171E26'
const WHITE: string = '#F4F6F9'
const SLATE: string = '#A8B5C3'
const TEAL: string = '#90E6CE'

@Entry
@Component
struct Index {
  @State private ready: boolean = false
  @State private busy: boolean = false
  @State private saving: boolean = false
  @State private selecting: boolean = false
  @State private progress: number = 0
  @State private status: string = '照片只在本机处理'
  @State private panel: number = 0
  @State private keyIndex: number = 0
  @State private edits: number[] = neutral()
  @State private codec: number = 0
  @State private quality: number = 95
  @State private gamut: number = 0
  @State private stamp: string = ''
  @State private wide: boolean = false
  @State private preview: image.PixelMap | undefined = undefined
  @State private original: image.PixelMap | undefined = undefined
  @State private compare: boolean = false
  @State private widthVp: number = 1
  @State private heightVp: number = 1
  @State private pxWidth: number = 1
  @State private pxHeight: number = 1
  @State private zoom: number = 1
  @State private dx: number = 0
  @State private dy: number = 0
  @State private help: boolean = false
  private startZoom: number = 1
  private startX: number = 0
  private startY: number = 0
  private history: History = new History()
  private session: Opened | undefined = undefined
  private before: number[] = []
  private generation: number = 0
  private painting: boolean = false
  private dead: boolean = false
  private cancelled: boolean = false
  private poll: number = -1

  private host(): common.UIAbilityContext {
    return this.getUIContext().getHostContext() as common.UIAbilityContext
  }

  async aboutToAppear(): Promise<void> {
    this.dead = false
    this.busy = true
    try { await prune(this.host().cacheDir) } catch { this.status = '请确认设备有可用缓存空间' }
    finally { this.busy = false }
  }

  aboutToDisappear(): void {
    this.dead = true
    this.generation++
    clearInterval(this.poll)
    this.detach()
  }

  private detach(): void {
    const old = this.session
    this.session = undefined
    if (old !== undefined) old.dispose()
    this.ready = false
    this.original = undefined
    this.preview = undefined
    this.compare = false
    this.help = false
    this.resetView()
  }

  private closePhoto(): void {
    if (this.saving || this.busy) return
    this.generation++
    this.detach()
    this.status = '照片已关闭，原件未改动'
    this.stamp = ''
  }

  private async choose(files: boolean): Promise<void> {
    if (this.busy || this.saving || this.ready) return
    this.busy = true
    let opened: Opened | undefined = undefined
    try {
      const ctx = this.host()
      const uri = await selectOne(ctx, files)
      if (!uri || this.dead) return
      this.status = '正在解码照片…'
      opened = await importOne(ctx, uri)
      const start = neutral()
      const view = await engine.render(opened.info.id, new Float32Array(start).buffer)
      const first = await toPixelMap(view)
      if (this.dead) return
      this.panel = 0
      this.keyIndex = 0
      this.edits = start
      this.history = new History()
      this.session = opened
      this.original = first
      this.preview = first
      this.pxWidth = view.width
      this.pxHeight = view.height
      this.status = opened.kind + '  ·  长按对比，双击回中'
      this.ready = true
      opened = undefined
    } catch {
      this.status = '未能打开。请从「文件」选择本地原片，确认格式、容量和缓存空间。'
    } finally {
      if (opened !== undefined) await opened.dispose()
      this.busy = false
    }
  }

  private invalidate(): void {
    this.generation++
    if (!this.painting) this.paint()
  }

  // At most one preview job; a drag overwrites the pending request, never the export snapshot.
  private async paint(): Promise<void> {
    this.painting = true
    try {
      while (this.session !== undefined && !this.dead) {
        const current = this.generation
        const id = this.session.info.id
        const values = this.panel === 5 ? uncropped(this.edits) : this.edits
        try {
          const frame = await engine.render(id, new Float32Array(values).buffer)
          if (current !== this.generation) continue
          const map = await toPixelMap(frame)
          if (current !== this.generation) {
            await map.release()
            continue
          }
          this.preview = map
          this.pxWidth = frame.width
          this.pxHeight = frame.height
        } catch {
          if (current !== this.generation) continue
          this.status = '预览未更新，请还原参数或重新打开照片'
        }
        break
      }
    } finally { this.painting = false }
  }

  private change(next: number[]): void {
    this.history.record(this.edits, next)
    this.edits = next
    this.invalidate()
  }
  private adjust(key: number, value: number): void {
    const next = this.edits.slice()
    next[key] = value
    this.change(next)
  }
  private slide(value: number, mode: SliderChangeMode): void {
    if (mode === SliderChangeMode.Begin || this.before.length === 0) this.before = this.edits.slice()
    const next = this.edits.slice()
    next[this.keyIndex] = value
    this.edits = next
    if (mode === SliderChangeMode.End || mode === SliderChangeMode.Click) {
      this.history.record(this.before, next)
      this.before = []
    }
    this.invalidate()
  }
  private selectPanel(i: number): void {
    const refresh = this.panel === 5 || i === 5
    this.panel = i
    if (KEYS[i].length) this.keyIndex = KEYS[i][0]
    if (refresh) { this.resetView(); this.invalidate() }
  }
  private autoExposure(): void {
    if (this.session !== undefined) {
      this.adjust(0, this.session.info.ev)
      this.selectPanel(0)
      this.status = '按平均亮度建议曝光 ' + this.edits[0].toFixed(2) + ' EV'
    }
  }
  private resetView(): void { this.zoom = 1; this.dx = 0; this.dy = 0 }
  private viewW(): number { return Math.max(1, Math.min(this.widthVp, this.heightVp*this.pxWidth/this.pxHeight)) }
  private viewH(): number { return Math.max(1, Math.min(this.heightVp, this.widthVp*this.pxHeight/this.pxWidth)) }
  private pan(x: number, y: number): void {
    const mx = Math.max(0, (this.viewW()*this.zoom-this.widthVp)/2)
    const my = Math.max(0, (this.viewH()*this.zoom-this.heightVp)/2)
    this.dx = limit(x,-mx,mx)
    this.dy = limit(y,-my,my)
  }
  private cropDrag(handle: number, event: GestureEvent): void {
    this.edits = dragCrop(this.before,handle,event.offsetX/this.viewW(),event.offsetY/this.viewH())
  }
  private finishCrop(): void {
    if (this.before.length === 40) this.history.record(this.before, this.edits)
    this.before = []
  }
  private rotate(): void {
    const next = uncropped(this.edits)
    next[22] = (next[22]+1)%4
    this.change(next)
  }

  private watermark(): ArrayBuffer {
    const name = this.stamp.trim()
    if (!name.length) return new ArrayBuffer(0)
    const canvas = new OffscreenCanvas(768, 96, LengthMetricsUnit.PX)
    const c = canvas.getContext('2d')
    c.clearRect(0, 0, 768, 96)
    c.font = 'bold 54px sans-serif'
    c.textAlign = 'right'
    c.fillStyle = '#000000'
    c.fillText(name, 758, 72, 740)
    c.fillStyle = '#FFFFFF'
    c.fillText(name, 756, 70, 740)
    return c.getImageData(0, 0, 768, 96).data.buffer
  }

  private async exportCopy(): Promise<void> {
    const input = this.session
    if (input === undefined || this.saving || this.busy) return
    const ctx = this.host()
    const output = ctx.cacheDir + '/qy-' + Date.now() + '-output'
    const id = input.info.id, format = this.codec
    this.saving = true
    this.cancelled = false
    this.progress = 0
    this.status = '按当前参数导出，可继续调色'
    try {
      const task = engine.save(id, new Float32Array(this.edits).buffer, output, format, this.quality, this.gamut, this.watermark())
      this.poll = setInterval(() => {
        const fraction = engine.progress(id)
        if (fraction >= 0) this.progress = Math.min(99, Math.floor(100*fraction))
      }, 200)
      await task
      clearInterval(this.poll)
      if (this.dead || this.cancelled) { this.status = '已取消导出'; return }
      this.selecting = true
      this.progress = 100
      this.status = '请选择新文件保存位置'
      const saved = await saveCopy(ctx, output, input.original, format)
      this.status = saved ? '新文件已保存，原片未修改' : '未保存，已取消'
    } catch {
      this.status = this.cancelled ? '已取消导出' : '导出未完成。请检查可用空间并另存为新文件。'
    } finally {
      clearInterval(this.poll)
      await discard(output)
      this.selecting = false
      this.saving = false
    }
  }

  @Builder
  chip(text: string, active: boolean, action: () => void) {
    Button(text, { type: ButtonType.Capsule })
      .fontSize(14).fontColor(active ? INK : WHITE).height(36)
      .padding({left: 15,right: 15}).backgroundColor(active ? TEAL : '#27323E')
      .onClick(action)
  }
  @Builder
  intro() {
    Scroll() {
      Column({space: 16}) {
        Image($r('app.media.launch')).width(86).height(86)
        Text('清影').fontSize(35).fontWeight(FontWeight.Bold).fontColor(WHITE)
        Text('本地照片与 RAW 编辑').fontSize(16).fontColor(SLATE)
        Button('选择相册照片').width('100%').height(52).fontColor(INK)
          .backgroundColor(TEAL).enabled(!this.busy).onClick(() => { this.choose(false) })
        Button('从文件打开 RAW / TIFF / 照片').width('100%').height(52).fontColor(WHITE)
          .backgroundColor('#293542').enabled(!this.busy).onClick(() => { this.choose(true) })
        if (this.busy) { LoadingProgress().width(30).height(30).color(TEAL) }
        Text(this.status).fontSize(14).fontColor(SLATE).textAlign(TextAlign.Center)
        this.chip('使用说明与隐私', false, () => { this.help = true })
      }.padding(24).constraintSize({maxWidth: 440}).width('100%')
    }.width('100%').height('100%')
  }

  @Builder
  instructions() {
    Scroll() {
      Column({space: 18}) {
        Text('清影  ·  使用说明').fontSize(25).fontWeight(FontWeight.Bold).fontColor(WHITE)
        Text('打开照片').fontSize(17).fontColor(TEAL)
        Text('从系统相册选择一张照片。相机 RAW 和 TIFF 请从「文件」选择本地原件，单文件不超过 512 MB、图像不超过 4500 万像素。不同相机和压缩格式的支持情况可能不同。').fontColor(WHITE).lineHeight(24)
        Text('调整与裁剪').fontSize(17).fontColor(TEAL)
        Text('默认不自动调色。长按查看原图，双指缩放，双击回中。进入裁剪后拖动四角，拖动框内可移动选区，切换工具即应用。局部曝光通过中心、半径和羽化控制。缩放展示的是预览，导出会重新处理原片。').fontColor(WHITE).lineHeight(24)
        Text('保存副本').fontSize(17).fontColor(TEAL)
        Text('在「导出」中选择格式、色域和可选文字水印。编码时可以继续调整，已开始的任务使用当时的参数。编码后选择新文件位置。关闭照片会丢弃本次编辑，原件不变。').fontColor(WHITE).lineHeight(24)
        Text('隐私与存储').fontSize(17).fontColor(TEAL)
        Text('只读取你选择的文件。在应用私有缓存中暂存原片或解码数据，关闭照片或下次启动时清理。导出暂存文件在保存或取消后清理。水印随导出写入图片。应用不联网、不建立账号、不上传照片或收集定位。系统文件服务的云端同步取决于你选择的位置与设置。').fontColor(WHITE).lineHeight(24)
        this.chip('返回',true,()=>{this.help=false})
      }.padding(26).alignItems(HorizontalAlign.Start).constraintSize({maxWidth:650}).width('100%')
    }.width('100%').height('100%')
  }

  @Builder
  bar() {
    Scroll() {
      Row({space:8}) {
        this.chip('关闭',false,() => {
          if (this.saving) { this.status = '请先保存或取消导出'; return }
          this.getUIContext().showAlertDialog({
            title: '关闭照片？', message: '未导出的调整将丢失，原件不会改变。',
            primaryButton: { value: '继续编辑', action: () => {} },
            secondaryButton: { value: '关闭', action: () => { this.closePhoto() } }
          })
        })
        this.chip('裁剪', this.panel === 5, () => { this.selectPanel(this.panel === 5 ? 0 : 5) })
        this.chip('导出', this.panel === 7, () => { this.selectPanel(7) })
        this.chip('撤销',false,() => { this.edits = this.history.undo(this.edits); this.invalidate() })
        this.chip('重做',false,() => { this.edits = this.history.redo(this.edits); this.invalidate() })
        this.chip('自动曝光', false, () => { this.autoExposure() })
        this.chip('还原',false,() => { this.resetView(); this.change(neutral()) })
        this.chip('说明',false,() => { this.help = true })
      }.padding({left:10, right:10})
    }.scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off).width('100%').height(50)
  }

  @Builder
  cropBox() {
    Stack({alignContent: Alignment.TopStart}) {
      Row().width((this.edits[26]-this.edits[24])*this.viewW())
        .height((this.edits[27]-this.edits[25])*this.viewH())
        .border({width:1.5,color:WHITE}).backgroundColor('#0AFFFFFF')
        .position({x:this.edits[24]*this.viewW(),y:this.edits[25]*this.viewH()})
        .gesture(PanGesture({distance:1})
          .onActionStart(() => { this.before = this.edits.slice() })
          .onActionUpdate((e: GestureEvent) => { this.cropDrag(4,e) })
          .onActionEnd(() => { this.finishCrop() })
          .onActionCancel(() => { this.finishCrop() }))
      ForEach([0,1,2,3], (i: number) => {
        Stack() {
          Row().width(16).height(16).borderRadius(8).backgroundColor(TEAL).border({width:1.5,color:INK})
        }.width(38).height(38)
          .position({x:this.edits[i%2 === 0 ? 24 : 26]*this.viewW()-19,
            y:this.edits[i < 2 ? 25 : 27]*this.viewH()-19})
          .gesture(PanGesture({distance:1})
            .onActionStart(() => { this.before = this.edits.slice() })
            .onActionUpdate((e: GestureEvent) => { this.cropDrag(i,e) })
            .onActionEnd(() => { this.finishCrop() })
            .onActionCancel(() => { this.finishCrop() }))
      })
    }.width(this.viewW()).height(this.viewH())
  }

  @Builder
  viewer() {
    Stack() {
      if (this.preview !== undefined && this.original !== undefined) {
        Image(this.compare ? this.original : this.preview)
          .width('100%').height('100%').objectFit(ImageFit.Contain)
          .scale({ x:this.zoom, y:this.zoom }).translate({ x:this.dx, y:this.dy })
          .gesture(GestureGroup(GestureMode.Exclusive,
            PinchGesture({fingers:2}).onActionStart(() => { this.startZoom = this.zoom })
              .onActionUpdate((e: GestureEvent) => {
                if (this.panel !== 5) {
                  this.zoom = limit(this.startZoom*e.scale,1,6)
                  this.pan(this.dx, this.dy)
                }
              }),
            PanGesture().onActionStart(() => { this.startX = this.dx; this.startY = this.dy })
              .onActionUpdate((e: GestureEvent) => {
                if (this.panel !== 5) this.pan(this.startX+e.offsetX,this.startY+e.offsetY)
              }),
            TapGesture({count:2}).onAction(() => { this.resetView() }),
            LongPressGesture({duration:350}).onAction(() => { this.compare = true })
              .onActionEnd(() => { this.compare = false }).onActionCancel(() => { this.compare = false })
          ))
      }
      if (this.panel === 5 && !this.compare) { this.cropBox() }
      if (this.compare) {
        Text('原图').fontColor(WHITE).fontSize(13).backgroundColor('#A8000000')
          .padding(7).borderRadius(6).position({x:12,y:12}).hitTestBehavior(HitTestMode.None)
      }
    }.flexBasis(0).flexGrow(1).alignSelf(ItemAlign.Stretch).backgroundColor('#070A0E').clip(true)
      .onAreaChange((oldArea: Area, area: Area) => {
        this.widthVp = Number(area.width)
        this.heightVp = Number(area.height)
        this.resetView()
      })
  }

  @Builder
  chooser(options: string[], selected: number, apply: (v: number) => void) {
    Scroll() {
      Row({space:8}) {
        ForEach(options, (label: string, i: number) => {
          this.chip(label, i === selected, () => { apply(i) })
        }, (label: string) => label)
      }.padding({left: 10,right:10})
    }.scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off).width('100%').height(42)
  }

  @Builder
  adjustment() {
    if (this.panel === 5) {
      Scroll() {
        Row({space:8}) {
          this.chip('完成',true,() => { this.selectPanel(0) })
          this.chip('旋转 90°',false,() => { this.rotate() })
          this.chip('镜像', this.edits[23] > 0, () => { this.adjust(23,1-this.edits[23]) })
          ForEach(ASPECTS.slice(1),(name: string, i: number) => {
            this.chip(name,false,() => { this.change(centered(this.edits,this.pxWidth,this.pxHeight,i+1)) })
          })
        }.padding({left:10,right:10})
      }.scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off).width('100%').height(42)
    }
    Scroll() {
      Row({space:8}) {
        ForEach(KEYS[this.panel],(k: number) => {
          this.chip(LABELS[k],this.keyIndex === k,() => { this.keyIndex = k })
        },(k: number) => k.toString())
      }.padding({left:10,right:10})
    }.scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off).width('100%').height(42)
    Row({space:6}) {
      Text(this.edits[this.keyIndex].toFixed(2)).fontSize(15).fontColor(TEAL).width(52)
      Slider({min:minimum(this.keyIndex),max:maximum(this.keyIndex),step:this.keyIndex === 21 ? 0.1 : 0.01,
        value:this.edits[this.keyIndex]}).layoutWeight(1).blockColor(WHITE).selectedColor(TEAL)
        .trackColor('#485763').onChange((v: number, mode: SliderChangeMode) => { this.slide(v,mode) })
      this.chip('复位',false,()=>{ this.adjust(this.keyIndex,neutral()[this.keyIndex]) })
    }.height(50).width('100%').padding({left:16,right:12})
  }
  @Builder
  exportOptions() {
    this.chooser(CODECS, this.codec, (i: number) => { this.codec = i })
    this.chooser(GAMUTS, this.gamut, (i: number) => { this.gamut = i })
    if (this.codec === 0) {
      Row() {
        Text('画质  ' + this.quality).fontSize(14).fontColor(WHITE)
        Slider({min:30,max:100,step:1,value:this.quality}).selectedColor(TEAL).layoutWeight(1)
          .onChange((v: number) => { this.quality = v })
      }.width('100%').padding({left:16,right:16}).height(40)
    }
    Row({space:8}) {
      TextInput({text:this.stamp,placeholder:'可选右下角水印'}).fontSize(14)
        .maxLength(24).fontColor(WHITE).backgroundColor('#26313D').layoutWeight(1)
        .onChange((s: string) => { this.stamp = s })
      Button('保存副本').height(42).fontColor(INK).backgroundColor(TEAL)
        .enabled(!this.saving).onClick(()=>{this.exportCopy()})
    }.width('100%').padding({left:10,right:10}).height(50)
  }
  @Builder
  toolbox() {
    Column() {
      this.chooser(PANELS,this.panel,(i: number) => { this.selectPanel(i) })
      Scroll() {
        Column({space:3}) {
          if (this.panel < 6) {
            this.adjustment()
          } else if (this.panel === 6) {
            this.chooser(PRESETS,-1,(i: number) => { this.change(styled(this.edits,i)) })
            Text('预设会替换全局调色，保留裁剪和局部设置。').fontSize(13).fontColor(SLATE).padding(10)
          } else {
            this.exportOptions()
          }
        }.width('100%')
      }.layoutWeight(1).width('100%').align(Alignment.Top)
    }.flexShrink(0).backgroundColor(PANEL).padding({top:6,bottom:6})
      .width(this.wide ? '39%' : '100%')
      .height(this.wide ? '100%' : (this.panel === 7 ? 250 : (this.panel === 5 ? 210 : 164)))
  }

  build() {
    Column() {
      if (this.help) {
        this.instructions()
      } else if (!this.ready) {
        this.intro()
      } else {
        this.bar()
        Flex({direction: this.wide ? FlexDirection.Row : FlexDirection.Column}) {
          this.viewer()
          this.toolbox()
        }.width('100%').layoutWeight(1)
        Row({space:8}) {
          Text(this.status).fontColor(SLATE).fontSize(13).maxLines(2).layoutWeight(1)
          if (this.saving) {
            Text(this.progress + '%').fontSize(13).fontColor(TEAL)
            if (!this.selecting) {
              this.chip('取消',false,() => {
                this.cancelled = true
                if (this.session !== undefined) engine.cancel(this.session.info.id)
              })
            }
          }
        }.padding({left:12,right:12,top:6,bottom:6}).width('100%').constraintSize({minHeight:36})
      }
    }.width('100%').height('100%').backgroundColor(INK)
      .onAreaChange((oldArea: Area, area: Area) => {
        this.wide = Number(area.width)>580 && Number(area.width)>Number(area.height)*1.1
      })
  }
}
