"use client"
import { createContext, useContext, useEffect, useReducer, useState } from "react"
import { api, type Team } from "@/lib/api"

export const TeamCtx = createContext<Team | null>(null)
export const useTeam = () => useContext(TeamCtx)
/** 팀 정보(초대 링크 등)를 서버에서 다시 받는다: 링크를 새로 만든 뒤 다른 화면이 옛 링크를 쓰지 않게 */
export const TeamRefresh = createContext<() => void>(() => {})

/**
 * 단톡 대화를 올릴 수 있는 때(정리 담당이 단톡방에 알린 지 6시간 뒤). 팀 레이아웃이 받아 둔 값은 알린 직후 낡을 수 있어 새로 받는다.
 * from: undefined 불러오는 중, null 아직 안 알림. 그 시각이 되면 다시 그린다(setTimeout 상한 약 24일)
 */
export function useUploadsFrom(t: string) {
  const [from, setFrom] = useState<string | null | undefined>(undefined)
  const [failed, setFailed] = useState(false)
  const [n, retry] = useReducer((x: number) => x + 1, 0)
  const [, tick] = useState(0)
  useEffect(() => {
    api<Team[]>("/teams").then(ts => { setFailed(false); setFrom(ts.find(x => String(x.id) === t)?.uploadsFrom ?? null) }).catch(() => setFailed(true))
  }, [t, n])
  useEffect(() => {
    if (!from) return
    const ms = new Date(from).getTime() - Date.now()
    if (ms <= 0 || ms > 2 ** 31 - 1) return
    const id = setTimeout(() => tick(k => k + 1), ms + 500)
    return () => clearTimeout(id)
  }, [from])
  const waiting = from !== undefined && (from === null || new Date(from) > new Date())
  return { from, failed, retry, waiting }
}
