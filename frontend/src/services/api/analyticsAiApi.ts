import { apiClient } from './apiClient';
import type { SriLankanDistrict } from './dispatchApi';
import type { components } from '@/types/generated/analytics-ai-service';

export type AiChatRequest = components['schemas']['AiChatRequest'];
export type AiChatResponse = components['schemas']['AiChatResponse'];

/**
 * `district` is for a system admin: one district, or undefined for the whole island. The server ignores it
 * for a dispatcher, who always gets their own.
 */
export const analyticsAiApi = {
  getDailyDeliveries: async (
    from: string,
    to: string,
    district?: SriLankanDistrict,
    signal?: AbortSignal
  ) => {
    const res = await apiClient.get<components['schemas']['ApiResponseDailyDeliveryReport']>(
      '/v1/analytics/deliveries/daily',
      { params: { from, to, district }, signal }
    );
    return res.data.data;
  },
  getSuccessRate: async (
    from: string,
    to: string,
    district?: SriLankanDistrict,
    signal?: AbortSignal
  ) => {
    const res = await apiClient.get<components['schemas']['ApiResponseDeliverySuccessRate']>(
      '/v1/analytics/success-rate',
      { params: { from, to, district }, signal }
    );
    return res.data.data;
  },
  getFailureReasons: async (
    from: string,
    to: string,
    district?: SriLankanDistrict,
    signal?: AbortSignal
  ) => {
    const res = await apiClient.get<components['schemas']['ApiResponseFailureReasons']>(
      '/v1/analytics/failures',
      { params: { from, to, district }, signal }
    );
    return res.data.data;
  },
  /** SYSTEM_ADMIN only: every district side by side. */
  getDistrictResults: async (from: string, to: string, signal?: AbortSignal) => {
    const res = await apiClient.get<components['schemas']['ApiResponseDistrictResults']>(
      '/v1/analytics/districts',
      { params: { from, to }, signal }
    );
    return res.data.data;
  },
  /** DISPATCHER only: each courier of their district. */
  getCourierResults: async (from: string, to: string, signal?: AbortSignal) => {
    const res = await apiClient.get<components['schemas']['ApiResponseCourierResults']>(
      '/v1/analytics/couriers/results',
      { params: { from, to }, signal }
    );
    return res.data.data;
  },
  chat: async (payload: AiChatRequest, signal?: AbortSignal): Promise<AiChatResponse> => {
    const res = await apiClient.post<components['schemas']['ApiResponseAiChat']>(
      '/v1/ai/chat',
      payload,
      { signal }
    );
    return res.data.data;
  }
};
