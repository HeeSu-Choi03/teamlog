const CUE = /^\s*(\d+:)?\d{1,2}:\d{2}[.,]\d{3}\s*-->\s*(\d+:)?\d{1,2}:\d{2}[.,]\d{3}/

/** C2 받아쓰기 파일을 글로. 자막(vtt·srt)만 헤더·큐 번호·태그를 빼고(시각 줄은 서버가 읽게 남김), <v 이름>은 "이름 말"로 남긴다. txt는 그대로 */
export function transcriptText(raw: string, name: string): string {
  const s = raw.replace(/^\uFEFF/, "").replace(/\r\n?/g, "\n")
  if (!/\.(vtt|srt)$/i.test(name)) return s.trim()
  const lines = s.split("\n")
  const out: string[] = []
  let skipBlock = false
  for (let i = 0; i < lines.length; i++) {
    const l = lines[i]
    if (!l.trim()) { skipBlock = false; out.push(""); continue }
    if (skipBlock) continue
    if (i === 0 && /^WEBVTT/.test(l)) { skipBlock = true; continue } // 헤더 블록(Kind:, Language: 포함)
    if (/^(NOTE|STYLE|REGION)\b/.test(l)) { skipBlock = true; continue }
    if (CUE.test(l)) { out.push(l.trim()); continue } // R145: 시각 줄은 남긴다(서버가 발언 시각으로 읽는다)
    if (i + 1 < lines.length && CUE.test(lines[i + 1])) continue // 큐 번호·큐 ID: 바로 다음 줄이 시각 줄일 때만
    // R112: 화자는 "이름: "으로, 자막의 &gt;&gt; 같은 엔티티는 글자로
    out.push(l.replace(/<v(?:\.[^ >]*)?\s+([^>]+)>/g, "$1: ").replace(/<\/?(?:[ibuvc]|font|ruby|rt|lang)\b[^>]*>|<\d[\d:.]*>/g, "").replace(/&(lt|gt|amp|quot|#39|nbsp);/g, (_, e: string) => ({ lt: "<", gt: ">", amp: "&", quot: '"', "#39": "'", nbsp: " " })[e] ?? "").trimEnd())
  }
  return out.join("\n").replace(/\n\s*\n(\s*\n)+/g, "\n\n").trim()
}

/** UTF-8로 읽다 깨지면 한국어 윈도우 기본(CP949)으로 다시 */
export async function readText(f: File): Promise<string> {
  const buf = await f.arrayBuffer()
  const b = new Uint8Array(buf, 0, Math.min(2, buf.byteLength)) // R112: 메모장 "유니코드"(UTF-16) 저장본
  if (b[0] === 0xFF && b[1] === 0xFE) return new TextDecoder("utf-16le").decode(buf)
  if (b[0] === 0xFE && b[1] === 0xFF) return new TextDecoder("utf-16be").decode(buf)
  try { return new TextDecoder("utf-8", { fatal: true }).decode(buf) } // R116: 정말 깨질 때만 CP949로(본문의 \uFFFD 글자 때문에 바꾸지 않게)
  catch { return new TextDecoder("euc-kr").decode(buf) }
}
