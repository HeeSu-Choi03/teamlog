"use client"
import { createContext, useContext } from "react"
import type { Team } from "@/lib/api"

export const TeamCtx = createContext<Team | null>(null)
export const useTeam = () => useContext(TeamCtx)
