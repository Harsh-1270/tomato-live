#!/usr/bin/env node
/**
 * Tomato Live G2 Load & Race Simulator (zero external dependencies — Node 20+).
 *
 * Usage:
 *   node simulator/simulate.mjs --url http://localhost:8080 --riders 100 --orders 300 --duration 120
 *   node simulator/simulate.mjs --url https://tomato.yourdomain.com --riders 100 --orders 200 --duration 120
 */
import crypto from 'node:crypto'

const args = parseArgs(process.argv.slice(2))
const BASE_URL = (args.url || 'http://localhost:8080').replace(/\/+$/, '')
const NUM_RIDERS = Number(args.riders || 100)
const NUM_ORDERS = Number(args.orders || 200)
const NUM_RESTAURANTS = Number(args.restaurants || 10)
const NUM_CUSTOMERS = Number(args.customers || 50)
const DURATION_SEC = Number(args.duration || 120)
const RIDER_CAPACITY = Number(args.capacity || 2)
const WEBHOOK_SECRET = args.secret || process.env.PAYMENT_WEBHOOK_SECRET || 'whsec_aiopen_r2_test'
const CENTER = { lat: 12.9716, lng: 77.5946 }

const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
const jitter = (spread) => (Math.random() - 0.5) * spread

function parseArgs(argv) {
  const out = {}
  for (let i = 0; i < argv.length; i++) {
    if (argv[i].startsWith('--')) {
      const key = argv[i].slice(2)
      const next = argv[i + 1]
      if (next && !next.startsWith('--')) {
        out[key] = next
        i++
      } else {
        out[key] = 'true'
      }
    }
  }
  return out
}

function signWebhook(rawBody) {
  const t = Math.floor(Date.now() / 1000)
  const hmac = crypto.createHmac('sha256', WEBHOOK_SECRET).update(`${t}.${rawBody}`).digest('hex')
  return `t=${t},v1=${hmac}`
}

async function api(path, { method = 'GET', token, body, headers = {} } = {}) {
  const hdrs = { ...headers }
  if (token) hdrs['Authorization'] = `Bearer ${token}`
  let payload
  if (body !== undefined) {
    if (typeof body === 'string') {
      payload = body
      if (!hdrs['Content-Type']) hdrs['Content-Type'] = 'application/json'
    } else {
      payload = JSON.stringify(body)
      hdrs['Content-Type'] = 'application/json'
    }
  }
  const res = await fetch(`${BASE_URL}${path}`, { method, headers: hdrs, body: payload })
  const text = await res.text()
  let json = null
  try {
    json = text ? JSON.parse(text) : null
  } catch {
    json = null
  }
  return { status: res.status, json, text }
}

function percentile(arr, p) {
  if (arr.length === 0) return 0
  const sorted = [...arr].sort((a, b) => a - b)
  const idx = Math.min(sorted.length - 1, Math.floor((p / 100) * sorted.length))
  return Math.round(sorted[idx])
}

async function checkSseSnapshot(orderId, customerToken) {
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), 5000)
  try {
    const res = await fetch(`${BASE_URL}/api/orders/${orderId}/track`, {
      headers: { Authorization: `Bearer ${customerToken}` },
      signal: controller.signal,
    })
    if (!res.ok || !res.headers.get('content-type')?.includes('text/event-stream')) {
      return false
    }
    const reader = res.body.getReader()
    const { value } = await reader.read()
    const chunk = new TextDecoder().decode(value || new Uint8Array())
    return chunk.includes('event:snapshot') || chunk.includes('event: snapshot')
  } catch {
    return false
  } finally {
    clearTimeout(timer)
    controller.abort()
  }
}

