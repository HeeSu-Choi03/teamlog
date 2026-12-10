"use client"
import { useParams } from "next/navigation"
import { DecisionDetail } from "@/components/DecisionDetail"

export default function Detail() {
  const { t, d } = useParams<{ t: string; d: string }>()
  return <DecisionDetail t={t} d={d} />
}
