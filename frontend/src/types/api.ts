export type Role = 'CUSTOMER' | 'RESTAURANT' | 'RIDER' | 'ADMIN'

export type OrderStatus =
  | 'PLACED'
  | 'ACCEPTED'
  | 'READY'
  | 'PICKED_UP'
  | 'DELIVERED'
  | 'CANCELLED'

export type PaymentStatus = 'PENDING' | 'PAID' | 'REFUND_PENDING' | 'REFUNDED'

export type DelayReason =
  | 'ON_TIME'
  | 'CANCELLED'
  | 'PAYMENT_PENDING'
  | 'KITCHEN_DELAY'
  | 'NO_RIDER_AVAILABLE'
  | 'OFFER_TIMEOUT_RETRY'
  | 'RIDER_GPS_STALE'
  | 'SLOW_TRANSIT'

export interface Coords {
  lat: number
  lng: number
}

export interface OrderItem {
  name: string
  quantity: number
  price: number
}

export interface OrderResponse {
  id: string
  status: OrderStatus
  payment_status: PaymentStatus
  total: number
  customer_id: string
  restaurant_id: string
  assigned_rider_id?: string | null
  items: OrderItem[]
  pickup: Coords
  drop: Coords
  rider_location?: Coords | null
  prep_time_minutes: number
  notes?: string | null
  eta_seconds?: number | null
  placed_at: string
  accepted_at?: string | null
  ready_at?: string | null
  assigned_at?: string | null
  picked_up_at?: string | null
  delivered_at?: string | null
  cancelled_at?: string | null
  created_at: string
  updated_at: string
}

export interface AuthResponse {
  id: string
  email: string
  name: string
  role: Role
  token: string
  capacity?: number | null
}

export interface EvalActorsResponse {
  riders: Array<{ id: string; token: string; capacity: number }>
  restaurants: Array<{ id: string; token: string }>
  customers: Array<{ id: string; token: string }>
}

export interface OfferSummary {
  offer_id: string
  order_id: string
  distance_km?: number | null
  expires_at: string
  batched: boolean
  batch_with_order_id?: string | null
  detour_km?: number | null
  pickup?: Coords | null
  drop?: Coords | null
  restaurant_id?: string | null
  total?: number | null
}

export interface RiderOffersResponse {
  offers: OfferSummary[]
}

export interface AcceptOfferResponse {
  offer_id: string
  order_id: string
  rider_id: string
  status: string
  rider_active_orders: number
  rider_max_capacity: number
  batched: boolean
  batch_with_order_id?: string | null
  detour_km?: number | null
  assigned_at: string
}

export interface PingResponse {
  rider_id: string
  lat: number
  lng: number
  online: boolean
  recorded_at: string
  active_orders: string[]
}

export interface TrackingEvent {
  type: string
  order_id?: string | null
  status?: OrderStatus | null
  rider_id?: string | null
  lat?: number | null
  lng?: number | null
  heading?: number | null
  speed_mps?: number | null
  eta_seconds?: number | null
  eta_minutes?: number | null
  distance_remaining_km?: number | null
  batched?: boolean | null
  batch_with_order_id?: string | null
  timestamp: string
}

export interface SupportAskResponse {
  answer: string
  order_id: string
  delay_reason?: DelayReason | null
  delay_summary?: string | null
  severity?: string | null
  tool_calls_used: string[]
  facts: Record<string, unknown>
  mode: 'llm_tool_call' | 'deterministic_fallback' | 'grounded_not_found' | string
}

export interface OpsOverview {
  total_active_orders: number
  orders_by_status: Record<string, number>
  total_riders: number
  online_riders: number
  busy_riders: number
  delayed_orders: number
  exhausted_jobs: number
  max_surge_multiplier: number
  avg_dispatch_latency_ms?: number | null
  generated_at: string
}

export interface OpsRider {
  id: string
  name: string
  online: boolean
  lat?: number | null
  lng?: number | null
  heading?: number | null
  speed_kmh?: number | null
  last_seen_seconds_ago?: number | null
  active_orders: number
  max_capacity: number
}

export interface OpsRestaurant {
  id: string
  name: string
  lat?: number | null
  lng?: number | null
}

export interface OpsOrder {
  id: string
  status: OrderStatus
  payment_status: PaymentStatus
  total: number
  customer_id: string
  restaurant_id: string
  assigned_rider_id?: string | null
  pickup: Coords
  drop: Coords
  eta_seconds: number
  eta_minutes: number
  delay_reason: DelayReason
  delay_severity: string
  batched: boolean
  batch_with_order_id?: string | null
  detour_km?: number | null
  created_at: string
  ready_at?: string | null
  assigned_at?: string | null
}

export interface DelayAlert {
  order_id: string
  status: OrderStatus
  assigned_rider_id?: string | null
  delay_reason: DelayReason
  severity: string
  summary: string
  elapsed_seconds: number
  expired_offer_count: number
  rider_last_ping_seconds_ago?: number | null
  eta_minutes: number
}

export interface SurgeCell {
  cell: string
  center_lat: number
  center_lng: number
  waiting_orders: number
  available_riders: number
  surge_ratio: number
  surge_multiplier: number
}

export interface SurgeResponse {
  cells: SurgeCell[]
  total_waiting_orders: number
  total_available_riders: number
}

export interface ApiErrorBody {
  error?: {
    code: string
    message: string
    status: number
    trace_id?: string
    details?: Array<{ field: string; message: string }>
  }
}
