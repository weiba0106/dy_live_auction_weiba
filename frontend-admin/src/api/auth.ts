import api from './index'
import type { LoginRequest, RegisterRequest } from '../types'

export const authApi = {
  login: (data: LoginRequest) => api.post('/auth/login', data),
  register: (data: RegisterRequest) => api.post('/auth/register', data),
}
