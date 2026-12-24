import { useEffect, useRef, useState } from 'react'
import { fetchEventSource } from '@microsoft/fetch-event-source'
import { apiUrl } from './api'
import type { TrackingEvent } from '../types/api'

export type SseStatus = 'idle' | 'connecting' | 'open' | 'error'

export function useSseStream(
  path: string | null,
  token: string | null | undefined,
  onEvent: (eventName: string, data: TrackingEvent) => void,
) {
  const [status, setStatus] = useState<SseStatus>('idle')
  const callbackRef = useRef(onEvent)
  callbackRef.current = onEvent

  useEffect(() => {
    if (!path || !token) {
      setStatus('idle')
      return
    }
    const controller = new AbortController()
    setStatus('connecting')

    void fetchEventSource(apiUrl(path), {
      method: 'GET',
      headers: {
        Authorization: `Bearer ${token}`,
        Accept: 'text/event-stream',
      },
      signal: controller.signal,
      openWhenHidden: true,
      async onopen(res) {
        if (res.ok && res.headers.get('content-type')?.includes('text/event-stream')) {
          setStatus('open')
          return
        }
        setStatus('error')
        throw new Error(`SSE open failed (${res.status})`)
      },
      onmessage(msg) {
        if (!msg.data) return
        try {
          const parsed = JSON.parse(msg.data) as TrackingEvent
          callbackRef.current(msg.event || parsed.type || 'message', parsed)
        } catch {
          // Ignore non-JSON keepalives
        }
      },
      onerror() {
        setStatus('error')
        // Let fetchEventSource retry automatically
      },
      onclose() {
        setStatus('idle')
      },
    })

    return () => {
      controller.abort()
    }
  }, [path, token])

  return status
}
