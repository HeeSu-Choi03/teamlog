"use client"
/** 불러오기 실패: 빈 목록으로 보이지 않게 따로 알리고 다시 시도할 수 있게. retry가 없으면 화면을 다시 불러온다(아직 받은 것이 없을 때) */
export function LoadError({ retry, what, msg }: { retry?: () => void; what?: string; msg?: string | null }) {
  return (
    <div className="info mt" role="alert">
      <span>{msg ?? `${what ? `${what} ` : ""}불러오지 못했어요`}</span>
      <button type="button" className="btn sm" onClick={retry ?? (() => window.location.reload())}>다시 불러오기</button>
    </div>
  )
}
