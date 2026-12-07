import NiconiComments from '@xpadev-net/niconicomments'
import { ncoSearch } from '@midra/nco-utils/search'
import { threads, watch } from '@midra/nco-utils/api/services/niconico'

// Kotlin側 (NcoBridge) の @JavascriptInterface
declare const NcoBridge: {
  fetch(id: number, url: string, method: string, headers: string, body: string | null): void
  onSearchResult(json: string): void
  onLoaded(json: string): void
}

// WebViewのfetchはCORSで止まるため、通信はKotlin(OkHttp)に任せる
const pending = new Map<number, (r: Response) => void>()
let nextId = 0
window.fetch = (input: RequestInfo | URL, init?: RequestInit) => {
  const id = nextId++
  const url = input instanceof Request ? input.url : input.toString()
  const headers = Object.fromEntries(new Headers(init?.headers).entries())
  return new Promise<Response>((resolve) => {
    pending.set(id, resolve)
    NcoBridge.fetch(id, url, init?.method ?? 'GET', JSON.stringify(headers), (init?.body as string) ?? null)
  })
}
;(window as any).__ncoResolve = (id: number, status: number, body: string) => {
  pending.get(id)?.(new Response(body, { status: status || 599 }))
  pending.delete(id)
}

let canvas = document.getElementById('c') as HTMLCanvasElement
let nc: NiconiComments | null = null
let baseVpos = 0
let baseTs = 0
let rate = 1
let playing = false
let offsetSec = 0
let looping = false
// clear()のたびに進む。話が変わったあとに届いた前の話の検索・読み込み結果を捨てる
let epoch = 0
// load()のたびに進む。後から始めた読み込みだけを使う
let loadSeq = 0

function vpos() {
  const elapsed = playing ? ((performance.now() - baseTs) * rate) / 10 : 0
  return Math.max(baseVpos + elapsed - offsetSec * 100, 0)
}

// 高リフレッシュレートの画面で描きすぎないよう60fpsに抑える (NCOverlayにも同じ設定がある)
const FRAME_MS = 1000 / 60
let lastFrame = 0

function loop(now: number) {
  // rAFの間隔は揺れるので、ちょうどFRAME_MSで判定すると1フレームおきに落ちる
  if (now - lastFrame >= FRAME_MS - 2) {
    lastFrame = now
    nc?.drawCanvas(vpos())
  }
  if (playing) requestAnimationFrame(loop)
  else looping = false
}

function startLoop() {
  // 停止の合図のあとループが止まる前に再生の合図が来ても、2本目を始めない
  if (looping) return
  looping = true
  requestAnimationFrame(loop)
}

function dispose() {
  nc?.clear()
  nc?.destroy()
  nc = null
}

async function search(title: string, duration: number) {
  const my = epoch
  try {
    const r = await ncoSearch.niconico({
      input: title,
      duration,
      targets: { official: true, danime: true },
      userAgent: 'Animiru',
    })
    const list = [...r.official, ...r.danime].map((v) => ({
      id: v.contentId,
      title: v.title,
      comments: v.commentCounter ?? 0,
      length: v.lengthSeconds ?? 0,
    }))
    if (my === epoch) NcoBridge.onSearchResult(JSON.stringify(list))
  } catch (e) {
    if (my === epoch) NcoBridge.onSearchResult('[]')
  }
}

async function load(ids: string[]) {
  const myEpoch = epoch
  const mySeq = ++loadSeq
  const all = []
  for (const id of ids) {
    const w = await watch(id, 'omit')
    if (!w) continue
    // かんたん・引用・AIコメントを除く (NCOverlayのfilterNvCommentと同じ)
    const ignore = w.data.comment.threads
      .filter((t) => t.label.includes('easy') || t.label.includes('extra') || t.forkLabel === 'ai' || t.label === 'ai')
      .map((t) => `${t.forkLabel}:${t.id}`)
    const nv = w.rawData.comment.nvComment
    nv.params.targets = nv.params.targets.filter((t) => !ignore.includes(`${t.fork}:${t.id}`))
    const data = await threads(w)
    if (data) all.push(...data.threads)
  }
  if (myEpoch !== epoch || mySeq !== loadSeq) return
  dispose()
  // NCOverlayと同じく、破棄済みインスタンスが触ったcanvasは使い回さない
  const fresh = canvas.cloneNode() as HTMLCanvasElement
  canvas.replaceWith(fresh)
  canvas = fresh
  nc = all.length ? new NiconiComments(canvas, all, { mode: 'html5', format: 'v1' }) : null
  nc?.drawCanvas(vpos())
  NcoBridge.onLoaded(JSON.stringify({ comments: all.reduce((n, t) => n + t.comments.length, 0) }))
}

Object.assign(window, {
  nco: {
    search,
    load,
    clear() {
      epoch++
      dispose()
    },
    sync(timeSec: number, isPlaying: boolean, speed: number) {
      const wasPlaying = playing
      // 再生が続いているときの毎秒の同期で基準を置き直すと、届くまでの遅れの分だけコメントが飛ぶ。
      // ずれが0.2秒未満なら補間を続ける
      const drift = Math.abs(baseVpos + ((performance.now() - baseTs) * rate) / 10 - timeSec * 100)
      if (isPlaying && wasPlaying && speed === rate && drift < 20) return
      baseVpos = timeSec * 100
      baseTs = performance.now()
      rate = speed
      playing = isPlaying
      if (isPlaying) startLoop()
      else nc?.drawCanvas(vpos())
    },
    setOffset(sec: number) {
      offsetSec = sec
    },
  },
})
