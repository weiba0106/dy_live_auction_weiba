import api from './index'
import type { AuctionFormValues, RoomCreateValues } from '../types'

export const roomApi = {
  getMyRoom: () => api.get('/admin/room'),
  create: (params: RoomCreateValues) =>
    api.post('/admin/room', null, { params }),
  update: (id: number, videoUrl: string) =>
    api.put(`/admin/room/${id}`, null, { params: { videoUrl } }),
  start: (id: number) => api.post(`/admin/room/${id}/start`),
  stop: (id: number) => api.post(`/admin/room/${id}/stop`),
}

export const auctionApi = {
  create: (data: AuctionFormValues & { roomId: number }) =>
    api.post('/admin/auction', data),
  update: (id: number, data: AuctionFormValues) =>
    api.put(`/admin/auction/${id}`, data),
  myList: (page: number, size: number) => api.get('/admin/auctions', { params: { page, size } }),
  detail: (id: number) => api.get(`/admin/auction/${id}`),
  start: (id: number) => api.post(`/admin/auction/${id}/start`),
  cancel: (id: number, reason: string) => api.post(`/admin/auction/${id}/cancel`, null, { params: { reason } }),
}

export const orderApi = {
  myOrders: () => api.get('/admin/orders'),
}
