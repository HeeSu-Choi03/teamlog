const CUE = /^\s*(\d+:)?\d{1,2}:\d{2}[.,]\d{3}\s*-->\s*(\d+:)?\d{1,2}:\d{2}[.,]\d{3}/

/** C2 받아쓰기 파일을 글로. 자막(vtt·srt)만 헤더·큐 번호·시각 줄·태그를 빼고, <v 이름>은 "이름 말"로 남긴다. txt는 그대로 */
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
    if (CUE.test(l)) continue
    if (i + 1 < lines.length && CUE.test(lines[i + 1])) continue // 큐 번호·큐 ID: 바로 다음 줄이 시각 줄일 때만
    out.push(l.replace(/<v(?:\.[^ >]*)?\s+([^>]+)>/g, "$1 ").replace(/<[^>]+>/g, "").trimEnd())
  }
  return out.join("\n").replace(/\n\s*\n(\s*\n)+/g, "\n\n").trim()
}

/** UTF-8로 읽다 깨지면 한국어 윈도우 기본(CP949)으로 다시 */
export async function readText(f: File): Promise<string> {
  const buf = await f.arrayBuffer()
  const u = new TextDecoder("utf-8").decode(buf)
  return u.includes("\uFFFD") ? new TextDecoder("euc-kr").decode(buf) : u
}
