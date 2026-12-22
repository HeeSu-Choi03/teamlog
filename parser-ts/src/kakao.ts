// 카카오톡 한국어 내보내기(.txt) 파서. 브라우저와 Node에서 같이 돈다(Web Crypto 사용).
// 서버용 Kotlin 구현(backend/.../KakaoParser.kt)과 결과가 같아야 한다: fixtures/kakao/*.expected 참고.

export type Format = "android" | "ios" | "pc" | "unknown";

export interface Message {
  author: string;
  at: string; // yyyy-MM-ddTHH:mm (분 단위, 내보내기에 초가 없음)
  seq: number; // 같은 작성자·같은 분 안의 순번(0부터)
  body: string;
  key: string;
}

export interface ParseResult {
  format: Format;
  room: string;
  skipped: number;
  messages: Message[];
}

// Kotlin과 같게: 줄은 \r\n|\n|\r 로만 나누고, 정규식 .은 모든 문자(s 플래그), 끝 공백은 스페이스·탭·줄바꿈만 지운다.
const LINE = /\r\n|\n|\r/;
const HEADER_ROOM = /^(.+) 님과 카카오톡 대화$/s;
const HEADER_SAVED = /^저장한 날짜 : /;
const ANDROID = /^(\d{4})년 (\d{1,2})월 (\d{1,2})일 (오전|오후) (\d{1,2}):(\d{2}), (.*)$/s;
const IOS = /^(\d{4})\. (\d{1,2})\. (\d{1,2})\. (오전|오후) (\d{1,2}):(\d{2}), (.*)$/s;
const PC_DATE = /^-+ (\d{4})년 (\d{1,2})월 (\d{1,2})일 .요일 -+$/s;
const PC_MSG = /^\[(.+?)\] \[(오전|오후) (\d{1,2}):(\d{2})\] (.*)$/s;
const DATE_ONLY = /^\d{4}년 \d{1,2}월 \d{1,2}일 .요일$/s;
// R176: PC 내보내기의 시각 없는 입장·퇴장 줄. 앞 메시지 본문에 붙지 않게(Kotlin 파서와 같게)
const PC_SYSTEM = /^.{1,40}님이 (?:들어왔습니다|나갔습니다|.{1,80}님을 초대했습니다|.{1,80}님을 내보냈습니다)\.$/;
const SEP = " : ";

const pad = (n: number) => String(n).padStart(2, "0");

function to24(ampm: string, h: number): number {
  if (ampm === "오전") return h === 12 ? 0 : h;
  return h === 12 ? 12 : h + 12;
}

/** 없는 날짜·시각이면 null(그 줄은 본문으로) */
function stamp(y: string, mo: string, d: string, ampm: string, h: string, mi: string): string | null {
  const H = to24(ampm, +h), D = new Date(Date.UTC(+y, +mo - 1, +d));
  if (H > 23 || +mi > 59 || D.getUTCMonth() !== +mo - 1 || D.getUTCDate() !== +d) return null;
  return `${y}-${pad(+mo)}-${pad(+d)}T${pad(H)}:${mi}`;
}

async function sha16(s: string): Promise<string> {
  const buf = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
  return Array.from(new Uint8Array(buf).slice(0, 8), (b) => b.toString(16).padStart(2, "0")).join("");
}

interface Draft { author: string; at: string; body: string }

export async function parseKakao(text: string): Promise<ParseResult> {
  const lines = text.replace(/^﻿/, "").split(LINE);
  let format: Format = "unknown";
  let room = "";
  let skipped = 0;
  let pcDate: string[] | null = null;
  let cur: Draft | null = null;
  const drafts: Draft[] = [];

  const push = (author: string, at: string, body: string) => {
    cur = { author, at, body };
    drafts.push(cur);
  };
  // "시각, 작성자 : 본문" 꼴. " : "가 없으면 시스템 메시지(입장·퇴장 등)
  const timed = (at: string, rest: string) => {
    const i = rest.indexOf(SEP);
    if (i <= 0) { skipped++; cur = null; return; }
    push(rest.slice(0, i), at, rest.slice(i + SEP.length));
  };

  for (const line of lines) {
    let m: RegExpMatchArray | null;
    // 머리말은 첫 메시지 전에만(본문 속 같은 꼴의 줄은 본문으로 남긴다)
    const head = drafts.length === 0;
    if (head && !room && (m = line.match(HEADER_ROOM))) { room = m[1]; continue; }
    if (head && HEADER_SAVED.test(line)) continue;
    let s: string | null;
    if ((m = line.match(ANDROID)) && (s = stamp(m[1], m[2], m[3], m[4], m[5], m[6]))) { format = "android"; timed(s, m[7]); continue; }
    if ((m = line.match(IOS)) && (s = stamp(m[1], m[2], m[3], m[4], m[5], m[6]))) { format = "ios"; timed(s, m[7]); continue; }
    if ((m = line.match(PC_DATE))) { format = "pc"; pcDate = [m[1], m[2], m[3]]; cur = null; continue; }
    if (pcDate && (m = line.match(PC_MSG)) && (s = stamp(pcDate[0], pcDate[1], pcDate[2], m[2], m[3], m[4]))) { push(m[1], s, m[5]); continue; }
    if (DATE_ONLY.test(line)) { cur = null; continue; }
    if (pcDate !== null && PC_SYSTEM.test(line)) { cur = null; skipped++; continue; } // 모바일 시스템 줄처럼 건너뛴 수로
    if (cur) { (cur as Draft).body += "\n" + line; continue; }
    if (/[^ \t]/.test(line)) skipped++;
  }

  const seen = new Map<string, number>();
  const same = new Map<string, number>();
  const messages: Message[] = [];
  for (const d of drafts) {
    let end = d.body.length; // 정규식 대신 뒤에서 한 번 훑기(긴 공백에서 느려지지 않게)
    while (end > 0 && " \t\n".includes(d.body[end - 1])) end--;
    const body = d.body.slice(0, end);
    const k = d.author + "\u0001" + d.at;
    const seq = seen.get(k) ?? 0;
    seen.set(k, seq + 1);
    // 키에는 seq 대신 "작성자·분·본문이 모두 같은 메시지 중 몇 번째"를 넣는다.
    // 내보내기가 같은 분 중간에서 시작해도 겹치는 메시지의 키가 같게 나오도록(증분 업로드 중복 방지)
    const sk = `${k}\u0001${body}`;
    const occ = same.get(sk) ?? 0;
    same.set(sk, occ + 1);
    messages.push({ author: d.author, at: d.at, seq, body, key: await sha16(`${k}\u0001${occ}\u0001${body}`) });
  }
  return { format, room, skipped, messages };
}

const esc = (s: string) => s.replace(/\\/g, "\\\\").replace(/\n/g, "\\n").replace(/\t/g, "\\t");

/** fixtures/kakao/*.expected 형식으로 직렬화 */
export function canonical(r: ParseResult): string {
  const head = [`#format ${r.format}`, `#room ${r.room}`, `#skipped ${r.skipped}`];
  return [...head, ...r.messages.map((m) => [m.author, m.at, m.seq, m.key, esc(m.body)].join("\t"))].join("\n") + "\n";
}
