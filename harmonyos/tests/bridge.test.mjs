// Host-side N-API validation; this is neither ArkTS compilation nor a device test.
import { test, after } from 'node:test'
import assert from 'node:assert/strict'
import { createRequire } from 'node:module'
import { tmpdir } from 'node:os'
import { mkdtempSync, rmSync, existsSync, writeFileSync, readFileSync } from 'node:fs'
import { neutral, centered, dragCrop, History, styled, KEYS, LABELS, minimum, maximum } from '../entry/src/main/ets/Recipe.ts'
const q = createRequire(import.meta.url)('../build/host/qy_host_node.node')
const base = mkdtempSync(tmpdir() + '/qy-bridge-')
after(() => rmSync(base, {recursive:true,force:true}))
const width=480, height=340
const rgba = new Uint8Array(width*height*4)
for (let i=0;i<rgba.length;i+=4) rgba.set([50,80,90,255],i)
const input = base+'/source'
writeFileSync(input,rgba)
const packet = (e=neutral()) => new Float32Array(e).buffer
const empty = new ArrayBuffer(0)
test('all ArkTS controls map to valid native defaults',()=>{
  assert.equal(LABELS.length,40)
  for(const k of KEYS.flat()) assert.ok(minimum(k)<=neutral()[k]&&neutral()[k]<=maximum(k))
  assert.deepEqual(styled(neutral(),0),neutral())
})
test('centred crop ratios and clamped handles',()=>{
  for(const [w,h] of [[480,340],[1920,1080],[200,900]]) {
    const ratios=[w/h,1,4/3,3/2,16/9,3/4,2/3,9/16]
    ratios.forEach((r,i)=>{
      const e=centered(neutral(),w,h,i+1)
      assert.ok(Math.abs((e[26]-e[24])*w/((e[27]-e[25])*h)-r)<1e-6)
      for(let handle=0;handle<5;handle++) for (const x of [-12,12]) for(const y of [-10,10]) {
        const b=dragCrop(e,handle,x,y)
        assert.ok(b[24]>=0&&b[25]>=0&&b[26]<=1&&b[27]<=1&&b[24]<b[26]&&b[25]<b[27])
      }
    })
  }
})
test('history preserves geometry, drops redo after a new edit',()=>{
  const hist=new History()
  const a=centered(neutral(),400,300,2)
  const b=styled(a,3)
  assert.deepEqual(a.slice(24,28),b.slice(24,28))
  hist.record(a,b)
  assert.deepEqual(hist.undo(b),a)
  assert.deepEqual(hist.redo(a),b)
  hist.undo(b)
  hist.record(a,neutral())
  assert.deepEqual(hist.redo(neutral()),neutral())
})
test('asynchronous preview, independent export packet, TIFF roundtrip, overwrite guard',async()=>{
  const {id,ev}=await q.open(input,0,width,height)
  assert.ok(ev>=-2&&ev<=2)
  const frame=await q.render(id,packet())
  assert.deepEqual([...new Uint8Array(frame.rgba).slice(0,4)],[50,80,90,255])
  const buf=packet(),path=base+'/test.tif'
  const task=q.save(id,buf,path,2,95,0,empty)
  new Float32Array(buf)[0]=2
  assert.throws(()=>q.save(id,buf,path,2,95,0,empty))
  const edited=await q.render(id,buf)
  assert.ok(new Uint8Array(edited.rgba)[0]>50)
  await task
  assert.equal(q.progress(id),-1)
  await assert.rejects(q.save(id,buf,path,1,95,0,empty))
  const other=await q.open(path,2,0,0)
  const check=await q.render(other.id,packet())
  assert.ok(Math.abs(new Uint8Array(check.rgba)[0]-50)<2)
  q.close(other.id)
  q.close(id)
  assert.throws(()=>q.render(id,buf))
})
test('cancel, cleanup, retry with a watermark, invalid input packet',async()=>{
  const {id}=await q.open(input,0,width,height)
  const path=base+'/out.png'
  const current=q.save(id,packet(),path,1,95,0,empty)
  q.cancel(id)
  await assert.rejects(current)
  assert.ok(!existsSync(path))
  await q.save(id,packet(),path,1,95,0,new Uint8Array(768*96*4).fill(255).buffer)
  assert.equal(readFileSync(path).subarray(1,4).toString(),'PNG')
  assert.throws(()=>q.render(id,new ArrayBuffer(12)))
  const a=neutral();a[26]=0
  await assert.rejects(q.render(id,packet(a)))
  q.close(id)
})
test('transparent RGBA composites to white in preview (straight and premultiplied)',async()=>{
  const src=base+'/transparent'
  writeFileSync(src,Buffer.alloc(400))
  for (const mode of [3,4]) {
    const {id}=await q.open(src,mode,10,10)
    const frame=await q.render(id,packet())
    assert.deepEqual([...new Uint8Array(frame.rgba).slice(0,4)],[255,255,255,255])
    q.close(id)
  }
})
