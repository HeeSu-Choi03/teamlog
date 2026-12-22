"use client"
import { useParams, useSearchParams } from "next/navigation"
import { DecisionDetail } from "@/components/DecisionDetail"

export default function Detail() {
  const { t, d } = useParams<{ t: string; d: string }>()
  const fix = useSearchParams().get("fix") === "1"
  return <DecisionDetail key={d} t={t} d={d} startFix={fix} />
}
