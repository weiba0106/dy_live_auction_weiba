import api from './index'
import type { PaymentSimulationMode } from '../types'

export const roomApi = {
  list: () => api.get('/rooms'),
}

export const auctionApi = {
  listByRoom: (roomId: number) => api.get(`/room/${roomId}/auctions`),
  detail: (id: number) => api.get(`/auction/${id}`),
  register: (id: number) => api.post(`/auction/${id}/register`),
  registration: (id: number) => api.get(`/auction/${id}/registration`),
  bid: (id: number, amount: number, requestId: string) =>
    api.post(`/auction/${id}/bid`, { amount, requestId }),
}

export const userApi = {
  myBids: () => api.get('/user/bids'),
  myOrders: () => api.get('/user/orders'),
  pay: (orderId: number, mode?: PaymentSimulationMode) =>
    api.post(`/order/${orderId}/pay`, mode ? { mode } : undefined),
  paymentStatus: (orderId: number) =>
    api.get(`/order/${orderId}/payment-status`),
  simulatePaymentResult: (orderId: number, result: PaymentSimulationMode) =>
    api.post(`/order/${orderId}/payment-simulation-result`, null, {
      params: { result },
    }),
}
