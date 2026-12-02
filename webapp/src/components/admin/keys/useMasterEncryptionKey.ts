import { useEffect, useRef, useState } from "react"
import { deriveKeyFromPassword } from "../../../lib/crypto"
import { useToastStore } from "../../../store/useToastStore"

export function useMasterEncryptionKey(accountId: string | null) {
  const [mekInput, setMekInput] = useState("")
  const [unlocked, setUnlocked] = useState<{ accountId: string; key: CryptoKey } | null>(null)
  const attempt = useRef(0)
  const mekKey = unlocked && unlocked.accountId === accountId ? unlocked.key : null

  useEffect(() => {
    try {
      sessionStorage.removeItem("tf_mek")
    } catch {
      console.warn("Could not clear legacy admin key storage.")
    }
  }, [])

  useEffect(() => {
    setUnlocked(null)
    setMekInput("")
    return () => { attempt.current++ }
  }, [accountId])

  async function handleMekSubmit() {
    if (!accountId) return
    const password = mekInput.trim()
    if (!password) {
      useToastStore.getState().addToast("Enter the master encryption key.", "error")
      return
    }
    const request = ++attempt.current
    setMekInput("")
    try {
      const { key } = await deriveKeyFromPassword(password, new Uint8Array(16))
      if (request !== attempt.current) return
      setUnlocked({ accountId, key })
      useToastStore.getState().addToast("Master key loaded. Confirm it matches the server key before saving credentials.", "info", 7000)
    } catch {
      if (request === attempt.current) {
        useToastStore.getState().addToast("Could not unlock the master encryption key.", "error")
      }
    }
  }

  function handleMekClear() {
    attempt.current++
    setUnlocked(null)
    setMekInput("")
  }

  return { mekInput, setMekInput, mekKey, handleMekSubmit, handleMekClear }
}
