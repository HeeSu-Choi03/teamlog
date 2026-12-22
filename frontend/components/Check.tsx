import { Icon } from "@/components/Icon"

/** 줄 전체가 눌리는 체크(약관 동의·올리기 동의) */
export function Check({ on, onClick, children }: { on: boolean; onClick: () => void; children: React.ReactNode }) {
  return (
    <button type="button" className="check" role="checkbox" aria-checked={on} onClick={onClick}>
      <span className={`box${on ? " on" : ""}`} aria-hidden><span>{on && <Icon n="check" />}</span></span>
      <span>{children}</span>
    </button>
  )
}
