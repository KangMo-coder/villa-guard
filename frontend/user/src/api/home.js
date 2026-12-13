import { getMe } from './auth.js';
import { isDemo, request } from './client.js';

export const getHome = async (signal) => {
  if (!isDemo()) return request('/api/me/home', { signal });

  const [{ readHome }, { unit }] = await Promise.all([import('./demo.js'), getMe(signal)]);
  return readHome(unit);
};
