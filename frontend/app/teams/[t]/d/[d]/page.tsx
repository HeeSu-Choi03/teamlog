"use client"
import { useParams } from "next/navigation"
import { DecisionDetail } from "@/components/DecisionDetail"

export default function Detail() {
  const { t, d } = useParams<{ t: string; d: string }>()
  return <DecisionDetail key={d} t={t} d={d} />
}