async function main() {
  console.log(`\n🍅 Tomato Live G2 Simulator`)
  console.log(`Target: ${BASE_URL} | Riders: ${NUM_RIDERS} | Orders: ${NUM_ORDERS} | Window: ${DURATION_SEC}s\n`)

  // 1. Provision actors
  const seed = await api('/api/eval/actors', {
    method: 'POST',
    body: {
      riders: NUM_RIDERS,
      restaurants: NUM_RESTAURANTS,
      customers: NUM_CUSTOMERS,
      near: CENTER,
      rider_capacity: RIDER_CAPACITY,
    },
  })
  if (seed.status !== 200) {
    throw new Error(`POST /api/eval/actors failed (${seed.status}): ${seed.text}`)
  }

  const riders = seed.json.riders.map((r) => ({
    ...r,
    lat: CENTER.lat + jitter(0.03),
    lng: CENTER.lng + jitter(0.03),
    activeOrders: new Map(), // orderId -> phase
    maxObservedLoad: 0,
  }))
  const restaurants = seed.json.restaurants
  const customers = seed.json.customers

  const orderAssignedTo = new Map() // orderId -> riderId (double-assignment invariant!)
  const readyAtByOrder = new Map()
  const dispatchLatenciesMs = []
  let doubleAssignments = 0
  let capacityViolations = 0
  let ordersCreated = 0
  let ordersReady = 0
  let ordersAccepted = 0
  let ordersDelivered = 0
  let batchedOffers = 0
  let httpErrors = 0
  let sseVerified = false
  let running = true

  // 2. Start moving riders (5s GPS pings + offer polling + accept + pickup + deliver)
  const riderLoops = riders.map(async (rider, idx) => {
    await sleep((idx % 20) * 50)
    // Immediate first ping so rider comes online right away
    await api(`/api/riders/${rider.id}/location`, {
      method: 'POST',
      token: rider.token,
      body: { lat: rider.lat, lng: rider.lng, heading: Math.random() * 360, speed_mps: 6.5 },
    })

    while (running) {
      rider.lat += jitter(0.0012)
      rider.lng += jitter(0.0012)
      const ping = await api(`/api/riders/${rider.id}/location`, {
        method: 'POST',
        token: rider.token,
        body: { lat: rider.lat, lng: rider.lng, heading: Math.random() * 360, speed_mps: 5.5 + Math.random() * 3 },
      })
      if (ping.status >= 400) httpErrors++

      const offersRes = await api(`/api/riders/${rider.id}/offers`, { token: rider.token })
      if (offersRes.status === 200 && Array.isArray(offersRes.json?.offers)) {
        for (const offer of offersRes.json.offers) {
          const acc = await api(`/api/riders/${rider.id}/offers/${offer.offer_id}/accept`, {
            method: 'POST',
            token: rider.token,
          })
          if (acc.status === 200) {
            if (offer.batched || acc.json?.batched) batchedOffers++
            if (orderAssignedTo.has(offer.order_id)) {
              doubleAssignments++
              console.error(`INVARIANT VIOLATION: double assignment on ${offer.order_id}!`)
            }
            orderAssignedTo.set(offer.order_id, rider.id)
            rider.activeOrders.set(offer.order_id, 'READY')
            rider.maxObservedLoad = Math.max(rider.maxObservedLoad, acc.json?.rider_active_orders || rider.activeOrders.size)
            if ((acc.json?.rider_active_orders || 0) > RIDER_CAPACITY) {
              capacityViolations++
              console.error(`INVARIANT VIOLATION: rider ${rider.id} load > ${RIDER_CAPACITY}!`)
            }
            const readyAt = readyAtByOrder.get(offer.order_id)
            if (readyAt) dispatchLatenciesMs.push(Date.now() - readyAt)
            ordersAccepted++
          }
        }
      }

      // Advance active deliveries
      for (const [orderId, phase] of [...rider.activeOrders.entries()]) {
        if (phase === 'READY') {
          const p = await api(`/api/orders/${orderId}/status`, {
            method: 'POST',
            token: rider.token,
            body: { status: 'PICKED_UP' },
          })
          if (p.status === 200) rider.activeOrders.set(orderId, 'PICKED_UP')
        } else if (phase === 'PICKED_UP' && Math.random() < 0.6) {
          const d = await api(`/api/orders/${orderId}/status`, {
            method: 'POST',
            token: rider.token,
            body: { status: 'DELIVERED' },
          })
          if (d.status === 200) {
            rider.activeOrders.delete(orderId)
            ordersDelivered++
          }
        }
      }

      await sleep(5000)
    }
  })

  // 3. Fire orders evenly across the duration window
  const intervalMs = Math.max(20, Math.floor((DURATION_SEC * 1000) / NUM_ORDERS))
  for (let i = 0; i < NUM_ORDERS; i++) {
    const rest = restaurants[i % restaurants.length]
    const cust = customers[i % customers.length]
    const total = Number((150 + Math.random() * 450).toFixed(2))
    const idemKey = `sim-${i}-${crypto.randomUUID()}`

    ;(async () => {
      try {
        const created = await api('/api/orders', {
          method: 'POST',
          token: cust.token,
          headers: { 'Idempotency-Key': idemKey },
          body: {
            restaurant_id: rest.id,
            total,
            drop_lat: CENTER.lat + jitter(0.025),
            drop_lng: CENTER.lng + jitter(0.025),
          },
        })
        if (created.status !== 201) {
          httpErrors++
          return
        }
        ordersCreated++
        const orderId = created.json.id

        if (!sseVerified && i === 0) {
          sseVerified = await checkSseSnapshot(orderId, cust.token)
        }

        const rawWebhook = JSON.stringify({
          id: `sim_evt_${crypto.randomUUID()}`,
          type: 'payment.succeeded',
          data: { order_id: orderId, amount: total },
        })
        const pay = await api('/api/payments/webhook', {
          method: 'POST',
          headers: { 'X-Signature': signWebhook(rawWebhook) },
          body: rawWebhook,
        })
        if (pay.status !== 200) {
          httpErrors++
          return
        }

        const ready = await api(`/api/orders/${orderId}/status`, {
          method: 'POST',
          token: rest.token,
          body: { status: 'READY' },
        })
        if (ready.status === 200) {
          readyAtByOrder.set(orderId, Date.now())
          ordersReady++
        } else {
          httpErrors++
        }
      } catch {
        httpErrors++
      }
    })()

    if ((i + 1) % 50 === 0) {
      console.log(`Progress: dispatched ${i + 1}/${NUM_ORDERS} orders | accepted=${ordersAccepted} delivered=${ordersDelivered}`)
    }
    await sleep(intervalMs)
  }

  // Drain window so final orders finish dispatch & delivery
  console.log('\nDraining in-flight offers and deliveries (25s)...')
  await sleep(25000)
  running = false
  await Promise.allSettled(riderLoops)

  console.log('\n================ SIMULATION REPORT ================')
  console.log(`Orders created          : ${ordersCreated}/${NUM_ORDERS}`)
  console.log(`Orders READY            : ${ordersReady}`)
  console.log(`Orders ACCEPTED         : ${ordersAccepted}`)
  console.log(`Orders DELIVERED        : ${ordersDelivered}`)
  console.log(`Batched offers accepted : ${batchedOffers}`)
  console.log(`SSE snapshot verified   : ${sseVerified ? 'YES' : 'NO'}`)
  console.log(`Dispatch latency p50    : ${percentile(dispatchLatenciesMs, 50)} ms`)
  console.log(`Dispatch latency p95    : ${percentile(dispatchLatenciesMs, 95)} ms`)
  console.log(`Dispatch latency p99    : ${percentile(dispatchLatenciesMs, 99)} ms`)
  console.log(`Double assignments      : ${doubleAssignments}`)
  console.log(`Capacity violations     : ${capacityViolations}`)
  console.log(`HTTP errors             : ${httpErrors}`)
  console.log('===================================================\n')

  if (doubleAssignments > 0 || capacityViolations > 0) {
    process.exit(1)
  }
}

main().catch((err) => {
  console.error('Simulator failed:', err)
  process.exit(1)
})
