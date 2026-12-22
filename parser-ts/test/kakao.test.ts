import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, readdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { parseKakao, canonical } from "../src/kakao.ts";

const dir = join(import.meta.dirname, "..", "..", "fixtures", "kakao");
const update = process.env.UPDATE_EXPECTED === "1";

for (const f of readdirSync(dir).filter((n) => n.endsWith(".txt"))) {
  test(`fixture ${f}`, async () => {
    const out = canonical(await parseKakao(readFileSync(join(dir, f), "utf8")));
    const exp = join(dir, f.replace(/\.txt$/, ".expected"));
    if (update) writeFileSync(exp, out);
    assert.equal(out, readFileSync(exp, "utf8"));
  });
}

test("오전 12시는 0시, 오후 12시는 12시", async () => {
  const r = await parseKakao("2026년 1월 1일 오전 12:05, 가 : a\n2026년 1월 1일 오후 12:05, 가 : b\n");
  assert.deepEqual(r.messages.map((m) => m.at), ["2026-01-01T00:05", "2026-01-01T12:05"]);
});

test("같은 작성자·같은 분 메시지는 순번으로 구분하고 키가 다르다", async () => {
  const r = await parseKakao("2026년 1월 1일 오후 1:00, 가 : 같음\n2026년 1월 1일 오후 1:00, 가 : 같음\n");
  assert.deepEqual(r.messages.map((m) => m.seq), [0, 1]);
  assert.notEqual(r.messages[0].key, r.messages[1].key);
});

test("본문 속 ' : '는 본문으로 남는다", async () => {
  const r = await parseKakao("2026년 1월 1일 오후 1:00, 가 : 표 : 3쪽\n");
  assert.equal(r.messages[0].author, "가");
  assert.equal(r.messages[0].body, "표 : 3쪽");
});

test("시스템 메시지와 알 수 없는 줄은 건너뛴 수로 센다", async () => {
  const r = await parseKakao("엉뚱한 줄\n2026년 1월 1일 오후 1:00, 하린님이 들어왔습니다.\n");
  assert.equal(r.messages.length, 0);
  assert.equal(r.skipped, 2);
  assert.equal(r.format, "android");
});

test("없는 날짜·시각의 줄은 메시지가 아니라 앞 메시지 본문으로 본다", async () => {
  const r = await parseKakao("2026년 1월 1일 오후 1:00, 가 : 앞\n2026년 2월 30일 오후 1:00, 나 : 가짜\n");
  assert.equal(r.messages.length, 1);
  assert.equal(r.messages[0].body, "앞\n2026년 2월 30일 오후 1:00, 나 : 가짜");
});
